# Chat-only Story Translation Operator Handbook

The user does **not** run commands. The assistant runs every command, reports the
result in chat, and stops at each approval gate.

## One-line flow

```text
event, main-story, interlude, or chocolate servant name
  → assistant identifies the chapter and checks its release scope
  → verify Atlas completeness; if an open section is missing scripts:
      ask `approve mumu gap-fill` → capture and verify the missing bodies
  → HARD STOP → `approve tsv` → prepare/refresh and validate TSV
  → HARD STOP → `approve translation` → translate, Pass-2 edit, verify, propose status/range
  → HARD STOP → `approve db` → title-proposal, update catalog, build & verify locally, then STOP
```

There are **only three** Story Library approval gates (`approve tsv`,
`approve translation`, `approve db`), plus the conditional `approve mumu gap-fill`
when Atlas is missing an open-section body. Agents never publish or upload
Story Library packs — the owner handles CDN/S3 publication manually after local
DB verification.

Each gate is enforced at the CLI layer (`story_builder/story-gate.mjs`, stored
in `story_builder/work/<chapter-id>/gates.json`). Never run
`story-gate.mjs approve` before the user explicitly replies with that exact gate
word in chat.

## Three mandatory gates plus a conditional gap-fill gate

When Atlas lists a script for a currently open section but its body is missing,
run the gap-fill preflight before asking for `approve tsv`. The conditional gate
and its exact approval scope are defined in step 4 of Gate 1 below.

### Gate 1 — Chapter → TSV

User says:

```text
event: <event name>
# or
main story: <chapter name>
# or
interlude: <interlude name>
# or
chocolate: <servant name + class/form>
```

Assistant:

1. For an event, runs `story-library.mjs lookup "<name>"`.
   For Main Story, runs `story-library.mjs lookup --war "<name>"`.
   For an interlude, runs `story-library.mjs lookup --interlude "<title or servant name>"`
   (matches both interlude titles and servant names).
   For a chocolate servant, runs `story-library.mjs lookup --chocolate "<servant or CE name>"`
   (reads `story_builder/work/chocolate-manifest.json`; run
   `chocolate-library.mjs discover` first if the manifest is missing or stale).
2. Reports the exact event ID, `main-<war-id>`, `interlude-<quest-id>`, or
   `chocolate-<servantId>`, title, script count, and any ambiguity. For an
   interlude, also reports the servant name(s) and the proposed
   `<servant> — <chapter>` title.
