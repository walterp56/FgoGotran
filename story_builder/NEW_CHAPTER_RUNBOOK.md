# New Chapter Runbook

This is the operator runbook for translating a **new** Story Library chapter with
one SQLite pack per chapter. It is not a guide for retranslating `event-80639`;
leave that existing pack alone. For the chat-only, approval-gated flow where the
user never runs commands, see
[CHAT_OPERATOR_HANDBOOK.md](CHAT_OPERATOR_HANDBOOK.md).

## 0. Before starting

```powershell
git status --short
git log -3 --oneline
```

Keep existing edits separate from the translation run. Record HEAD, changed
paths, approved chapter ID, current version and DB hash. Do not commit without
authorization, and never upload or publish Story Library packs (the owner
handles CDN/S3 publication manually). On a daily update, begin with the baseline
checks in [section 10](#10-day-by-day-re-release) before preparing the TSV.

Before `prepare`, verify the chapter's Atlas script completeness with
[ATLAS_SCRIPT_UPDATE_VERIFICATION.md](ATLAS_SCRIPT_UPDATE_VERIFICATION.md). The
gate requires every script in the war manifest to return metadata and non-empty
raw text; a single working script is not sufficient. If only the body of an
open-section script is missing, use the conditional MuMu gap-fill gate below
before asking for `approve tsv`.

### Atlas gap preflight and MuMu gap-fill

```powershell
node story_builder/gap-fill.mjs plan <chapter-id>
```

`plan` is read-only and checks every manifest script body, future placeholders,
and already verified snapshots under `work/gap-fill/<chapter-id>/`.

- `next_gate: approve tsv`: Atlas (or a verified local snapshot) covers all
  expected scripts. Continue to `approve tsv`.
- `next_gate: approve mumu gap-fill`: report the missing IDs and required
  bundles, then ask the user for `approve mumu gap-fill`. Only after that reply:

  ```powershell
  node story_builder/gap-fill.mjs approve <chapter-id> --gap-fingerprint <fp>
  node story_builder/gap-fill.mjs capture <chapter-id> --gap-fingerprint <fp>
  ```

  `capture` reads only the listed bundles from the dedicated local MuMu instance
  over loopback ADB; it never writes to FGO. If it reports `needs_download`, the
  user must open the relevant story normally in FGO in MuMu and the same
  approved capture can be retried. If the scope changed, run `plan` again and
  request fresh approval. [gap_fill/README.md](gap_fill/README.md) documents the
  decoder venv, key table, and failure states.
- `wait_for_release`: only future placeholder scripts are missing; do not ask
  for root capture or continue preparation yet.
- `blocked_bundle_mapping`: report the blocker; do not capture.

After a verified snapshot exists, the normal `prepare` automatically resolves
Atlas-missing bodies from `work/gap-fill/<chapter-id>/` and records `gap_fill`
provenance in `source-inventory.json`. Do not stage files by hand. A verified
snapshot whose parsed content disagrees with a newly available Atlas body is a
blocking conflict, not an automatic replacement.

Do **not** reuse old response files after a policy change. A response produced
before the current quote/punctuation rules may still contain `「」` and will fail
`check`.

## 1. Find and prepare the chapter

Use the Japanese event/chapter title.

### Event

```powershell
node story_builder/story-library.mjs lookup "<JP event title>"
node story_builder/story-library.mjs prepare <event-id>
```

### Main Story

Main Story is not in the event index. Use the war lookup:

```powershell
node story_builder/story-library.mjs lookup --war "<JP chapter title>"
node story_builder/story-library.mjs prepare --war <war-id>
```

The chapter ID is `main-<war-id>`, for example `main-501`. Only `main` quests
are included; free quests are excluded.

### Interlude

Interludes are individual `friendship` quests (`lookup --interlude` matches both
quest titles and servant names, e.g. `"杉谷善住坊"` or `"限界凌駕の狙撃"`):

```powershell
node story_builder/story-library.mjs lookup --interlude "<JP interlude or servant name>"
node story_builder/story-library.mjs prepare --interlude <quest-id>
```

The chapter ID is `interlude-<quest-id>`, for example `interlude-91100102`.
Use one DB per interlude. Interlude menu titles must use the servant-oriented
format:

```text
<localized servant name> — <localized chapter title>
```

`lookup --interlude` now reports the quest's `servant_id` and localized servant
names. `prepare` stores that servant metadata in `source-inventory.json`, and
the title proposal requires all four titles to begin with the localized servant
name and ` — `. Do not use a bare chapter title for an interlude.

### Chocolate servant chapters

Chocolate is servant-oriented, not year-oriented. Ensure
`story_builder/work/chocolate-manifest.json` is up to date (run
`chocolate-library.mjs discover` + `audit` when a new Valentine event arrives),
then use the standard lookup and prepare commands:

```powershell
node story_builder/story-library.mjs lookup --chocolate "<JP servant or CE name>"
node story_builder/story-library.mjs prepare --chocolate <servant-id>
```

The chapter ID is `chocolate-<servantId>` (resolved through
`valentineEquipOwner`; see [README.md](README.md)).

This writes under:

```text
story_builder/work/<chapter-id>/
  <chapter-id>.tsv
  source-inventory.json
  validation.json
story_builder/work/sources/<chapter-id>/
story_builder/work/atlas-<chapter-id>.json
```

For an event, `<chapter-id>` is `event-<event-id>`; for Main Story it is
`main-<war-id>`; for an interlude it is `interlude-<quest-id>`; for a
servant-oriented chocolate chapter it is `chocolate-<servantId>`.

Check the status:

```powershell
node story_builder/story-library.mjs size-tokens <chapter-id>
```

The work folder is ignored by Git. Do not commit story scripts or TSV content.

## 2. Official Atlas pre-fill (Stage 0) & chapter sheet (Stage 1)

First check whether Atlas Academy already ships complete official CN / TW / NA
scripts for this chapter (Option A: aligns 1-to-1, normalizes quotes to our
locale policy, and stages `responses/official-<locale>.json` at zero AI cost):

```powershell
node story_builder/story-translation.mjs official-prefill <chapter-id> all
# For older/rerun chapters with partial official alignment (hybrid_eligible: true),
# stage 100%-clean official scripts and send only divergent scripts to AI:
node story_builder/story-translation.mjs official-prefill <chapter-id> all --hybrid
```

Only locales listed in `needs_ai_translation` need full AI translation. For any
locale in `official_with_fixups`, patch only the few structural rows listed in
`translation/<locale>/official-fixups.json` (preserving official wording) into
`responses/official-fixups-<locale>.json` and run `check`. For AI locales,
auto-scaffold the private chapter sheet before translating:

```powershell
node story_builder/story-translation.mjs sheet-init <chapter-id>
```

This writes `story_builder/work/<chapter-id>/translation/chapter-sheet.json`
pre-filled with every speaker, explicit gender (`unknown` / `性別不明` flagged
`no_gendered_honorific: true`), `[charaSet]` cast hints for `？？？`, all
`[&male:female]` patterns, recurring `unmatched_candidates` (katakana and
quoted `『…』` chapter terms), semantic/spaced rubies, and repeated-script
counts. Review and lock every `TODO_DECIDE` / `TODO_LOCK` item (names,
speaker→addressee pairs, `[&male:female]` pairs, top chapter `terms` from
`unmatched_candidates`, and `wordplay` — setting `"decision": "drop"` on pure
phonetic `spaced_hiragana` emphasis rubies so workers never emit Romaji inside
`〈〉`), then set `"status": "locked"` **before** running `next-wave` / `export`
so every exported batch embeds the locked sheet. `check` enforces locked speaker
names and rejects `romaji-in-ruby`.

## 3. Sequential wave-relay export (Stage 2 — 5h-quota safe & lean coordinator)

Do **not** spawn dozens of parallel subagents or `/swarm` bursts — sequential
waves of 6–10 batches keep context coherent and minimize quota burn on Google AI
Pro / GPT Plus (and resume cleanly across 5-hour quota windows or separate quota
pools).

Coordinator anti-bloat discipline:

- Do **not** run manual `Import-Csv` / `Get-Content` / `foreach` / `Select-String`
  or ad-hoc `node -e` inspection/merge scripts — use built-in
  `story-translation.mjs wave-status <chapter-id> all` and
  `story-translation.mjs qa-merge <chapter-id> <locale>`.
- **Long chapters (>12 batches)**: rotate to a fresh Coordinator window per
  locale or every ~15–20 waves (resuming cleanly from disk via `wave-status`) so
  Coordinator context stays under 80K instead of ballooning past 500K+. Keep
  concurrent child subagents **≤ 4** and use long wait timeouts (`600s`).
- **Always isolate each locale (`cn`, `tw`, `en`) in its own clean worker
  subagent or fresh window — even for short chapters (≤120 rows).** Translating
  `tw` in the same session right after `cn` causes S2T phrasing drift and
  balloons coordinator context to 250k+ tokens before `approve db`.
- **Short chapters (≤2 batches / ≤170 rows)**: assign all 1–2 batches to each
  locale's isolated worker in **one** turn (skip the separate pilot round-trip).
  **Medium/large chapters (≥3 batches)**: after Pilot Batch 1 passes `check`,
  dispatch **2–4 batches per fresh worker wave** in **one** turn and run
  `wave-status` / `check` **once** after the wave finishes. For 1–3 row
  mechanical fixes (e.g. stray simplified chars in TW), patch directly instead
  of waking a heavy worker subagent via `send_message`.

```powershell
# Rolls completed term_proposals into terms.json, propagates exact repeats,
# exports readable-v2 batches (max 85 rows/scene) with translated previous_context,
# and prints the next wave of pending batches:
node story_builder/story-translation.mjs next-wave <chapter-id> cn --size 8
```

Repeat per wave until `done: true`, then repeat for each remaining AI locale
(`tw`, `en`). Use a fresh `responses/` directory for a new chapter.

## 4. Lean translation-agent prompt (low-step discipline)

Give the worker this prompt, replacing `<locale>`, `<chapter-id>`, and wave
batch paths. Workers read **only** the brief, locale card, and batch JSON (~7.5
KB overhead instead of 52 KB):

```text
You are the <locale> translation agent for FGO Story Library.

Read ONLY these files:
1. story_builder/translation-worker-brief.md
2. story_builder/translation-agent-<locale>.md
3. Your assigned readable-v2 batch JSON file(s) listed below (they already embed
   chapter_sheet locks, glossary, character_context, and translated previous_context).

Assigned wave batches:
- Input:  story_builder/work/<chapter-id>/translation/<locale>/batch-XXX.json
- Output: story_builder/work/<chapter-id>/translation/<locale>/responses/batch-XXX.json

Strict rules:
- Translate directly and write valid UTF-8 (no BOM) response JSON sequentially
  one batch at a time (`batch-001.json` written before reading `batch-002.json`).
- Do NOT run `pwsh`/`bash`, `grep`, `glob`, or `check`, do NOT write
  pretty-print/unpack scripts, do NOT read `story_builder/*.mjs` or `app/src/**`,
  and do NOT read other chapters or old responses.
- Preserve [%N], [&male:female] (including empty-side forms), true semantic/foreign
  ruby, emphasis ⟦⟧, [line N] bars, and 1-to-1 box alignment. Drop `〈〉` on
  phonetic spaced-hiragana emphasis — NEVER write Romaji inside `〈〉` or
  self-redundant `X〈X〉`.
- Use meta cues (branch, scene_cut, tone, ruby_keep, repeat_of) for quality only;
  never copy metadata into target text.
- Never add gendered honorifics (先生/小姐/女士, Mr./Ms.) to gender: unknown / 性別不明 names.
- Record new proper nouns/terms in term_proposals (never `〈〉` rubies or generic
  1–2 char nouns). Return a short summary only (no dialogue text).
```

For a **pilot**, translate batch 1 only, run `check`, and inspect before running
the remaining waves.

## 5. Check & Stage-3 High-Risk QA Pass before apply

Run the validator after each wave (or check all three locales at once with
`check <chapter-id> all`):

```powershell
node story_builder/story-translation.mjs check <chapter-id> cn `
  story_builder/work/<chapter-id>/translation/cn/responses
# Or check cn + tw + en in one command:
node story_builder/story-translation.mjs check <chapter-id> all
```

Once all batches for an AI-translated locale pass `check` with 0 errors, run the
100% full-scene Pass-2 independent editor review (default on DSH) using
`review-export` → clean editor subagents → `qa-merge` → `qa-apply`:

```powershell
node story_builder/story-translation.mjs review-export <chapter-id> cn
# Clean Pass-2 editor wave subagents write work/<chapter-id>/translation/cn/review/qa-patch-*.json
node story_builder/story-translation.mjs qa-merge <chapter-id> cn
node story_builder/story-translation.mjs qa-apply <chapter-id> cn `
  story_builder/work/<chapter-id>/translation/cn/review/qa-patch-merged.json `
  --qa-model "<versioned-label>" --qa-harness "<label>"
```

(`qa-apply` pre-validates every fix atomically before writing so broken Pass-2
edits cannot corrupt staged responses or `qa-review.json`. On 5h-capped plans,
you may fall back to `qa-extract <chapter-id> <locale>` for high-risk-only QA.)

Repeat for `tw` and `en` (skip `qa-extract` for locales cleanly filled by
`official-prefill`). Review candidates in **every** AI-translated locale (do not
skip TW/EN patches after reviewing CN). Do not apply a pilot batch as partial
production without the lead's explicit `--allow-partial` decision.

## 6. Apply a complete locale

`apply` is all-or-nothing per locale. Run it only after the locale covers the
required rows:

```powershell
# Pass --model and --harness when known for clean provenance:
node story_builder/story-translation.mjs apply <chapter-id> cn `
  story_builder/work/<chapter-id>/translation/cn/responses --model <label> --harness <label>

node story_builder/story-translation.mjs apply <chapter-id> tw `
  story_builder/work/<chapter-id>/translation/tw/responses --model <label> --harness <label>

node story_builder/story-translation.mjs apply <chapter-id> en `
  story_builder/work/<chapter-id>/translation/en/responses --model <label> --harness <label>
```

Then:

```powershell
node story_builder/story-translation.mjs status <chapter-id>
```

## 7. Build and package the one DB

The chapter ID is `event-<event-id>` for an event, `main-<war-id>` for Main
Story, `interlude-<quest-id>` for an interlude, or `chocolate-<servantId>` for
one servant's chocolate chapter, matching the work folder. After `approve db`
(recorded via `node story_builder/story-gate.mjs approve <chapter-id> db`),
the coordinator chooses a new immutable version above the previous release.
Compare the local catalog and the live CDN first. If the same version has
different digests, or a newer published pack supersedes the working baseline,
stop and reconcile the chapter. Never repackage an already published version.

For a new chapter, create a [title proposal](title-agent.md) with all four
titles. The example below creates a daily event. Substitute the actual chapter
ID and proposal path for placeholders. For a confirmed complete chapter, use
`--status finished` and choose the appropriate latest flag. For an existing
row, skip this step unless the title itself needs correction.

```sh
node story_builder/title-proposal.mjs context <chapter-id> --pretty
# Prepare the proposal under story_builder/work/<chapter-id>/chapter-title.json.
node story_builder/title-proposal.mjs check <chapter-id> <title-json> --status progressing --latest true
node story_builder/title-proposal.mjs apply <chapter-id> <title-json> --status progressing --latest true
```

Before the DB build, follow [catalog progress](README.md#day-by-day-progress)
to preview, review and apply the confirmed state and range. Use the exact
same version for the pack. Check the diff against the approved chapter.
If another process changed the TSV, obtain a fresh preview.

```sh
node story_builder/build-story-db.mjs <chapter-id>
node story_builder/build-story-db.mjs <chapter-id> --check
node story_builder/package-story-release.mjs <chapter-id> --version <new-version> --keep-old-releases
node story_builder/package-story-release.mjs <chapter-id> --check
```

The package also writes `story.db.gz` and records `dbGzUrl`/`dbGzSize`/
`dbGzSha256` in `latest.json`; the app verifies the expanded raw database and
falls back to `story.db` if the compressed copy is unusable. To add compressed
copies to versions that were published before gzip support:

```powershell
node story_builder/package-story-release.mjs --compress-existing
```

That mode does not bump `contentVersion` and leaves `dbUrl`/`dbSha256` unchanged.

Both Node and PowerShell keep prior local releases. Agents stop here after
verifying the locally staged DB, chapter manifest, and catalog; CDN/S3 upload
and publication are handled manually by the owner. Never infer publication
from a local build.

## 8. Catalog (and user-owned announcements)

Compare `story/<chapter-id>/latest.json` and the corresponding row in
`story/latest/catalog.json` under `release/cdn/` after a new build. Confirm
the expected version, filenames, hashes, entry count, status and progress.
For `progressing`, compare each localized label to the verified range.
For `finished`, require the whole chapter and no `translatedThrough`.
Verify that other published chapters remain available. Report local DB
checks separately from checks of remote metadata. If the live catalog is
unavailable or malformed, stop and report the mismatch before handing off local
staged files to the owner. Only use `--offline` for
isolated testing with a separate output root.

For an approved correction to a title or cutoff on an existing version,
use the matching TSV row and the following menu-only commands.

```sh
node story_builder/package-story-release.mjs <chapter-id> --catalog-metadata-only
node story_builder/package-story-release.mjs <chapter-id> --catalog-metadata-only --check
```

Only the target metadata and menu generation time should change. Verify
the unchanged DB version and digest. Preserve the chapter manifest, other
chapters and both announcement files. If the diff is broader, stop and
report it. A subsequent handoff must carry the matching TSV correction.
The separate `--catalog-only` mode rewrites **both** the catalog and board.
Use `--catalog-only --check` to check the board when that work is in scope.

For an interlude, the four title cells must follow
`<localized servant name> — <localized chapter title>`, matching the chocolate
convention. The title proposal workflow enforces this once the prepared
inventory contains `servant` metadata.

**Do not edit `story_builder/announcements.json` without explicit user
authorization.** By default, release announcements remain untouched unless the
user explicitly asks for an announcement update in the current run.

## 9. App verification

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```

On a separately authorized test device, using an isolated test catalog:

1. Refresh the catalog.
2. Download the new chapter; the app tries `story.db.gz` first and falls back to
   `story.db` if the compressed copy is missing or unreadable.
3. Confirm the old pack is not deleted until the new one verifies.
4. Open the chapter and test a few dialogue/choice rows.
5. With Section 1 installed, load a menu offering Section 2. Verify the active
   card still reflects Section 1 and the detail sheet identifies the newer
   version. A legacy installation without saved progress may only indicate
   an update. Test a failed update, then a successful replacement. Only the
   verified new install should advance the active range. Check all three UI
   languages and the final `finished` state.
6. Temporarily point the catalog at a version without `dbGzUrl` (or remove the
   `.gz`) and confirm the download still succeeds through `story.db`.

Publication/upload needs explicit authorization; this runbook stops before CDN
publication.

## 10. Day-by-day re-release

Use one DB per chapter. Follow the existing chat approval gates on every
run. Neither a new day nor complete coverage of the current DB proves the
game has released every quest.

1. **Every day.** Check the event's release schedule and run the built-in Atlas
   verification gate (equivalent to
   [Atlas verification procedure](ATLAS_SCRIPT_UPDATE_VERIFICATION.md)):

   ```sh
   node story_builder/story-library.mjs verify-atlas <chapter-id>
   ```

   It enumerates every script from the war manifest, checks metadata and raw
   text for every ID, compares the JP `/info` hash before/after with the latest
   Atlas data commit, and reports missing IDs (do not write ad-hoc check scripts).
   Then run `node story_builder/gap-fill.mjs plan <chapter-id>`; if it returns
   `approve mumu gap-fill`, obtain that explicit approval and capture on Windows
   before continuing. On Day 1, follow the new-pack flow and create the daily
   row as `progressing` at section 7 after `approve db`. The next two steps
   cover later updates.
2. **Later days.** On Windows or WSL2/macOS, confirm the same chapter ID,
   prior release version, source inventory, accepted multilingual TSV,
   chapter sheet and ledger. If prior work is missing, stop before
   preparation and recover that baseline. The CDN pack alone cannot
   supply the editable translation history.
3. After `approve tsv`, record the gate (`node story_builder/story-gate.mjs approve <chapter-id> tsv`,
   which automatically resets downstream `translation` and `db` gates for this
   update cycle) and run the built-in delta refresh command:

   ```sh
   node story_builder/story-library.mjs refresh <chapter-id>
   ```

   `refresh` fetches the fresh Atlas inventory and sources (using verified
   gap-fill snapshots for Atlas-missing bodies), saves an automatic backup
   snapshot of the previous TSV/inventory under `work/<chapter-id>/backups/`,
   diffs added/changed/removed scripts and `entry_id`s, preserves unchanged
   translations (keeping existing rows whose `jp_fingerprint` matches), writes
   the updated TSV/inventory/validation plus `refresh-report.json`, and
   refreshes locale manifests. Review any removed or changed JP rows before
   proceeding.
4. After `approve translation`, record the gate
   (`node story_builder/story-gate.mjs approve <chapter-id> translation`) and
   translate only added or changed rows. Verify
   the last continuous section shared by CN, TW and EN, starting with the
   prologue. Check choices and required names. A gap in any locale prevents
   advancing beyond that point. Keep the previous cutoff if still valid.
5. **Final review.** Confirm all planned releases, branches and extra quests
   are accounted for. If completion is uncertain, retain `progressing`.
   Once all locales and the release scope are verified, propose
   `--status finished` to clear the five progress fields in step 6.
   Do not infer this change from the word “Finale”.
6. After `approve db`, record the gate
   (`node story_builder/story-gate.mjs approve <chapter-id> db`), apply the
   decision with the progress tool, run sections 7–8, and stop after local DB
   verification (owner handles CDN/S3 publication manually). For an unknown or
   withdrawn range, use `--clear` with the exact version. Prefer correcting an
   erroneous label when possible.
   The menu can omit a withdrawn label while the active card still displays
   the same version's previously saved range. Record the decision and
   comparison privately.

Suggested private release record:

```json
{
  "chapterId": "<chapter-id>",
  "contentVersion": "YYYY.MM.DD.2",
  "previousVersion": "YYYY.MM.DD.1",
  "status": "progressing",
  "translatedThrough": {"jp": "第二節", "cn": "第二节", "tw": "第二節", "en": "Section 2"},
  "addedScripts": [],
  "changedScripts": [],
  "addedEntries": 0,
  "changedEntries": 0,
  "removedEntries": 0
}
```

Revisit delta/part packs only if the pack grows large enough that a full
replacement is no longer acceptable.

## 11. Do not do

- Do not retranslate `event-80639` as part of this run.
- Do not apply old response files.
- Do not modify Japanese columns, row order, `entry_id`, or `type`.
- Do not publish story content to the repo, and do not upload/publish Story
  Library packs to S3/CDN (the owner handles publication manually).
- Do not add a full-book Series Bible.
- Do not change the App API prompt or `PromptBuilder.kt` for this workflow.
- Do not edit `story_builder/announcements.json` unless explicitly authorized by
  the user.
