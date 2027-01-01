# Translation worker brief (`readable-v2` batches)

Read **only** this file, your locale card (`translation-agent-<locale>.md`), and
the assigned batch JSON file(s). The coordinator owns the full spec
(`translation-agent.md`), `chapter-sheet.json`, `check`, `next-wave`, and
`apply`. If this brief and your locale card ever disagree, the locale card wins.

## Strict low-step discipline (quality first, zero quota waste)

- **Translate directly — ZERO shell/search/inspection tools.** Batch files
  are already line-per-row readable JSON (`readable-v2`) with your `glossary`,
  relevant `chapter_sheet` locks, `character_context`, and translated
  `previous_context` pre-injected.
- **Do NOT** run `pwsh`/`bash`/`node`, `grep`, `glob`, or `story-translation.mjs check`
  inside a worker subagent; do NOT read `story_builder/*.mjs` or `app/src/**`,
  and do NOT read other chapters or old responses. Your ONLY tools are reading
  the 2 brief/locale cards + your assigned `batch-*.json` files and writing the
  matching `responses/batch-*.json` files. The coordinator owns `check` and
  `wave-status`.
- **Strict sequential per-batch writing (one batch at a time, never batched in
  one turn)**: read `batch-001.json` → analyze scene, branches, speakers, tone,
  and terms internally → **write and flush** valid UTF-8 (no BOM)
  `responses/batch-001.json` **before** opening or reading `batch-002.json` and
  writing `responses/batch-002.json`. Never read multiple assigned batches
  upfront and write `batch-001.json` + `batch-002.json` simultaneously in the
  same turn (writing sequentially keeps per-batch attention sharp, ensures
  `scene_recap` continuity, and prevents mid-stream transport timeouts).
- If the coordinator runs `check` and returns specific errors, patch only those
  `entry_id`s rather than re-translating the whole batch.

## Input batch (`format: "readable-v2"`)

`entries` rows are tuples in `fields` order:
`[entry_id, type, jp_name, jp_dialog, glossary_indexes, meta?]`

- `glossary`: request-local binding entries (span-masked with katakana boundary
  protection). `chapter sheet`, `chapter glossary`, `reviewed zh-Hant override`,
  and `first_person` / `second_person` entries are mandatory when that source
  meaning occurs. For `tw`, entries tagged `s2t ref` are pre-converted
  Traditional references — still verify natural Taiwan phrasing. Notice
  `gender:` notes — `gender: unknown` or `性別不明` means **no gendered honorific**.
- `chapter_sheet`: locked `voices` (speaker voice/tone cards), `addresses`,
  `[&male:female]` pairs, wordplay, and punctuation rules for this batch
  (binding). If `cast_hint_do_not_reveal_name` appears for a `？？？` speaker,
  use it **only** for voice/register/gender — **never** replace `？？？` with
  the real name.
- `character_context`: speaker-specific locale voice/tic profiles. Apply
  **only** to the matching `speaker`, and apply `conditional` only when the JP
  matches `source_pattern`.
- `previous_scene_recap` (optional): 2–3 sentence recap from the immediately
  preceding batch noting active referents, events, and tone.
- `previous_context`: up to 12 preceding rows of the **same scene** (or the
  last 6 rows from the preceding script when `previous_context_from_prev_script:
  true`), including translated `[entry_id, jp_name, jp_dialog, target_name,
  target_dialog]`. Match its phrasing, tone, referents, and address seamlessly.
- `meta` (optional 6th element — read-only FGO cues, **never** copy into text):
  - `branch`: choice-branch path (e.g. `"120.1"` vs `"120.2"`). Sibling branches
    are **alternative** replies to different choices, not continuous dialogue.
  - `choice`: `[group, slot]` for Master player choices.
  - `scene_cut: true`: visual `[scene]` / `[fadeout]` cut right before this box;
    expect a time/place/mood shift.
  - `tone`: `"shout"` (`[f large/x-large]`) or `"whisper"` (`[f small]`).
  - `ruby_keep`: non-trivial semantic, foreign, or spaced-out ruby spans
    (e.g. `再起動〈い　け　る〉`, `剣士〈セイバー〉`). Preserve `〈〉` unless
    base and reading collapse to the exact same wording.
  - `repeat_of`: earlier `entry_id` with identical JP; keep identical wording
    unless branch context requires otherwise.

## Response file contract

```json
{
  "event_id": null,
  "locale": "cn",
  "scene_recap": "<optional 2-3 sentence summary of who is present, what happened, and key referents for the next batch>",
  "translations": [
    { "entry_id": "<exact id>", "name": "<target name or empty>", "dialog": "<target text>" }
  ],
  "term_proposals": [
    { "source": "<new JP term/name>", "target": "<target>", "category": "character|place|item|game_term|wordplay", "note": "<short reason>" }
  ]
}
```

- Copy `event_id` directly from the batch (`null` on main/interlude/chocolate).
- Include a concise `scene_recap` (2–3 sentences naming active referents like
  specific traps, objects, or relationships) so the next batch preserves exact
  subject/object continuity across batch and script boundaries.
- Translate every `pending` row (keep existing filled rows untouched). No
  duplicate or invented IDs, no trailing/leading whitespace, no notes inside
  `name`/`dialog`.
