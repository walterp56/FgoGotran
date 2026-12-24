# Verified starting points

Snapshot inspected on **2026-11-01**. Re-inspect current files before planning changes. Paths below are relative to the confirmed repository root.

## App and evaluation tooling

| File | Relevant responsibility |
| --- | --- |
| `app/src/main/java/com/fgogotran/translation/PromptBuilder.kt` | Target-specific core, contracts, conditional cards, glossary guidance, ruby and Japanese ambiguity rules. |
| `app/src/main/java/com/fgogotran/translation/GeneralPromptRequests.kt` | General single/batch user requests, current speaker, emphasis instructions, and strict repair request reuse. |
| `app/src/main/java/com/fgogotran/translation/Translator.kt` | Real routing, private scene and voice-hint user builders, retrieval, normalization, cache identity, repair, provider parameters, wire serialization. |
| `app/src/main/java/com/fgogotran/translation/TranslationGlossaryBuilder.kt` | Exact matching targets, meaning qualification, player-name protection, gender metadata. |
| `app/src/main/java/com/fgogotran/translation/GeneralSceneContext.kt` | General previous-scene preparation and reference policy. |
| `app/src/main/java/com/fgogotran/translation/GeneralTranslationResponseContract.kt` | Structural output validation; not a semantic-quality judge. |
| `app/src/main/java/com/fgogotran/text/EmphasisText.kt` | Internal emphasis representation and final `EmphasisText.wire` conversion. |
| `app/src/main/java/com/fgogotran/data/SettingsRepository.kt` | Supported backends, model defaults and sampling capabilities. |
| `app/src/test/java/com/fgogotran/translation/GeneralPromptEvaluationFixtureTest.kt` | Offline production single/batch builders, exports and recorded response contract checks. |
| `tools/translation_eval/README.md` | Existing evaluation usage and explicitly documented gaps. |
| `tools/translation_eval/evaluate.py` | Local fixture/evidence validation, prompt lengths, blind packets and recorded result summaries. |
| `tools/translation_eval/run_deepseek.py` | Paid, bounded first-response DeepSeek collector; do not run without authorization. |

Supported general provider branches at inspection: DeepSeek, Zhipu, Qwen, GPT, Gemini, Claude and custom OpenAI-compatible endpoints. Test the user's actual non-Sakura model, not the reviewer model. The inspected DeepSeek code default is `deepseek-v4-flash`; re-read before running. A custom endpoint can still select a Sakura model, so a backend label alone does not establish general routing. Do not inspect or invoke Sakura-specific templates for this evaluation.

### Existing harness gaps that matter

- `cases.json` contains 15 synthetic cases, expanded across 3 targets. They are **not** an official-story benchmark. Other foreign-language case sets also contain authored examples; preserve their provenance.
- The Kotlin exporter accepts `FGO_TRANSLATION_EVAL_CASES`, `FGO_TRANSLATION_EVAL_VARIANT`, and `FGO_TRANSLATION_EVAL_EXPORT`. Its supported fixture targets are exactly `zh-Hans`, `zh-Hant`, `en` in that order.
- It uses prepared fixture glossary and previous translations, not live DB retrieval, Android ICU/Hant conversion, OCR, cache routing, or transport.
- Its `scene_system_checks` contain **system/contract checks only**, not a complete scene request. `Translator.buildSceneUserPrompt` and `buildDialogueWithVoiceHintUserPrompt` are private and are not exported by that fixture. Close this coverage gap with an approved test seam or a faithfully captured request before claiming production story coverage; do not duplicate the builder in Python.
- Final backend messages pass through `EmphasisText.wire`. The single/batch exporter does not demonstrate this final transport step. An emphasis benchmark must preserve this transformation and the corresponding response decoding; do not pass raw internal control characters to the model.
- `run_deepseek.py` currently fixes `max_tokens=256`, `temperature=1.0`, and thinking disabled, allowing a limited Flash model set. It records one HTTP response per request and has no app repair loop, output decoding, cache, rendering, or TTFT measurement. Check parity with the actual route/settings before reuse. Do not mislabel this controlled first-response test as full production latency.
- `evaluate.py` already hides variant/model identity in a blind packet and protects immutable review fields with hashes. Regional references should be a separate sidecar keyed by case ID; keep them out of the exported production messages and `previous` translations. Do not edit immutable blind-packet source/response fields to insert references.
- Plain-text contract validation currently checks nonblank only. JSON validity and nonblank strings do not prove translation, completeness, terminology, or correct annotation mapping.
- Prompt size comparison returns characters/UTF-8 bytes, not provider token counts or a noise score.
- Existing `check` output labels its cases synthetic. If adding verified Atlas cases later, update inaccurate provenance labels only within an approved tooling change. Existing evidence-ledger case references may not match a replacement dataset; validate a dataset-specific ledger rather than deleting evidence checks.

