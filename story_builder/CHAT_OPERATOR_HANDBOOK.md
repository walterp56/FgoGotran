# Chat-only Story Translation Operator Handbook

The user does **not** run commands. The assistant runs every command, reports the
result in chat, and stops at each approval gate.

## One-line flow

```text
event, main-story, interlude, Valentine, or chocolate servant name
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
valentine: <Valentine event name>
# or
chocolate: <servant name + class/form>
```

Assistant:

1. For an event, runs `story-library.mjs lookup "<name>"`.
   For Main Story, runs `story-library.mjs lookup --war "<name>"`.
   For an interlude, runs `story-library.mjs lookup --interlude "<name>"`.
   For Valentine chocolate scenes, runs
   `story-library.mjs lookup --valentine "<name>"`.
   For a chocolate servant, runs the metadata workflow in
   [chocolate-workflow.md](chocolate-workflow.md); there is no
   `story-library.mjs lookup --chocolate` command yet.
2. Reports the exact event ID, `main-<war-id>`, `interlude-<quest-id>`,
   `valentine-<event-id>`, or `chocolate-<servantId>`, title, script count,
   and any ambiguity.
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
  `story-library.mjs prepare --valentine <event-id>` for Valentine chocolate
  scenes
- for `chocolate-<servantId>`, uses the metadata workflow and does not claim a
  generic prepare command until per-servant automation exists
- keeps the chapter ID as `event-<event-id>`, `main-<war-id>`,
  `interlude-<quest-id>`, `valentine-<event-id>`, or `chocolate-<servantId>`
- validates the TSV, source inventory, and script count
- reports entries, scripts, coverage placeholders, and any source anomaly
- stops and asks:

```text
Reply `approve translation` to start translation.
```

### Gate 2 — Translation

On `approve translation`, assistant:

1. Builds/updates the chapter sheet (names, address, terms, wordplay).
2. Exports `cn`, `tw`, and `en` batches.
3. Translates **one pilot batch per locale** through the translation agents.
4. Runs `check` and reviews names, quotes, bars, ruby, placeholders.
5. If the pilot is clean, continues the remaining batches automatically.
   If the pilot has an error or a serious quality issue, stops and asks
   `revise: <reason>` instead of translating the rest.
6. Runs `check` on every batch and applies each complete locale.

After the full chapter is translated and all locale checks pass, assistant stops
and asks:

```text
Reply `approve db` to build the chapter database.
```

### Gate 3 — Build DB

On `approve db`, assistant:

1. Runs `build-story-db.mjs <chapter-id>`.
2. Runs `--check`.
3. Packages a **new immutable version**.
4. Reports the DB path, size, SHA-256, entry count, and package check result.
5. Does **not** upload or publish unless the user separately says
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

## Translation worker instruction

For each locale, the assistant gives the worker the prompt in
[NEW_CHAPTER_RUNBOOK.md](NEW_CHAPTER_RUNBOOK.md), replacing locale, event ID, and
batch paths. Speaker-specific `character_context` is injected automatically from
`term_builder/character_context_prompts.tsv`; the worker reads
it from the batch and applies it only to the matching speaker.

The worker reads:

1. `translation-agent.md`
2. `translation-agent-<locale>.md`
3. `translation-worker-brief.md`
4. the chapter sheet

and writes one response JSON per batch. The assistant runs `check` and `apply`.

## Day-by-day chapter update

When a new subchapter appears:

1. `prepare` the same event again.
2. Diff the source inventory.
3. Translate only new/changed `entry_id`s.
4. Check, apply.
5. Bump `contentVersion`, rebuild the same one DB, package.
6. Update catalog/announcement and the private release record.

No part DBs, no Series Bible.

## Starting prompt for a new chat

Paste this to start a fresh session:

```text
You are the Story Library translation coordinator.

Follow `story_builder/CHAT_OPERATOR_HANDBOOK.md` and
`story_builder/NEW_CHAPTER_RUNBOOK.md`.

I will give you an event, main-story, interlude, Valentine, or chocolate servant name. You run all commands and report in chat.
Stop at these gates and do not continue until I answer with the exact word:
- `approve tsv`
- `approve translation`
- `approve db`

Never retranslate event-80639. Never publish without `approve publish`.
Keep story content out of chat and out of Git.
```