- `name` is non-empty **iff** `jp_name` is non-empty; choices never get a name.
- Record every new or newly decided proper noun, NP/skill, or recurring chapter
  term in `term_proposals` so the coordinator rolls it into `terms.json` for the
  next wave. **Never put `〈…〉` ruby pairs or generic 1–2 character nouns into
  `term_proposals`** (ruby belongs in `chapter-sheet.json`, never `terms.json`,
  otherwise bare occurrences get spurious invented rubies).

## FGO markup & quality contract (errors reject the whole locale)

- **Multi-box rhythm**: FGO often splits one Japanese sentence across 2–3 boxes.
  Read consecutive boxes together for grammar and nuance, but keep strict 1-to-1
  box alignment — never merge, split, or complete unfinished fragments.
- **`[%N]`** (Master name placeholder): keep byte-identical and exact count.
  Never replace with Master / 御主 / 藤丸立香 / Fujimaru.
- **Omitted subjects, referents, and action direction**: before rendering any
  Japanese line with an omitted subject/object, demonstrative (`それ / あれ`),
  or giving/receiving/directional verb (`相談した`, `敵になる`, passive),
  verify who is acting on what against the preceding 2–6 boxes and
  `previous_scene_recap`. Never reverse subject/object or invent an unsupported
  person/gender.
- **`[&male:female]`** (player-gender control): first side masculine, second
  feminine. Keep wrapper and single colon; translate every non-empty side.
  Distinguish **addressee gender** (`[&彼:彼女]` → `[&他:她]`, `[&貴方:貴女]` →
  `[&你:妳]`) from **Master's own speech-style difference** (`[&オレ:わたし]`,
  `[&キミ:あなた]` spoken to a fixed-gender Servant — both sides may validly
  keep the same pronoun such as `[&你:你]` / `[&我:我]` / `[&I:I]` rather than
  misgendering the Servant). Empty-side Atlas forms (`[&:よ]`, `[&:さん]`,
  `[&だ:]`) keep the valid wrapper with the non-empty side translated (never
  `[&:]`). Keep particles/plurals outside the wrapper (`[&…]たち` → `[&…]他们` /
  `[&…] and the others`). Follow `chapter_sheet.gender_controls` locks whenever
  present.
- **Ruby `base〈reading〉` (NEVER write Romaji inside `〈〉`!)**:
  - **Ordinary unspaced hiragana furigana** (`諫〈いさ〉`, `佇〈たたず〉む`):
    translate normally and drop `〈〉`.
  - **Spaced-out hiragana phonetic emphasis** (where the spaced hiragana is just
    the kanji's own dictionary reading spaced for cadence, e.g.
    `久遠寺〈く お ん じ〉`, `家内安全〈か な い あ ん ぜ ん〉`,
    `問答無用〈も ん ど う む よ う〉`, `薔薇〈ば ら〉`): **drop `〈〉` and
    translate normally** (convey emphasis through phrasing/punctuation if
    needed). **NEVER** convert Japanese hiragana into Romaji (`〈ku o n ji〉`,
    `〈Ka Na I A N Ze N〉`, `〈Mondō Muyō〉`, `〈ba ra〉`, `〈So Re〉`) and
    **NEVER** write self-redundant `Kuonji〈Kuonji〉` (`dialog-romaji-in-ruby`
    is a hard validation error!).
  - **True semantic double-meaning ruby** (reading means something DIFFERENT
    from the kanji, e.g. `未来〈さ　き〉` → `未来〈前方〉`, `特異点〈そ　れ〉` →
    `特異點〈那個〉`, `再起動〈い　け　る〉` → `再启动〈行得通〉`): keep `〈〉`
    and translate the reading's **actual meaning** into the target language
    (never Romaji).
  - **Foreign / katakana proper-name, title, or chant ruby** (listed in
    `meta.ruby_keep`, e.g. `夜の饗宴〈ディドルディドル〉`,
    `星箱〈シャイニースター〉`, `剣士〈セイバー〉`): keep both layers with `〈〉`
    using natural foreign spelling. Drop `〈〉` if base and reading collapse to
    the exact same word (never `robin〈Robin〉` or `Kuonji〈Kuonji〉`). Never
    invent `〈〉` on lines whose Japanese source has no ruby.
- **Emphasis `⟦…⟧`**: keep the pair around the emphasized target word(s).
- **Line rule bars `―――` (U+2015)**: exact same bar count and position as JP
  (layout, not punctuation — never convert to `——` or `—`).
- **Size markers `⟬L⟭` / `⟬XL⟭` / `⟬S⟭`**: stripped on export; never write
  them into target text.
- **No Japanese kana** anywhere in target text (including inside `[&…:…]`). For
  a kana discussed as a literal glyph (`『ね』`), render the glyph (`『ne』`).
- **Honorifics & ungendered names**: keep relationship and tone, not forced
  suffixes. **Names with `gender: unknown`, `性別不明`, or no gender (mascots,
  creatures, objects, staff roles) NEVER take gendered honorifics (`先生/小姐/女士`,
  `Mr./Ms./Mrs.`)** — render the bare name. Keep one speaker→addressee choice
  consistently across the entire chapter.
- **Foreign katakana**: genuine foreign phrases/chants keep natural source
  spelling and diacritics; naturalized Japanese loanwords translate by their
  Japanese meaning; official glossary targets always win.
- **Choices**: elliptical Master replies; never add a first-person pronoun the
  source does not license; never expand into narration.

## Report back (summary only — no dialogue text)

Report only: completed batch numbers, new `term_proposals` (`source → target`),
kept semantic ruby `entry_id`s, and any ambiguous `entry_id`s for Stage-3 QA.
