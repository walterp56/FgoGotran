# Atlas-aligned evaluation protocol

## Dataset and leakage controls

The evaluation unit is a real **screenful/request**, not an arbitrary sentence or source-file line. Keep the app's two-row dialogue grouping and complete choice sets. For each unit, store a stable case ID, script/quest/phase, branch and message locator, visible JP speaker/source, annotation and player-variable data, target region, alignment confidence, source URLs, retrieval UTC time, and file hashes. Keep those provenance fields in a dataset manifest/reference sidecar, not in the model prompt.

Resolve one-to-many localization turns at scene level before scoring. Exclude uncertain matches, missing target releases, and materially different regional content from the paired reference benchmark; retain a separately labelled source-faithfulness diagnostic if useful. JP-only newer chapters cannot be described as having an official CN/EN reference. Never call CN→Traditional script conversion an official TW localization.

Adapt only the source-side game commands to the existing app representation: rendered line breaks, base-plus-reading ruby, recognized emphasis ranges, explicit player choices, and a consistent test Master name/gender. Resolve player variables and gender-dependent branches consistently across languages. Do not reveal a hidden true identity to the request simply because metadata or the target script exposes it. Unknown speakers remain unknown as in the visible scene.

Reserve entire script IDs/scenes for holdout before tuning. Sample multiple chapters and voices; one prologue is a source-access smoke test, not representative evidence. Distinguish:

- Natural-frequency story cases for likely everyday benefit.
- Deliberate challenge cases for omitted subjects/possession, benefactive/passive direction, honorifics, gender, short/full names, glossary homographs, ruby/alternate meanings, emphasis, foreign expressions, and choices.
- Separate synthetic OCR-corruption regressions, clearly labelled and not counted as verbatim game script.

Keep target reference dialogue out of current messages, newly harvested glossary entries, repair instructions, and previous-scene target translations. Frozen production glossary entries are allowed, with recorded hashes and overlap disclosure. In production-like sequential tests, previous translations must come from each variant's earlier generated outputs, with current app limits. Frozen pre-generated context can isolate a rule in a separate test; label it and use the same context for A/B. Official previous translations are an oracle-context diagnostic, never the primary runtime result. No future scenes.

## Baseline, candidate and collection

Record source hashes, exact post-serialization messages/hashes, prompt/cache policy versions, fixture and reference hashes, route, backend, requested/reported model, non-secret parameters, output cap and retry policy. Keep runtime glossary, annotation switches, player settings and character cards fixed across variants. Explain any reference/production-terminology conflict instead of silently changing the glossary to improve the score.

Prefer one candidate addressing demonstrated failures. If changing a conditional card, include cases where it should fire and cases where it should stay absent. Test the initial request and actual repair reuse so a good draft instruction is not lost during correction. Do not shorten by removing meaningful safeguards just to reduce bytes.

Before calls, approve the full experiment envelope. The default pilot proposal is 12 JP units × 3 targets × baseline/candidate × 2 repeats, or 144 first requests. State any additional repair, diagnostic and judge-call budgets. Never quietly scale a pilot to thousands of calls. Stop at the first approved call or spending limit reached; if monetary spend cannot be bounded reliably, resolve that before running. Authentication/balance/permission failure stops immediately; stop after 3 consecutive transport failures rather than retrying indefinitely. Record partial results and why collection stopped.

Interleave adjacent matched A/B requests with randomized order and a recorded seed. Run under comparable concurrency and network conditions; do not batch one version today and the other tomorrow then attribute the difference to the prompt. Record provider prefix-cache hits separately from app response-cache hits; bypass app response caches for prompt A/B. A provider may know public FGO scripts from training: this is a localization-reference benchmark, not proof of unseen translation generalization.

## Translation quality: highest priority

Blind reviewers to variant/model identity and prompt wording. They see visible JP, permissible prior context, the aligned regional localization, and one output. Use independent bilingual review where available; document model-assisted grading and uncertainty. The prompt author evaluating its own outputs is not an independent blind judge. If one person/model must do both, disclose the limitation.

Use the existing four 0–4 review dimensions:

| Dimension | What to judge |
| --- | --- |
| Meaning | Completeness, actor/action direction, negation, relationships, justified ambiguity, no added facts. |
| Terminology | Correct names/titles and current glossary meaning; correct target script/locale; no injected terms. |
| Voice | Current character's supported register, honorifics, first person and emotion; choices remain the player's voice. |
| Naturalness | Readable, fluent dialogue faithful to scene; sensible foreign-language tradeoffs and punctuation. |

