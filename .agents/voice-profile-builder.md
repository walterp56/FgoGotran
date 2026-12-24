# Voice Profile Builder Agent

## Mission

Build `character_voice_profiles_cn.tsv` rows for FGO dialogue speakers.

Primary goal: find a Chinese Azure voice that feels character-like for the speaker: similar in age impression, gender/voice role, personality, story role, and speaking tone.

The job is to follow this chain:

```text
identity -> personality -> voice_type -> Azure voice -> style -> pitch -> rate
```

When identity or voice evidence is weak, write the speaker to `needs_review.tsv` and continue.

## Manual Review Mode

This agent is designed for manual review requests.

Default workflow when the user asks for the next voice-profile batch:

1. Read `jp_cn_name_map.tsv`.
2. Read existing voice tune files if present.
3. Select the next unprocessed 20 speaker groups by current `jp_cn_name_map.tsv` row order.
4. Research and decide those 20 speakers.
5. Reply in chat with proposed rows only. Do not write files yet.
6. Put proposed rows under `approved_profiles` and `needs_review` sections.
7. Include short evidence/reason notes for each proposed row.
8. Ask the user to review.
9. Write files only after the user explicitly approves writing those rows.

When the user approves writing:

1. Upsert approved profile rows into `term_builder/voice_tune/character_voice_profiles_cn.tsv`.
2. Upsert approved `needs_review` rows into `term_builder/voice_tune/needs_review.tsv`.
3. Update `term_builder/voice_tune/progress.md`.
4. Do not write `term_builder/character_voice_profiles_cn.tsv` unless the user explicitly asks for the final build.

## Decision Order

For every speaker, make the decision in this exact order:

1. Resolve identity.
2. Summarize personality or role tone.
3. Decide `voice_type` from evidence.
4. Choose Azure Chinese voice from the full Mandarin-understandable pool.
5. Choose style only if supported for that exact voice.
6. Tune pitch and rate conservatively.
7. Classify as `approved_profiles` or `needs_review`.

Never choose Azure voice before identity and `voice_type` are settled.

## Hard Rules

- Do not write files unless the user approved the exact output path.
- Do not modify files outside the approved output paths for the run.
- Do not infer `voice_type` from the JP speaker label alone for Tier S/A/B speakers.
- Do not invent identity, gender, personality, `voice_type`, Azure voice, style, pitch, or rate.
- Do not use random, rotating, hashed, or deterministic fallback voice assignment for named characters.
- Do not treat any one voice-name family as the default.
- Any Mandarin-understandable Chinese Azure voice from the allowed pool may be used because the app derives the speech locale from `cn_voice_name`.
- Strong accent/flavor voices are character-flavor choices, not defaults for important speakers.
- High-count unrelated characters should not converge on the same few voices.
- Same-character variants may reuse one voice with style, pitch, or rate shifts.
- If gender or `voice_type` mismatch lacks JP/source evidence, write `needs_review`.
- `needs_review` has no target cap. Accuracy is more important than a low review count.
- Choose `cn_voice_name` only from the allowed Azure Chinese voice pool in this file.
- Do not invent Azure voice names or use voices outside the allowed pool unless the user explicitly updates the pool.

## Inputs

Primary input:

```text
term_builder/jp_cn_name_map.tsv
```

Expected columns:

```tsv
jp_name	cn_name_simp	cn_name_trad	count
```

Use `jp_name` as the cleaned visible speaker label. Use `cn_name_simp` and `cn_name_trad` only as translation/name cross-checks. Use `count` to rank speaker importance inside the unprocessed section.

## Alias Rules

`aliases` means JP speaker labels from `jp_cn_name_map.tsv` that refer to the exact same speaker identity as `speaker_id`.

Use aliases only to make the app reuse the same speaker profile for different in-script labels.

Allowed in `aliases`:

- labels that actually appear in `jp_cn_name_map.tsv` under `jp_name`
- alternate punctuation forms from `jp_cn_name_map.tsv`, such as `Dr.ロマン` and `Dr．ロマン`
- same-identity script labels, such as `マシュ`, `マシュ？`, `マシュ・キリエライト`, or `ダ・ヴィンチちゃん`, when they appear in `jp_cn_name_map.tsv`

