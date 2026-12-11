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

Commit the current agent/validator/app changes first, so a translation run is not
mixed with code changes.

Before `prepare`, verify the chapter's Atlas script completeness with
[ATLAS_SCRIPT_UPDATE_VERIFICATION.md](ATLAS_SCRIPT_UPDATE_VERIFICATION.md). The
gate requires every script in the war manifest to return metadata and non-empty
raw text; a single working script is not sufficient.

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

Interludes are individual `friendship` quests:

```powershell
node story_builder/story-library.mjs lookup --interlude "<JP interlude title>"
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

Chocolate is servant-oriented, not year-oriented:

```powershell
node story_builder/chocolate-library.mjs discover --event <event-id>
node story_builder/chocolate-library.mjs audit
```

Resolve the shop CE through `valentineEquipOwner`; the chapter ID is
`chocolate-<servantId>`. The metadata workflow is in
[chocolate-workflow.md](chocolate-workflow.md). Per-servant TSV/DB automation is
not yet a generic `story-library.mjs` command; use the approved pilot flow for
now.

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

## 2. Make the chapter sheet

Create a private chapter sheet before translating. Keep it under the ignored work
folder, for example:

```text
story_builder/work/<chapter-id>/translation/chapter-sheet.json
```

Suggested shape:

```json
{
  "chapterId": "<chapter-id>",
  "contentVersion": "YYYY.MM.DD.1",
  "characters": [
    {"jp": "...", "cn": "...", "tw": "...", "en": "...", "note": "speaker label"}
  ],
  "addresses": [
    {"speaker": "...", "addressee": "...", "style": "natural / title / retained suffix", "note": "..."}
  ],
  "terms": [
    {"jp": "...", "cn": "...", "tw": "...", "en": "...", "source": "official / evaluated"}
  ],
  "wordplay": [
    {"jp": "...", "decision": "...", "note": "..."}
  ],
  "punctuation": [
    {"source": "...", "target": "...", "note": "line bars / quote exception"}
  ]
}
```

Rules:

- Names, official terms, and speaker labels are **binding** once reviewed.
- Do not invent a chapter-wide Series Bible; this sheet is only for the current
  chapter.
- Do not put story content into a tracked repo file.

## 3. Export translation batches

For each locale, using the chapter ID (`event-12345`, `main-501`, or
`interlude-91100102`):

```powershell
node story_builder/story-translation.mjs export <chapter-id> cn
node story_builder/story-translation.mjs export <chapter-id> tw
node story_builder/story-translation.mjs export <chapter-id> en
```

Batches and manifests are written under:

```text
story_builder/work/<chapter-id>/translation/<locale>/
```

Use a fresh `responses/` directory. Do not copy responses from another chapter.

Batches include a `character_context` entry automatically when a speaker in the
batch has a profile in
`term_builder/character_context_prompts.tsv`. The worker must
use it only for that speaker and follow conditional guidance only when the
Japanese matches `source_pattern`; do not copy the rules to another character.

## 4. Translation-agent prompt

Give the worker this prompt, replacing `<locale>`, `<chapter-id>`, and paths.
The worker must read the workflow files rather than the old App API prompt.

```text
You are the <locale> translation agent for FGO Story Library.

Read these files in order:
1. story_builder/translation-agent.md
2. story_builder/translation-agent-<locale>.md
3. story_builder/translation-worker-brief.md
4. story_builder/work/<chapter-id>/translation/chapter-sheet.json
   (if present; it is binding)

Input batch:
story_builder/work/<chapter-id>/translation/<locale>/batch-XXX.json

Write only the response file:
story_builder/work/<chapter-id>/translation/<locale>/responses/batch-XXX.json

Rules:
- Translate only pending rows; preserve entry IDs, names, types, and row order.
- Preserve [%N], [&male:female], ruby, emphasis, [line N] bars, and line shape.
- Follow the locale punctuation/quote inventory.
- Use the chapter sheet for names, terms, address, and wordplay.
- If the batch glossary has a `first_person` or `second_person` entry, use that
  target exactly; do not infer a different mapping.
