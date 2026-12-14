# Chocolate servant catalog workflow

The chocolate catalog is servant-oriented, not year-oriented:

```text
chocolate-<servantId>
```

The `targetIds` on an Atlas Valentine shop item are **chocolate CE ids**, not
servant ids. Resolve the owner through:

```text
CE metadata.valentineEquipOwner
```

## Current workflow

### 1. Discover metadata

Run one or more Valentine events:

```powershell
node story_builder/chocolate-library.mjs discover `
  --event 80043 --event 80089 --event 80276 `
  --event 80313 --event 80460 --event 80603
```

This writes only:

```text
story_builder/work/chocolate-manifest.json
```

It does not create TSV files, chapter databases, or release files.

Each chapter keeps:

- `chapter_id`: `chocolate-<servantId>`
- `servant_id` and JP `servant_name`
- `canonical`: latest event/script for that servant
- `variants`: every event/CE/script occurrence, newest first

### 2. Audit the manifest

```powershell
node story_builder/chocolate-library.mjs audit
```

It checks chapter-id/ servant-id consistency, duplicate chapter ids, and the
presence of canonical script/event fields.

### 3. Content dedupe and translation

The canonical script is the latest version. Older variants are provenance, not
separate chapters.

Before building real chapters, compare visible dialogue across variants:

- 391 of 409 repeated servants had identical visible dialogue;
- 17 had revisions (typos, gender-variant markup, speaker labels, punctuation);
- `9805090` (Gilles de Rais) had a real shortened passage and needs review;
- 53 servants were new in the latest Valentine event.

Do not copy an old translation onto a changed canonical script without checking
the diff.

### 4. Per-servant lookup, prepare, and build

Per-servant lookup and TSV preparation are built into `story-library.mjs`:

```powershell
node story_builder/story-library.mjs lookup --chocolate "<servant or CE name>"
node story_builder/story-library.mjs prepare --chocolate <servant-id>
```

After `prepare --chocolate <servant-id>`, the chapter follows the standard
translation (`official-prefill` → `sheet-init` → `next-wave` → `qa-extract` →
`apply`), DB build (`build-story-db.mjs chocolate-<servantId>`), and package
(`package-story-release.mjs chocolate-<servantId>`) pipeline, producing one
small DB per servant:

```text
work/chocolate-<servantId>/chocolate-<servantId>.tsv
work/chocolate-<servantId>/chocolate-<servantId>.db
```

## App side

`StoryCatalogRules.categoryForId` maps `chocolate-` to `VALENTINE`, so older
catalog rows without an explicit category still render in the app's Chocolate
tab (the catalog value remains `Valentine` for compatibility).

Search already checks the chapter id and all four catalog titles. A chocolate
chapter title must therefore contain the localized servant name, and should
include class/form when names collide, for example:

```text
JP: 宮本武蔵 — チョコレート
CN: 宫本武藏 — 巧克力
TW: 宮本武藏 — 巧克力
EN: Miyamoto Musashi — Chocolate
```

The app does not need a new database schema for this design.