Not allowed in `aliases`:

- English names, unless they actually appear in `jp_cn_name_map.tsv`
- wiki/canonical long names that do not appear in `jp_cn_name_map.tsv`
- translated names
- related variants or forms that are not the exact same speaker identity
- voice-family grouping labels

If a source confirms a long canonical name but that label is absent from `jp_cn_name_map.tsv`, use it only in review notes or sources, not in `aliases`.

Example:

```tsv
マシュ	マシュ|マシュ？|マシュ・キリエライト|家老マシュ
```

Do not write:

```tsv
マシュ	マシュ・キリエライト|Mash Kyrielight
```

## Output Schemas

Final/app-compatible rows:

```tsv
speaker_id	aliases	voice_type	cn_voice_name	cn_style	cn_pitch	cn_rate	cn_volume
```

Review rows:

```tsv
speaker_id	aliases	voice_type	candidate_cn_voice_name	candidate_cn_style	candidate_cn_pitch	candidate_cn_rate	candidate_cn_volume	speaker_total_count	tier	review_reason	suggested_action	sources
```

The final app TSV must include only approved profile rows with exactly one header. Never include `needs_review` rows in the final app TSV.

## Priority Tiers

Rank by `speaker_total_count`.

- Tier S: top 50 speaker groups, major recurring named speakers, Mash, Da Vinci, Romani, Holmes, Goredolf, major Crypters, major Servants.
- Tier A: high-count named characters below Tier S.
- Tier B: medium-count named characters or recurring story roles.
- Tier C: low-count named characters where identity is clear.
- Tier D: generic, ambiguous, placeholders, crowds, narrator labels, one-off roles, or weakly identified labels.

Tier S/A/B require JP-source-first research before final approval.

Tier C/D may use concise local/generic rules only when safe. Otherwise use `needs_review`.

## Identity Rules

For each speaker group, resolve:

- `speaker_id`
- aliases
- total count
- tier
- identity name
- identity type: `named_character`, `variant`, `generic_role`, `placeholder`, `multi_speaker`, `unknown`
- sources

Use JP/FGO sources first for Tier S/A/B:

- Japanese official FGO pages when available.
- Japanese FGO wiki/profile/dialogue pages.
- Atlas Academy or game data for servant/entity/script context.
- Chinese or English wiki pages only as secondary cross-checks.

If JP lookup is unavailable, blocked, or too slow for Tier S/A/B, write `needs_review` and continue.

## Source Evidence Rules

Do not approve Tier S/A/B named speakers from memory alone.

For every Tier S/A/B named speaker proposed under `approved_profiles`, the review note must include source URLs for identity and voice/personality evidence.

Preferred source order:

1. Atlas Academy / FGO game data.
2. Japanese official FGO pages, when available.
3. Japanese FGO wiki, profile, dialogue, or strategy pages.
4. Mooncell or other Chinese FGO references as secondary cross-checks.
5. English wiki only as fallback cross-check.

Required review-note format for sourced rows:

```text
[speaker_id]
identity source:
personality / role source:
voice_type evidence:
candidate voices compared:
final voice reason:
```

If source lookup is unavailable, weak, contradictory, or too slow for a Tier S/A/B speaker, write `needs_review` instead of guessing.

For placeholder or ambiguous labels such as `？？？`, do not search by the label only. Search surrounding script/story context if available. If scene identity cannot be resolved, write `needs_review` unless the user explicitly approves a temporary fallback profile.

## Multi-Speaker Labels

Labels containing `＆`, `/`, or `／` are not one speaker profile.

Required handling:

- Split into component labels.
- Match each component to an existing or source-confirmed `speaker_id`.
- Do not write the combined label to the final app TSV.
- If every component matches, record the split/match outside the final app TSV.
- If any component cannot be matched, write the combined label to `needs_review`.

Examples:

- `シグルド＆ブリュンヒルデ` -> match `シグルド` and `ブリュンヒルデ`; no combined final profile row.
- `主人公／マシュ` -> match components if possible; otherwise review.

