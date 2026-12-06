# FGO Terminology Builder

This folder contains the editable glossary sources and scripts used to build the terminology database downloaded by the Android app.

## Editable TSV Files

Edit these files when adding or correcting translations:

```text
term_builder/character_names.tsv
term_builder/term.tsv
term_builder/first_second_person.tsv
term_builder/character_context_prompts.tsv
term_builder/traditional_glossary_overrides.tsv
```

The editable TSV files use UTF-8. Keep them as UTF-8 text and do not save them as ANSI, Big5, or CP950, or Japanese text may become corrupted.

## `character_names.tsv`

Used for deterministic speaker-name translation. Exact Japanese names and aliases are rendered directly without calling the LLM.

Columns:

```tsv
jp_name	cn_name	en_name	en_components	gender	aliases
FULL_JP_NAME	OFFICIAL_CN_NAME	OFFICIAL_EN_NAME	JP_PART=EN_PART;JP_PART=EN_PART	女性	ALIAS_1,ALIAS_2
```

`gender` accepts `女性`, `男性`, `性別不明`, or an empty value. It is translation
metadata used by the Sakura glossary and is never appended to the displayed name.
`aliases` is optional and comma-separated. `en_name` is the target used for English translations. `en_components` is optional and only needed when English name parts cannot be aligned automatically.

Use explicit `en_components` when a localized full name rewords an ordinary noun.
For example, `ネモ・エンジン` uses `Nemo Engineer`, while its standalone
`エンジン` component keeps `Engine` so ordinary engine references do not become
people. Keep distinct short and formal English labels as separate rows, such as
`エルン` / `Rún` and `エルルーン` / `Ölrún`.

`ゴッホ` uses `Van Gogh`; `ヴァン・ゴッホ` and `ヴァンゴッホ` are aliases.
Keep `クリュティエ`, `クリュティエ＝ヴァン・ゴッホ`, and the historical
`ヴィンセント・ヴァン・ゴッホ` as separate displayed names. Clytie is female;
the historical Vincent is male. Clytie needs an explicit short row because
her full Japanese and Chinese names split into different numbers of parts.
Their explicit `en_components` omit the shared `ヴァン` and `ゴッホ` parts.
The app also prefers stored DB rows over runtime-generated name parts,
so full names cannot overwrite existing `ヴァン` / `von` or `ゴッホ` targets.
The exceptional
short label `イリヤ` stays explicit as `Illya`, rather than becoming an alias
that returns `Illyasviel von Einzbern`. Bazett and Caren use their full-name
rows to generate the existing short labels and female gender.

Keep full character names here. `build_db.py` automatically adds component records for separator-based names, so a full official row can also become searchable through its name parts. Curated TSV rows still win over generated component rows.

Generated character-name parts inherit gender only when they belong to one
unambiguous full-name record with known gender. Shared parts, conflicting or
unknown parents remain blank. Explicit TSV rows keep their supplied metadata,
including an intentionally blank gender. Name targets and aliases are unchanged.

Remove a standalone short-name row only after reviewing that it identifies the
same character as the full name and that rebuilding preserves its Chinese and
English targets, gender, aliases, and Traditional Chinese overrides. Matching
name parts alone do not establish identity: keep separate forms such as
`ロムルス` / `ロムルス＝クィリヌス`, `エミヤ` / `エミヤ・オルタ`, and
`スカサハ` / `スカサハ＝スカディ` as explicit rows.

The reviewed short labels `ホームズ`, `カドック`, `ムニエル`, and `ゴルドルフ`
are generated from their full-name rows. Keep exceptions such as compound short
names (`ダ・ヴィンチ`), special translations (`ゴッホ`), short-name-only aliases
(`オルガマリー`), and ambiguous labels (`ジャック`) explicit. Short-name rows
remain in the generated database for direct name lookup and RAG; reducing the
editable TSV does not itself reduce the runtime index.

