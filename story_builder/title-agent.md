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
- Explain a non-obvious choice; do not hide uncertainty.
- Never edit `catalog.tsv`, a TSV, a database, or a release file directly.

## Validation and apply

```powershell
node story_builder/title-proposal.mjs check main-500 chapter-title.json
node story_builder/title-proposal.mjs apply main-500 chapter-title.json
```

`check` rejects empty values, tabs/newlines, leading or trailing whitespace,
kana in any locale, Han in English, and titles longer than 100 characters.

`apply` changes only the `cn_title`, `tw_title`, and `en_title` cells for the
named chapter. It preserves the header, JP title, category, latest flag, status,
order, and every other catalog row.

After applying titles, rebuild the chapter DB and package the release because
the titles are copied into the DB metadata and the CDN manifest.
