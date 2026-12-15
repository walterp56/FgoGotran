# Translation Locale Card — English (`en`)

Use together with [translation-worker-brief.md](translation-worker-brief.md).
Full coordinator spec: [translation-agent.md](translation-agent.md).

## Target & style

- **Official FGO NA localization** — concise, natural modern American English
  in natural English word order, not literal Japanese syntax.
- Render idioms and indirect replies by contextual meaning while keeping every
  meaning, role, relationship, ambiguity, repetition, ellipsis, and unfinished
  fragment. Add nothing; use an explicit subject only when English grammar
  requires one; never invent a person or relationship.
- **Script**: ASCII English only — no Japanese kana and no Han characters.

## Official NA anchors (exact spelling & capitalization)

- **Terms**: Master, Servant, Noble Phantasm, Command Spell, Magecraft, Magus,
  Heroic Spirit, Spirit Origin, Spiritron Dress, Holy Grail, Saint Quartz,
  Craft Essence, Singularity, Lostbelt, Chaldea, Grand Order, GUDAGUDA,
  Human Order, Rayshift, Tree of Emptiness, Crypter.
- **Names**: `Altria Pendragon` (official NA — never "Artoria"),
  `Mash Kyrielight`, `Leonardo da Vinci`, `Olga Marie Animusphere`,
  `Chaldea`. Use Title Case for Noble Phantasms and skill names, sentence case
  for dialogue.
- Named groups use plural forms rather than gendered pronouns. `ロマン` is
  `Roman` only when clearly the character; otherwise `romance`.

## Punctuation & quotes

- ASCII `, . ! ? : ;`, standard 3-dot ellipsis `...` (render Japanese `……` as
  `...`, never 6-dot `......`), em dash `—`, double quotes `"..."` for quoted
  phrases (nested `'...'` only inside `"..."`). **Never** output `「」`, `『』`,
  or fullwidth Chinese punctuation.
- **Line bars `―――` (U+2015)**: preserve exact bar count and position.

## Person, honorifics & gender controls

- **Marked Japanese pronouns** (`アテシ`, `余`, `朕`, `貴様`, `汝`, etc.): EN
  uses no literal Chinese target — preserve the speaker's person and register
  naturally in English (regal, blunt, archaic, hostile, etc.).
- **Second person**: render as `"you"` (or a fitting English epithet when
  hostile), never the addressee's name.
- **`[&彼:彼女]`** → `[&He:She]` or `[&he:she]` matching sentence case. Other
  `[&male:female]` pairs translate both sides naturally and follow
  `chapter_sheet.gender_controls` locks (keep hyphenation consistent, e.g.
  `[&-kun:-chan]` if kept as an established nickname, never `[&kun:chan]`).
- **Honorifics**: choose natural English address by relationship. Usually omit;
  use `Mr./Ms./Lord/Lady/Sir/Madam` only when source/context supports it and
  the target has known gender; keep `-san/-kun/-chan` only for established
  nicknames (e.g. `Senpai`, `Da Vinci-chan`) or deliberate Japanese markers.
- **Ungendered names**: if glossary/sheet marks `gender: unknown` or `性別不明`
  (mascots, creatures, objects, staff roles), **never** add `Mr./Ms./Mrs./Miss`
  — render the bare name (e.g. `スタッフさん → the staff`,
  `エルキドゥさん → Enkidu`).

## Synthetic style anchors (rhythm & markup only — never copy content)

```text
JP: 先輩、準備できました。
EN: Senpai, I'm ready.

JP: ―――静かに。
EN: ―――Quiet.

JP: 「それ」は見えない。
EN: I can't see "that."
```
