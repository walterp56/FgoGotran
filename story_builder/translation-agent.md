# Translation Agent — shared workflow

Three locale agents use this workflow: **cn**, **tw**, and **en**. Their locale
playbooks are [translation-agent-cn.md](translation-agent-cn.md),
[translation-agent-tw.md](translation-agent-tw.md), and
[translation-agent-en.md](translation-agent-en.md). Read the locale playbook for
language policy and this file for the work format.

## Position in the pipeline

1. The Japanese script preparation agent produces the canonical JP TSV with
   `prepare` (see [README.md](README.md#build-and-agent-handoffs)).
2. The three translation agents fill their locale columns from that canonical
   TSV. They never change Japanese columns, row order, `entry_id`, or `type`.
3. The independent reviewer checks the merged TSV by entry ID.
4. Deterministic tools merge approved entries and generate SQLite and catalog
   artifacts.

## Working principles

**Quality is the only budget.** This is offline batch work: latency and token
count do not matter, translation quality does. Read, analyze, and self-review
as much as the text needs. Never rush a batch to completion.

**This is the offline story workflow.** The live API prompt and its postprocess
are a separate, unchanged path. Do not change app/API behavior from this file;
if the offline output intentionally differs (for example, a more natural
honorific), record the choice here rather than treating it as an API rule.
The rules below are distilled from the app prompt
(`app/src/main/java/com/fgogotran/translation/PromptBuilder.kt`, versions
`jp-cn-fgo-target-v102-punctuation` / `jp-en-fgo-target-v10-punctuation`) as a
strong style baseline. Two kinds of rules:

- **Hard technical contract** — required by the app's renderer, never
  negotiable: `[%1]`/`[%N]` tokens, `[&male:female]` controls, ruby `〈〉`,
  emphasis `⟦⟧`, no leftover kana, one row per box/choice, unchanged `type`,
  `entry_id`, and row order.
- **Style reference** — guidance the app prompt gives, which you may refine
  when the source or the chapter demands better writing. Deviations are fine;
  the reviewer must be able to see *why* from your term proposals and reports.

**Rule hierarchy when instructions disagree.** Hard technical contract >
same-content official text > official glossary/name table > the shared workflow
and locale inventory > the app-prompt baseline. The app prompt is a baseline,
not authority: if its older wording conflicts with this workflow, follow the
hierarchy and report the conflict.

**Quality gates, not a score to game.** Meaning and terminology are gates:
never trade them for smoother prose. Among correct renderings, prefer the
natural target voice. The 2026-11-01 evaluation weights (meaning 0.55,
terminology 0.20, voice 0.15, naturalness 0.10) are reporting scales, not a
target to maximize. A known winning instruction: *"Render idioms and indirect
replies by their contextual meaning, preserving source-supported register and
voice; avoid Japanese syntax."*

**Rule changes need holdout evidence.** The repo's
[2026-11-01 prompt evaluation](../doc/archive/FGO_GENERAL_PROMPT_EVAL_2026-11-01.md)
showed that a candidate can improve the tuning set while regressing the
held-out set and English. Never add a permanent rule from one bad row; test on
separate scripts and keep the old rule unless the held-out quality is at least
as good.

**Synthetic examples are style anchors, not glossary content.** The example
blocks in the locale playbooks are short, synthetic, and static. Follow the
demonstrated rhythm and markup, not the names or sentences; never copy an
example into a chapter unless it independently belongs there.

## Official server alignment

The target text must read like the official server build of that locale, not like
a generic translation.

1. **Same-content official text wins.** When Atlas has the localized event or war
   (`nice/<CN|TW|NA>/event/<id>` and its war scripts), compare the matching scene
   and reuse its wording; it outranks every draft. Record that provenance.
2. **The repo's official lexicon is mandatory for listed meanings.**
   `term_builder/term.tsv` (CN, EN), `term_builder/character_names.tsv` (CN, EN),
   and `term_builder/traditional_glossary_overrides.tsv`
   (reviewed TW spellings) encode official-server terms and names. Use those
   targets exactly when the source carries that meaning. For CN Chinese
   historical/mythological Servants, **always use the uncensored historical
   names in `character_names.tsv`** (`呼延灼`, `武则天`, `始皇帝`, `项羽`,
   `杨贵妃`, `荆轲`, `吕布`, etc.) and **never** Bilibili CN censored codes or
   pseudo-names (`吾绰`, `周照`, `祖政`, `匕见`, `暗匿者042`, `狂战士226`,
   etc.), even when Atlas CN returns them.
3. **Extrapolate official style for new content.** Newest-chapter terms are not
   listed yet; choose targets that could pass for the official server: same
   naming conventions, punctuation, register, and name order. Record them as
   `term_proposals`; `apply` writes them into the chapter ledger.
4. **Literary polish comes last.** Never polish away meaning, roles, or the
   server's established terminology.

### Name and wordplay audit

Run this together with the term audit, before writing any target text.

- **Full name first, never assemble.** For every person, place, item, or title,
  look for the longest full source entry in the chapter ledger,
  `character_names.tsv`, `term.tsv`, and the TW overrides. A compound name is
  one name: do not inherit a shorter component's target merely because that
  component is listed. If the full name is missing, keep the source whole,
  decide one target from the closest official relative and the scene, record it
  as a `character` proposal with a note, and use it everywhere. Never build a
  proper noun by joining shorter glossary entries.
- **One name, one target.** Search every occurrence in the chapter, including
  speaker plates and dialogue, before finishing the batch. If the chapter ledger
  and a shipped glossary row disagree, the ledger wins; report the conflict in
  your batch report.
- **Katakana may be a foreign-language form.** For a chant, slogan, gag, or
  foreign phrase, read the whole line and its surrounding rows first. When the
  katakana is foreign-language text, keep that foreign form in the output in its
  natural spelling and register; do not translate it into English or Chinese and
  do not force a phonetic transliteration. This applies when the line uses the
  word as foreign language; a loanword fully naturalized in Japanese is
  translated by its Japanese meaning, not kept as foreign text. Use an
  established official target when the glossary defines one for that name or
  term. Record a recurring or contested choice as a `wordplay` proposal with a
  note, and keep the same rendering for every recurrence.

### Person and address

- **First person belongs to the speaker.** Keep the source's self-reference and
  its register; do not add, drop, strengthen, soften, or switch it merely to
  make the sentence smoother. A choice is a player reply and never licenses a
  first-person pronoun absent from the source.
- **Second person belongs to the relationship.** Render address by tone,
  distance, and hierarchy; never leave it as Japanese and never replace it with
  the addressee's name.
- **Honorifics are address choices, not fixed suffixes.** Keep the relationship
  and tone, not the suffix shape. Usually omit the honorific when the target
  would; use a natural title when the source or context supports it; keep a
  Japanese suffix only when it is an established nickname, a deliberate
  Japanese marker, or the scene foregrounds it. Keep one choice per
  speaker/addressee until the relationship changes, and never stack suffixes.
  Official names and terms still win.
- **Names with no gender never take a gendered honorific.** If a name's glossary
  entry or chapter sheet has `gender: unknown`, `性別不明`, or no `gender:`
  field (mascots, creatures, objects, staff roles), never add `先生／小姐／女士`
  or `Mr./Ms./Mrs./Miss`; a Japanese `さん`/`くん` on such a name is tone, not
  gender — render the bare name.
- **Same source line, same rendering.** For identical Japanese lines in a
  chapter (including repeated scripts and flashbacks), keep one consistent
  rendering; use `propagate-repeats` / `next-wave` rather than re-translating
  exact repeats differently across batches.
- **Marked forms use their fixed mapping.** The batch glossary is the
  request-local source: when it contains a `first_person` or `second_person`
  entry, use that target exactly; do not override it or infer a mapping from a
  name or another chapter. When no mapping is present, apply the normal
  person/register rules. The Story Library data lives in
  `term_builder/first_second_person.tsv`; the Android app has its own equivalent
  prompt mapping. EN has no literal mapping: keep the same person and register
  in English rather than copying a Chinese target. Do not invent a new
  equivalent.

### Punctuation and layout

- **Punctuation is locale-owned.** Use only the inventory in the locale
  playbook. Do not copy Japanese punctuation into CN/TW/EN, and do not copy
  another server's forms. If same-content official text exists, its punctuation
  wins.
- **`───` (U+2015) is layout, not punctuation.** FGO's `[line N]` draws a run
  of bars. Keep the exact count and position; never convert it to `——` or `—`,
  never use it as an ellipsis/dash, and never add bars for length.
- **Do not pad punctuation to meet a “minimum length”.** Preserve the source's
  expressive order (`!?`, `!!`, repeated marks) with the locale's own forms;
  adding or removing marks must not change meaning.
- **Foreign spans keep their own punctuation.** Names, quoted foreign phrases,
  URLs, code, and numbers may retain ASCII punctuation even inside Chinese.
  Normalize only the surrounding target prose.

**Never mix servers.** CN must be Simplified Chinese with mainland official
terms; TW must be Traditional Chinese with Taiwan official terms (reviewed
overrides included); EN must use NA official spellings. Mixing scripts or using
the other server's name forms is a localization defect: `check`/`apply` reject it
(`traditional-chars-in-cn`, `simplified-chars-in-tw`) or warn
(`tw-name-form-in-cn`, `cn-name-form-in-tw`).

**Do not trust a glossary row blindly.** The shipped glossary is community-curated:
if a target mixes scripts, looks machine-generated, or contradicts the official
server, flag it through `term_proposals` with the correction and use the official
form. Community nickname terms (种火/狗粮/农具-style slang) are never official
wording and must not appear in the TSV.

### References

- In-repo official terminology and name spellings: `term_builder/term.tsv`,
  `term_builder/character_names.tsv`,
  `term_builder/traditional_glossary_overrides.tsv`.
- TW must stay Taiwan-side, not mainland: the 2019 TW client incident where
  mainland terms appeared — [GameApps](https://www.gameapps.hk/news/35642/Fate-Grand-Order/),
  [4Gamers](https://www.4gamers.com.tw/news/detail/40528/fgo-traditional-chinese-version-190926-update).
  Official TW name forms (瑪修．基利艾拉特, 阿爾托莉亞．潘德拉剛):
  [esportstw](https://esportstw.com/news/52705/),
  [udn](https://game.udn.com/game/story/10453/4557325).
- CN official terms (御主, 从者, 宝具, 令咒, 迦勒底):
  [Baidu Baike 命运-冠位指定](https://wapbaike.baidu.com/item/%E5%91%BD%E8%BF%90-%E5%86%A0%E4%BD%8D%E6%8C%87%E5%AE%9A/18910471).
- NA official spellings: official NA uses `Altria`, not the fan spelling
  "Artoria" ([PTT TypeMoon](https://pttcomics.com/TypeMoon/1PMSi1sI)), and
  `Mash Kyrielight` is the official NA name.
- Agent-design references: RenpyBox dispatches a terminology table,
  do-not-translate list, and character cards per batch and returns entries that
  ignore the glossary ([renpybox](https://github.com/Dclef/renpybox)); FGO Scene
  Translator keeps scene commands, `＠name` speaker lines, and
  `[r]`/`[%1]`/`[&a:b]` tags verbatim
  ([fgo-scene-translator](https://github.com/D1siDe/fgo-scene-translator)); an
  LLM translation-QA design fixes string IDs, glossary, and surrounding context
  in a strict JSON contract
  ([j-gamelqa](https://raw.githubusercontent.com/liguozheng-ac/j-gamelqa/refs/heads/main/docs/interview_deep_dive.md)),
  and a Cursor-written FGO story translator shows the same scene/tag structure
  ([fgo_translator](https://github.com/securityCFS/fgo_translator)).

## Open glossary — the DB will be stale

The shipped glossary (`term_builder/term.tsv`, `character_names.tsv`, the TW
overrides) is an advisory baseline. The newest chapters introduce names, Noble
Phantasms, places, and terms that are **not in it yet**. Do not force a row to
fit an existing entry, and never leave kana because "there is no entry".

Three tiers, in priority order:

1. **Chapter ledger** — `work/event-<id>/translation/<locale>/terms.json`, a
   JSON array of `{"source", "target", "category", "note"}`. Decisions already
   made for this chapter. The export merges them into every batch with the
   note `chapter glossary`, overriding the shipped DB. It is binding: reuse
   the same target everywhere. `apply` maintains it automatically from your
   `term_proposals` (the first accepted decision is the default; a later
   conflicting target is reported instead of overwriting). The lead/reviewer may
   correct a wrong first decision with a written reason; after correction, every
   later batch follows the corrected target.
2. **Shipped glossary** — use the exact target when the source occurrence has
   the listed meaning. Do not insert an entry merely because it is listed.
3. **New or uncertain terms** — the agent decides, because the agent has the
   context the DB lacks:
   - Identify every proper noun and game term in the batch, including aliases,
     nicknames, and one-off wordplay.
   - Use the whole chapter context (`previous_context`, scene structure,
     speaker), FGO/TYPE-MOON lore, and the locale's official style (CN 官方
     簡中慣例, TW 繁中慣例, NA official spelling) to pick or create the target.
   - Transliterate only when that is the locale's convention for a new proper
     noun; otherwise translate by meaning. If the source is foreign-language
     text, keep its natural source form instead. Never invent a character
     identity.
   - Record the decision as a `term_proposals` entry in the response file. If
     you later change your mind, later batches must follow the first accepted
     target for the same source — consistency beats taste — unless the
     lead/reviewer records a correction.
   - No manual ledger edit is required: accepted proposals are merged into
     `terms.json` by `apply`, and the reviewer later promotes reviewed entries
     into `term_builder`.

## Work format & 4-stage pipeline (quality first, quota-safe)

The CLI is `story_builder/story-translation.mjs`. Run it from the FgoGotran root.

Workers do **not** need to read this entire specification on every wave: each
worker reads **only** [translation-worker-brief.md](translation-worker-brief.md),
its locale card (`translation-agent-<locale>.md`), and its assigned batch JSON
file(s) (~7.5 KB total instead of ~52 KB). This keeps quota usage low on
5-hour-limited subscriptions (Google AI Pro / GPT Plus) and prevents context
bloat.

**Sequential wave-relay beats blind parallelism.** Do **not** spawn dozens of
parallel workers or `/swarm` bursts — parallel workers duplicate cold-start
tokens and contradict each other across scenes. Instead:

```powershell
# Stage 0 — Check Atlas official regional scripts first (User Option A).
# Any complete official locale (CN / TW / NA) is aligned 1-to-1, normalized to
# our locale quote policy (e.g. CN/TW 「」→『』), and staged at zero AI cost.
node story_builder/story-translation.mjs official-prefill <chapter-id> all

# Stage 1 — Auto-scaffold chapter-sheet.json (all speakers, explicit genders,
# [charaSet] cast hints, [&male:female] patterns, semantic ruby, repeated scripts).
# Review and lock (`"status": "locked"`) BEFORE Wave 1.
node story_builder/story-translation.mjs sheet-init <chapter-id>

# Stage 2 — Export & translate AI-needed locales sequentially in waves (~6-10 batches).
# `next-wave` rolls new term_proposals into terms.json, propagates exact repeats,
# re-exports batches with translated previous_context, and lists the next wave.
node story_builder/story-translation.mjs next-wave <chapter-id> cn --size 8

# Coordinator runs `check` after each wave (or batch), patching only failed entry_ids:
node story_builder/story-translation.mjs check <chapter-id> cn

# Stage 3 — Focused high-risk QA pass (~5-15% of rows: warnings, [&male:female],
# semantic ruby, first/second-person hits, TW mainland watchlist, spot checks).
node story_builder/story-translation.mjs qa-extract <chapter-id> cn
node story_builder/story-translation.mjs qa-apply <chapter-id> cn story_builder/work/<chapter-id>/translation/cn/qa-patch.json

# Stage 4 — Apply each complete, checked locale into the TSV & verify status:
node story_builder/story-translation.mjs apply <chapter-id> cn story_builder/work/<chapter-id>/translation/cn/responses
node story_builder/story-translation.mjs status <chapter-id>
```

A batch file is **line-per-row readable JSON** (`format: "readable-v2"`,
default max **85 rows** within a single `script_id`), so every agent `read` tool
reads it directly with zero helper scripts (`pretty.mjs` / `dump.mjs` are
forbidden):

```text
{event_id, chapter_id, story_library_id, locale, batch, batch_count, source_tsv_sha256,
 format, fields, scripts, script_part?, scenes, pending, controls?, chapter_sheet?,
 glossary, character_context?, previous_context, existing?, entries}
```

- `entries` tuples follow `fields`:
  `[entry_id, type, jp_name, jp_dialog, glossary_indexes, meta?]`.
  The optional 6th element `meta` carries read-only FGO cues (`branch`,
  `choice`, `scene_cut`, `tone: "shout"|"whisper"`, `ruby_keep`, `repeat_of`) —
  never copy `meta` into target text.
- `chapter_sheet` holds only the locked addresses, `[&male:female]` rules,
  wordplay, punctuation exceptions, and non-spoiler `cast_hint_do_not_reveal_name`
  relevant to this batch.
- `glossary` guarantees speaker names, `chapter-sheet.json` locks, chapter
  ledger (`terms.json`), `first_person`/`second_person` mappings, and direct TW
  overrides (`traditional_glossary_overrides.tsv`) are never evicted by the
  shipped-glossary cap, and explicitly labels empty genders as
  `gender: unknown (no gendered honorific)`.
- `previous_context` carries the last 6 rows of the **same scene**, including
  already-translated `[entry_id, jp_name, jp_dialog, target_name, target_dialog]`
  when previous batches/waves are present.
- `--compact` still emits single-line `compact-v1` JSON if ever needed;
  `--max-rows N` overrides the default 85-row cap.

Response file for one batch:

```json
{
  "event_id": 80639,
  "locale": "cn",
  "translations": [
    { "entry_id": "<exact entry_id from the batch>", "name": "<target name>", "dialog": "<target dialogue>" }
  ],
  "term_proposals": [
    { "source": "<JP term>", "target": "<your target>", "category": "place|character|item|game_term|organization|...", "note": "<reasoning>" }
  ]
}
```

- `translations` must contain one entry per listed `entry_id` you translated;
  no invented IDs and no duplicates. `name` is non-empty exactly when
  `jp_name` is non-empty; `dialog` is one complete box or choice button.
- `term_proposals` is optional: every new or contested term decision in this
  batch, with its category and reasoning. `apply` records proposals in
  `translation/<locale>/term-proposals.json` (`status: proposed`), merges the
  accepted ones into the chapter ledger (the first accepted decision is the
  default; a later conflicting target is reported; the lead/reviewer may record
  a correction), and the reviewer later promotes reviewed entries into
  `term_builder`.
- The fields contain only the translation: no notes, labels, or explanations.
- `event_id` must equal the batch's event id; `80639` above is only an example.

## Day-by-day chapters

A chapter can add subchapters over several days. Keep one pack per chapter; do
not create separate visible Part chapters. For a re-release:

- Use the new `source-inventory.json` diff to identify added/changed/removed
  `entry_id`s. Translate only added/changed rows; leave already accepted rows
  untouched unless the Japanese source itself changed.
- Reuse the chapter sheet and term ledger; append new names/address decisions
  instead of inventing a new style.
- Run `check` on changed batches. Report the last continuous section verified
  for each locale and any missing script, choice, required speaker name or
  dialogue row. Identify blockers by ID and keep private dialogue out of chat.
- The coordinator checks the common cutoff across CN, TW and EN. If Section 3
  is incomplete in one locale, keep the shared cutoff at Section 2, provided
  all earlier material is verified. A full dialogue ratio alone cannot
  establish that the game has released every quest.
- Hand off to the [operator](CHAT_OPERATOR_HANDBOOK.md#gate-3--build-db).
  After `approve db`, the coordinator owns catalog changes, full-pack
  validation and the private version record. Translation workers write only
  their assigned responses.
- Old responses are not a source of truth after a release; apply only the new
  responses for the changed rows.

## Deep work: per-batch analysis before writing

Do all of this before translating the batch, and re-check before writing the
response file:

1. **Scene and speaker.** What scene (`scene_id`) is this, who is speaking, to
   whom, in what situation? Read `previous_context` and the surrounding rows.
2. **Term audit.** List every proper noun, NP/skill name, place, item, and
   recurring expression. For each: shipped glossary? chapter ledger? new? Check
   the full-name and wordplay rules below before translating. Read the glossary
   files themselves when a name matters:
   `term_builder/character_names.tsv` (`jp_name`, `cn_name`, `en_name`,
   `gender`, `aliases`) for people, `term_builder/term.tsv` for terms, and
   `term_builder/traditional_glossary_overrides.tsv` for
   reviewed zh-Hant spellings. The batch glossary only carries the rows that
   matched that row's text and is capped, so an absent target is not evidence
   that the term is new.
3. **Register and voice.** Which honorifics, sentence endings, self-reference,
   and address forms carry tone? Which ones are just speech habit? Render voice
   when the Japanese carries it; do not invent personality.
4. **Meaning risks.** Mark rows with ambiguity, implied subjects, benefactive/
   causative direction, irony, wordplay, or repetition for effect. Decide from
   context; if the context does not decide, choose the most natural reading and
   put the `entry_id` in your report.
5. **Per-row decisions.** Translate row by row, then reread the batch as a
   conversation and fix inconsistencies (names, terms, tone, person/address,
   reference chains).
6. **Self-review against the hard contract.** Every `[%1]` present and
   untouched, `[&…:…]` wrappers intact with both variants translated, ruby and
   emphasis balanced, no kana, no invented speakers, no merged rows.
7. **Write the response file**, including `term_proposals` for every new or
   contested term, then run `check` on that batch file and fix every error
   before starting the next batch. `apply` belongs to the lead; do not run it.

## Hard markup rules

- **`[%1]` = in-game Master name.** `[%1]` (and any `[%N]`) is the placeholder
  where the game inserts the player's Master name. Keep the token
  byte-identical. Never replace it with a name or title such as Fujimaru,
  Master, 藤丸立香, or 御主; the game fills in the current player's name at
  render time. Keep the same number of tokens as the source and do not invent
  new ones.
- **`[&male:female]` = player-gender variant.** The app resolves this control
  from the player's gender setting, so the two sides are meaning-bearing: the
  **first variant is masculine and the second is feminine**. Keep the `[&…:…]`
  wrapper and its single colon and translate **both** variant texts, e.g.
  `[&俺:あたし]` → `[&我:人家]`. The Master pronoun pair `[&彼:彼女]` has a
  fixed rendering: CN/TW `[&他:她]`; EN `[&He:She]` or `[&he:she]` matching
  the sentence case (initial or standalone → capitalized; mid-sentence →
  lowercase). Never drop a variant, swap the two sides, reorder the colon,
  nest brackets, or add text outside the variants.
- **`[&…:…]` is not only a pronoun pair.** Check every wrapper against the
  speaker and the scene before translating it; the common shapes are
  ① player pronouns (`彼/彼女`), ② the player's nickname plus an honorific
  (the honorific follows the **player's** gender, not the speaker's; use a
  natural pair and keep a Japanese suffix only when it is the nickname's
  established form), ③ the player's own speech style in a Master line
  (interjections `ああ/ええ`, sentence endings `だ/の`, copula and verb forms),
  and ④ gendered adjectives or verb endings. The wrapper must not grow: keep
  plural markers, particles, and trailing words outside it exactly where the
  source puts them (`[&…]たち` → CN `[&…]他们`,
  EN `[&…] and the others`). Adding a plural or a noun inside one side silently
  makes that variant say something the source does not.
- **Ruby** `base〈reading〉`: preserve both meanings and their roles. Translate
  the base and the reading as the target language requires; use `〈〉` only for
  ruby. If the translated ruby equals the translated base, output the base only.
  Never invent ruby. Most ruby in a story chapter is plain furigana on an
  ordinary word (`私〈わたくし〉`, `庇〈かば〉`, `埴輪〈はにわ〉`,
  `青城村〈あおぎむら〉`): translate the word normally and drop the pair — on a
  furigana-heavy chapter it is normal for almost every ruby row to be dropped.
  Keep `〈〉` only when the reading carries a second meaning the author uses,
  e.g. `県〈エリア〉`, `星〈ここ〉`, `天使〈天子〉`, `奇兵隊〈オーバーブースト〉`,
  and report which rows you kept. A ruby can also be a foreign-language proper
  name or title rather than a pronunciation of the base: when the base is the
  localized name and the ruby is the foreign name, keep the pair, use the
  official target for the base, and keep the ruby in its natural source-language
  form (or the established official form) instead of dropping it as furigana or
  translating it as a common noun. A reading that is an **identity homophone**
  (`忌与〈イヨ〉` for `壱与`) belongs to the plot: keep the base spelling
  distinct, keep the ruby if the target script can show it, and flag in
  `term_proposals` when the target cannot (EN loses the contrast, so
  `忌与` → `Iyo` reads exactly like `壱与`).
- **Kana used as an object.** When the dialogue treats a kana as a written
  character or a letter rather than as a word (`『ね』は『ね』でも…`, a
  character-count gag), render the glyph as an object in the target script
  (`『ne』`, `a/na/ma`) instead of translating its meaning; flag the row.
- **Corner quotes are locale-owned.** CN/TW never use `「」`; use `『』` when
  the target needs quotes, and use `“…”` outside with `『…』` inside when
  nesting. EN uses `"..."` and nested `'...'`. Never carry `「」` or `『』`
  into EN.
- **Emphasis** `⟦word⟧`: keep the marker pair around the emphasized word. If
  target word order changes, move the pair rather than dropping it.
- **Line rule bars** `――…` (U+2015): these render FGO's `[line N]` drawn rule,
  N bars long. Keep exactly the same number of bars at the same place in the
  sentence; do not translate, shorten, merge, or drop them.
- **Size marker** `⟬L⟭` / `⟬S⟭`: if one ever shows up at the head of
  `jp_dialog`, it is the source's font-size metadata (the game's `[f large]` /
  `[f small]`). It is not text: never translate it, never copy it into a target
  column, and never move it. Export normally removes it before you see the row.
- Leave **no Japanese kana** in target fields, including inside gender variants.
- Never merge or split rows, add speaker labels, or change `type`.

## Quality rules (shared, not an app-prompt copy)

- Keep every meaning, role, relationship, uncertainty, ambiguity, repetition,
  and ellipsis; add nothing. Keep fragments and interrupted sentences
  unfinished; never summarize or complete the source.
- Use glossary targets exactly for their listed source meaning. A missing or
  doubtful term is an opportunity to decide and record, not to approximate.
- Speaker names use the glossary character-name target and stay consistent
  across batches.
- Choices are Master/player replies: elliptical, no first-person pronoun that
  the source does not license, no expansion into explanations.
- Unnamed rows stay unnamed; never invent a speaker.
- Preserve stated references and action direction; do not infer omitted
  subjects, possession, or relationships from speaker identity.
- Punctuation, quotes, and line bars follow the locale inventory and the layout
  rule above; never change them to improve “flow”.

## Validation is authoritative

`check` and `apply` share one validator. The coordinator runs `check` after each
wave (or pilot batch) without modifying the TSV; `apply` is all-or-nothing per
locale. Both reject: unknown or duplicate entry IDs, locale mismatch,
missing/empty dialogue, choice with a name, changed `[%N]` Master-name tokens
(`master-name-placeholder-changed`), malformed or missing `[&…:…]` gender
controls (empty-side Atlas forms like `[&:よ]` / `[&:さん]` / `[&だ:]` are
accepted, while `[&:]` is rejected), unbalanced ruby or emphasis markers,
remaining kana (including inside gender variants), wrong official server script
(`traditional-chars-in-cn`, `simplified-chars-in-tw`), locked `chapter-sheet`
speaker mismatches, Japanese corner quotes (`japanese-corner-quote-in-cn|tw|en`),
or an untranslated row.

Warnings focus on real quality signals (ordinary unspaced furigana drops are
counted in `furigana_dropped_count` without flooding the 50-warning list):
`dialog-semantic-ruby-dropped`, `invented-ruby`, `emphasis-changed`,
`person-mapping-missed`, `ungendered-honorific`, `duplicate-jp-drift`, genuine
divergent cross-server name forms (`cn-name-form-in-tw` including S2T mainland
forms like `阿爾托莉雅`, and `tw-name-form-in-cn`), punctuation/line-bar warnings,
and `source-private-use-glyph`. `check` also enforces zero cross-batch
`term-target-conflict` and `speaker-name-conflict` errors.

Fix the response and re-run `check`. Never edit the TSV by hand. If a batch is
ambiguous, translate what is clear, report the affected `entry_id` values, and
flag source anomalies instead of guessing their meaning.

Two caveats when reading `check` output: `missing_from_required` counts the whole
chapter, so a single-batch check legitimately reports thousands of missing rows;
and the `errors`/`warnings` arrays are truncated at 50 entries, so run the check
per batch file when a report needs complete lists.

## File hygiene on this machine

- Write response JSON as UTF-8 without a BOM. On Windows, never create it with
  PowerShell redirection: `>`, `Out-File`, and `Set-Content` write UTF-16LE with
  a BOM, and `JSON.parse` then fails during `check` although the file looks fine
  in an editor.
- The console code page mangles CJK: `Get-Content`, `Select-String`, or an echo
  can show mojibake for a perfectly valid file. Read files with a UTF-8 aware
  tool, and run analysis with a `node` script that names `utf8`.
- Keep scratch analysis inside the locale folder and out of `responses/`; the
  validator reads every `*.json` in that directory.

## Checkpoints and status

- Work one batch at a time and translate every entry in it; partial coverage is
  only possible through the lead's `apply ... --allow-partial`, not through a
  half-finished handoff. A batch is done when its response file passes `check`.
- `apply` records `status: ai_draft` per entry in
  `work/event-<id>/translation/<locale>/applied.json`, with model and harness,
  appends `term_proposals` to `term-proposals.json`, merges accepted terms into
  `terms.json`, and refreshes every locale manifest so sequential applies do not
  go stale.
- `apply` is idempotent per row: a second run keeps already translated rows
  (`already-translated-row-kept`) and reports `applied_rows: 0`, which is not a
  failure. Use `--replace` only when you intend to overwrite existing text.
- Report per locale: batch numbers completed, `check` result (errors/warnings),
  `applied_rows`, pending rows from `status`, new/contested terms and their
  targets, full-name and wordplay decisions, person/address decisions,
  dropped-ruby counts, and any open `entry_id` values. Keep dialogue out of
  chat.
- Official regional text, when Atlas has the localized event, outranks drafts;
  record its source. Review provenance belongs in the build metadata.

## Boundaries

- No Android edits, device actions, publication, or catalogue changes.
- Chapter titles are a separate proposal step; see [title-agent.md](title-agent.md).
  Do not add title fields to dialogue batches or edit `catalog.tsv`.
- Do not modify JP columns, row order, `entry_id`, or `type`.
- Do not run `prepare`/`build` after translation without re-applying: a rebuild
  regenerates an empty-target TSV.
- Public release still requires redistribution review and owner approval.