3. Identify a first release, daily update or possible final release. For an
   ongoing event, follow [the daily checklist](#day-by-day-chapter-update).
   For a new event or main chapter, check the release scope and
   [verify Atlas scripts](ATLAS_SCRIPT_UPDATE_VERIFICATION.md). If the known
   scripts are present but finality is uncertain, keep `progressing`.
4. **Atlas completeness preflight (before asking for `approve tsv`).** Run:

   ```powershell
   node story_builder/gap-fill.mjs plan <chapter-id>
   ```

   - If `needs_mumu_approval` is false and `next_gate` is `approve tsv`, ask for
     `approve tsv` as usual.
   - If `needs_mumu_approval` is true, report the missing script IDs and
     required bundles, and stop by asking for **`approve mumu gap-fill`**.
     Do not run `gap-fill approve`, `gap-fill capture`, or `adb root` before the
     user explicitly approves that plan's scope.
   - After `approve mumu gap-fill`, run
     `node story_builder/gap-fill.mjs approve <chapter-id> --gap-fingerprint <fp>`
     and then
     `node story_builder/gap-fill.mjs capture <chapter-id> --gap-fingerprint <fp>`.
     If capture returns `needs_download`, ask the user to open the relevant
     story normally in MuMu and retry the same approved scope. If the scope
     changed, run `plan` again and ask for fresh approval. Do not continue to
     `approve tsv` until capture verifies or the user chooses to wait for Atlas.
   - If `next_gate` is `wait_for_release` (future placeholders only) or
     `blocked_bundle_mapping`, explain the blocker and stop.
   - The gap approval is only for the listed capture scope. It does not grant
     `approve tsv`, `approve translation`, or `approve db`.
5. **HARD STOP** — if the match is clear, do **not** run `prepare`, `refresh`,
   `sheet-init`, or `title-proposal.mjs`. Stop and ask:

```text
Reply `approve tsv` to prepare the TSV.
```

If there are multiple matches, lists them and **does not prepare** until the user
chooses an ID.

On `approve tsv`, assistant:

- first records the user's approval:
  `node story_builder/story-gate.mjs approve <chapter-id> tsv`
  (on a day-by-day refresh, approving `tsv` automatically resets downstream
  `translation` and `db` gates so fresh approval is required at each gate)
- runs the normal prepare; verified bodies under `work/gap-fill/<chapter-id>/`
  are used automatically when Atlas cannot supply a missing body. Report local
  provenance and any Atlas/local conflict. Do not hand-stage files from a
  download directory.
- for an existing daily pack, runs
  `node story_builder/story-library.mjs refresh <chapter-id>` (automatically
  snapshots the prior TSV/inventory, diffs added/changed/removed entries, and
  preserves accepted translations) as described in
  [section 10](NEW_CHAPTER_RUNBOOK.md#10-day-by-day-re-release)
- for a new pack, runs `story-library.mjs prepare <event-id>` for an event,
  `story-library.mjs prepare --war <war-id>` for Main Story,
  `story-library.mjs prepare --interlude <quest-id>` for an interlude, or
  `story-library.mjs prepare --chocolate <servant-id>` for a chocolate chapter
- keeps the chapter ID as `event-<event-id>`, `main-<war-id>`,
  `interlude-<quest-id>`, or `chocolate-<servantId>`
- for an interlude, keeps the servant-oriented catalog title
  `<servant> — <chapter>`; the title proposal gate rejects a bare chapter title
- validates the TSV, source inventory, and script count
- reports entries, scripts, coverage placeholders, and any source anomaly
- **HARD STOP** — do **not** run `title-proposal.mjs`, `sheet-init`, or any
  translation command. Stop and ask:

```text
Reply `approve translation` to start translation.
```

### Gate 2 — Translation (quality first, quota-safe sequential waves)

On `approve translation`, assistant:

0. Records the user's approval:
   `node story_builder/story-gate.mjs approve <chapter-id> translation`

1. **Stage 0 (Official Atlas pre-fill — Option A + optional `--hybrid`)**: runs
   `story-translation.mjs official-prefill <chapter-id> all`. Any locale with
   complete 1-to-1 official Atlas scripts is aligned, quote-normalized to our
   locale policy (`「」` → `『』` in CN/TW, ASCII quotes in EN), and staged in
   `responses/official-<locale>.json` at **zero AI token cost**. If a handful of
   official rows lack a required `[&male:female]` wrapper (`official_with_fixups`),
   patch only `official-fixups.json` into `responses/official-fixups-<locale>.json`
   while preserving official wording. For older/rerun chapters where some scripts
   align 100% cleanly while others diverge (`hybrid_eligible: true`), passing
   `--hybrid` stages the 100%-clean official scripts into `responses/official-<locale>.json`
   and sends only the remaining `ai_needed_scripts` to AI waves. Only locales in
   `needs_ai_translation` proceed to AI translation.
2. **Stage 1 (Mandatory chapter sheet — lock BEFORE Wave 1)**: runs
   `story-translation.mjs sheet-init <chapter-id>`, reviews and locks all
   speakers, genders (marking `unknown` / `性別不明` as `no_gendered_honorific`),
   concise per-character **`voice`** cards for major speakers,
   speaker→addressee pairs (especially every speaker's Master second-person
   register `你` vs `您`), `[&male:female]` pairs, **top recurring chapter
   terms from `unmatched_candidates`** into `terms` (locking all three locales
   upfront so long chapters never drift mid-run), and `wordplay` (marking pure
   phonetic `spaced_hiragana` emphasis rubies as `"decision": "drop"` and
   locking actual translated targets for genuine double-meaning/foreign rubies
   — NEVER romaji). Sets `"status": "locked"` **before** calling `next-wave` /
   `export` so every exported batch embeds the locked sheet from the start.
3. **Stage 2 (Quality-first sequential wave-relay — isolated per locale, lean coordinator)**:
   - **Always isolate each locale (`cn`, `tw`, `en`) in its own clean worker
     subagent (in Antigravity, use `invoke_subagent` with 1 subagent per locale;
     never `/swarm`) or fresh window — even for short chapters (≤120 rows).** Never
     translate `tw` in the same conversation right after `cn` (otherwise TW
     drifts toward S2T copies of CN and coordinator context balloons).
   - **Long-chapter Coordinator cost discipline (>12 batches)**: never keep one
     Coordinator window alive for 500–700 steps (a 700K-token Coordinator alone
     can burn ~40% of the entire chapter's cost!). Rotate to a fresh Coordinator
     window per locale or every ~15–20 waves — all progress lives on disk
     (`responses/`, `terms.json`, `gates.json`), so a fresh window resumes cleanly
     with `node story_builder/story-translation.mjs wave-status <chapter-id> all`.
   - **Low-concurrency, low-poll discipline**: keep active child subagents
     **≤ 4** (never hit DSH's 8-child cap), use long `wait_agent` timeouts
     (e.g. `600000` ms) so you wake up only when waves finish, and use built-in
     `story-translation.mjs wave-status <chapter-id> all` instead of writing
     ad-hoc PowerShell `foreach` / `Get-ChildItem` / `Select-String` / `node -e`
     scripts.
   - Runs `story-translation.mjs next-wave <chapter-id> <locale> --size 4`
     (default `4` batches / ~120–240 rows per clean worker — keeping attention
     razor-sharp and avoiding 7-batch context degradation) to export
     `readable-v2` pending batches with injected `chapter_sheet` (including
     `voices` and always-present Master `addresses`), span-masked `glossary`,
     rolling `terms.json`, exact-repeat propagation, `previous_scene_recap`,
     and 12-row + cross-script `previous_context`.
   - **Short chapters (≤2 batches / ≤170 rows)**: skip the 2-turn pilot split
     and dispatch all 1–2 batches to each locale's isolated worker in **one**
     turn. **Medium/large chapters (≥3 batches)**: translate Pilot Batch 1 first
     and run `check`; once clean, dispatch **2–4 batches per fresh worker wave**
     in **one** worker assignment and run `check` (or `wave-status`) **once**
     after the wave completes. For trivial 1–3 row mechanical errors (such as
     1–2 stray simplified chars in TW), patch those exact rows directly rather
     than waking an already-heavy 200K-context worker subagent via
     `send_message`.
   - Continues wave by wave with `next-wave` until `done: true`, patching only
     failed `entry_id`s.
4. **Stage 3 (100% Full-Scene Pass-2 Independent Editor — quality-first DSH default)**:
   - Runs `story-translation.mjs review-export <chapter-id> <locale>` (pass
     `--new-only` on day-by-day updates so only newly added/unapplied scenes are
     exported) for **every AI-translated locale** (`cn`, `tw`, `en` — never stop
     after CN). This builds 100% side-by-side JP + draft scene packets under
     `review/review-*.json` with deterministic high-risk `flags` pre-attached.
   - Dispatches a **brand-new, clean Pass-2 Editor subagent** per locale (reading
     only `story_builder/translation-editor-brief.md`, `translation-agent-<locale>.md`,
     and 2–4 `review-*.json` packets per wave — zero Pass-1 chat history, ≤4
     concurrent children) to perform a surgical edit pass and emit
     `review/qa-patch-XXX-YYY.json` (empty `fixes: []` allowed when clean).
   - Merges wave patches deterministically with
     `node story_builder/story-translation.mjs qa-merge <chapter-id> <locale>`
     (never ad-hoc `node -e` scripts), then applies fixes atomically via
     `qa-apply <chapter-id> <locale> <qa-patch-merged.json> --qa-model "<versioned-label>" --qa-harness "<label>"`
     (`qa-apply` pre-validates every fix before writing, rejects broken fixes
     cleanly, records `qa-review.json`, and warns if `chapter-sheet.json`
     changed after `review-export`). Verifies all three locales in one shot with
     `story-translation.mjs check <chapter-id> all`.
   - *(Optional quota-saving fallback on 5h-capped plans only: use
     `qa-extract <chapter-id> <locale> --new-only` for high-risk-only review.)*
5. Runs `apply` for each complete locale (**always** passing a versioned
   `--model "<label>"` such as `DeepSeek-V4.1-Flash` and `--harness "<label>"`),
   generates a standardized JSON summary via
   `story-translation.mjs report <chapter-id>` (which also verifies all three
   locales recorded `qa-review.json`), and reports `status`.

For each locale, report the last continuous section verified in the approved
scope, including choices and required speaker names. Use the earliest cutoff
shared by all three locales. A gap in Section 3 leaves the label at Section 2.
If the range is unknown, report the missing evidence. Also explicitly state the
proposed catalog status (`progressing` vs `finished`) so the user can confirm
it before DB packaging. **HARD STOP** — do **not** run `title-proposal.mjs`,
edit `catalog.tsv`, or build the DB until the user replies:

```text
Reply `approve db` to build the chapter database (confirm `progressing` vs `finished` if applicable).
```

### Gate 3 — Build DB (final agent stage)

On `approve db`, the coordinator first records the user's approval:
`node story_builder/story-gate.mjs approve <chapter-id> db`
and then follows [sections 7–8](NEW_CHAPTER_RUNBOOK.md#7-build-and-package-the-one-db).

1. Confirm the intended chapter, previous version and digest against the
   published catalog. Choose a new immutable version for a new DB. Preserve
   existing titles and the `latest` flag unless a change is in scope.
2. Create a missing row with `title-proposal.mjs` (never before `approve db`).
   For a new daily release, pass `--status progressing --latest true` to both
   `check` and `apply`.
3. Only the coordinator may run `catalog-progress.mjs show`, `check` and
   `apply` to set the verified cutoff or mark a confirmed final release.
   Follow the [version and fingerprint rules](README.md#day-by-day-progress).
   Never hand-edit the TSV or infer finality from coverage.
4. Build and verify the DB. Package locally with the same version used for
   progress. Check the actual generated chapter manifest and menu for the same
   version, hash, status and four labels. Compare unrelated chapters with the
   baseline.
5. Report the validated local result below and **STOP**. Stop on any mismatch
   and report the blocking item. Leave both the announcement source and its
   release copy untouched unless the user explicitly authorizes an announcement
   update. **Never upload to S3/CDN** — the owner handles CDN/S3 publication
   manually.

For an approved correction to an existing version's title or range, use
[the metadata-only path](NEW_CHAPTER_RUNBOOK.md#8-catalog-and-user-owned-announcements).
Skip DB creation. Report the unchanged pack digest and exact menu diff.

## Reply words

| User reply | Meaning |
|---|---|
| `approve tsv` | Prepare/refresh TSV |
| `approve mumu gap-fill` | Approve one scoped, single-use MuMu root read from the gap plan just shown |
| `approve translation` | Start translation, Pass-2 review, and apply to TSV |
| `approve db` | Update catalog titles/progress, build and locally verify the DB, then stop |
| `revise: ...` | Fix the named issue and stop again |
| `stop` | Abort and leave current files untouched |

Anything that is not an approval word is treated as discussion, not permission.
Only these approval words exist; CDN/S3 publication is always handled manually
by the owner.

## Assistant report format

Keep every gate report short:

```text
GATE: TSV READY
Chapter: event-12345 — <title>
Scripts: 39
Entries: 4521
Issues: none
Next: reply `approve translation`
```

```text
GATE: PILOT CLEAN
CN/TW/EN: 1 batch each
Check: 0 errors, N warnings
Review: names OK, quotes OK, bars OK; N points to inspect
Action: continuing automatically. If something is wrong, reply `stop` or
`revise: ...`.
```

```text
GATE: DB READY
Chapter: <chapter-id>
Version: <previous> → <new>
Status: progressing · 最新 ✓ · 已譯至第二節
Range (JP/CN/TW/EN): 第二節 / 第二节 / 第二節 / Section 2
Scripts / entries: <counts>
CN / TW / EN: <filled rows per locale>, choices and names <result>
DB: <path>, <bytes>, SHA-256 <digest>
Checks: DB <result>, gzip <result>, catalog and progress <result>
Other chapters: <comparison> · Announcements: unchanged
Publication: local staging verified only (owner handles CDN/S3 upload manually)
Next: workflow complete — stopped here
```

## Hard rules

- Only three Story Library approval gates exist (`approve tsv`,
  `approve translation`, `approve db`), plus conditional `approve mumu gap-fill`.
  Never call `story-gate.mjs approve` before the user sends that exact gate word
  in chat.
- Never run `title-proposal.mjs` or edit `catalog.tsv` before `approve db`.
- Never upload or publish Story Library packs to S3/CDN; stop after local DB
  verification so the owner can handle publication manually.
- Never retranslate `event-80639` as part of this flow.
- Never apply old response files after a policy change.
- Never run `gap-fill approve`/`capture` or `adb root` before the user explicitly
  approves the displayed gap-fill plan. Never use MuMu gap-fill on a non-local
  ADB endpoint, a phone, or a personal account instance.
- Never merge batches without a clean `check`.
- Never delete the installed chapter before the new DB is verified.
- Never expose story scripts in chat or commit them.
- One DB per chapter; no part/delta packs and no full-book Series Bible.
- Do not change the App/API prompt as part of story translation.
- Do not edit `story_builder/announcements.json` without explicit user
  authorization (leave both the source and release copy untouched by default).

## What the assistant must not make the user do

- Do not ask the user to run `node`, `gradlew`, or any command.
- Do not ask the user to edit JSON/TSV.
- Do not ask the user to choose a file path unless two real ambiguities exist.
- Do not dump raw story text into chat; report counts and issue IDs instead.

## Chapter sheet

Before translation, the assistant maintains a private chapter sheet in the
ignored work folder:

```text
story_builder/work/event-<id>/translation/chapter-sheet.json
```

It contains only:

- character names and speaker labels
- speaker → addressee address style
- official/decided terms
- recurring wordplay/foreign forms
- punctuation exceptions

It is per chapter, not a full-series bible.

## Translation worker instruction (lean, low-step mode)

For each wave, the worker reads **only**:

1. `story_builder/translation-worker-brief.md`
2. `story_builder/translation-agent-<locale>.md`
3. the assigned `readable-v2` batch JSON file(s) (which already embed the
   relevant `chapter_sheet`, `glossary`, `character_context`, and translated
   `previous_context`)

The worker writes **only** the response JSON files — no `pwsh`/`bash`, no
`grep`/`glob`, no `pretty.mjs` scripts, no reading `.mjs`/`.kt` code, no
snooping other chapters. The coordinator runs `next-wave`, `wave-status`,
`check`, `review-export`, `qa-merge`, `qa-apply`, and `apply` — and must keep
its own context lean (≤4 concurrent children, long `wait_agent` timeouts, no
ad-hoc `foreach`/`Import-Csv`/`node -e` scripts, and fresh Coordinator window
rotation every ~15–20 waves or per locale on long chapters).

## Recommended multi-model split (quality first, quota-safe)

| Model | Best role | Window rule |
|---|---|---|
| **Gemini 4 Neon (High)** | Coordinator (`lookup`, `prepare`, `official-prefill`, `check`, `apply`, DB build/package), CN/TW waves, fast QA | Can handle coordinator + prep/build across all locales |
| **Claude Opus 5.5 (High)** | Stage-1 `chapter-sheet.json` lock, short chapters (≤120 rows), Stage-3 cross-model QA | **1 locale per fresh window** (tight 5h/weekly pool) |
| **GPT-6.3** (GPT Plus) | EN waves, Stage-3 cross-model QA | **1 locale per fresh window** |
| **DeepSeek Flash (DSH — Primary All-in-One)** | Full pipeline: Stage-1 `chapter-sheet` lock, Stage-2 sequential waves (`cn`/`tw`/`en` in parallel, no 5h cap), Stage-3 100% Pass-2 Editor (`review-export`) | Spawn 1 clean worker per locale (`cn`, `tw`, `en`) — **2–4 batches per wave** for peak attention — then spawn a **fresh clean Pass-2 Editor subagent** per locale on `review/review-*.json` |

## Day-by-day chapter update

Keep the three gates above. The user can name an event once and request a
daily update or a final review without specifying status flags.

- **First day.** Confirm the prologue and the last complete section across
  CN, TW and EN. Use `progressing` and mark the new daily event as latest.
- **Later days.** Check the [previous work and inventory](NEW_CHAPTER_RUNBOOK.md#10-day-by-day-re-release)
  before any preparation. Preserve accepted rows, translate the delta and
  advance only to the last continuous, verified section. Keep one DB.
- **Final review.** Check the game's release scope, including extra quests,
  and all required lines, choices and names. Once the full chapter is
  verified, mark it `finished` and clear all five progress cells. Otherwise
  keep `progressing` and report any gap.

## Overnight & crash-recovery stability (Windows host)

For long chapters (>15 batches) running overnight on Windows:

- **Prevent system sleep without modifying permanent power plans**: before
  leaving a long DSH run unattended, run
  `.\scripts\keep-awake.ps1 -ChapterId <chapter-id> -MaxHours 10` in a separate
  Windows PowerShell terminal (or enable Microsoft PowerToys Awake with screen
  sleep allowed). The script keeps CPU and Wi-Fi awake while letting the monitor
  turn off normally, and automatically releases the wake lock as soon as all
  three locales finish `apply` (or when `-MaxHours` expires).
- **Zero-loss resume after sleep, network drop, or crash**: every completed
  batch is saved atomically on disk under `translation/<locale>/responses/`.
  Open a fresh Coordinator window and run
  `node story_builder/story-translation.mjs wave-status <chapter-id> all` —
  it reports completed/missing batches and flags any `corrupt_files` cleanly
  without crashing, so you only re-run missing or corrupt batches (never
  re-translate finished waves).
- **Keep active subagents ≤ 4** and rotate to a fresh Coordinator window per
  locale or every ~15–20 waves so prompt cache and cost stay predictable.

## Starting prompt for a new chat

Paste this to start a fresh session:

```text
You are the Story Library translation coordinator.

Follow `story_builder/CHAT_OPERATOR_HANDBOOK.md` and
`story_builder/NEW_CHAPTER_RUNBOOK.md`.

I will give you an event, main-story, interlude, or chocolate servant name. You run all commands and report in chat.
Stop at these three gates (HARD STOP) and do not continue or call `story-gate.mjs approve` until I answer with the exact word:
- `approve tsv`
- `approve translation`
- `approve db`

Never run `title-proposal.mjs` or edit `catalog.tsv` before `approve db`.
Stop after local DB verification following `approve db` (I handle CDN/S3 publication manually).
Never retranslate event-80639. Do not edit `story_builder/announcements.json`
unless I explicitly ask for an announcement update.
Keep story content out of chat and out of Git.
```