## `jp_cn_name_map.tsv`

After running the JP/CN/TW generator, append the English name-box column:

```
python term_builder\py\add_en_name_map.py            # dry-run
python term_builder\py\add_en_name_map.py --write    # write en_name
```

The file header becomes `jp_name cn_name_simp cn_name_trad en_name count`.
The `en_name` column is built from Atlas NA script name boxes (short in-game names
such as Lev, Mash, Dr. Roman), with NA servant names and `character_names.tsv`
`en_name` as fallbacks. Older app versions ignore the extra column.

Optional helper map for visible FGO speaker/name-box labels. It is generated
from Atlas Academy JP/CN/TW script speaker labels, not servant roster names.

Columns:

```tsv
jp_name	cn_name_simp	cn_name_trad	count
JP_NAME_BOX_LABEL	SIMPLIFIED_CN_NAME	TRADITIONAL_CN_NAME	JP_NAME_BOX_COUNT
```

Dry-run and review changes:

```powershell
python term_builder\py\update_jp_cn_name_map.py
```

Write the TSV and its metadata sidecar after reviewing the printed update
summary:

```powershell
python term_builder\py\update_jp_cn_name_map.py --write
```

The updater counts JP name-box labels from Atlas JP scripts, sorts output rows
by that JP count, and aligns CN/TW labels by the same script id plus speaker
occurrence index. If a CN/TW label is missing or ambiguous, it reports that in
the dry-run summary instead of guessing.

The default source discovers script ids from Atlas `nice_war`, downloads static
script text files, and caches Atlas responses under
`term_builder/atlas_cache/jp_cn_name_map`.

For faster API testing, limit the number of discovered scripts:

```powershell
python term_builder\py\update_jp_cn_name_map.py --max-scripts 20
```

Use more or fewer parallel fetch workers depending on your network:

```powershell
python term_builder\py\update_jp_cn_name_map.py --workers 24
```

Force a fresh Atlas download with `--refresh-cache`, or disable cache reads and
writes with `--no-cache`.

The visible TSV intentionally stays four columns. `count` is the JP name-box
count used to keep high-impact voice-review rows near the top.

## `term.tsv`

Used for terminology RAG and exact term matches in dialogue or choice text.

Columns:

```tsv
jp_term	cn_term	en_term	en_components	category	aliases
JP_TERM	CN_TERM	OFFICIAL_EN_TERM	JP_PART=EN_PART;JP_PART=EN_PART	place	ALIAS_1,ALIAS_2
```

`category` examples:

```text
place
game_term
class
item
organization
```

`build_db.py` can also add component records for separator-based terms when the Japanese and Chinese text split into the same number of parts. Curated TSV rows still win over generated component rows.

## `first_second_person.tsv`

Request-local first- and second-person mappings for the Story Library dialogue
agent. This is not a CDN translation asset and is not loaded into the app's
glossary database. `story_builder/story-translation.mjs` reads it during
`export`; only mappings whose source form appears in a row are added to that
batch's `glossary`. The agent never receives the whole table.

Columns:

```tsv
policy_id	kind	source_forms	cn_target	tw_target	en_mode	detection	note
first_person.ateshi	first_person	アテシ	本姑娘	本姑娘	policy	substring	stylized first person
```

- `kind`: `first_person` or `second_person`.
- `source_forms`: pipe-separated Japanese forms.
- `en_mode`: `policy` means English keeps person/register instead of copying the
  Chinese target; `literal` is reserved for a fixed English form.
- `detection`: `substring`, `standalone_first_person`, or
  `standalone_second_person`.
- Empty targets, duplicate source forms, and bare `?` placeholders are invalid.

The Android app still carries the equivalent mapping in
`SpecialFirstPersonPronouns.kt` and `SpecialSecondPersonPronouns.kt`. Story
Library currently uses this TSV directly; the app and Story Library are not yet
generated from one shared file.