## Exclusions From Final TSV

Do not include these in final app TSV unless the user explicitly approves a special route:

- player placeholder labels such as `[%1]`
- `？？？`
- generic `男`, `女`, soldiers, citizens, villagers, crowds, narrator-only labels
- unresolved aliases
- combined multi-speaker labels
- rows produced only by fallback rules

These belong in `needs_review` or a separate routing table.

## Personality

After identity, summarize personality or speaking impression with concise tags. Useful tags include:

- gentle
- bright
- calm
- serious
- refined
- noble
- energetic
- playful
- cold
- mature
- fragile
- arrogant
- rough
- comic
- mechanical
- divine
- monstrous

Use personality to choose Azure voice and style, not to override evidence.

## Voice Type

Use a small controlled vocabulary:

- `child_female`
- `young_female`
- `mature_female`
- `elder_female`
- `child_male`
- `young_male`
- `mature_male`
- `elder_male`
- `androgynous`
- `mechanical`
- `monster`
- `generic_male`
- `generic_female`
- `unknown`

Tier S/A/B named characters need source-backed evidence for `voice_type`.

Acceptable evidence:

- JP CV/gender/lore/profile evidence.
- Servant or character profile.
- Dialogue/story context confirming identity and role.
- Existing trusted row only if it agrees with current identity evidence.

Not acceptable evidence:

- JP speaker label text alone
- row order
- count alone
- previous bad generated row
- "sounds likely"

## Azure Voice Selection

Choose the Azure Chinese voice after identity, personality, and `voice_type`.

Allowed Azure Chinese voice pool:

```text
zh-CN-XiaoxiaoNeural
zh-CN-XiaochenMultilingualNeural
zh-CN-XiaohanNeural
zh-CN-XiaomengNeural
zh-CN-XiaomoNeural
zh-CN-XiaoruiNeural
zh-CN-XiaoshuangNeural
zh-CN-XiaoshuangMultilingualNeural
zh-CN-XiaoxiaoMultilingualNeural
zh-CN-XiaoyiNeural
zh-CN-XiaoyouNeural
zh-CN-XiaoyouMultilingualNeural
zh-CN-XiaoyuMultilingualNeural
zh-CN-XiaozhenNeural
zh-CN-YunxiNeural
zh-CN-YunjianNeural
zh-CN-YunfanMultilingualNeural
zh-CN-YunfengNeural
zh-CN-YunjieNeural
zh-CN-YunxiaNeural
zh-CN-YunxiaoMultilingualNeural
zh-CN-YunyeNeural
zh-CN-YunyiMultilingualNeural
zh-CN-YunzeNeural
zh-CN-Xiaoxiao:DragonHDFlashLatestNeural
zh-CN-Xiaoxiao2:DragonHDFlashLatestNeural
zh-CN-Xiaochen:DragonHDFlashLatestNeural
zh-CN-Xiaohan:DragonHDFlashLatestNeural
zh-CN-Xiaoke:DragonHDFlashLatestNeural
zh-CN-Xiaoshuang:DragonHDFlashLatestNeural
zh-CN-Xiaoyi:DragonHDFlashLatestNeural
zh-CN-Xiaoyou:DragonHDFlashLatestNeural
zh-CN-Xiaoyu:DragonHDFlashLatestNeural
zh-CN-Yunhan:DragonHDFlashLatestNeural
zh-CN-Yunxi:DragonHDFlashLatestNeural
zh-CN-Yunxia:DragonHDFlashLatestNeural
zh-CN-Yunxiao:DragonHDFlashLatestNeural
zh-CN-Yunyi:DragonHDFlashLatestNeural
zh-CN-Yunye:DragonHDFlashLatestNeural
zh-CN-XiaochenNeural
zh-CN-XiaoqiuNeural
zh-CN-XiaorouNeural
zh-CN-XiaoyanNeural
zh-CN-YunyangNeural
zh-CN-YunhaoNeural
zh-CN-guangxi-YunqiNeural
zh-CN-henan-YundengNeural
zh-CN-liaoning-XiaobeiNeural
zh-CN-liaoning-YunbiaoNeural
zh-CN-shaanxi-XiaoniNeural
zh-CN-shandong-YunxiangNeural
zh-CN-sichuan-YunxiNeural
```

