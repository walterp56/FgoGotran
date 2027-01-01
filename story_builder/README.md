# FgoGotran Story Library Pipeline

## Status

Story Library is an operational pipeline, not a first-run setup design. A chapter
is prepared from Atlas Academy data, translated with DeepSeek, built into a
read-only SQLite pack, packaged, and served from the CDN. The app downloads and
applies a pack, then Story Mode matches OCR against the active pack and renders the
selected language in the overlay.

The current catalog carries **Main Story**, **Events**, **Interludes**, and
**Chocolate**. Chocolate uses servant-oriented `chocolate-<servantId>` chapters.
The pipeline is chapter-agnostic:

| Chapter type | Story Library ID | Atlas source |
| --- | --- | --- |
| Main Story | `main-<warId>` | `main` quests of one war |
| Event | `event-<eventId>` | quests of one event war |
| Interlude | `interlude-<questId>` | one `friendship` quest |
| Chocolate | `chocolate-<servantId>` | shop CE → `valentineEquipOwner` |

Every command below takes a source/chapter ID and runs the same prepare → translate
→ apply → build → package flow. `event-80639` is a reference chapter used for
regression checks, not a workflow boundary. Its Atlas event ID is `80639`;
Atlas's JP war metadata resolves it to 39 script occurrences and 39 distinct
script IDs. JP script text comes from the raw script URLs that Atlas publishes.
[Atlas event index](https://apps.atlasacademy.io/db/JP/events) ·
[Official event schedule](https://news.fate-go.jp/2026/10/2026gudaguda/)

For the per-chapter script-completeness gate before `prepare`, use
[ATLAS_SCRIPT_UPDATE_VERIFICATION.md](ATLAS_SCRIPT_UPDATE_VERIFICATION.md). It
checks every script ID in the war manifest, not a single sample.

JP is the source. The target locales are Simplified Chinese (`zh-Hans`),
Traditional Chinese (`zh-Hant`), and English (`en`). Check official regional
text in Atlas CN, TW, and NA, respectively. Measure coverage per target locale
from the actual source inventory.

## Source and translation

- **Atlas Academy is the source/index for story preparation.** The builder reads
  JP script text, event/war/quest metadata, script occurrence IDs, and the CN/TW/NA
  reference text exposed by Atlas Academy. The relevant entry points are the
  [Atlas event index](https://apps.atlasacademy.io/db/JP/events),
  [Atlas API](https://api.atlasacademy.io), and the raw script URLs that Atlas
  publishes.
- **Approved MuMu gap-fill is the only non-Atlas body source.** When Atlas lists
  an open-section script but has no body yet, the assistant first asks for the
  scoped `approve mumu gap-fill` approval, then runs the local root-MuMu
  capture described in [gap_fill/README.md](gap_fill/README.md). Verified
  snapshots live in ignored work storage; `prepare` uses them only for
  Atlas-missing bodies and records explicit provenance.
- **Atlas is not the rights holder.** It is an index and reference service. FGO
  story text, characters, audio, and artwork remain the property of their
  respective rights holders.
- **DeepSeek performs the translation.** Chapter rows are translated through the
  `story-translation.mjs` agent workflow with DeepSeek. Each target starts as an
  `ai_draft`; review status and provenance are recorded with the chapter build.
  Official regional text is a reference, not something to copy blindly.
- **Build-time only.** Atlas and DeepSeek are called during preparation and
  translation, never by the Android app at runtime. The released artifact is a
  read-only SQLite chapter pack served from the CDN.
- **Day-by-day updates.** One database per chapter. A release only adds or changes
  affected rows; existing translations are not automatically retranslated unless
  the JP source for that row changes.

## Data and catalog

| Artifact | Contract |
| --- | --- |
| Chapter TSV | UTF-8 editable source named `<story-library-id>.tsv` (for example, `event-80639.tsv`). One logical row represents a complete Japanese dialogue box or choice button. |
| Chapter SQLite database | One read-only multilingual pack per chapter. Store chapter metadata, the Japanese entries and search keys, and translations keyed by entry ID and locale. |
| Catalog TSV and generated manifest | Stable chapter ID, localized titles, category, latest flag, pack version, download path, SHA-256, chapter status, optional version-bound section labels and per-locale coverage. The app reads the generated manifest. |
| Private build records | `source-inventory.json` holds source hashes, per-row entry IDs and scene structure, and translation provenance. The validation report records unresolved cases and check results. Keep these files in private build storage with version-control exclusions. |

Chapter TSV header, shown as tab-separated columns.

```tsv
jp_name	jp_dialog	cn_name	cn_dialog	tw_name	tw_dialog	en_name	en_dialog	type	script
```

- The Japanese agent fills `jp_name`, `jp_dialog`, and `type` and leaves the
  six target-language fields empty. `type` is `dialogue` or `choice`. Narration
  uses `dialogue` with an empty name. Choices also use an empty name.
- `script` identifies the subchapter (one Atlas 劇情文本 id, e.g. `9416400221`).
  The inventory remains the authority: `build-story-db.mjs` and
  `story-translation.mjs` fail when a row's `script` differs from its
  `source-inventory.json` counterpart, so a reordered or hand-edited table can
  never silently join another scene. The column is the last one so every
  existing column index stays valid.
- In `source-inventory.json`, map each logical data row, numbered from one
  after the header, to its stable `entry_id`, quest, phase, script and slot,
  scene and position, and any branch, choice group, and choice slot. Preserve
  separate occurrences of a shared script. An opening script may have empty
  quest and phase fields when no quest owns it.
- Derive `entry_id` from the script occurrence and logical entry locator. Keep
  it stable for repeat builds of the same source. Record a fingerprint of
  the Japanese fields and `type` with each row mapping. Agents merge by entry
  ID, and the builder emits TSV rows in the inventory's story order. When
  upstream changes the structure, verify the mapping before carrying forward
  translations.
- Use tab-delimited quoting for embedded tabs, quotes, and line breaks.
  Preserve intentional line breaks and punctuation. The builder or loader
  converts `base〈reading〉` and `⟦emphasis⟧` to the overlay's annotation
  representation. Preserve player-name and gender controls as templates.
- Store target status (`official`, `ai_draft`, `ai_reviewed`, or `missing`)
  and review provenance in the build metadata. Derive coverage and completion
  separately for each target locale.

## Build and agent handoffs

The Japanese agent works in two phases with one approval gate. Run both
commands from the FgoGotran root with Node.js.

**Phase 1 — identify the chapter (read-only).** Given a JP chapter name:

```powershell
node story_builder/story-library.mjs lookup "<JP chapter name>"
```

`lookup` reads the Atlas JP event index in memory, writes nothing, and prints
candidate `atlas_event_id`, `type`, `name`, `war_ids`, and `started_at` values
with `eventQuest` entries first. The agent confirms the single `eventQuest`
match, reports the Atlas event ID, Story Library ID, and proposed paths, then
waits for the user's `Approve <atlas-event-id>`.

Main Story is not in the event index. For a main-story war:

```powershell
node story_builder/story-library.mjs lookup --war "<JP chapter name>"
```

This prints `atlas_war_id` and a `chapter_id` such as `main-501`. A war chapter
contains only its `main` quests; `free` quests are excluded.

Interludes are individual `friendship` quests under the Atlas interlude war:

```powershell
node story_builder/story-library.mjs lookup --interlude "<JP interlude name>"
```

This prints an `atlas_quest_id` and a `chapter_id` such as
`interlude-91100102`. Each interlude is its own small chapter/DB.

The servant-oriented catalog uses `chocolate-<servantId>` chapters. Each
chocolate CE is resolved through `valentineEquipOwner`, and the canonical latest
script for that servant is used. Discover and audit the Valentine manifest
before lookup/prepare:

```sh
node story_builder/chocolate-library.mjs discover --event 80043 --event 80089 --event 80276 --event 80313 --event 80460 --event 80603
node story_builder/chocolate-library.mjs audit
```

This writes `story_builder/work/chocolate-manifest.json` (`canonical` latest
script plus `variants` provenance).

**Phase 2 — approve and build the TSV.** After approval:

```sh
node story_builder/story-library.mjs prepare 80639
# or, for a main-story war:
node story_builder/story-library.mjs prepare --war 501
# or, for one interlude:
node story_builder/story-library.mjs prepare --interlude 91100102
# or, for one chocolate servant chapter:
node story_builder/story-library.mjs prepare --chocolate 705100
```

`prepare` saves the Atlas event/war inventory in
`work/atlas-<chapter-id>.json`, downloads one UTF-8 `<script-id>.txt` per
distinct script ID from the `static.atlasacademy.io` script URLs published in
the metadata into `work/sources/<chapter-id>/`, and publishes
`work/<chapter-id>/<chapter-id>.tsv`, `source-inventory.json`, and
`validation.json`. It is idempotent (`status: already_prepared`) and rebuilds
incomplete output. The work folder is Git-ignored, and the command's JSON is the
handoff record. These paths use `80639` only as the reference event; substitute
the approved `<event-id>`, `main-<war-id>`, or
`interlude-<quest-id>`. Chocolate chapters use
`chocolate-<servantId>` and follow the same work-folder shape.
When an event war exposes the same titled story under both a canonical quest and
an alternate duplicate quest, only the canonical occurrence is kept;
`source-inventory.json` records the excluded quest IDs under
`excluded_duplicate_quests`.

Maintenance commands: `stage` stops after the source handoff, `inventory`
writes metadata only, and `build <chapter-id> <local-source-dir>` re-converts
already-staged sources without downloading. `main-501` and
`interlude-91100102` are valid chapter IDs for the same commands. Do not source
JP script text from any provider other than Atlas, except through the
approval-gated MuMu gap-fill snapshot documented in
[gap_fill/README.md](gap_fill/README.md).

The converter handles the line-based speaker, dialogue, choice, ruby, and
template syntax exercised by the fixtures, plus the markup Atlas publishes in
the JP raw script: `[#base:reading]` ruby, `[#word]` emphasis, `[#rrggbb]`,
`[-]`, `[line N]`, `[r]`, `[sr]`, `[&male:female]` and `[%N]` templates, inline
stage commands, `=spot[...]` speaker metadata, and `[backlogStart]` narration
boxes. Main-story scripts also use voice, colour, and effect commands inside a
box (`[tVoice ...]`, `[wait tVoice]`, `[FF4040]`, `[effectmessage ...]`); these
are presentation only and are ignored. `[line N]` is a draw command, not a
character: the game paints a rule N
character-widths long, so the table stores it as N `―` characters inline
(`[line 3]『禁門』だ。` → `―――『禁門』だ。`). Normalization removes the bar
characters again, so the exact `jp_norm`/`jp_hash` stay unchanged and OCR that
does or does not capture the drawn rule hashes the same. Unsupported visible
syntax and missing files stop the build. Errors identify the affected script or
line without showing dialogue.
[Atlas API documentation](https://api.atlasacademy.io/docs)

## Translation stage

Three locale agents fill the TSV target columns from the canonical Japanese
rows, one locale per agent: [Simplified Chinese](translation-agent-cn.md),
[Traditional Chinese](translation-agent-tw.md), and
[English](translation-agent-en.md). All three share
[the translation workflow](translation-agent.md), which distills the app's
translation prompts (`PromptBuilder.kt`, `TranslationGlossaryBuilder.kt`) and the
`term_builder` glossary. First- and second-person mappings are request-local
batch glossary entries from `term_builder/first_second_person.tsv`; they are not
copied into a duplicate prompt section. When one locale is split across parallel workers, each
worker also reads [the worker brief](translation-worker-brief.md) and the
orchestrator keeps the speaker-name and term tables that bind them.

```powershell
node story_builder/story-translation.mjs export 80639 cn
# main story uses its chapter id:
node story_builder/story-translation.mjs export main-501 cn
# one interlude uses its quest chapter id:
node story_builder/story-translation.mjs export interlude-91100102 cn
# one chocolate servant uses chocolate-<svtId>:
node story_builder/story-translation.mjs export chocolate-705100 cn
# translate the batches under work/<chapter-id>/translation/cn/, saving responses
node story_builder/story-translation.mjs check 80639 cn   # read-only validation
node story_builder/story-translation.mjs apply 80639 cn story_builder/work/event-80639/translation/cn/responses
node story_builder/story-translation.mjs status 80639
```

The commands use `80639` only as the reference event; replace it with the target
Atlas event ID or with a chapter ID such as `main-501` or
`interlude-91100102`. The paths become `work/<chapter-id>/...`.

`export` writes `manifest.json` and `batch-XXX.json` in story order as compact
rows (`format: "compact-v1"`: `entry_id`, `type`, `jp_name`, `jp_dialog`, and
indexes into a batch-level glossary — about 190 bytes/row instead of ~710 for
the older object-per-row shape), plus scene ranges, the pending entry IDs, and
the previous six rows for continuity. A batch never straddles a subchapter: it
is one `script` (or one equal part of it when it exceeds `MAX_BATCH_SIZE = 60`
rows), it lists that id in `scripts`, and a split scene adds
`script_part: [part, parts]`. `previous_context` therefore only ever reaches
back inside the same scene; a batch that opens a scene starts with none. When a
speaker in the batch has a profile in
`term_builder/character_context_prompts.tsv`, the batch also
carries only that speaker's `character_context` (base style, source pattern, and
conditional guidance). It is not a full character bible. The reference pack
(4,521 rows, 39 scripts) exports as 94 batches instead of 114 fixed 40-row
windows, none of which splits a scene across workers. `--pretty` indents the
same fields for human reading. The locale agents work offline and deep: translation
quality is the only budget, the app prompt (`PromptBuilder.kt`) is a style
reference rather than a template, and the shipped glossary is advisory because
newest chapters introduce terms the DB does not know yet. New terms are decided
from context and lore and recorded as `term_proposals` in responses. `check`
runs the same validator as `apply` without writing the TSV; it reports per-batch
errors, warnings, cross-batch term and speaker-name conflicts, source anomalies
(private-use glyphs), and dropped-ruby rows, so agents can self-check each batch
before handing off. `apply` validates responses (entry IDs, `[%N]` Master-name
tokens, `[&male:female]` gender variants, ruby, emphasis, kana, coverage), merges
them into `cn_*`, `tw_*`, or `en_*`, records `ai_draft` status with model and
harness in `translation/<locale>/applied.json`, appends `term_proposals` to
`term-proposals.json`, merges accepted terms into the per-locale chapter ledger
(`translation/<locale>/terms.json`; the first accepted decision is the default,
and a reviewer may record a correction), and refreshes every locale manifest so
sequential cross-locale applies do not go stale. `[%1]` is the in-game Master
name slot and must stay byte-identical; `[&male:female]` keeps its wrapper with
both variants translated. `status` reports coverage per locale. A rebuild (`prepare`) regenerates an empty-target
TSV, so re-apply responses after one. When Atlas has the localized event,
official regional wording outranks drafts and is recorded as provenance.

### Official server fit

Each locale agent must produce text that fits its official server build, not a
generic translation: mainland **CN** (Simplified, 御主/从者/宝具…), Taiwan **TW**
(Traditional, 御主/從者/寶具…, reviewed
`traditional_glossary_overrides.tsv` spellings, no mainland 中國用語), and **NA**
(official `Altria Pendragon`, `Mash Kyrielight`, Magecraft/Noble Phantasm, Title
Case NPs). The in-repo `term_builder` glossary and the TW override table are the
mandatory anchors; newest-chapter terms are extrapolated in the same style and
recorded as `term_proposals`. `check`/`apply` enforce this: wrong-script targets
are errors (`traditional-chars-in-cn`, `simplified-chars-in-tw`) and the other
server's reviewed name forms warn (`tw-name-form-in-cn`,
`cn-name-form-in-tw`). Research and agent-design references are listed in
[the translation workflow](translation-agent.md#references).

**Five specialist agents, or six including the coordinator.**

| Count | Role | Responsibilities |
| ---: | --- | --- |
| 1 | Coordinator / Japanese script preparation (`story-library.mjs`) | Run the approval-gated flow in [CHAT_OPERATOR_HANDBOOK.md](CHAT_OPERATOR_HANDBOOK.md): lookup/verify Atlas read-only (`verify-atlas` + `gap-fill.mjs plan`), then after approval prepare or `refresh` the validated JP TSV and source inventory. |
| 3 | [CN](translation-agent-cn.md), [TW](translation-agent-tw.md), and [EN](translation-agent-en.md) language agents | Review official alignments and translate missing rows using the canonical JP TSV and the project glossary. Work by scene and locale with checkpoints keyed by entry ID; responses merge through `story-translation.mjs`. |
| 1 | Independent reviewer | Check the JP conversion and target meaning, terminology, speaker identity, scene order, choices, and markup. Return issues by entry ID. |

The Japanese agent runs the importer and parser, reviews ambiguous conversions,
and hands off a validated TSV and source inventory. The language agents can
then work in parallel. Deterministic tools merge approved entries by ID,
validate the multilingual TSV, and generate SQLite and catalog artifacts. The
coordinator verifies the handoffs and reports counts, IDs, and issue types to
the owner. Official translations keep their wording. Generated translations
carry their review state. See the operator step-by-step in
[NEW_CHAPTER_RUNBOOK.md](NEW_CHAPTER_RUNBOOK.md), the chat-only approval flow in
[CHAT_OPERATOR_HANDBOOK.md](CHAT_OPERATOR_HANDBOOK.md); the project glossary
format is in [term_builder/README.md](../term_builder/README.md).

## Day-by-day releases (one DB per chapter)

Keep **one SQLite pack per chapter**. Do not split a chapter into visible
Part DBs or require the player to switch packs. At the current ~3 MB pack size,
a full-pack replacement is cheaper and much simpler than a delta/part runtime.

For each new subchapter release:

1. Follow the [daily runbook](NEW_CHAPTER_RUNBOOK.md#10-day-by-day-re-release):
   run `node story_builder/story-library.mjs verify-atlas <chapter-id>` and
   `node story_builder/story-library.mjs refresh <chapter-id>` to back up the
   prior TSV/inventory automatically, diff changes, and preserve accepted
   translations.
2. Diff script and entry IDs against the last release. Keep unchanged
   translations and review any removed rows. Translate only added or changed
   rows, then check all three locales.
3. After `approve db`, choose a new immutable `contentVersion`. Set
   [catalog progress](#day-by-day-progress) before building the full DB.
4. Build, package and validate the DB. Check the actual menu and manifest against
   the approved progress and version. Leave announcement files unchanged.
5. The app downloads the new full DB, verifies size/SHA/entry count, and
   atomically replaces the old file only after verification. A failed download
   must leave the old pack active.

Suggested private release record:

```json
{
  "chapterId": "event-12345",
  "contentVersion": "2026.11.30.4",
  "status": "progressing",
  "translatedThrough": {"jp": "第二節", "cn": "第二节", "tw": "第二節", "en": "Section 2"},
  "previousVersion": "2026.11.30.3",
  "addedScripts": [],
  "changedScripts": [],
  "addedEntries": 0,
  "changedEntries": 0,
  "removedEntries": 0,
  "coverage": {"cn": 1, "tw": 1, "en": 1}
}
```

Revisit delta/part packs only when the full DB or update traffic becomes large
enough that a 3 MB replacement is no longer acceptable.

## Story Library packs (CDN)

The translated TSV is packaged as one SQLite database per chapter and published
for the app's Story Library page: a menu of chapters, one download per selected
chapter, and offline rendering instead of API translation. This is separate from
`story_assets/`, which holds local Atlas sources and review material for the
translation work itself.

**`story_builder/catalog.tsv` is the menu mapping.** One row per chapter:

| Column | Meaning |
| --- | --- |
| `chapter_id` | Story Library ID, e.g. `event-80639` (also the chapter folder name) |
| `jp_title` `cn_title` `tw_title` `en_title` | Menu titles per locale (single line, no tabs) |
| `category` | `Main Story`, `Events`, `Interludes`, or `Valentine`; Chocolate chapters use the Valentine category internally, while the English app label is Chocolate |
| `latest` | `✓` when the chapter belongs to the currently open set in FGO JP — e.g. new releases or rerun events (several rows may be ✓); blank otherwise. The app labels this filter/badge **Now Open** (`当期` / `當期`) while keeping the `latest` key for compatibility |
| `status` | `finished` or `progressing` |
| `order` | Menu sort key, newest first (use the event start date) |
| `translated_through_jp` `translated_through_cn` `translated_through_tw` `translated_through_en` | Optional single-line names of the last fully translated section, e.g. `第二節`, `第二节`, `第二節`, `Section 2` |
| `translated_through_version` | Exact content version for those four labels, e.g. `2026.12.18.1` |

Chapter titles are not translated by the dialogue batch agent. Use the separate
title proposal workflow in [title-agent.md](title-agent.md): generate a context,
include all four titles for a new row, run `title-proposal.mjs check`, then
`apply`. For a new daily event, use `--status progressing --latest true` on
both commands. Existing rows retain their progress when titles change.

**Interludes use the servant-oriented title format**:

```text
<localized servant name> — <localized chapter title>
```

The servant id is resolved from the interlude quest's `svtGet` /
`svtFriendship` release condition and stored in the prepared
`source-inventory.json`; the title context supplies all four localized servant
names. Interlude proposals therefore include `jp` as well as `cn`, `tw`, and
`en`, and `title-proposal.mjs` rejects a title that omits the servant prefix.
Existing example:

```text
interlude-91104701
JP: 渡辺綱 — 鬼と修羅と華と華
CN: 渡边纲 — 鬼与修罗与花与花
TW: 渡邊綱 — 鬼與修羅與華與華
EN: Watanabe-no-Tsuna — Oni, Shura, and Two Blossoms
```

Add the servant class or form only when needed to distinguish servants with the
same name, matching the chocolate convention.

Menu-only corrections use the [metadata-only command](#catalog-updates).
For a completed chapter, the DB builder checks that every locale is complete.
The coordinator separately confirms whether all story content is available.

### Day-by-day progress

Before packaging, confirm that the prologue and every section through the
named section are complete in all supported languages, including choices and
speaker names. Use the last continuous stretch of verified content. A 100%
dialogue ratio only describes the rows in this pack. It cannot identify the
last released section or verify that all scripts are present.

The coordinator uses `catalog-progress.mjs` after `approve db` or explicit
authorization for a menu correction. Keep the existing `latest` flag unless
changing the newest set is intentional. The following example previews Day 2.
Substitute the actual chapter and verified version. Replace angle-bracket
placeholders before running any command.

```sh
node story_builder/catalog-progress.mjs show <chapter-id>
node story_builder/catalog-progress.mjs check <chapter-id> --status progressing --version 2026.12.18.1 --jp 第二節 --cn 第二节 --tw 第二節 --en "Section 2"
node story_builder/catalog-progress.mjs apply <chapter-id> --status progressing --version 2026.12.18.1 --jp 第二節 --cn 第二节 --tw 第二節 --en "Section 2" --expect <fingerprint>
```

Review the preview before `apply`. Repeat the same arguments with the
fingerprint from `check`. If the file has changed, recheck and review the
new diff. Use `--latest true` or `--latest false` on both commands only
when changing that chapter's newest flag. For isolated checks, supply the
same `--catalog <path>` to all three commands.

| Situation | Arguments for both `check` and `apply` |
| --- | --- |
| Ongoing, verified range | `--status progressing --version <version>` and all four localized labels as above |
| Unknown range or explicit withdrawal | `--status progressing --version <version> --clear` keeps the version and clears the four labels |
| Verified final chapter, including extra quests | `--status finished` clears all five progress cells |

Use just the section name, including non-numeric labels such as `後日談`.
Keep the last common verified section if the following section has a gap
in any locale. Bind that range to the version being packaged. A missing
range on an older TSV row is different from an explicit withdrawal for a
specific version. Withdrawing a published label requires `--clear`.
If the correct range is known, supply the corrected labels. Omitting a
label clears the menu, but an installed pack's active card can still use
its saved label when status and version are unchanged.

The generated schema remains 1. A daily package carries optional
`translatedThrough` labels in its `latest.json` and the menu's
`catalog.json`. The label applies only to the named version. Finished
chapters omit it. The app shows **Translated through Section 2** for that
range, **Translating** without a range, and **Finished** for a complete
chapter. A newer menu entry cannot advance an older installed pack.

### Catalog updates

| Intended change | Node command after `node story_builder/package-story-release.mjs` | Files affected |
| --- | --- | --- |
| New DB version | `<chapter-id> --version <new-version> --keep-old-releases` | Versioned pack, chapter `latest.json` and menu |
| Approved title or progress correction for an existing pack | `<chapter-id> --catalog-metadata-only` | Only `story/latest/catalog.json` |
| Explicit owner-approved board and menu update | `--catalog-only` | Menu and `story/latest/announcements.json` |

For a new chapter pack, run the following commands from the repository root.

```sh
node story_builder/build-story-db.mjs <chapter-id>
node story_builder/build-story-db.mjs <chapter-id> --check
node story_builder/package-story-release.mjs <chapter-id> --version <new-version> --keep-old-releases
node story_builder/package-story-release.mjs <chapter-id> --check
```

For a metadata-only correction, run the following commands instead.
Compare the target title or labels against the approved change, and verify
the original DB URLs, sizes, hashes, minimum app version and all other rows.

```sh
node story_builder/package-story-release.mjs <chapter-id> --catalog-metadata-only
node story_builder/package-story-release.mjs <chapter-id> --catalog-metadata-only --check
```

For local PowerShell preparation, use
`./scripts/release-story.ps1 -ChapterId <chapter-id> -Version <new-version>`
or `./scripts/release-story.ps1 -CatalogMetadataOnly -ChapterId <chapter-id>`.
These commands prepare new output. Use `-UseStaged` below to check
already reviewed files locally without uploading.
For local checks, call the PowerShell script directly without an S3 destination.
The `.bat` wrapper is for owner-driven manual uploads when `FGOGOTRAN_S3_URI` is set;
agents stop after local staged verification and never upload to S3/CDN.
Omit the minimum app version override to keep the existing
minimum. A section label alone requires no schema or minimum version change.

### Verifying the staged output

After `approve db`, keep the verified version immutable. Run only the
matching local verification command below from PowerShell (without `-S3Uri`).
The chapter's `--version` and the `-Version` used to verify staged files must
match. `-SkipBuild` skips DB construction but still invokes the packager. Use
`-UseStaged` to avoid repackaging.

```powershell
# Approved chapter pack (local verification only)
./scripts/release-story.ps1 -UseStaged -ChapterId <chapter-id> -Version <verified-version>

# Approved single-chapter menu correction (local verification only)
./scripts/release-story.ps1 -UseStaged -CatalogMetadataOnly -ChapterId <chapter-id>

# Explicitly requested board and catalog update (local verification only)
./scripts/release-story.ps1 -UseStaged -CatalogOnly
```

Compare the file list and hashes to the reviewed output, then stop. CDN/S3
upload and CloudFront invalidation are handled manually by the owner (agents
never pass `-S3Uri` or publish Story Library packs). If anything changed in the
local staged files, stop and recheck the diff. Never delete a previous version
as a recovery step.

Output mirrors the terminology DB release:

```text
release/cdn/story/<chapter-id>/releases/<version>/story.db
release/cdn/story/<chapter-id>/releases/<version>/story.db.sha256
release/cdn/story/<chapter-id>/releases/<version>/story.db.gz
release/cdn/story/<chapter-id>/latest.json
release/cdn/story/latest/catalog.json        # the app menu mapping
release/cdn/story/latest/announcements.json  # the Story Library announcement board
```

For Windows and MacBook handoffs, compare local and live chapter IDs,
versions and DB hashes. Keep the status and progress of the selected version
together. Confirm that remote-only chapters remain present. Stop if a
version regresses, the same version has conflicting hashes, or the live
catalog cannot be verified. Use `--offline` only for local tests in an
isolated output directory. Offline `--catalog-metadata-only` uses the
existing local menu in that directory as the baseline. Never publish that
partial view.

After explicit authorization, upload versioned chapter files first, then
`story/<id>/latest.json`, then `story/latest/catalog.json` last. A
metadata-only update uploads just the menu. Verify the live catalog's
version, hash, status and labels. The app uses `contentVersion` to identify
updates. Cached menus may still reference older packs, so keep them through
the refresh window.

`story.db.gz` is an optional compressed copy of `story.db` (gzip, level 9). The
app prefers it, expands it, and still verifies the raw `dbSize`/`dbSha256`; a
missing, truncated, or unreadable `.gz` falls back to `story.db`, so the raw file
must stay published. Serve the `.gz` as `application/gzip` or
`application/octet-stream` **without** `Content-Encoding: gzip` (otherwise a
client may expand it once before the app does).

For releases published before gzip support, add the compressed copies without
bumping the version:

```powershell
node story_builder/package-story-release.mjs --compress-existing
node story_builder/package-story-release.mjs --check
```

That writes `story.db.gz` next to every published database, records
`dbGzUrl`/`dbGzSize`/`dbGzSha256` in each `latest.json`, and regenerates the
catalog. `dbUrl`, `dbSha256`, and `dbSize` keep describing the raw file.

### Announcement board

`story_builder/announcements.json` is the board source: an array of
`{id, title, body, date, level}`, where `title`/`body` are either a plain string
or `{"en", "zh-Hans", "zh-Hant"}` and `level` is `info`, `success`, or `warning`.
The app shows the entries at the top of Story Library, in file order, and a
failure to fetch keeps the previous board rather than hiding it.

```powershell
# Prepare both files locally through the wrapper.
./scripts/release-story.ps1 -CatalogOnly

# Alternatively, prepare and verify both files with Node.
node story_builder/package-story-release.mjs --catalog-only
node story_builder/package-story-release.mjs --catalog-only --check
```

Bare `--check` and `--catalog-only --check` include the board check.
A normal `<chapter-id> --check` or a metadata-only check covers its own
scope and leaves the owner-managed board alone. Use `--catalog-only` only for an expressly approved change
to both files. Upload the board first and the menu last.

Both Node and the PowerShell wrapper retain local versions by default.
Remote cleanup requires a separate, explicit `-PruneOldReleases` request
on a verified full publication.
Keep old versions if clients may still have cached catalog entries.

Database schema (`PRAGMA user_version = 1`), one file holding all three locales:

```text
meta(key,value)        chapter ids and titles, category, latest, status, schema,
                       normalization, entry counts, coverage per locale,
                       source TSV/inventory SHA-256, content_version
scripts(script_id, quest_id, phase, script_slot, first_seq, last_seq)
entries(entry_id, seq, script_id, scene_id, position, type,
        branch_id, choice_group, choice_slot,
        jp_name, jp_dialog, jp_norm, jp_hash,
        cn_name, cn_dialog, tw_name, tw_dialog, en_name, en_dialog)
script_openings(script_id, seq, jp_norm)     -- wrong-chapter detection
entry_variants(seq, variant, gender, jp_norm, jp_hash)
                                              -- every `[&male:female]` rendering
```

`seq` is the canonical story order, so the app can follow the flow entry by
entry; `jp_norm`/`jp_hash` use the same normalization contract as the app
(`fgogotran-ocr-v2`: masculine gender side, `%N` name token, ruby readings dropped,
NFKC, no spaces, punctuation, or bar characters `― — ─ ━`), so an exact lookup
is one hash comparison, with scene/position as the fallback and
`script_openings` for “this is not the selected chapter”. The app never falls
back to the API while a chapter pack is applied; that switch is app-side.

`entry_variants` is optional and keeps `PRAGMA user_version = 1`: old apps ignore
the extra table, while a new app uses it for the rendered side of a gender
control. The builder emits every normalized side of every `[&male:female]` row
(`gender` is `male`, `female`, or `mixed` for several controls); identical sides
collapse to one row. A pack without the table still works: the app expands
`jp_dialog` itself. The table is additive because OCR sees the rendered text, not
the `[&]` markup, and the stored `jp_norm` can only describe one side.

The app also folds the dash-width family (`～`, `〜`, `~`), the horizontal-bar
family (`—`, `―`, `ー`, `-` — an ASCII or typographic hyphen is the same stroke
as the long-vowel mark, and the capture `これ---、` must reach `これーーー、`),
the long-vowel mark OCR reads as `一`, and a small
katakana promoted to its full-size form (`スラニョっ` captured as `スラニヨっ`)
onto one approximate lookup key. That key is app-side only: stored `jp_hash`
values are unchanged, so packs built before the rule keep matching exactly, and
an approximate hit is rendered exactly like an exact one. Hiragana is not
folded; small katakana are the capture artifact that matters. Speaker plates
use the same fold on `jp_name`, because the short names that need it most
(`ノッブ`, `カッツ`, `マシュ`) are below the approximate lookup's minimum.

The same small-katakana fold (`app/src/main/java/com/fgogotran/text/KanaFold.kt`)
keys the character-name and term lookups, so a plate read as `ノツブ` still
reaches the stored `ノッブ` on the dialogue, suffix, and glossary paths. The
glossary repair restores the stored spelling inside a matched form as well
(`ジヤンヌ・ダルク` → `ジャンヌ・ダルク`); a repair changes the request, so it
carries its own cache policy (`ocr-glossary-v2`).

## Android flow

1. **Select.** Story Library shows **Main Story**, **Events**, **Interludes**, and
   **Chocolate**. The catalog value remains `Valentine` for compatibility.
   **Now Open** (`当期` / `當期`, backed by the `latest` flag) filters the same catalog. Each view uses the same `chapter_id`.
   For a chapter, that ID points to a versioned file such as
   `story/main-501/releases/2026.12.01.1/story.db`.
2. **Download and apply.** Verify the checksum, supported schema, source region,
   chapter ID, and version before **Apply** activates the staged pack. **Update**
   checks the catalog and activates the replacement only after validation.
   Keep the active pack usable during an incomplete update.
3. **Select the translation source.** Route the complete Story Mode scene at
   its entry point. Dialogue, names, choices, retries, and translation-provider
   voice hints follow the selected mode. The API provider is reachable only in
   **API** mode. **Chapter database** mode resolves the scene locally.
4. **Render.** Pass local hits to the existing overlay and history. Preserve
   Accessibility OCR, MediaProjection voice behavior, and the LOG's fresh
   `「 」` frame around verbatim speaker dialogue. Leave the original visible
   on a miss. Distinguish missing target coverage from repeated complete-frame
   misses that suggest the user should check the selected chapter.

[Story Mode entry point](../app/src/main/java/com/fgogotran/accessibility/FgoAccessibilityService.kt) ·
[Overlay emphasis codec](../app/src/main/java/com/fgogotran/text/EmphasisText.kt)

## Matching and performance

- Index `(type, normalized_jp)` for exact lookup in the active pack. Use a
  shared, versioned normalization contract in the builder and app. Normalize
  known OCR formatting differences and preserve meaning-bearing punctuation.
  A `[&male:female]` line has two renderings while OCR sees only one: index both
  sides (the builder's `entry_variants` table, or the app expanding `jp_dialog`
  for an older pack) across the exact, `%N` slot, approximate, scene-window, and
  opening indexes. Never lower the choice threshold to absorb a gender variant:
  the one-glyph difference can score close to an unrelated short choice.
- A stored `[%1]`/`[%N]` slot survives normalization as a `%N` token, but the
  screen shows the filled name, so both the exact hash and the Dice score miss
  (`カルデア学院からきた[%1]でーす` scored 0.73 against the 0.78 choice
  threshold). Reduce both sides to the slot-free template instead: the capture
  with the configured player name removed, the row with its `%N` tokens removed.
  Exact template first, then the normal approximate rule, and never across line
  types. No pack rebuild is involved; the template comes from `jp_norm`.
- A frame carries both plates and a matched row carries both answers, so a line
  that resolved also decides its speaker. A damaged or unknown short plate must
  never leave Japanese, or another character, next to a line that came from the
  pack; the plate decides only when the line itself misses. The OCR speaker is
  already evidence inside the approximate lookup and the exact-duplicate rule.
- A frame only matches its own kind. Punctuation is not part of the key, so
  `だって……、` (dialogue) and `だって……！` (choice) share one hash; the dialogue
  lookup, the flow, the scene window, the `[%N]` template index, and the
  approximate index all exclude `type = 'choice'`, and a choice frame is matched
  as a choice before any dialogue fallback. Otherwise a button's wording could
  appear in a dialogue box, or the reverse.
- Index `(scene_id, position)` for nearby entries. Wait for a complete box.
  Use the OCR speaker when reliable, recent confirmed dialogue, and the ordered
  choice group to resolve duplicates. A distinctive exact match can re-establish
  the position after a skip or replay.
- After an exact miss, score character-bigram sets (Dice) against `jp_norm` with
  the folded key. Thresholds: dialogue 0.72, choice 0.78, speaker name 0.75; keys
  shorter than four code points must match the folded key exactly. A candidate
  wins only when it beats every rival by 0.04, or when all close rivals render
  the same line; recent `script_id`/`seq` breaks real duplicates. Otherwise the
  original text stays.
- While a script is confirmed, story order is the stronger prior: score the next
  six dialogue entries (choices excluded) with OCR coverage as well as Dice. A
  half-read next line is accepted at 0.45; skipping the immediate next line needs
  0.60 and a 0.10 lead over any rival that renders differently. A miss leaves the
  position untouched, so the next good line re-syncs instead of shifting the flow.
- Lines shorter than four code points carry too few bigrams to score. Inside the
  window an exact folded short line wins wherever it appears in the window;
  otherwise the immediate next line may absorb a single glyph error (the captured
  `ほ一ん` against the source `ほーん`). Two-character lines still need an exact
  match, and short lines never use this rule outside a confirmed script.
- Abstain when multiple candidates remain plausible. Short lines need strong
  context. Reset progress when the chapter, pack version, or source mode changes.
  The **Tolerant OCR matching** switch in Story Library turns the approximate
  stages off; they are on by default.

- Two OCR paths exist. The API path transcribes for a language model: it detects
  text boxes, separates ruby, repairs edges, and retries weak crops. The Story
  Library path (`StoryOcrScanner`) recognizes the fixed rows once — dialogue at
  48–100 and 134–186 of the 219 px crop, plus the inked name band and one band per
  choice panel — with no detection and no repair passes, because the pack, not the
  transcription, decides whether the read was good enough. A read is accepted only
  when the active pack already matches it (`StoryChapterResolver.probe`); otherwise
  the same screenshot goes through the full API pipeline. The **Fast story OCR**
  switch in Story Library turns the path off and runs exactly the pipeline that
  predates it. It needs PaddleOCR; with ML Kit, in voice-only mode, and on
  non-Japanese servers the full pipeline runs unchanged.

Measured on the built `event-80639` pack (4,170 dialogue rows, 213 choices) on a
JVM: the bigram index builds in ~50 ms, each whole-pack lookup scans in ~1 ms,
and 137 single-character OCR corruptions resolved 96.4% with zero wrong
translations. Simulated against the scene window: a half-read next line resolved
98.4%, one dropped character in three resolved 98.6%, a 12-line chain with one
damaged line held 99.1% with zero wrong text, and unrelated text inside a foreign
script window matched 0.35%. Short lines (four code points or fewer) with one
substituted character resolved 96.6% with zero wrong text and no foreign-script
accept. Android device latency is still to be measured.
[SQLite query planner](https://www.sqlite.org/queryplanner.html)

## Acceptance and delivery

1. **Full-event offline check.** Account for all expected script occurrences.
   Validate TSV round-tripping, IDs, branches, choice order, template controls,
   annotations, SQLite integrity, and per-locale coverage. Exercise exact hits,
   duplicates, missing locales, and ambiguity with synthetic fixtures. Mark a
   target language complete only after verified event coverage and review.
2. **One-section live check.** Use the regular apply-to-overlay flow with an API
   key configured. Check 10–20 complete boxes if the section permits. Record
   correct matches, misses, wrong matches, and OCR-to-overlay latency. Require
   correct output for the expected lines, zero wrong matches, and zero
   translation-provider requests. Use a synthetic choice fixture if the live
   section has no choices.
3. **Delivery.** Agents build and verify the local pack and stop after
   `approve db`. CDN/S3 upload and publication are handled manually by the owner
   (immutable pack first, catalog last, after confirming redistribution rights).
   A staged chapter update reports coverage of unlocked, reviewed sections by
   locale.
   [CDN release pattern](../term_builder/README.md#cdn-release-package) ·
   [FGO scenario guidelines](https://static.fate-go.jp/guidelines/)

This document describes the working Story Library pipeline. Preparation
(`approve tsv`), translation (`approve translation`), and local database
build/packaging (`approve db`) are separate gated operations enforced via
`story-gate.mjs`; CDN/S3 publication is manual by the owner.
