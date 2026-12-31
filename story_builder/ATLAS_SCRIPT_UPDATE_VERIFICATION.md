# Atlas Academy Script Update Verification

**Scope:** FGO JP story, event, interlude, and chocolate scripts exposed by the Atlas Academy `nice` API.

**Purpose:** Verify deterministically — without guessing from the clock — whether every script listed for a chapter is available on Atlas before `prepare` or `refresh`.

## 1. Completion Criteria

Atlas has no global "update complete" flag. Treat a chapter as Atlas-complete only when all of the following hold:

1. The war/event/quest exists in Atlas and exposes its quest/phase structure.
2. Every distinct `scriptId` in `war.spots[].quests[].phaseScripts[].scripts[]` (plus any war-level script) returns metadata with `scriptSizeBytes > 0`.
3. Every script's raw text URL returns non-empty text (fetched with `cache: "no-store"`).
4. The Atlas JP `/info` hash and timestamp did not change between the start and end of the check.
5. The JP `/info` hash matches the latest commit on `atlasacademy/fgo-game-data` (when reachable).

One `200 OK` script is never enough: new chapters frequently load partially.

## 2. Built-in Verification Commands

Run the built-in read-only verifier instead of writing ad-hoc check scripts:

```sh
node story_builder/story-library.mjs verify-atlas <chapter-id>
```

- Exits `0` with `ok: true` when all manifest scripts are non-empty, `/info` is stable, and the hash matches the latest data commit.
- Exits `1` and lists `missing_script_ids` / `missing_details` if any script is missing or Atlas updated mid-check.

Before asking for `approve tsv`, also run the gap-fill preflight:

```sh
node story_builder/gap-fill.mjs plan <chapter-id>
```

- `next_gate: approve tsv`: Atlas (or a verified local gap-fill snapshot) covers all expected scripts.
- `next_gate: approve mumu gap-fill`: open-section bodies are missing on Atlas; report missing IDs and bundles and request explicit `approve mumu gap-fill` before capturing on a Windows host.
- `next_gate: wait_for_release`: only future unopened placeholders are missing.

## 3. Timing Context

- **Preload vs opening:** Atlas often publishes a preload commit ~2 hours before official JST story opening (e.g., 18:xx JST before a 20:00 JST release) and a post-opening commit shortly after.
- If `verify-atlas` already passes at preload time, you may start early; if scripts are missing, wait 2–5 minutes and re-run (or use approved MuMu gap-fill for already-open sections).
- Atlas's published SLO is within ~1 hour of a new game version; always use `verify-atlas` as the real gate rather than the clock.

## 4. Limitations

1. **Manifest completeness:** `verify-atlas` proves Atlas has bodies for every script it currently lists, not that Atlas has already ingested a brand-new quest. Cross-check expected sections against official announcements/schedules on day-by-day updates.
2. **Non-empty != guaranteed untruncated:** `scriptSizeBytes > 0` and non-empty raw text catch missing/empty files; for high-stakes chapters, review entry counts and opening/closing rows.
3. **Per-chapter scope:** Events may span multiple wars; verify the canonical `<chapter-id>` resolved by `story-library.mjs lookup`.
4. **Re-verify before DB build:** If Atlas `DataVer` updates during translation, run `story-library.mjs refresh <chapter-id>` to reconcile changes safely while preserving accepted translations.