## `character_context_prompts.tsv`

Optional reviewed character-voice and speech-tic instructions for the general
translation model. This is prompt data, not a glossary or a story pack. Keep it
small and review every row: an edit can change translation style and cache
identity.

Columns:

```tsv
speaker_id	aliases	base_general	base_english	source_pattern	conditional_general	conditional_english	prompt_sakura
SPEAKER_ID	ALIAS_1|ALIAS_2	BASE_CN_PROMPT	BASE_EN_PROMPT	JP_REGEX	CONDITIONAL_CN_PROMPT	CONDITIONAL_EN_PROMPT	SAKURA_CN_PROMPT
```

`aliases` is `|`-separated. `source_pattern` and both conditional prompts must
be either all blank or all supplied. Keep `source_pattern` at 160 characters or
fewer. `base_general`, `base_english`, and `prompt_sakura` are required.

## `traditional_glossary_overrides.tsv`

The existing glossary DB remains shared. General-model Traditional Chinese requests
can select a reviewed character name or term from
`term_builder/traditional_glossary_overrides.tsv` instead of relying on character
conversion alone. Its only columns are `jp_source`, `cn_reference`, and `zh_hant`.
The original Chinese reference must still match the current glossary. This covers
character names and glossary terms, including places, organizations, skills, and
Noble Phantasms; no `kind` column is needed. Add only differences that the
existing character conversion cannot reliably express, rather than copying every
glossary entry. Reviewed names use the app's middle-dot separator style. Matched
exception targets retain their reviewed spelling in RAG and exact-term lookups;
other entries continue to use the existing character conversion. Aliases use the
existing glossary; local player names and Sakura requests bypass the exception
selector.

## Traditional Chinese character and term exceptions

Run the read-only audit from the repo root:

```powershell
python -B term_builder/py/check_traditional_glossary.py --check
```

It reads both `character_names.tsv` and `term.tsv`, the existing Atlas cache, and
the speaker-name map without network access. Cached Servant names, skill names,
and Noble Phantasm names are paired by the same entity ID and field. Other terms
can be added after manual verification. Candidates require review: the fallback
character map used for screening is not a measurement of Android ICU, and speaker-map alignments can be
ambiguous. No candidate is automatically added to the exception table.
`--report PATH` explicitly writes a report; by default output is stdout only.
Package changed rows for CDN with the translation-asset packager described below.

## Translation asset CDN package

The character-context and Traditional glossary TSVs are packaged together for
upload under `cdn.fgogotran.com/translation-assets/`:

```powershell
python term_builder\py\package_translation_assets.py `
  --content-version 2026.12.03.1

python term_builder\py\package_translation_assets.py --check
```

Output:

```text
release/cdn/translation-assets/releases/2026.12.03.1/
  character_context_prompts.tsv
  traditional_glossary_overrides.tsv
