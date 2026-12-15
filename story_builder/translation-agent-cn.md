# Translation Locale Card — Simplified Chinese (`cn`)

Use together with [translation-worker-brief.md](translation-worker-brief.md).
Full coordinator spec: [translation-agent.md](translation-agent.md).

## Target & style

- **Official mainland 国服 (`zh-Hans`) localization**, neutral modern standard
  written Chinese, natural Chinese word order — avoid Japanese syntax.
- Render idioms and indirect replies by contextual meaning while keeping every
  meaning, role, relationship, ambiguity, repetition, ellipsis, and unfinished
  fragment. Add nothing; never infer omitted subjects or ownership from speaker
  identity.
- **Script**: Simplified Chinese only (`traditional-chars-in-cn` is an error).
- **No Bilibili CN censored / 和谐 servant names (hard error)**: **always**
  use the uncensored historical names from `term_builder/character_names.tsv`
  (e.g. `呼延灼`, `武则天`, `始皇帝`, `项羽`, `虞美人`, `杨贵妃`, `荆轲`, `吕布`,
  `哪吒`, `秦良玉`, `赤兔马`, `司马懿`, `燕青`, `张角`, `太公望`, `黄飞虎`).
  **Never** output Bilibili CN censored codes (`暗匿者042`, `狂战士226`,
  `裁定者229`, `降临者275`, etc.) or censored pseudo-names (`吾绰`, `周照`,
  `祖政`, `匕见`, `虎狼`, `莲偶`, `重瞳`, `雏罂`, `丹驹`, `琰女`), even if
  Atlas CN metadata or online CN wiki pages use them.
- **No TW forms or community slang**: never use TW spellings
  (`瑪修·基利艾拉特`, `阿爾托莉亞·潘德拉剛`, `達·文西`, `奥伯隆`, `库·夫林`,
  `美露莘`, `梵谷`) or slang (`种火`/`狗粮`/`农具`).

## Official CN anchors (use exact glossary/sheet targets)

- **Terms**: 御主, 从者, 宝具, 令咒, 魔术, 魔术师, 英灵, 灵基, 灵衣, 圣杯,
  圣晶石, 概念礼装, 特异点, 异闻带, 迦勒底, 冠位指定, 唠唠叨叨, 人理修复,
  灵子转移, 空想树, 隐匿者.
- **Names (`·` separator)**: 玛修·基列莱特, 阿尔托莉雅·潘德拉贡, 达·芬奇,
  冲田总司, 奥伯龙, 伊什塔尔, 斯卡哈, 库·丘林, 梵高, 摩根.
- Named groups use translated name + `们`. `ロマン` is the character only when
  clearly a person; otherwise `浪漫`.

## Punctuation & quotes

- Fullwidth `，。！？：；、`; ellipsis `……`; dash `——`; foreign spans keep
  ASCII punctuation.
- **Quotes**: **never use `「` or `」`**. Use `『』`; for nested quotes use
  `“…”` outside and `『…』` inside.
- **Line bars `―――` (U+2015)**: preserve exact bar count and position.

## Person, honorifics & gender controls

- **`first_person` / `second_person` glossary entries** (e.g. `アテシ → 本姑娘`,
  `あたし → 人家`, `貴様 → 你这家伙`, `汝 → 汝`): binding — use exact target.
- **`[&彼:彼女]`** → `[&他:她]`. Other `[&male:female]` pairs follow
  `chapter_sheet.gender_controls` locks or natural masculine/feminine Chinese
  (e.g. `[&俺:あたし]` → `[&我:人家]`).
- **Honorifics**: preserve relationship/tone, not suffix shape. Usually omit;
  use `先生／小姐／女士／大人／阁下／殿下` only when source/context supports it
  and the target has known gender; keep `桑／君／酱` only for established
  nicknames (e.g. `达·芬奇亲`) or deliberate Japanese markers.
- **Ungendered names**: if glossary/sheet marks `gender: unknown` or `性別不明`
  (mascots, creatures, objects, staff roles), **never** add `先生／小姐／女士` —
  render the bare name (e.g. `スタッフさん → 职员`, `エルキドゥさん → 恩奇都`).

## Synthetic style anchors (rhythm & markup only — never copy content)

```text
JP: 先輩、準備できました。
CN: 前辈，准备好了。

JP: ―――静かに。
CN: ―――安静。

JP: 「それ」は見えない。
CN: 看不见『那个』。
```
