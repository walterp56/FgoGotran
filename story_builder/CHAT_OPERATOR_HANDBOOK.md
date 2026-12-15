# Chat-only Story Translation Operator Handbook

The user does **not** run commands. The assistant runs every command, reports the
result in chat, and stops at each approval gate.

## One-line flow

```text
event, main-story, interlude, or chocolate servant name
  → assistant finds/prepares TSV
  → approve tsv
  → assistant translates
  → approve translation
  → assistant builds DB
  → approve build
  → done
```

## Three mandatory gates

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
3. If the match is clear, asks:

```text
Reply `approve tsv` to prepare the TSV.
```

If there are multiple matches, lists them and **does not prepare** until the user
chooses an ID.

On `approve tsv`, assistant:

- runs `story-library.mjs prepare <event-id>` for an event,
  `story-library.mjs prepare --war <war-id>` for Main Story,
  `story-library.mjs prepare --interlude <quest-id>` for an interlude, or
  `story-library.mjs prepare --chocolate <servant-id>` for a chocolate chapter
- keeps the chapter ID as `event-<event-id>`, `main-<war-id>`,
  `interlude-<quest-id>`, or `chocolate-<servantId>`
- for an interlude, keeps the servant-oriented catalog title
  `<servant> — <chapter>`; the title proposal gate rejects a bare chapter title
- validates the TSV, source inventory, and script count
- reports entries, scripts, coverage placeholders, and any source anomaly
- stops and asks:

```text
Reply `approve translation` to start translation.
```

### Gate 2 — Translation (quality first, quota-safe sequential waves)

On `approve translation`, assistant:

1. **Stage 0 (Official Atlas pre-fill — Option A)**: runs
   `story-translation.mjs official-prefill <chapter-id> all`. Any locale with
   complete 1-to-1 official Atlas scripts is aligned, quote-normalized to our
   locale policy (`「」` → `『』` in CN/TW, ASCII quotes in EN), and staged in
   `responses/official-<locale>.json` at **zero AI token cost**. If a handful of
   official rows lack a required `[&male:female]` wrapper (`official_with_fixups`),
   patch only `official-fixups.json` into `responses/official-fixups-<locale>.json`
   while preserving official wording. Only locales in `needs_ai_translation`
   proceed to full AI translation.
2. **Stage 1 (Mandatory chapter sheet — lock BEFORE Wave 1)**: runs
   `story-translation.mjs sheet-init <chapter-id>`, reviews and locks all
   speakers, genders (marking `unknown` / `性別不明` as `no_gendered_honorific`),
   speaker→addressee pairs, `[&male:female]` pairs, semantic rubies, wordplay,
   and new terms in `chapter-sheet.json`, and sets `"status": "locked"`
   **before** calling `next-wave` / `export` so every exported batch embeds the
   locked sheet from the start.
3. **Stage 2 (Sequential wave-relay — isolated per locale, no `/swarm`, no 1-batch babysitting)**:
   - **Always isolate each locale (`cn`, `tw`, `en`) in its own clean worker
     subagent or fresh window — even for short chapters (≤120 rows).** Never
     translate `tw` in the same conversation right after `cn` (otherwise TW
     drifts toward S2T copies of CN and coordinator context balloons past 250k
     before `approve db`).
   - Runs `story-translation.mjs next-wave <chapter-id> <locale> --size 8` to
     export readable `readable-v2` batches (max 85 rows/scene) with injected
     `chapter_sheet`, rolling `terms.json`, exact-repeat propagation, and
     translated `previous_context`.
   - **Short chapters (≤2 batches / ≤170 rows)**: skip the 2-turn pilot split
     and dispatch all 1–2 batches to each locale's isolated worker in **one**
     turn. **Medium/large chapters (≥3 batches)**: translate Pilot Batch 1 first
     and run `check`; once clean, dispatch the **entire remaining wave**
     (`batch-002`..`batch-008`) in **one** worker assignment and run `check`
     **once** after the whole wave completes (never babysit 1 batch per
     `send_message` / `check` round-trip, and never write ad-hoc `Import-Csv` or
     `node -e` inspection scripts).
   - Continues wave by wave with `next-wave` until `done: true`, patching only
     failed `entry_id`s.
4. **Stage 3 (Focused High-Risk QA Pass)**: runs
   `story-translation.mjs qa-extract <chapter-id> <locale>` (~5%–15% high-risk
   rows: warnings, `[&male:female]`, semantic ruby, `chapter-sheet` wordplay,
   `tone_size` shouts/whispers, `long_em_dash`, person mappings, TW mainland
   watchlist including `的哦`, spot checks), reads `qa-candidates.json` directly
   (no ad-hoc `node -e` scans) for **every AI-translated locale** (`cn`, `tw`,
   `en` — do not stop after CN), applies fixes via `qa-apply`, and verifies all
   three locales in one shot with `story-translation.mjs check <chapter-id> all`.
5. Runs `apply` for each complete locale (passing `--model` / `--harness` when
   known) and reports `status`.

After the full chapter is translated and all locale checks pass, assistant stops
and asks:

