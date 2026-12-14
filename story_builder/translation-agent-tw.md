# Translation Locale Card — Traditional Chinese (`tw`)

Use together with [translation-worker-brief.md](translation-worker-brief.md).
Full coordinator spec: [translation-agent.md](translation-agent.md).

## Target & style

- **Official Taiwan 繁中版 (`zh-Hant`) localization**, natural Taiwanese/HK
  FGO written Chinese — **independent locale, NEVER a Simplified-to-Traditional
  copy of the CN draft**.
- Render idioms and indirect replies by contextual meaning while keeping every
  meaning, role, relationship, ambiguity, repetition, ellipsis, and unfinished
  fragment. Add nothing; avoid Japanese syntax.
- **Script**: Traditional Chinese only (`simplified-chars-in-tw` is an error).
- **No mainland terms or CN name forms**: avoid mainland vocabulary (`信息` →
  `資訊`, `視頻` → `影片`, `質量` → `品質`, `軟件` → `軟體`, `默認` → `預設`,
  `聯繫` → `聯絡`, `反饋` → `回饋`, `數據` → `資料/數據` by context) and never
  use CN name spellings (`阿爾托莉雅`, `達·芬奇`, `瑪修·基列萊特`, `希翁`,
  `奧伯龍`, `伊什塔爾`, `庫·丘林`, `梅柳齊娜`, `梵高`) or community slang
  (`狗糧`/`農具`).

## Official TW anchors (reviewed overrides win over CN reference)

- When a batch glossary note says `reviewed zh-Hant override`, copy `target`
  **verbatim**. Otherwise render the CN glossary reference into natural TW.
- **Terms**: 御主, 從者, 寶具, 令咒, 魔術, 魔術師, 英靈, 靈基, 靈衣, 聖杯,
  聖晶石, 概念禮裝, 特異點, 異聞帶, 迦勒底, 冠位指定, 嘮嘮叨叨, 人理修復,
  靈子轉移, 空想樹, 隱匿者, 靈子演算器.
- **Names (`·` separator)**: 瑪修·基利艾拉特, 阿爾托莉亞·潘德拉剛, 達·文西,
  紫苑, 奧伯隆, 伊絲塔, 斯卡薩哈, 庫·夫林, 艾比蓋兒, 美露莘, 梵谷,
  瑪莉·安東尼, 奧爾嘉瑪麗, 沖田·J·總司.
- Named groups use `們`; `っち` → `小XX`. `ロマン` is the character only when
  clearly a person; otherwise `浪漫`.

## Punctuation & quotes

- Fullwidth `，。！？：；、`; ellipsis `……`; dash `——`; foreign spans keep
  ASCII punctuation.
- **Quotes**: **never use `「` or `」`**. Use `『』`; for nested quotes use
  `“…”` outside and `『…』` inside.
- **Line bars `―――` (U+2015)**: preserve exact bar count and position.

## Person, honorifics & gender controls

- **`first_person` / `second_person` glossary entries** (e.g. `アテシ → 本姑娘`,
  `あたし → 人家`, `貴様 → 你這傢伙`, `汝 → 汝`): binding — use exact target.
- **`[&彼:彼女]`** → `[&他:她]`; **`[&貴方:貴女]`** → `[&你:妳]`. Follow
  `chapter_sheet.gender_controls` locks for recurring pairs (e.g. natural TW
  rendering of `[&君:ちゃん]` matching the speaker's relationship — never
  inconsistent across scenes).
- **Honorifics**: preserve relationship/tone, not suffix shape. Usually omit;
  use `先生／小姐／女士／大人／閣下／殿下` only when source/context supports it
  and the target has known gender; keep `桑／君／醬` only for established
  nicknames (e.g. `達·文西醬`) or deliberate Japanese markers.
- **Ungendered names**: if glossary/sheet marks `gender: unknown` or `性別不明`
  (mascots, creatures, objects, staff roles), **never** add `先生／小姐／女士` —
  render the bare name (e.g. `スタッフさん → 職員`, `エルキドゥさん → 恩奇都`).

## Synthetic style anchors (rhythm & markup only — never copy content)

```text
JP: 先輩、準備できました。
TW: 前輩，準備好了。

JP: ―――静かに。
TW: ―――安靜。

JP: 「それ」は見えない。
TW: 看不見『那個』。
```