Useful offline entry points (confirm current arguments):

```powershell
python -B tools/translation_eval/evaluate.py check
python -B -m unittest discover -s tools/translation_eval -p 'test_*.py'
```

Use the installed Python interpreter if `python` is unavailable. Kotlin export invokes the existing Gradle test named `com.fgogotran.translation.GeneralPromptEvaluationFixtureTest`; read the repository README for environment-variable usage. Export baseline and candidate to unique paths; environment changes may require forcing the test to rerun. Do not run the paid collector merely to verify its CLI.

## Atlas sources verified live

- [Atlas Academy](https://atlasacademy.io/) links its game-data tools.
- [Live API schema](https://api.atlasacademy.io/openapi.json) documents `/nice/{region}/script/{script_id}`, script search, and raw script endpoints. The inspected `Region` enum contains `JP`, `NA`, `CN`, `KR`, `TW`.
- [JP metadata for script 0100000011](https://api.atlasacademy.io/nice/JP/script/0100000011) and [NA metadata](https://api.atlasacademy.io/nice/NA/script/0100000011) both identify quest `1000000`, war `100`, phase `1`, and link the corresponding script files. Prefer returned URLs over guessed path patterns.

The following four raw files returned HTTP 200 and decoded as UTF-8 during creation. Keep script IDs as strings, including leading zeroes.

| Region | File | SHA-256 of downloaded bytes |
| --- | --- | --- |
| JP | [0100000011](https://static.atlasacademy.io/JP/Script/01/0100000011.txt) | `faa41b781c7697fb137111f895b37d7ed3b309b9759bbe63bbdf12adfc7feaf5` |
| CN | [0100000011](https://static.atlasacademy.io/CN/Script/01/0100000011.txt) | `815c02c13968703ffe870badd4f80ab850d01b40f6b344b22897ed55ceba0261` |
| NA | [0100000011](https://static.atlasacademy.io/NA/Script/01/0100000011.txt) | `225a4d5e39a5ddc7a6dcb86accc6e819b17b3d8bc0af321ac27dbc892119830e` |
| TW | [0100000011](https://static.atlasacademy.io/TW/Script/01/0100000011.txt) | `8593f5d3c436acf8b9c691441f6769336f97f0ee55486a67fccd1250ff7cd485` |

This is source discovery, **not** a completed aligned benchmark or a translation evaluation.

Observed format: `＠` speaker records, `[r]` row breaks, `[#base:reading]` ruby, `[%1]` player variables, `？1：` / `？2：` branches and `？！` branch controls. Do not globally strip bracketed content: that would destroy ruby and variable semantics. Other scripts may use additional commands; inspect them before parsing.

The same opening speaker records occur at JP/CN/NA line 19 but TW line 16. JP has ruby where NA has none. Even this simple sample disproves line-number pairing and exact annotation equivalence across regional localizations. Preserve both source annotation fidelity and regional-reference differences in review.

Cache downloaded raw files and provenance in ignored evaluation storage, with UTC retrieval time and content hashes. Save only the necessary excerpts in a shareable report; do not put whole scripts in the skill, production APK, or translation prompt.
