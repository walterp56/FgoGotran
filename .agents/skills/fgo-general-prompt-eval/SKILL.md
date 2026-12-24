---
name: fgo-general-prompt-eval
description: Review and tune FgoGotran general non-Sakura translation prompts using aligned Atlas Academy Japanese and regional story scripts, paired backend evaluations, latency measurements, and prompt-noise review.
---

# FGO general prompt evaluation

Improve actual FgoGotran translation requests in this order: **translation quality, response time, prompt noise**. Context, meaning, character voice, and readability take priority over copying an official translation or preserving a foreign word mechanically.

Run from the FgoGotran repository root. Confirm its current location and instructions. Default first backend: **DeepSeek**, with **JP → zh-Hans / zh-Hant / en**. Discover the current configured model and request parameters from code and available non-secret runtime configuration; defaults are not proof of the user's selected settings.

## Scope and authorization

- Exclude Sakura prompts, templates, adapters, versions, and their dedicated tests. Do not rewrite, optimize, compare, or merge Sakura with general prompts. Identify shared infrastructure boundaries without changing Sakura behavior.
- An invocation to review, plan, or evaluate does not by itself approve production changes or paid API calls. Preserve any explicit authorization already given for this run; do not ask again for an approved action.
- Default first deliverable: a code-backed review, aligned sample manifest, exact candidate wording and triggers, evaluation protocol, and implementation plan. Stop there until implementation or paid testing is authorized.
- Before paid testing, make the backend/model, targets, cases, variants, trials, maximum total calls including repairs, and spending ceiling concrete. Use a dedicated test credential via hidden input or a securely supplied process environment; never include keys in prompts, commands, fixtures, or reports. Do not reuse credentials from old chats.
- Offline research, public Atlas reads, prompt-size inspection, and fixture validation are allowed within the requested review. Do not download whole regional corpora when a bounded sample suffices.

## Inspect before proposing changes

Read [references/repo-and-atlas.md](references/repo-and-atlas.md) for verified starting points and existing tooling limitations. Re-check code because this reference is a dated snapshot.

Trace production entry points through `PromptBuilder.kt`, `Translator.kt`, `GeneralPromptRequests.kt`, glossary construction, character/speaker context, previous-scene handling, response contracts, retries, cache identity, and final provider serialization. Inspect only what affects general requests.

For each meaningful instruction, record its purpose, activation condition, positive failure-prevention case, counterexample, and evidence level: code/test fact, source-text evidence, inference, or measured result. Export representative **effective system and user messages**; do not evaluate a manually simplified substitute as the app prompt.

Cover actual story dialogue and player choices first. Include general summoning only when it shares affected builders; do not describe a name-less dialogue fixture as verified summon routing. Separate single/plain, array, scene JSON, and voice-hint paths instead of assuming their prompts and output caps match.

## Build a trustworthy Atlas comparison

Read [references/evaluation.md](references/evaluation.md) before building datasets or claiming improvement.

- Obtain JP source and the corresponding **CN Simplified Chinese**, **NA English**, and, where available, **TW Traditional Chinese** game script data hosted by Atlas. Atlas is the data source, not the author of the localization. Label unavailable regional references honestly.
- Verify correspondence using script/quest/phase metadata, speaker, nearby turns, and choice branch identity. Never zip lines or assume identical IDs imply exact one-to-one turns.
- Preserve raw text and locators separately from normalized model input. Normalize game commands into the current app representation, preserving page/row boundaries, ruby base/readings, emphasis, choices, and player variables. Keep uncertain alignment out of scored results.
- Keep official target references **outside model inputs**, glossary additions, repair feedback, and runtime previous translations. Production glossary entries may already derive from localization; record that overlap rather than claiming a completely unseen benchmark.
- Use a script-disjoint tuning set and untouched holdout. Include ordinary clean dialogue, ambiguous Japanese, distinctive voice, names/aliases/gender, player choices, ruby, emphasis, and contextual foreign expressions. Keep OCR-corruption tests separate from clean-script prompt quality.
- Judge against Japanese meaning and available context with the official localized text as a reference, not an exact-string answer key. A natural faithful alternative can be better; source ambiguity or localization adaptation is not automatically a model error.

## Evaluate small, justified candidates

Freeze baseline source and message hashes before changing anything. Prefer one focused candidate, with an ablation if a conditional safeguard is proposed for removal. Keep production terminology, character facts, rendering, OCR, and regional naming policy fixed unless separately authorized; do not repair a glossary defect by adding generic prompt prose.

Use the actual DeepSeek configuration and current production message/response transformations. Run matched requests in randomized adjacent A/B order with identical settings. Bypass app response cache, record provider prefix-cache usage, validate the output contract, and count truncation, failures, repairs, and failed attempts. A first-response collector is not an app end-to-end test.

The suggested initial pilot is **12 aligned screen units × 3 targets × 2 variants × 2 trials = 144 first requests**. This is a proposal, not permission or a quality guarantee. Add repair/cost allowance explicitly if repairs are tested. Expand to new scripts only if the pilot and authorization justify it.

Apply the rubric and promotion rules in [references/evaluation.md](references/evaluation.md). Report paired differences, per-target results, concrete wins/regressions, and uncertainty. No invented scores, latency estimates presented as measurements, or automatic winner from token savings.

## Deliver and finish

Provide:

1. Current workflow and relevant conditional instructions, with verified file/line evidence.
2. Dataset provenance, alignment exclusions, actual request-path coverage, and leakage controls.
3. Exact old/new instruction wording, triggers, and expected tradeoffs.
4. Quality, latency, and prompt-noise comparison; distinguish measured, reviewed, estimated, and untested.
5. Representative Japanese / regional reference / baseline / candidate comparisons, using short necessary excerpts and full private local artifacts where appropriate.
6. Adoption decision, regressions, and a precise implementation plan including cache/version and shared-boundary implications.

If approved to implement, change only justified general paths, test the changed assembly/contracts, and evaluate an untouched holdout before recommending adoption. Do not automatically deploy, install an APK, or alter AWS. If no candidate improves the quality-first tradeoff, retain the baseline and explain why.

For a ready-to-paste task, use [assets/review-prompt.md](assets/review-prompt.md).