```text
Reply `approve db` to build the chapter database.
```

### Gate 3 — Build DB

On `approve db`, assistant runs this exact 4-step sequence directly (do **not**
waste steps probing `--help` on scripts):

1. Ensure the chapter row exists in `story_builder/catalog.tsv`: run
   `node story_builder/title-proposal.mjs context <chapter-id> --pretty` (works
   even when `<chapter-id>` is not in `catalog.tsv` yet — never hand-edit
   `catalog.tsv`), write `story_builder/work/<chapter-id>/chapter-title.json`,
   then run `node story_builder/title-proposal.mjs check <chapter-id> <title-json>`
   and `node story_builder/title-proposal.mjs apply <chapter-id> <title-json>`
   (appends the new 9-column row automatically if missing).
2. Build and verify DB:
   `node story_builder/build-story-db.mjs <chapter-id>` and
   `node story_builder/build-story-db.mjs <chapter-id> --check`.
3. Package a **new immutable version** and verify:
   `node story_builder/package-story-release.mjs <chapter-id> --version YYYY.MM.DD.1 --minimum-app-version 5.0.2`
   and `node story_builder/package-story-release.mjs <chapter-id> --check`.
   (This also updates `story_builder/published/<chapter-id>.json`; commit it
   alongside `story_builder/catalog.tsv` so packaging works across machines.)
4. Report the DB path, size, SHA-256, entry count, and package check result.
5. **Do NOT edit `story_builder/announcements.json`** (managed manually by the
   user) and do **not** upload or publish unless the user separately says
   `approve publish`.

## Reply words

| User reply | Meaning |
|---|---|
| `approve tsv` | Prepare TSV |
| `approve translation` | Start translation and finish the clean batches |
| `approve db` | Build/package the DB |
| `approve publish` | Explicit publication authorization |
| `revise: ...` | Fix the named issue and stop again |
| `stop` | Abort and leave current files untouched |

Anything that is not an approval word is treated as discussion, not permission.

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
Chapter: event-12345
Version: 2026.12.01.1
Entries: 4521
SHA-256: ...
Check: ok
Next: reply `approve publish` or stop here
```

## Hard rules

- Never retranslate `event-80639` as part of this flow.
- Never apply old response files after a policy change.
- Never merge batches without a clean `check`.
- Never delete the installed chapter before the new DB is verified.
- Never expose story scripts in chat or commit them.
- One DB per chapter; no part/delta packs and no full-book Series Bible.
- Do not change the App/API prompt as part of story translation.
- Never edit `story_builder/announcements.json` — announcements are handled manually by the user.
- Do not publish without a separate `approve publish`.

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

The worker writes **only** the response JSON files — no `pretty.mjs` scripts,
no reading `.mjs`/`.kt` code, no snooping other chapters. The coordinator runs
`next-wave`, `check`, `qa-extract`/`qa-apply`, and `apply` — and must also keep
its own context lean (no manual `Import-Csv`/TSV dumps, no 1-batch-at-a-time
`send_message`/`check` micro-loops).

## Recommended multi-model split (quality first, quota-safe)

| Model | Best role | Window rule |
|---|---|---|
| **Gemini 4 Neon (High)** | Coordinator (`lookup`, `prepare`, `official-prefill`, `check`, `apply`, DB build/package), CN/TW waves, fast QA | Can handle coordinator + prep/build across all locales |
| **Claude Opus 5.5 (High)** | Stage-1 `chapter-sheet.json` lock, short chapters (≤120 rows), Stage-3 cross-model QA | **1 locale per fresh window** (tight 5h/weekly pool) |
| **GPT-6.3** (GPT Plus) | EN waves, Stage-3 cross-model QA | **1 locale per fresh window** |
| **DeepSeek Flash (Max / High)** | Large-chapter Stage-2 sequential waves (`cn`/`tw`/`en`, no 5h cap) | Spawn 1 clean worker subagent per locale (`cn`, `tw`, `en`) — even for short chapters — and dispatch whole waves (6–8 batches) per turn so TW stays independent and coordinator context stays small |

## Day-by-day chapter update

When a new subchapter appears:

1. `prepare` the same event again.
2. Diff the source inventory.
3. Translate only new/changed `entry_id`s.
4. Check, apply.
5. Bump `contentVersion`, rebuild the same one DB, package.
6. Update `story_builder/catalog.tsv` if needed and the private release record (never edit `story_builder/announcements.json`).

No part DBs, no Series Bible.

## Starting prompt for a new chat

Paste this to start a fresh session:

```text
You are the Story Library translation coordinator.

Follow `story_builder/CHAT_OPERATOR_HANDBOOK.md` and
`story_builder/NEW_CHAPTER_RUNBOOK.md`.

I will give you an event, main-story, interlude, or chocolate servant name. You run all commands and report in chat.
Stop at these gates and do not continue until I answer with the exact word:
- `approve tsv`
- `approve translation`
- `approve db`

Never retranslate event-80639. Never edit `story_builder/announcements.json`.
Never publish without `approve publish`. Keep story content out of chat and out of Git.
```
