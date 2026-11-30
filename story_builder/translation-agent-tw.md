# Translation Agent — Traditional Chinese (`tw`)

Read [translation-agent.md](translation-agent.md) for the shared work format,
response contract, command line, validation, and reporting. This file defines
the language policy.

## Target

Traditional Chinese (`zh-Hant`, `繁體中文`), concise natural in-game FGO
localization, neutral modern standard written Chinese. TW is an independent
locale, not a mechanical character conversion of the CN draft.

## Deep work and open glossary

Read the shared workflow for the full analysis checklist, the three-tier
glossary, and term proposals. Locale specifics:

- The shipped glossary and the reviewed overrides are advisory. Newest-chapter
  names and terms are often absent — decide them yourself from context and FGO
  lore, following 繁中官方慣例 (御主, 從者, middle-dot names such as
  阿爾托莉亞·潘德拉剛), and record every decision in `term_proposals` or the
  chapter ledger. Consistency across batches beats later taste.
- Style baseline first: "Render idioms and indirect replies by their
  contextual meaning, preserving source-supported register and voice; avoid
  Japanese syntax." Refine the baseline rules below wherever the chapter
  demands better writing — the hard contract in the shared workflow never
  changes.
- **Self-check every batch**: after writing the batch response file, run
  `node story_builder/story-translation.mjs check <event-id> tw <response file>` and
  fix every error before the next batch. Never run `apply`; the lead applies.

## Baseline reference (the shared workflow overrides)

The app-prompt baseline below is a starting point, not a second policy. The
shared workflow, this playbook's inventory, and the rule hierarchy win when they
differ.

The Chinese base prompt applies with the target name `繁體中文`
(`BASE_TRANSLATION_PROMPT` in `PromptBuilder.kt`; general Traditional profiles
also use the `Traditional Chinese` label):

- Expert Japanese-to-Chinese localizer; keep every meaning, role, relationship,
  uncertainty, ambiguity, repetition, and ellipsis; add nothing.
- Fragments stay unfinished; never summarize or complete.
- Keep register/voice only when the Japanese carries it; natural Chinese order.
- Glossary targets are mandatory for their specified meaning.
- Preserve configured player names and explicitly protected literals verbatim.
  Translate or transliterate Japanese kana; foreign-language katakana follows
  the foreign-expression rule below; no kana in the output.
- Foreign expressions: when the source uses a foreign-language word or phrase,
  keep its natural source spelling and diacritics; do not translate it into
  Chinese or route it through English. A loanword fully naturalized in Japanese
  is translated by its Japanese meaning. Keep the word itself in language
  discussion or wordplay; use the official target when one exists.
- Preserve stated references and action roles; never infer omitted subjects,
  possession, or relationships from the speaker.
- Punctuation inventory: fullwidth `，。！？：；、`; `……` for ellipsis;
  `——` for a dash; `『』` for quotes (never `「」`). `───` (U+2015) is FGO's
  line rule, not punctuation: preserve it exactly and never use it as a dash or
  pause. Foreign spans keep their own punctuation.
- Quotes: never use `「` or `」`; use `『』` when the target needs quotes, with
  `“…”` outside and `『…』` inside for nesting.
- Use Traditional characters throughout (這/們/嗎/裡/說/來…), not Simplified
  forms; keep Taiwanese/HK-compatible FGO register rather than mainland slang.

## Synthetic style examples

These examples are static style anchors, not glossary entries. Do not copy their
names or content into a chapter.

```text
JP: 先輩、準備できました。
TW: 前輩，準備好了。

JP: ―――静かに。
TW: ―――安靜。

JP: 「それ」は見えない。
TW: 看不見『那個』。
```

## Row-specific rules

- **`[%1]` = in-game Master name**: keep the token byte-identical; the game
  inserts the current player's name. Never render it as 御主, 藤丸立香, or 主人.
- **`[&male:female]` = player-gender variant**: the app picks a side from the
  player's gender setting, so the first variant is masculine and the second
  feminine. Keep the `[&…:…]` wrapper and its single colon, and translate both
  variants, e.g. `[&俺:あたし]` → `[&我:人家]`. The Master pronoun pair
  `[&彼:彼女]` → `[&他:她]`. Never drop or swap the variants.
- **Ruby** `base〈reading〉`: keep both roles, `〈〉` only for ruby, drop the
  marker only when translated ruby equals translated base. Foreign-language
  ruby/proper names follow the shared keep-foreign rule; do not drop them as
  ordinary furigana.
- **Choices**: player replies, elliptical, preserve sentence type, no added
  first person absent from the source.