release/cdn/translation-assets/latest/manifest.json
```

Upload the whole `release/cdn/translation-assets/` tree. The manifest records
the per-file URL, SHA-256, size, row count, and minimum app version. `--check`
revalidates the latest manifest, files, hashes, sizes, and TSV headers.

The Android app downloads this package into its private
`translation_assets` cache and reloads the character-context and Traditional
glossary indexes after installation. There is no APK fallback for these two
files; the fallback is the empty index until the first successful CDN update.

## Build

From the repo root:

```powershell
python -m pip install -r term_builder\requirements.txt
python term_builder\py\ingest_atlas.py --skip-atlas
python term_builder\py\build_db.py
```

Output:

```text
term_builder/fgo_terms.db
```

## CDN Release Package

After `build_db.py` finishes, create the files for `cdn.fgogotran.com`:

```powershell
.\scripts\release-db.ps1
```

Output:

```text
release/cdn/db/zh-Hans/latest/manifest.json
release/cdn/db/zh-Hans/releases/VERSION/fgo_terms.db
release/cdn/db/zh-Hans/releases/VERSION/fgo_terms.db.sha256
```

Upload the versioned `releases/...` files first, then upload `latest/manifest.json` last.

The app checks:

```text
https://cdn.fgogotran.com/db/zh-Hans/latest/manifest.json
```

To publish directly to S3 and invalidate CloudFront in the safe order:

```powershell
.\scripts\release-db.ps1 -S3Uri s3://YOUR_BUCKET -CloudFrontDistributionId YOUR_DISTRIBUTION_ID
```

The script uploads the versioned DB and checksum first, uploads `db/zh-Hans/latest/manifest.json` last, waits for the CloudFront invalidation, then verifies the live manifest content version.

Terminology schema 2 adds character gender metadata and requires app version
2.5.0 or newer. Publish the schema-2 DB before releasing that app version;
older apps reject the unsupported manifest and keep their installed database.

## Voice CDN Release Package

Voice CDN releases package the reviewed runtime voice TSVs together so the
profile table and JP/CN/TW name map cannot update out of sync.

Sources:

```text
term_builder/voice_tune/character_voice_profiles_cn.tsv
term_builder/voice_tune/jp_cn_name_map.tsv
```

Create the files for `cdn.fgogotran.com`:

```powershell
.\scripts\release-voice.ps1
```

Output:

```text
release/cdn/voice/zh/latest/manifest.json
release/cdn/voice/zh/releases/VERSION/voice_data.zip
release/cdn/voice/zh/releases/VERSION/voice_data.zip.sha256
```

Upload the versioned `releases/...` files first, then upload
`latest/manifest.json` last.

The app checks:

```text
https://cdn.fgogotran.com/voice/zh/latest/manifest.json
```

To publish directly to S3 and invalidate CloudFront in the safe order:

```powershell
.\scripts\release-voice.ps1 -S3Uri s3://YOUR_BUCKET -CloudFrontDistributionId YOUR_DISTRIBUTION_ID
```

The script uploads the versioned ZIP and checksum first, uploads
`voice/zh/latest/manifest.json` last, waits for the CloudFront invalidation,
then verifies the live manifest content version.

## Runtime DB Tables

`build_db.py` creates one SQLite DB with two tables:

- `character_names`: `jp_name`, `cn_name`, `en_name`, `gender`, `aliases`
- `terms`: `jp_term`, `cn_term`, `en_term`, `category`, `gender`, `aliases`

Schema 3 requires app version 4.0.0 or newer. Older apps reject this manifest and keep any already installed database.

The APK does not include this DB. The app downloads the latest verified package from:

```text
https://cdn.fgogotran.com/db/zh-Hans/latest/manifest.json
```

## AI Voice Profiles

AI voice speaker routing is generated from `character_names.tsv` so every known character can resolve to a stable draft voice profile.

Edit the manual override file for important speakers:

```text
term_builder/character_voice_overrides.tsv
```

Build the app voice assets from the repo root:

```powershell
python term_builder\py\build_voice_profiles.py
```

Atlas Academy can be used as the source for Servant gender/class metadata, which improves the generated draft voice family:

```powershell
python term_builder\py\build_voice_profiles.py --fetch-atlas
```

To also fill Japanese CV names in the review TSV, fetch the larger lore export:

```powershell
python term_builder\py\build_voice_profiles.py --fetch-atlas-lore
```

Output:

```text
release/cdn/voice/zh/releases/<contentVersion>/voice_data.zip
term_builder/character_voice_profiles.tsv
```

The CDN voice package is the app runtime source. It uses one row per speaker with `speaker_id`, `aliases`, `gender`, and the `cn_voice_*` Azure values. `term_builder/character_voice_profiles.tsv` remains the review/tuning file with JP and CN fields. Manual overrides always win. Atlas metadata guides only the generated draft rows; tune important characters in `character_voice_overrides.tsv` after listening tests.

## Resumable AI Voice Profile Agent Runs

Use one clean workspace for long Codex voice-review tasks:

```text
term_builder/voice_build_batch/
```

The helper splits multi-speaker labels such as `マシュ＆ダ・ヴィンチ`, generates pack prompts with multiple mini-batches, validates checkpoint TSVs, and only builds the final TSV after the checkpoints are safe.

On this machine, use the bundled Python runtime if `python` is not on `PATH`:

```powershell
& "C:\Users\user\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe" term_builder\py\voice_batch.py status
```

Start or reset the workspace:

```powershell
python term_builder\py\voice_batch.py init
```

Check progress:

```powershell
python term_builder\py\voice_batch.py status
```

Generate the next Codex pack prompt. By default, each manual pack contains 20 speakers:

```powershell
python term_builder\py\voice_batch.py next-pack
```

Generated pack prompts show only `speaker_id`, aliases, count, tier, and identity status. Old app TSV voice choices are not shown to the agent.

Manual quality loop:

```text
next-pack -> paste prompt into Codex -> inspect changed checkpoint TSVs -> status -> next-pack
```

Use a larger pack only after the first few manual runs look good:

```powershell
python term_builder\py\voice_batch.py next-pack --batch-size 20 --batches 5
```

Open the generated prompt:

```text
term_builder/voice_build_batch/prompts/pack_0001.md
```

Paste it into Codex. The prompt tells Codex to process all mini-batches in the pack, checkpoint after every mini-batch, update memory files, and never write the final app TSV.

Validate before building:

```powershell
python term_builder\py\voice_batch.py validate
```

Build the final TSV only after validation is clean and no rows are pending:

```powershell
python term_builder\py\voice_batch.py final
```

The final TSV is built only from `auto_ok_high.tsv + auto_ok_low.tsv`. `needs_review.tsv`, placeholder labels, and combined multi-speaker labels are never included automatically.

## Atlas Official Voice Audio

Atlas servant lore exposes the official FGO character voice MP3 URLs. These files are copyrighted game assets, so keep them local for research/testing and do not commit them or bundle them into releases.

Create a manifest first:

```powershell
python term_builder\py\download_atlas_voice_audio.py --dry-run
```

Download a small sample:

```powershell
python term_builder\py\download_atlas_voice_audio.py --limit-characters 1
```

Download all matched `character_names.tsv` audio:

```powershell
python term_builder\py\download_atlas_voice_audio.py
```

Useful filters:

```powershell
python term_builder\py\download_atlas_voice_audio.py --include-types home
python term_builder\py\download_atlas_voice_audio.py --limit-assets 100
python term_builder\py\download_atlas_voice_audio.py --fetch-atlas-lore
python term_builder\py\download_atlas_voice_audio.py --workers 16
```

Output:

```text
term_builder/atlas_voice_audio/manifest.tsv
term_builder/atlas_voice_audio/unmatched.tsv
term_builder/atlas_voice_audio/failed.tsv
term_builder/atlas_voice_audio/audio/JP_NAME__CN_NAME__SERVANT_ID/VOICE_TYPE/VOICE_ID__LINE_NAME.mp3
```

By default the audio folder uses character names. To keep Atlas's raw `ChrVoice_*` layout instead, add `--folder-style atlas`.

Downloads are resumable. Existing non-empty MP3 files are skipped unless `--overwrite` is set.
Missing remote files are reported as warnings and do not stop the run; add `--strict` if you want any failed MP3 to make the command fail.

Rows that cannot be matched safely are written to `unmatched.tsv`. If a short local speaker name needs a specific servant ID, create `term_builder/character_audio_overrides.tsv` with:

```tsv
jp_name	svt_id	aliases
アルトリア・オルタ	100200	アルトリアオルタ
```

Use comma-separated `svt_id` values when one TSV speaker should intentionally download several Atlas servant variants.
