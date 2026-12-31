# FgoGotran

- Use the model selected for the session. Inspect the repo root, HEAD, dirty
  paths, and current implementation before proposing a change.
- Audit, review, investigate, “don't code/write,” and Release Phase 1 are
  read-only. Give the plan and evidence in chat. An unambiguous fix or update
  request authorizes scoped local edits, except where an explicit workflow gate
  applies (see Story Library mandatory stop gates below). Respect any explicit
  approval gate. Approval covers the named work and actions. Ask before
  expanding that scope. Push, publication, device writes, and host-permission
  changes need explicit authorization. Reuse authorization already given for the
  exact action.
- Identify the original symptom and the behavior to preserve. Reproduce at the
  normal entry point where possible. Trace the first wrong value, make the
  smallest authorized change, and rerun the original case plus one relevant
  control. Check the final diff. Ask only when the answer would change scope,
  expected behavior, or an action that needs authorization.
- Report the exact input, command or runtime setup, observed result, and open
  verification. If a tool or permission is missing, use available read-only
  evidence or a representative fixture and name the remaining runtime check.
- Keep raw chats, private logs, credentials, and owner settings out of shared
  files. For handoff, give HEAD and dirty paths, approved scope, symptom,
  decisions and sources, checks and results, and the next authorized step.
  For pilots, also record the model label, harness version, and permissions.

## Load when relevant

- Story Library mandatory stop gates (**overrides the general scoped-edit rule**)
  — Naming a chapter (`event:`, `main story:`, `interlude:`, `chocolate:`) or
  asking to translate/update a chapter authorizes **read-only lookup and Atlas
  completeness preflight ONLY** (`story-library.mjs lookup`, `verify-atlas`,
  `gap-fill.mjs plan`). Only **three** Story Library approval gates exist (plus
  the conditional `approve mumu gap-fill` when an open-section body is missing
  on Atlas):
  1. `approve tsv` → record `node story_builder/story-gate.mjs approve <chapter-id> tsv`,
     run `prepare` / `refresh` and validate, then **HARD STOP**.
  2. `approve translation` → record `node story_builder/story-gate.mjs approve <chapter-id> translation`,
     run `official-prefill`, lock `chapter-sheet.json`, translate in isolated
     per-locale waves, run 100% Pass-2 `review-export` + `qa-apply`, `apply`
     (with versioned `--model` and `--harness`), and `report`; propose
     `progressing` vs `finished` status and verified range, then **HARD STOP**.
  3. `approve db` → record `node story_builder/story-gate.mjs approve <chapter-id> db`,
     run `title-proposal.mjs` (never before `approve db`), `catalog-progress.mjs`,
     `build-story-db.mjs`, and local `package-story-release.mjs` + `--check`,
     then **STOP**.
  Never call `story-gate.mjs approve` before the user sends that exact gate
  word in chat. Only those three gates exist — the owner handles Story Library
  CDN/S3 publication manually; agents never upload Story Library packs or edit
  `story_builder/announcements.json` unless explicitly authorized.
- Execution environments (Windows-host vs WSL2) — **Windows-host only**
  (Codex / DeepSeek Harness on Windows): `.\scripts\run-app-qa.ps1 -Run`,
  `story_builder/gap-fill.mjs capture` (MuMu ADB), and PowerShell `.ps1`
  release/upload wrappers (`release-app.ps1`, `release-story.ps1`, etc.).
  WSL2/Linux agents (e.g., Antigravity) must not invoke Windows `.exe` or
  PowerShell; report the Windows-host prerequisite instead. **Cross-platform
  (Windows & WSL2)**: `story-library.mjs`, `story-translation.mjs`,
  `gap-fill.mjs plan`/`approve`, `package-story-release.mjs`,
  `./gradlew :app:testDebugUnitTest`, and `python3 -B -X utf8` unit tests.
  Under WSL2 on `/mnt/c`, prefer `git --no-optional-locks status --porcelain`
  or path-scoped checks to avoid slow full-index refreshes.
- For `run app qa`, `run app qa full` or 「跑 QA」 run the single full suite
  with `.\scripts\run-app-qa.ps1 -Run` (Windows-host only). See doc/qa/RUNBOOK.md and, when
  available, .agents/app-qa-manager.md. Use only the dedicated FgoGotran_QA_35
  emulator under build/qa-avd, never a phone, user AVD, live FGO or providers.
  Full QA may reset its isolated QA packages. Use reviewed native screenshots
  only. Exclude FgoGotran-rendered dialogue or choices. Use fixed translations
  offline. Keep functional, strict OCR/pixel, build and lint results separate.
  Review requests remain read-only. Baseline approval, production fixes and
  release are separate actions. Do not run QA just for a tooling review.
- OCR, overlay, and LOG — Preserve Accessibility OCR and MediaProjection
  voice. Check the affected mode and visible state. LOG speaker dialogue
  always gets fresh 「 」 around its verbatim body. Check typography separately.
- Glossary or cache — Read term_builder/README.md. Check affected source TSVs
  and derived data for aliases, identity/gender collisions, and exact output.
  Check applicable standalone/scene and cold/warm paths. Rebuild only affected
  generated outputs.
- Release — Follow .agents/app-release-manager.md. Read
  FgoGotranLocal/docs/portable-releases.md for Local. If the release playbook
  is unavailable, report readiness from tracked sources and request the
  playbook before executing release steps.
- Voice profile data — Read .agents/voice-profile-builder.md when available
  and term_builder/README.md for schema and validation.
- General prompt tuning — Use `.agents/skills/fgo-general-prompt-eval/SKILL.md`
  when available. Otherwise compare effective app requests on paired, source-backed
  cases. Prioritize quality, then latency, then prompt noise. Keep Sakura out
  of general prompt changes.
- Atlas story/script checks — Read
  story_builder/ATLAS_SCRIPT_UPDATE_VERIFICATION.md before claiming an Atlas
  story update is complete, or run `node story_builder/story-library.mjs verify-atlas <chapter-id>`.
  Enumerate every script from `war.spots[].quests[].phaseScripts[].scripts[]`,
  verify metadata and raw text for every ID, compare the `/info` hash with the
  latest data commit, and report missing IDs. For day-by-day updates, use
  `node story_builder/story-library.mjs refresh <chapter-id>` instead of manual
  ad-hoc backup/merge scripts. Do not infer completion from one script or from the clock.
- Atlas gap fill — When an open-section script body is missing, run
  `story_builder/gap-fill.mjs plan <chapter-id>` before asking for
  `approve tsv`. If it needs MuMu, ask the user for `approve mumu gap-fill`
  before running `gap-fill approve`/`capture` or `adb root`. Read
  `story_builder/gap_fill/README.md` for the bounded scope and local-only
  safeguards.
- Story Library interlude titles — Follow story_builder/title-agent.md. An
  interlude menu title is `<localized servant name> — <localized chapter title>`
  in all four locales; resolve the servant from the quest's `svtGet` /
  `svtFriendship` condition and report the servant when classifying an
  interlude. Do not leave a bare chapter title.
- Delegate independent evidence gathering when it saves time. Give workers
  disjoint scope and require a real checkpoint for long runs. Review their
  evidence before using it. Run the same checks serially if needed.
