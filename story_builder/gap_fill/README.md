# MuMu gap-fill for Atlas-missing scripts

This optional workflow fills a specific gap: Atlas lists a script ID in a
chapter, but its raw script body is empty or returns 404. It reads only the
already-downloaded `ScriptActionEncrypt` bundle from a dedicated local MuMu
emulator, after the user explicitly approves that scope.

## Preconditions

- **Execution environment**: `plan` and `approve` are cross-platform (Windows and
  WSL2/Linux). `capture` is **Windows-host only** (requires loopback ADB to the
  local Windows MuMu emulator and the Windows decoder venv); WSL2 agents should
  stop after `plan`/`approve` and hand off `capture` to a Windows host.
- A dedicated MuMu instance with FGO JP running and the relevant story already
  downloaded by the game itself. Do not use a personal phone or main-account
  instance.
- MuMu's loopback ADB endpoint (commonly `127.0.0.1:16384`) and root enabled in
  that dedicated instance.
- An assetbundle key table in `story_assets/keys/*.json` or a local path passed
  with `--keys`. Key tables are not committed and are never written to output.
- A Python environment with `UnityPy==1.25.4` and `lz4==4.4.5`:

```powershell
python -m venv story_builder/gap_fill/.venv
story_builder/gap_fill/.venv/Scripts/python.exe -m pip install -r story_builder/gap_fill/requirements.txt
```

If the venv is elsewhere, pass `--python <python.exe>` or set
`FGO_GAPFILL_PYTHON`.

## Flow

1. **Plan (read-only).** After the chapter has been identified and before
   asking for `approve tsv`:

   ```powershell
   node story_builder/gap-fill.mjs plan event-80646
   ```

   `plan` contacts Atlas only. It checks every manifest script ID, lists the
   IDs missing a body, classifies currently-open gaps versus future
   placeholders, and checks for an already verified local snapshot. If
   `needs_mumu_approval` is true, show the missing IDs and required bundles to
   the user and ask for **`approve mumu gap-fill`**. Do not run `approve` or
   `capture`, and do not run `adb root`, before that explicit reply.

2. **Record the approved scope.** After the user approves that exact plan:

   ```powershell
   node story_builder/gap-fill.mjs approve event-80646 --gap-fingerprint <gap_fingerprint>
   ```

   This writes an approval record under
   `work/gap-fill/<chapter-id>/approvals/<gap_fingerprint>.json`. The record is
   single-use and bound to the Atlas revision and script IDs. If the plan
   changes, run `plan` again and request a fresh approval.

3. **Capture and decode.** Only after the approval record exists:

   ```powershell
   node story_builder/gap-fill.mjs capture event-80646 --gap-fingerprint <gap_fingerprint>
   # optional: --mumu-serial 127.0.0.1:16384 --adb <adb.exe> --python <python.exe> --keys <keys.json>
   ```

   `capture` accepts only a loopback ADB endpoint or an `emulator-*` serial.
   It runs `adb root` (when the dedicated instance permits it), reads only the
   listed script bundles with `adb exec-out cat`, copies them to a temp
   directory, decodes them offline, and validates every requested script with
   the normal FgoGotran script parser. Nothing is written to FGO.

   - `needs_download`: open the relevant story normally in FGO/MuMu, then retry
     the same command while the same approval is still valid.
   - `root_required` / `adb_error` / `key_missing` / `decode_failed`: stop and
     report; do not bypass a check or try another device.
   - On success, the snapshot is installed under
     `work/gap-fill/<chapter-id>/<snapshot-id>/` with `extraction.json`,
     `validation.json`, `captures/` and `scripts_ja/`. The approval is marked
     fulfilled.

4. **Prepare normally.** After the user says `approve tsv`:

   ```powershell
   node story_builder/story-gate.mjs approve event-80646 tsv
   node story_builder/story-library.mjs prepare 80646
   ```

   `prepare` (and `stage`) automatically loads the newest verified snapshot
   under `work/gap-fill/<chapter-id>/`. For each script it uses the Atlas body
   when available; only when Atlas cannot supply the body does it use the
   verified local bundle body. Normalized content conflict between Atlas and a
   local snapshot blocks preparation. The resulting `source-inventory.json`
   records `gap_fill` provenance and per-source `acquisition_provider`.

   Passing an explicit local source directory to `build` remains supported and
   behaves as before.

## What the planner returns

- `atlas_ready_script_ids` / `atlas_missing_script_ids`
- `actionable_missing_script_ids`: open-section scripts that still need a body
- `future_placeholder_script_ids`: listed but not yet open; do not ask for
  capture yet
- `locally_covered_script_ids`: already covered by verified local snapshots
- `needs_mumu_approval`, `tsv_ready`, `next_gate`
- `gap_fingerprint`: approval scope token
- `required_bundles`: `asset_name`, `device_file`, `script_ids`
- `local_snapshots` and `rejected_snapshots`

## Safety boundaries

- One approval covers one gap fingerprint and is fulfilled after a successful
  capture. New IDs or a changed Atlas revision require new approval.
- `plan` never accesses a device; `capture` refuses without an approval record.
- Only the listed bundle files are copied and decoded. No accounts, tokens,
  preferences, other apps, or whole emulator images are collected.
- Raw scripts, keys and snapshots remain in ignored local work paths. No story
  text is printed by the CLI.
- Decoder provenance: `fgo_crypto.py` is vendored from D1siDe/fgo-scene-translator
  (MIT); see `NOTICE.md` for the original cipher credit and review note.