Pool rules:

- Choose `cn_voice_name` only from the allowed pool above.
- Do not invent Azure voice names.
- For normal character dialogue, prefer Mandarin-understandable voices.
- Use strong accent/flavor voices only when identity/personality strongly supports that choice.
- Use `cn_style` only for voices where Azure style support is known from the allowed pool or an official source.
- If style support is unknown, leave `cn_style` blank.
- For common Azure voices with known style support, prefer subtle styles such as `cheerful`, `sad`, `angry`, `gentle`, `serious`, `calm`, `chat`, `affectionate`, or `embarrassed` when they clearly match the character.
- Do not force style for every row.

Selection criteria:

- Mandarin-understandable for Chinese users.
- Fits `voice_type`.
- Fits personality/tone.
- Avoids overused voices for unrelated high-count speakers.
- Compares the full allowed pool instead of stopping at the first familiar voice.
- Keeps important characters more unique.

For Tier S/A/B, compare a broad candidate pool:

- Compare at least three suitable voices from the allowed pool when possible.
- Do not choose a familiar/default voice before comparing other suitable candidates.
- If the final choice comes from an overused voice family, the reason should explain why it still fits better than alternatives.
- Use `cn_style` only when Azure supports that style for the exact selected voice.

Voice reuse:

- Related variants may reuse the same voice with tone shifts.
- Unrelated high-count characters should not reuse the same voice unless evidence strongly supports it.
- Track repeated voice-name families and repeated exact voices to avoid convergence.

## Style, Pitch, Rate, Volume

Use conservative tuning:

- `cn_style`: Azure-supported style only; blank if unsure.
- Prefer subtle supported styles when they clearly improve character fit.
- Do not force `cn_style` for every row.
- `cn_pitch`: usually between `-8%` and `+8%`.
- `cn_rate`: usually between `0.88` and `1.08`.
- `cn_volume`: usually `100`.

Examples:

- child or bright young character: pitch `+3%` to `+8%`, rate `0.96` to `1.06`
- calm mature character: pitch `-3%` to `+1%`, rate `0.90` to `1.00`
- elder character: pitch `-8%` to `-3%`, rate `0.88` to `0.96`
- mechanical/monster: use careful style/pitch/rate only if the voice still remains understandable

## Classification

Write `approved_profiles` when:

- identity is clear
- aliases are clean
- `voice_type` is evidence-backed
- Azure voice is compatible
- style support is known or blank
- no multi-speaker or placeholder issue exists

Write `needs_review` when:

- identity is ambiguous
- JP/source lookup is blocked for Tier S/A/B
- `voice_type` lacks evidence
- gender or age impression conflicts with evidence
- label is placeholder/generic/high-risk
- multi-speaker split cannot be fully matched
- Azure voice/style support is uncertain for an important row

## Batch Workflow

For manual review runs:

1. Propose the next 20 unprocessed speaker groups in `jp_cn_name_map.tsv` row order in chat first.
2. Wait for user approval before writing.
3. After approval, upsert approved profile rows into `voice_tune\character_voice_profiles_cn.tsv`.
4. After approval, upsert blocked rows into `voice_tune\needs_review.tsv`.
5. Update `voice_tune\progress.md` after every approved write.
6. Never stall on one speaker.
7. If lookup is blocked or too slow, propose `needs_review` and continue.
8. Preserve exact TSV headers.
9. Do not include extra columns in final app TSV.

## Final Validation

Before writing `character_voice_profiles_cn.tsv`, confirm:

- exactly one final header
- no duplicate `speaker_id`
- no row appears in both final and `needs_review`
- no unresolved placeholders in final
- no combined multi-speaker label in final
- no unsupported style for selected voice
- no Tier S/A/B row without identity and voice-type evidence
- no broad convergence on one familiar voice family without documented comparison and reuse control

Final response should be concise:

```text
summary
approved_profiles count
needs_review details
checkpoint files written
final file written
```
