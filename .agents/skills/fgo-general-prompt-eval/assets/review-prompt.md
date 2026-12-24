Use the `fgo-general-prompt-eval` skill (`.agents/skills/fgo-general-prompt-eval/SKILL.md`) to review and design improvements for the general FGO translation prompts in this FgoGotran repository.

Read the current production code and the skill first. Start with research, design, and evaluation preparation only: reading files, checking public Atlas data, and running offline checks are allowed; do not modify production app prompts, glossaries, or character cards, and do not make paid API calls without explicit approval for this run. Present a concrete plan and wait for approval before implementing or running live tests.

Scope and priority order:

- **GENERAL NON-SAKURA ONLY.** Completely exclude Sakura prompts, templates, adapters, versions, and Sakura-only tests; if shared code could affect Sakura, identify the boundary and preserve its behavior.
- **Quality first, response latency second, prompt noise third.** Context, meaning, character voice, and readability come first; foreign-language retention is contextual, never mechanical.
- **Default first backend:** DeepSeek, JP -> zh-Hans / zh-Hant / en. Verify the app's actual configured model, parameters, and request paths; the reviewer model is not a substitute for the production translation backend.

Deliverables:

1. Trace the actual system/user prompts sent via `PromptBuilder.kt`, `Translator.kt`, and `GeneralPromptRequests.kt`, covering conditional rules, glossary, character short/full names and gender, Master profile, previous context, ruby/emphasis, JSON contract, retries, and caching. Explain why each rule fits FGO; separate code facts, inferences, and measurements.
2. Use Atlas Academy JP/CN/NA scripts (plus TW where available). Align by matching scene, speaker, branch, and screen unit with source URLs, locators, and hashes. Never zip lines blindly; never label S2T output as official TW. Explicitly exclude missing regional versions.
3. Treat official localizations as references rather than exact-string answer keys; judge first against Japanese meaning and context. Keep official references out of model inputs, repair hints, and previous translations. Hold existing glossaries/character cards fixed and disclose overlap with references.
4. Split script-disjoint tuning and untouched holdout sets covering ordinary dialogue, character voice, Japanese ellipsis/ambiguity, terms/aliases, choices, ruby, emphasis, and contextual foreign expressions; keep OCR-corruption cases separate.
5. Propose a small number of evidence-backed candidates with exact old/new wording, activation triggers, and counterexamples. Assess coverage across single-line, array, scene JSON, voice-hint, and repair paths; state any export gaps explicitly instead of claiming full story-flow coverage.
6. Design a randomized adjacent A/B blind evaluation. State case count, trials, model/parameters, call cap (including repairs), and cost ceiling before asking for approval. Prefer a small pilot first; never auto-run using credentials from earlier chats.
7. Score quality on meaning, terminology, character voice, naturalness, and critical failures; report measured p50/p95 latency, failures/retries, and token/prefix-cache stats, separating first response from usable end result. Audit prompt noise for duplicates, conflicts, irrelevance, and dead instructions; never equate shorter text with better quality or faster latency.

Deliver a clear current-flow summary, file/line issue list, exact candidate wording, Atlas sample/alignment manifest, rubric, before/after comparison table, and implementation plan. Label unmeasured items honestly as untested; never fabricate scores or improvements. If a candidate does not clearly improve the quality-first tradeoff, retain the baseline.