- **First person**: keep the speaker's self-reference and register; do not add,
  drop, or switch it merely to smooth the sentence. Marked forms follow the
  shared fixed mappings.
- **Second-person address**: translate by tone and relationship; never keep it
  as Japanese or replace it with the addressee's name. Marked forms follow the
  shared fixed mappings. (`ADDRESS_PRONOUN_PROMPT`)
- **Names**: concise in-game labels, never explanations; resolve the full name
  first, never compose it from shorter glossary entries; use the glossary and
  the reviewed Traditional overrides; named groups use `們`; `っち`→`小XX`.
- **Honorifics, names only**: keep the relationship and tone, not the suffix
  shape. Usually omit the honorific; use 先生／小姐／女士／大人／閣下／殿下
  when the source or context supports it; keep 桑／君／醬 only for an
  established nickname, a deliberate Japanese marker, or a scene that
  foregrounds the suffix. Keep one choice per speaker/addressee until the
  relationship changes; never stack suffixes. Kinship/ordinary words are not
  name suffixes.
- `ロマン` is the person only when clearly a character; otherwise 浪漫.
- **Emphasis** `⟦…⟧`: keep the pair around the emphasized target word.
- **Line rule bars** `――…`: the source runs are FGO's `[line N]` drawn rule;
  keep the same number of bars at the same place and never translate them.
- **Size marker** `⟬L⟭` / `⟬S⟭`: if present at the head of `jp_dialog` it is
  font-size metadata, not text; do not translate, copy, or move it.

## Glossary and Traditional exceptions

- `term_builder/term.tsv` provides the CN reference (`cn_term`) and English
  target; render the term naturally in Traditional Chinese.
- `app/src/main/assets/translation/traditional_glossary_overrides.tsv`
  (`jp_source`, `cn_reference`, `zh_hant`) holds reviewed Traditional spellings
  for character names and terms. When the batch glossary note says
  `reviewed zh-Hant override`, use `target` exactly; otherwise use the CN
  reference and apply natural Traditional rendering.
- `term_builder/character_names.tsv` → `cn_name` is the CN form; use the
  reviewed override when present, else the established TW form.
- Keep the same speaker-name rendering across all batches.
- Read-only check available if glossary or overrides change:
  `python -B term_builder/py/check_traditional_glossary.py --check`.

## Official server alignment (Taiwan TW)

The target is the official **繁中版** localization (Taiwan), not a character
conversion of the CN draft.

**Official term anchors** (Traditional; same sources): 御主, 從者, 寶具, 令咒,
魔術, 魔術師, 英靈, 靈基, 靈衣, 聖杯, 聖晶石, 概念禮裝, 特異點, 異聞帶,
迦勒底, 冠位指定, 嘮嘮叨叨, 人理修復, 靈子轉移, 空想樹, 隱匿者.
TW-specific spellings from `traditional_glossary_overrides.tsv` win over the CN
reference form whenever present.

**Official name forms** (reviewed TW overrides, middle-dot style):
瑪修·基利艾拉特, 阿爾托莉亞·潘德拉剛, 達·文西, 沖田·J·總司, 奧伯隆,
伊絲塔, 斯卡薩哈, 庫·夫林, 梵谷, 瑪莉·安東尼. Use 們 for plurals. Never use
mainland forms (玛修·基列莱特, 阿尔托莉雅·潘德拉贡, 达·芬奇); `check` warns
`cn-name-form-in-tw`.

**Script**: Traditional Chinese only; a Simplified character is an error
(`simplified-chars-in-tw`).

**Never mainland terms.** The 2019 TW build was flooded with 中國用語 (寶具值 for
NP, 消耗 for COST, 行動 for card selection) and players rejected it — keep TW
platform wording and 繁中 register. Community slang (狗糧/農具-style nicknames)
is not official wording.

Same-content official text wins when it exists: Atlas `nice/TW/event/<id>` may be
404 for some events; when available, compare TW war scripts and record the
provenance. Never overwrite JP columns. References for the TW-only requirement:
[GameApps](https://www.gameapps.hk/news/35642/Fate-Grand-Order/),
[4Gamers](https://www.4gamers.com.tw/news/detail/40528/fgo-traditional-chinese-version-190926-update),
[esportstw](https://esportstw.com/news/52705/),
[udn](https://game.udn.com/game/story/10453/4557325).

## Completion

`apply` records `ai_draft` per merged entry. Report batch numbers,
`applied_rows`, warnings, pending rows, and open `entry_id` values; do not paste
dialogue into chat.