- Do not read another chapter, old responses, or private evaluation references.
- Return JSON only: no markdown, notes, or commentary.
```

For a **pilot**, translate one batch only and stop for review.

## 5. Check before apply

Run the validator on the batch or the whole response directory:

```powershell
node story_builder/story-translation.mjs check <chapter-id> cn `
  story_builder/work/<chapter-id>/translation/cn/responses/batch-001.json

node story_builder/story-translation.mjs check <chapter-id> cn `
  story_builder/work/<chapter-id>/translation/cn/responses
```

Repeat for `tw` and `en`.

Pilot review must check:

- Names and speaker labels
- Address/honorific consistency
- `「」` vs `『』`
- `───` line bars
- Ruby/emphasis/placeholders
- Natural target language
- Term/glossary decisions

Do not apply a pilot batch as partial production without the lead's explicit
`--allow-partial` decision.

## 6. Apply a complete locale

`apply` is all-or-nothing per locale. Run it only after the locale covers the
required rows:

```powershell
node story_builder/story-translation.mjs apply <chapter-id> cn `
  story_builder/work/<chapter-id>/translation/cn/responses

node story_builder/story-translation.mjs apply <chapter-id> tw `
  story_builder/work/<chapter-id>/translation/tw/responses

node story_builder/story-translation.mjs apply <chapter-id> en `
  story_builder/work/<chapter-id>/translation/en/responses
```

Then:

```powershell
node story_builder/story-translation.mjs status <chapter-id>
```

## 7. Build and package the one DB

The chapter ID is `event-<event-id>` for an event, `main-<war-id>` for Main
Story, `interlude-<quest-id>` for an interlude, or `chocolate-<servantId>` for
one servant's chocolate chapter, matching the work folder.

```powershell
node story_builder/build-story-db.mjs <chapter-id>
node story_builder/build-story-db.mjs <chapter-id> --check
```

Package a new immutable version:

```powershell
node story_builder/package-story-release.mjs <chapter-id> `
  --version YYYY.MM.DD.1 --minimum-app-version 5.0.2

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

Packaging prunes older `releases/<version>/` folders locally unless
`--keep-old-releases` is passed. The automatic publisher
(`.\scripts\release-story.ps1 -S3Uri ...`) uploads `story.db`, `story.db.gz`,
`story.db.sha256`, `latest.json`, `announcements.json`, and `catalog.json`
(catalog last), then removes older `releases/<version>/` prefixes in S3 unless
`-KeepOldReleases` is passed. `-KeepOldReleases` also keeps the older local
release folders.

Do not overwrite a version that users may already have cached. Use a new
`contentVersion`.

## 8. Catalog and announcements

Add one row to `story_builder/catalog.tsv` for the new chapter. The generated
catalog points the App at `latest`.

For an interlude, the four title cells must follow
`<localized servant name> — <localized chapter title>`, matching the chocolate
convention. The title proposal workflow enforces this once the prepared
inventory contains `servant` metadata.

Update `story_builder/announcements.json` with user-facing “what’s new” text.
Keep story content out of the announcement; use a short release description.

## 9. App verification

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```

On a test device:

1. Refresh the catalog.
2. Download the new chapter; the app tries `story.db.gz` first and falls back to
   `story.db` if the compressed copy is missing or unreadable.
3. Confirm the old pack is not deleted until the new one verifies.
4. Open the chapter and test a few dialogue/choice rows.
5. Update to a newer release and confirm the atomic replacement.
6. Temporarily point the catalog at a version without `dbGzUrl` (or remove the
   `.gz`) and confirm the download still succeeds through `story.db`.

Publication/upload needs explicit authorization; this runbook stops before CDN
publication.

## 10. Day-by-day re-release

One DB per chapter remains the rule.

1. Run `prepare` again for the same event ID.
2. Diff the new `source-inventory.json` against the previous release.
3. Translate only added/changed `entry_id`s.
4. Append the new chapter-sheet/term decisions.
5. Bump `contentVersion`, rebuild the one DB, validate, package.
6. Update catalog/announcements and the release record.
7. The App downloads the full new DB and verifies before replacing the old one.

Suggested private release record:

```json
{
  "chapterId": "<chapter-id>",
  "contentVersion": "YYYY.MM.DD.2",
  "previousVersion": "YYYY.MM.DD.1",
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
- Do not publish story content to the repo.
- Do not add a full-book Series Bible.
- Do not change the App API prompt or `PromptBuilder.kt` for this workflow.