Anchors: 4 correct/appropriate; 3 minor flaw; 2 needs substantive correction; 1 major error; 0 failure or missing content. No-term cases get terminology credit for not introducing wrong terminology. A different but faithful wording can receive 4 even if it differs from the official localization. When the reference adapts or omits meaning, Japanese and scene context decide fidelity. Record actual disagreements with short examples.

Report all four dimensions and paired win/tie/loss per target. Optional transparent 0–10 quality summary:

`Q = 2.5 × (0.55×meaning + 0.20×terminology + 0.15×voice + 0.10×naturalness)`

These weights are a declared review convention, not an objective property of translation. Do not blend Q with speed/noise into a single total. Report critical semantic failures, missing clauses/choices, invalid JSON, truncation, untranslated source, protected-name changes, leaked controls, annotation-body loss, wrong locale, and current/previous speaker contamination separately; a high mean cannot conceal them. If the existing validator checks only nonblank plain text, add semantic review rather than describing it as full validation.

BLEU, character overlap, edit distance or similar metrics may flag cases for inspection; they cannot determine quality or pick the winner. Contextual foreign expressions may be naturally retained or translated. Preserve original wording where the plot depends on language/wordplay; do not force every katakana phrase into foreign spelling.

## Response time: second priority

Use monotonic elapsed measurements. Report at least per-target p50, p95, sample count and failures; label small-sample p95 exploratory. Separate:

1. First backend response, including its network/request duration.
2. Time to usable validated output, including actual repairs, parameter fallback and backoff.
3. App end-to-end latency only if measured inside the app, with a defined start/end and OCR/render contributions identified.

Do not report TTFT for a non-streaming collector. Do not infer milliseconds from token savings. Keep failed/time-limited requests and retry overhead visible; survivor-only timing can make a worse candidate appear fast. Report input/output tokens, prefix-cache usage and cost where supplied, separating measured usage from pricing-based estimates. Different output lengths are part of the observed tradeoff, not automatically an input-prompt speed gain.

Compare matched A/B deltas and variability. Repeats from the same scene are not independent scenes; use script/scene-grouped uncertainty estimates when the sample supports them. For a tiny pilot, report descriptive differences and request more data before strong claims.

## Prompt noise: third priority

Audit effective messages per route and triggered conditional section. Categorize each instruction as necessary core/contract, useful conditional safeguard, redundant, conflicting, irrelevant, or unsupported. A useful rule is not noise merely because it is long. Record an exact excerpt, case/trigger, and the reason for each issue. Include repairs and context blocks, not just the static system prompt.

Report characters/UTF-8 bytes, measured provider tokens when available, repeated content, and condition-off cost. Existing byte comparison is not a token estimator. If a 0–10 noise mark is requested, use a declared anchored review: 9–10 focused and consistent, 7–8 minor redundancy, 5–6 recurring irrelevant/repeated text, 3–4 substantial conflict or distraction, 0–2 pervasive conflict. Support the mark with concrete issues; do not claim statistically measured noise or penalize required terminology/context tokens as inherently wasteful.

## Promotion decision and report

Predeclare acceptable quality and latency tradeoffs before viewing candidate outcomes. Preserve quality as the first criterion: no demonstrated increase in critical semantic/contract failures, inspect every regression, and require a supported improvement or supported quality equivalence before speed/noise can decide. A nonsignificant difference in a small sample is not evidence of equivalence. Set any latency tolerance before collection; do not invent a target after seeing the numbers.

Use a comparison table with baseline/candidate, evidence type, per-target quality, critical/contract failure rates, latency scopes, token usage and documented noise issues. Include paired examples and all exclusions, not only wins. Conclude adopt / revise / retain baseline / insufficient evidence. No measured outputs means no measured quality or speed claim.

After an authorized implementation, re-export the final compiled requests, verify that they are the evaluated candidate, check general cache/version boundaries, and run the untouched holdout plus relevant offline tests. Replaying previously tuned examples alone does not establish improvement. Keep downloaded scripts and raw outputs local/ignored; publish only necessary excerpts, provenance, aggregate results and review decisions.
