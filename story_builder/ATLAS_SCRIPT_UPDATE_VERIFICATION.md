# Atlas Academy Script Update Verification

**Status:** validated against the live Atlas Academy API on 2026-12-11 19:08 HKT
(11:08 UTC).

**Scope:** FGO JP story/event war scripts exposed by the Atlas Academy `nice` API.

**Purpose:** decide, without guessing from the clock, whether every script for one
chapter/event has reached Atlas and is usable as a translation source.

---

## 1. What “Atlas finished” means

Atlas has **no global “update complete” flag**. There is no endpoint that says
“all scripts for this chapter are done”.

For one war/chapter, treat it as complete only when all of the following are true:

1. The war exists in Atlas.
2. The war exposes its quest/phase structure.
3. Every script listed in that structure returns metadata with
   `scriptSizeBytes > 0`.
4. Every script's raw text URL returns non-empty text.
5. The Atlas JP data hash did not change during the check.

This proves that **the scripts Atlas knows about are all present**. It cannot
prove that Atlas knows about a quest it has not ingested at all; see
[Limitations](#8-limitations).

---

## 2. Why one script is not enough

This is not sufficient:

```text
GET /nice/JP/script/9416400010  ->  200
```

A 200 response only proves that one script exists. A new chapter can be partially
loaded: one episode may exist while another episode or phase is still missing.

The authoritative list is the war manifest:

```text
war
└─ spots[]
   └─ quests[]
      └─ phaseScripts[]
         └─ scripts[]
            ├─ scriptId
            └─ script      (raw-text URL)
```

Also check the war-level `scriptId` / `script` when it is not `NONE`.

---

## 3. API inputs

Replace `<WAR_ID>` with the Atlas war ID for the chapter/event.

| Purpose | Endpoint |
|---|---|
| Current data version | `https://api.atlasacademy.io/info` |
| War manifest | `https://api.atlasacademy.io/nice/JP/war/<WAR_ID>` |
| Script metadata | `https://api.atlasacademy.io/nice/JP/script/<SCRIPT_ID>` |
| Latest data commit | `https://git.atlasacademy.io/api/v1/repos/atlasacademy/fgo-game-data/commits?limit=1` |
| Atlas DB chapter view | `https://apps.atlasacademy.io/db/JP/wars` |

`/info` returns a short JP hash. The first six characters of the latest Git
commit should match it:

```json
{
  "JP": {
    "hash": "ca3a81",
    "timestamp": 1796979671
  }
}
```

`JP.timestamp` is the **game data version timestamp**, not the time Atlas
finished fetching. Do not use it as an Atlas completion timestamp.

---

## 4. Check procedure

### Step 0 — Snapshot the data version

1. Read `/info` and record `JP.hash`.
2. Read the latest data commit and record its `sha`, `created`, and
   `Version / DataVer` message.
3. Confirm the commit hash starts with `JP.hash`.

If they do not match, Atlas API and the data repository are on different
versions. Stop and recheck later.

### Step 1 — Build the expected script set

Fetch `/nice/JP/war/<WAR_ID>` and collect:

```text
war.scriptId                       (if not NONE)
war.spots[].quests[].phaseScripts[].scripts[].scriptId
```

Deduplicate the IDs. This is the manifest for the chapter.

If `spots`, `quests`, or `phaseScripts` are missing/empty for a story chapter,
the chapter structure is not fully exposed yet. Do not treat it as complete.

### Step 2 — Check every script ID

For each unique `scriptId`:

1. `GET /nice/JP/script/<SCRIPT_ID>`.
2. Require HTTP 200.
3. Require `scriptSizeBytes > 0`.
4. Fetch the `script` URL returned by the metadata response.
5. Require the response body, after trimming, to be non-empty.

A missing ID, a 404, `scriptSizeBytes == 0`, or empty raw text means the chapter
is not complete.

Do not cache the result while checking. Use `cache: "no-store"` (or a
cache-busting query in a browser) so a CDN/API cache cannot hide a fresh update.

### Step 3 — Recheck stability

Read `/info` again after all scripts have been checked.

- If `JP.hash` changed, Atlas updated while you were checking. Rerun the whole
  manifest check against the new hash.
- If the hash is unchanged and all scripts pass, record the version and start
  translation.

A hotfix can change the DataVer after the initial opening. If Atlas publishes a
new commit while you are translating, rerun the check before publishing the
translation.

### Step 4 — Record the evidence

Record at minimum:

```text
checked_at_utc
war_id
war_name
jp_hash
latest_commit_sha
data_ver
script_count
ready_count
missing_script_ids
```

Pin the translation job to that `war_id` + `jp_hash` + `data_ver`.

### Gap-fill handoff when Atlas is incomplete

An incomplete Atlas check is not the end of the workflow. Run the read-only
planner so the missing scope is explicit:

```powershell
node story_builder/gap-fill.mjs plan <chapter-id>
```

The planner enumerates the same manifest and body checks and separates
`actionable_missing_script_ids` (open sections) from future placeholders. If it
returns `needs_mumu_approval: true`, report the exact missing IDs and ask for
`approve mumu gap-fill`. Only after that approval may the MuMu root capture be
recorded and run:

```powershell
node story_builder/gap-fill.mjs approve <chapter-id> --gap-fingerprint <fp>
node story_builder/gap-fill.mjs capture <chapter-id> --gap-fingerprint <fp>
```

The captured bodies live in a verified local snapshot under
`work/gap-fill/<chapter-id>/`; they do not change the Atlas revision or pretend
to have come from Atlas. Normal `prepare` uses them only where Atlas has no
body and records their provenance. See [gap_fill/README.md](gap_fill/README.md).

---

## 5. Runnable checker

Requires Node.js 20+ (uses built-in `fetch` and `AbortSignal.timeout`).

Save as `check-atlas-scripts.mjs` and run:

```bash
node check-atlas-scripts.mjs 9208
```

```js
#!/usr/bin/env node

const WAR_ID = process.argv[2] ?? process.env.ATLAS_WAR_ID;
if (!WAR_ID) {
  console.error("usage: node check-atlas-scripts.mjs <WAR_ID>");
  process.exit(2);
}

const API = "https://api.atlasacademy.io";
const COMMITS =
  "https://git.atlasacademy.io/api/v1/repos/atlasacademy/fgo-game-data/commits?limit=1";

async function getJson(url) {
  const res = await fetch(url, {
    cache: "no-store",
    signal: AbortSignal.timeout(30_000),
  });
  if (!res.ok) throw new Error(`${res.status} ${url}`);
  return res.json();
}

function collectScriptIds(war) {
  const ids = new Set();
  if (war.scriptId && war.scriptId !== "NONE") {
    ids.add(String(war.scriptId));
  }
  for (const spot of war.spots ?? []) {
    for (const quest of spot.quests ?? []) {
      for (const phase of quest.phaseScripts ?? []) {
        for (const script of phase.scripts ?? []) {
          ids.add(String(script.scriptId));
        }
      }
    }
  }
  return [...ids].sort();
}

async function checkScript(id) {
  try {
    const meta = await getJson(`${API}/nice/JP/script/${id}`);
    const size = Number(meta.scriptSizeBytes ?? 0);
    let textLength = 0;

    if (meta.script) {
      const textRes = await fetch(meta.script, {
        cache: "no-store",
        signal: AbortSignal.timeout(30_000),
      });
      if (textRes.ok) {
        textLength = (await textRes.text()).trim().length;
      }
    }

    return {
      scriptId: id,
      size,
      textLength,
      ok: size > 0 && textLength > 0,
    };
  } catch (error) {
    return {
      scriptId: id,
      size: 0,
      textLength: 0,
      ok: false,
      error: error.message,
    };
  }
}

async function main() {
  const infoBefore = await getJson(`${API}/info`);
  const war = await getJson(`${API}/nice/JP/war/${WAR_ID}`);
  const ids = collectScriptIds(war);
  const results = new Array(ids.length);

  let cursor = 0;
  async function worker() {
    while (cursor < ids.length) {
      const index = cursor++;
      results[index] = await checkScript(ids[index]);
    }
  }
  await Promise.all(
    Array.from({ length: Math.min(5, ids.length) }, () => worker())
  );

  const infoAfter = await getJson(`${API}/info`);
  let latestCommit = null;
  try {
    latestCommit = (await getJson(COMMITS))[0] ?? null;
  } catch {
    // Git API is an auxiliary signal; script checks still decide readiness.
  }

  const stable = infoBefore.JP.hash === infoAfter.JP.hash;
  const hashMatches = latestCommit
    ? latestCommit.sha.startsWith(infoAfter.JP.hash)
    : null;
  const missing = results.filter((result) => !result.ok);
  const ok =
    ids.length > 0 &&
    missing.length === 0 &&
    stable &&
    hashMatches !== false;

  console.log(
    JSON.stringify(
      {
        checkedAt: new Date().toISOString(),
        warId: war.id,
        warName: war.name,
        scriptCount: ids.length,
        readyCount: results.length - missing.length,
        missing,
        jpHashBefore: infoBefore.JP.hash,
        jpHashAfter: infoAfter.JP.hash,
        stable,
        latestCommit: latestCommit
          ? {
              sha: latestCommit.sha,
              created: latestCommit.created,
              message: latestCommit.commit?.message?.trim(),
            }
          : null,
        hashMatches,
        ok,
      },
      null,
      2
    )
  );

  process.exitCode = ok ? 0 : 1;
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
```

Exit code `0` means all **listed** scripts are present, non-empty, and the data
hash was stable during the check. Exit code `1` means incomplete or unstable.

A successful run looks like:

```json
{
  "warId": 9208,
  "scriptCount": 39,
  "readyCount": 39,
  "missing": [],
  "stable": true,
  "hashMatches": true,
  "ok": true
}
```

---

## 6. Pass/fail matrix

| Manifest | All scripts 200 | All raw text non-empty | Hash stable | Verdict |
|---|---:|---:|---:|---|
| Present | Yes | Yes | Yes | **Complete for this war** |
| Present | Yes | No | Any | Incomplete: script content missing |
| Present | No | No | Any | Incomplete: script endpoint missing |
| Missing/partial | — | — | Any | Incomplete: war structure not ready |
| Present | Yes | Yes | No | Recheck: Atlas changed during check |

---

## 7. Validation record

Live check performed while writing this document:

```text
checked_at_utc: 2026-12-11T11:08:06Z
checked_at_hkt: 2026-12-11 19:08:06
war_id: 9208
war_name: 特N型生命圏 GUNMA
jp_hash_before: ca3a81
jp_hash_after: ca3a81
latest_commit: ca3a819280e610ab2e2fee21863c2cc3ce6d5afd
data_ver: 2741
script_count: 39
ready_count: 39
missing: []
```

All 39 script metadata responses had `scriptSizeBytes > 0`, and all 39 raw-text
URLs returned non-empty text. The JP hash matched the latest commit during the
check. This validates the manifest enumeration and text check against a real
Atlas war.

Validation commands used the same endpoints documented above:

```text
https://api.atlasacademy.io/info
https://api.atlasacademy.io/nice/JP/war/9208
https://api.atlasacademy.io/nice/JP/script/<SCRIPT_ID>
```

---

## 8. Limitations

### 8.1 Atlas cannot reveal a quest it never ingested

The manifest is generated from what Atlas has ingested. If Atlas has not yet
ingested a whole quest, that quest will not appear in `war.spots[].quests[]`, and
this checker cannot know it is missing.

For a new chapter, cross-check the expected structure against one of:

- the in-game chapter/episode list;
- the official opening notice;
- the previous DataVer / Atlas DB chapter page;
- the game master data (`mstQuest`, `mstQuestPhase`) when available.

If the quest count/section list itself is short, the chapter is not complete even
if every listed script passes.

### 8.2 “Non-empty” is not a full content proof

A non-empty script can still be truncated. `scriptSizeBytes > 0` and
`text.trim().length > 0` catch missing/empty files, not every partial file.

For high-stakes chapters, also compare one of:

- the first and last dialogue lines;
- expected episode count;
- a hash of the raw text against a known-good copy.

### 8.3 This is per war, not global

The result applies to the `warId` you queried. An event can contain multiple
wars, and main-story chapters/event stories can be separate entries. Check every
war you intend to translate.

### 8.4 Caching layers

Atlas API, the static asset host, and your app can each cache. Use
`cache: "no-store"` or a cache-busting URL. Do not trust a cached chapter page
that still shows old text.

---

## 9. Timing context

The checker is time-independent: if all scripts are already present at 18:xx,
you can start early; if they are not, wait for the manifest/scripts to fill in.

Recent story openings show a two-stage pattern:

| Story | Official opening (JST) | Atlas preload commit | Atlas post-opening commit |
|---|---:|---|---|
| パスト・カルデア | 2026-06-03 **20:00** | 18:02 DataVer 2568 | 20:02 DataVer 2570 |
| ぐだぐだ水着 2026 | 2026-11-11 **20:00** | 18:01 DataVer 2708 | 20:01 DataVer 2710 |
| ハロウィン 2026 | 2026-09-16 **20:00** | 18:31 DataVer 2658 | 20:01 DataVer 2660 |

Consequences:

- **18:xx is often a preload**, not necessarily the story opening.
- Do not treat the first commit as completion; run the manifest/script check.
- If all scripts pass at 18:xx, preload is usable and you may start early.
- If scripts are missing, wait for the post-opening data and re-run.
- Atlas's published expectation is still “within an hour of a new game version”.
  Use the script check as the real gate, not the clock alone.

References:

- [Atlas Academy API](https://atlasacademy.io/apps/)
- [Atlas `/info`](https://api.atlasacademy.io/info)
- [Atlas data commits](https://git.atlasacademy.io/atlasacademy/fgo-game-data/commits)
- [Atlas DB wars](https://apps.atlasacademy.io/db/JP/wars)
- [Atlas commit for 2026-12-11](https://git.atlasacademy.io/atlasacademy/fgo-game-data/commit/ca3a819280e610ab2e2fee21863c2cc3ce6d5afd)

---

## 10. Quick runbook

```text
1. Get warId for the chapter/event.
2. Run: node check-atlas-scripts.mjs <WAR_ID>
3. If exit code != 0:
   - inspect missing[] in JSON;
   - wait 2–5 minutes;
   - rerun;
   - if JP hash changed, rerun from scratch.
4. On success:
   - record jpHash / commit / DataVer / scriptCount;
   - start translation;
   - pin the source to that version.
5. If scripts change/DataVer changes later:
   - rerun before publishing.
```

For the 20:00 JST story schedule, a practical check window is:

```text
19:00 HKT  story opens
19:05 HKT  first full manifest check
19:15 HKT  normal start
20:00 HKT  Atlas 1-hour SLO buffer
```

If the official opening is 18:00 JST, shift the window two hours earlier.

---

**Repository note:** this document lives with the tracked Story Library workflow
in `story_builder/`. The checker is intentionally independent of the app; it
validates the Atlas source before the prepare step.
