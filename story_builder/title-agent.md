# Chapter title proposal agent

Dialogue translation is row-scoped. A chapter title is a separate decision: it
must read like a menu entry, keep the chapter's identity, and remain consistent
across the four catalog columns. The dialogue agent must not edit
`catalog.tsv`; title work goes through this proposal step.

## Input

Generate the context with:

```powershell
node story_builder/title-proposal.mjs context main-500 --pretty `
  > story_builder/work/main-500/title-context.json
```

The context contains:

- `source_title` and `category`
- current catalog titles
- row, script, and speaker counts
- a few opening and closing dialogue lines for tone and subject
- the required proposal instructions
- for an interlude: `servant` (ID and JP/CN/TW/EN names) and the required
  ` — ` title format

The context can contain private story text. Keep it under `story_builder/work/`;
do not copy it into a public document or chat.

## Output

Write one JSON proposal:

```json
{
  "chapter_id": "main-500",
  "titles": {
    "cn": "余时之始",
    "tw": "餘時之始",
    "en": "The Beginning of Aftertime"
  },
  "rationale": {
    "cn": "Short reason.",
    "tw": "Short reason.",
    "en": "Short reason."
  },
  "confidence": "high"
}
```

Rules:

- One line per title; no tabs or newlines.
- Keep official names, terminology, and any official localized title.
- Prefer a concise menu title over a literal sentence.
- For CN/TW, decide deliberately whether the Japanese/English brand should be
  retained or translated; do not leave an accidental mixed form.
- For EN, use NA-style title case and the established English brand spelling.
- For an interlude, all four titles are required and must be:
  `<localized servant name> — <localized chapter title>`.
  Use one em dash (U+2014) with one space on each side. Add the servant class or
  form only when it is needed to distinguish servants with the same name.
- Explain a non-obvious choice; do not hide uncertainty.
- Never edit `catalog.tsv`, a TSV, a database, or a release file directly.

Example interlude proposal:

```json
{
  "chapter_id": "interlude-91104701",
  "titles": {
    "jp": "渡辺綱 — 鬼と修羅と華と華",
    "cn": "渡边纲 — 鬼与修罗与花与花",
    "tw": "渡邊綱 — 鬼與修羅與華與華",
    "en": "Watanabe-no-Tsuna — Oni, Shura, and Two Blossoms"
  },
  "rationale": {
    "cn": "保留官方从者名与章节名。",
    "tw": "保留官方從者名與章節名。",
    "en": "Use the official NA servant name, then the localized chapter title."
  },
  "confidence": "high"
}
```

## Validation and apply

```powershell
node story_builder/title-proposal.mjs check main-500 chapter-title.json
node story_builder/title-proposal.mjs apply main-500 chapter-title.json
```

`check` rejects empty values, tabs/newlines, leading or trailing whitespace,
kana in CN/TW, Han in English, titles longer than 100 characters, and—for an
interlude—a title that does not start with the localized servant name and
` — `.

For a new chapter, supply all four titles. The coordinator chooses the release
state before creating the row. For a daily event, use the same options on
both commands.

```sh
node story_builder/title-proposal.mjs check <chapter-id> <title-json> --status progressing --latest true
node story_builder/title-proposal.mjs apply <chapter-id> <title-json> --status progressing --latest true
```

Keep section labels out of the title proposal. The coordinator records them
separately using [catalog progress](README.md#day-by-day-progress).
Use `finished` only for a confirmed complete chapter.

For an existing chapter, omit the creation flags. `apply` updates the
`cn_title`, `tw_title` and `en_title` cells and the optional `jp_title`. It
preserves the status, latest flag, order, category, five progress cells and
other chapters.

For an approved menu-only correction, use
`node story_builder/package-story-release.mjs <chapter-id> --catalog-metadata-only`
and verify with the same command plus `--check`. Leave the DB, chapter
manifest and announcement board unchanged. Rebuild and package a new version
only when DB metadata must also be versioned.
