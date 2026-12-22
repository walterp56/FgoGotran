#!/usr/bin/env node

import { existsSync, mkdirSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync }
  from 'node:fs';
import { join, resolve, isAbsolute } from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { loadAtlasInventory } from './story-library.mjs';
import { parseJapaneseScript } from './japanese-script.mjs';
import {
  canonicalChapterId,
  deviceFileFromAssetName,
  gapFingerprint,
  isLocalAdbSerial,
  loadGapFillSources,
  scriptAssetNameFromScriptUrl,
  sha256Hex,
} from './lib/gap-fill.mjs';

const atlas = 'https://api.atlasacademy.io';
const defaultWork = fileURLToPath(new URL('./work/', import.meta.url));
const repoRoot = fileURLToPath(new URL('..', import.meta.url));
const packageName = 'com.aniplex.fategrandorder';
const deviceData = `/storage/emulated/0/Android/data/${packageName}/files/data/d713`;
const defaultSerial = '127.0.0.1:16384';
const decoderScript = fileURLToPath(new URL('./gap_fill/decode.py', import.meta.url));

const usage = [
  'Usage:',
  '  node story_builder/gap-fill.mjs plan <chapter-id> [--work <dir>] [--mumu-serial <serial>]',
  '  node story_builder/gap-fill.mjs approve <chapter-id> --gap-fingerprint <fp> [--work <dir>]',
  '  node story_builder/gap-fill.mjs capture <chapter-id> --gap-fingerprint <fp>',
  '      [--work <dir>] [--mumu-serial <serial>] [--adb <exe>] [--python <exe>] [--keys <file>]',
].join('\n');

class GapFillError extends Error {
  constructor(code, message) {
    super(message);
    this.name = 'GapFillError';
    this.code = code;
  }
}

function json(value) {
  return JSON.stringify(value, null, 2) + '\n';
}

function parseCli(argv) {
  const positional = [];
  const flags = {};
  for (let index = 0; index < argv.length; index++) {
    const value = argv[index];
    if (value.startsWith('--')) {
      const key = value.slice(2);
      const next = argv[++index];
      if (next === undefined || next.startsWith('--')) throw new GapFillError('usage', usage);
      flags[key] = next;
    } else {
      positional.push(value);
    }
  }
  return { positional, flags };
}

async function getJson(url, fetchImpl = fetch) {
  const response = await fetchImpl(url, {
    cache: 'no-store',
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) throw new GapFillError('atlas_error', `HTTP ${response.status} for ${url}`);
  return response.json();
}

function probeUrl(url) {
  const parsed = new URL(url);
  parsed.searchParams.set('gap_fill_probe', String(Date.now()));
  return parsed.href;
}

/**
 * Read-only Atlas script-body check. A body is ready only when both the
 * script metadata and the raw text establish that it is non-empty.
 */
async function probeAtlasScripts(inventory, { fetchImpl = fetch } = {}) {
  const byScript = new Map();
  for (const occurrence of inventory.script_occurrences) {
    if (!byScript.has(occurrence.script_id)) {
      byScript.set(occurrence.script_id, occurrence.script_url);
    }
  }
  const ids = [...byScript.keys()].sort();
  return Promise.all(ids.map(async (scriptId) => {
    const result = {
      script_id: scriptId,
      ready: false,
      script_url: byScript.get(scriptId) ?? null,
      script_size_bytes: 0,
      raw_http_status: null,
      error: null,
    };
    try {
      const meta = await getJson(`${atlas}/nice/JP/script/${scriptId}`, fetchImpl);
      result.script_size_bytes = Number(meta.scriptSizeBytes ?? 0);
      if (typeof meta.script === 'string' && meta.script) result.script_url = meta.script;
      if (result.script_size_bytes > 0 && result.script_url) {
        const raw = await fetchImpl(probeUrl(result.script_url), {
          cache: 'no-store',
          redirect: 'error',
          signal: AbortSignal.timeout(20_000),
        });
        result.raw_http_status = raw.status;
        if (raw.ok) {
          const body = await raw.text();
          result.ready = body.trim().length > 0;
        }
      }
    } catch (error) {
      result.error = error.message;
    }
    return result;
  }));
}

function questIdsForScript(inventory, scriptId) {
  return [...new Set(inventory.script_occurrences
    .filter((occurrence) => occurrence.script_id === scriptId && occurrence.quest_id !== null)
    .map((occurrence) => occurrence.quest_id))];
}

async function loadQuestOpenTimes(inventory, scriptIds, { fetchImpl = fetch } = {}) {
  const questIds = [...new Set(scriptIds.flatMap((scriptId) => questIdsForScript(inventory, scriptId)))];
  const entries = await Promise.all(questIds.map(async (questId) => {
    try {
      const quest = await getJson(`${atlas}/nice/JP/quest/${questId}`, fetchImpl);
      const openedAt = Number(quest.openedAt ?? quest.openAt ?? quest.startedAt);
      return [questId, Number.isFinite(openedAt) ? openedAt : null];
    } catch {
      return [questId, null];
    }
  }));
  return new Map(entries);
}

function missingClassification(inventory, scriptId, openTimes, now) {
  const questIds = questIdsForScript(inventory, scriptId);
  if (!questIds.length) return 'opened';
  const known = questIds.map((questId) => openTimes.get(questId));
  if (known.some((openedAt) => openedAt === null || openedAt === undefined)) return 'opened';
  return known.some((openedAt) => openedAt <= now) ? 'opened' : 'future';
}

function requiredBundlesFor(probeRows) {
  const bundles = new Map();
  for (const row of probeRows) {
    try {
      const assetName = scriptAssetNameFromScriptUrl(row.script_id, row.script_url);
      const deviceFile = deviceFileFromAssetName(assetName);
      const existing = bundles.get(assetName) ?? { asset_name: assetName, device_file: deviceFile, script_ids: [] };
      existing.script_ids.push(row.script_id);
      bundles.set(assetName, existing);
    } catch {
      // A missing resource naming rule is reported by capture as a bounded
      // blocking error rather than guessed here.
    }
  }
  return [...bundles.values()].map((bundle) => ({
    ...bundle,
    script_ids: [...new Set(bundle.script_ids)].sort(),
  })).sort((a, b) => a.asset_name.localeCompare(b.asset_name));
}

/**
 * Read-only gap plan. It is the only command needed before asking the user
 * whether a MuMu root capture may be used.
 */
export async function planGapFill(chapterId, {
  work = defaultWork,
  now = Math.floor(Date.now() / 1000),
  serial = defaultSerial,
  fetchImpl = fetch,
  inventory: providedInventory = null,
} = {}) {
  chapterId = canonicalChapterId(chapterId);
  const workDir = resolve(work);
  const infoBefore = (await getJson(`${atlas}/info`, fetchImpl)).JP;
  const inventory = providedInventory ?? await loadAtlasInventory(chapterId, { work: workDir });
  const probes = await probeAtlasScripts(inventory, { fetchImpl });
  const infoAfter = (await getJson(`${atlas}/info`, fetchImpl)).JP;
  if (!infoBefore?.hash || infoBefore.hash !== infoAfter?.hash ||
      infoBefore.timestamp !== infoAfter?.timestamp) {
    throw new GapFillError('atlas_changed', 'Atlas JP data changed during the gap check. Rerun the plan.');
  }
  const expected = probes.map((row) => row.script_id).sort();
  const ready = probes.filter((row) => row.ready).map((row) => row.script_id).sort();
  const missing = probes.filter((row) => !row.ready);
  const openTimes = await loadQuestOpenTimes(inventory, missing.map((row) => row.script_id), { fetchImpl });
  const gapState = await loadGapFillSources(workDir, chapterId);
  const locallyCovered = new Set([...gapState.sources.keys()].filter((id) => expected.includes(id)));
  const remaining = missing.filter((row) => !locallyCovered.has(row.script_id));
  const actionable = [];
  const future = [];
  for (const row of remaining) {
    const classification = missingClassification(inventory, row.script_id, openTimes, now);
    (classification === 'opened' ? actionable : future).push(row.script_id);
    row.open_state = classification;
  }
  actionable.sort();
  future.sort();
  const actionableRows = remaining.filter((row) => actionable.includes(row.script_id));
  const requiredBundles = requiredBundlesFor(actionableRows);
  const mappedIds = new Set(requiredBundles.flatMap((bundle) => bundle.script_ids));
  const unmappedBundleIds = actionable.filter((scriptId) => !mappedIds.has(scriptId));
  const atlasGap = missing.map((row) => row.script_id).sort();
  const tsvReady = remaining.length === 0;
  const needsMumuApproval = actionable.length > 0 && unmappedBundleIds.length === 0;
  const fingerprint = actionable.length
    ? gapFingerprint({
      chapterId,
      atlasRevision: infoAfter,
      expectedScriptIds: expected,
      missingScriptIds: actionable,
    })
    : null;
  return {
    ok: true,
    read_only: true,
    chapter_id: chapterId,
    checked_at_utc: new Date().toISOString(),
    atlas_revision: { hash: infoAfter.hash, timestamp: infoAfter.timestamp },
    expected_script_count: expected.length,
    expected_script_ids: expected,
    atlas_ready_script_count: ready.length,
    atlas_ready_script_ids: ready,
    atlas_missing_script_ids: atlasGap,
    locally_covered_script_ids: [...locallyCovered].sort(),
    remaining_missing_script_ids: remaining.map((row) => row.script_id).sort(),
    actionable_missing_script_ids: actionable,
    future_placeholder_script_ids: future,
    needs_mumu_approval: needsMumuApproval,
    tsv_ready: tsvReady,
    next_gate: unmappedBundleIds.length ? 'blocked_bundle_mapping'
      : actionable.length > 0 ? 'approve mumu gap-fill' : tsvReady ? 'approve tsv' : 'wait_for_release',
    gap_fingerprint: fingerprint,
    gap_state: { session_default_serial: serial },
    required_bundles: requiredBundles,
    unmapped_bundle_script_ids: unmappedBundleIds,
    local_snapshots: gapState.snapshots.map((snapshot) => ({
      snapshot_id: snapshot.snapshotId,
      target_script_ids: [...snapshot.targets.keys()].sort(),
      covers_current_missing: [...snapshot.targets.keys()].filter((id) => atlasGap.includes(id)).sort(),
    })),
    rejected_snapshots: gapState.rejected,
    probes: probes.map((row) => ({
      script_id: row.script_id,
      ready: row.ready,
      script_size_bytes: row.script_size_bytes,
      raw_http_status: row.raw_http_status,
      error: row.error,
    })),
  };
}

export async function approveGapFill(chapterId, gapFingerprintValue, {
  work = defaultWork,
  serial = defaultSerial,
  fetchImpl = fetch,
  inventory: providedInventory = null,
  now = undefined,
} = {}) {
  if (!gapFingerprintValue) throw new GapFillError('usage', '--gap-fingerprint is required');
  chapterId = canonicalChapterId(chapterId);
  const workDir = resolve(work);
  const plan = await planGapFill(chapterId, {
    work: workDir, serial, fetchImpl, inventory: providedInventory, now,
  });
  if (!plan.needs_mumu_approval) {
    throw new GapFillError('no_approval_needed', 'No actionable MuMu gap remains. Use the current plan next_gate.');
  }
  if (plan.gap_fingerprint !== gapFingerprintValue) {
    throw new GapFillError('scope_changed', 'The Atlas gap scope changed. Run plan again and request fresh approval.');
  }
  const approvalsDir = join(workDir, 'gap-fill', chapterId, 'approvals');
  mkdirSync(approvalsDir, { recursive: true });
  const approvalPath = join(approvalsDir, `${gapFingerprintValue}.json`);
  const approval = {
    schema_version: 1,
    chapter_id: chapterId,
    gap_fingerprint: gapFingerprintValue,
    approved_script_ids: plan.actionable_missing_script_ids,
    approved_bundle_device_files: plan.required_bundles.map((bundle) => bundle.device_file),
    mumu_serial: serial,
    scope: 'One read-only root adb capture from the dedicated local MuMu instance; listed script bundles only.',
    status: 'approved',
    approved_at_utc: new Date().toISOString(),
    single_use: true,
  };
  writeFileSync(approvalPath, json(approval), 'utf8');
  return {
    ok: true,
    chapter_id: chapterId,
    gap_fingerprint: gapFingerprintValue,
    approved_script_ids: approval.approved_script_ids,
    approval_path: approvalPath,
    note: 'Record this approval only after the user explicitly approved the MuMu gap-fill scope.',
  };
}

function commandText(value) {
  return Buffer.isBuffer(value) ? value.toString('utf8') : String(value ?? '');
}

function runCommand(command, args, { binary = false, timeout = 30_000 } = {}) {
  const result = spawnSync(command, args, {
    encoding: binary ? undefined : 'utf8',
    maxBuffer: 64 * 1024 * 1024,
    timeout,
  });
  return {
    status: result.status,
    stdout: result.stdout ?? (binary ? Buffer.alloc(0) : ''),
    stderr: result.stderr ?? (binary ? Buffer.alloc(0) : ''),
    error: result.error ?? null,
  };
}

function firstExisting(candidates) {
  for (const candidate of candidates.filter(Boolean)) {
    if (!isAbsolute(candidate)) return candidate;
    if (existsSync(candidate)) return candidate;
  }
  return null;
}

function findAdb(explicit) {
  const programFiles = process.env.ProgramFiles;
  const localAppData = process.env.LOCALAPPDATA;
  return firstExisting([
    explicit,
    process.env.FGO_ADB,
    programFiles && join(programFiles, 'Netease', 'MuMu', 'nx_main', 'adb.exe'),
    programFiles && join(programFiles, 'Netease', 'MuMu', 'nx_device', '15.0', 'shell', 'adb.exe'),
    programFiles && join(programFiles, 'Netease', 'MuMuPlayer-12.0', 'shell', 'adb.exe'),
    localAppData && join(localAppData, 'Programs', 'MuMu', 'adb.exe'),
    'adb',
  ]);
}

function findPython(explicit) {
  return firstExisting([
    explicit,
    process.env.FGO_GAPFILL_PYTHON,
    join(repoRoot, 'story_builder', 'gap_fill', '.venv', 'Scripts', 'python.exe'),
    join(repoRoot, 'temp', 'gap-fill-tools', 'venv', 'Scripts', 'python.exe'),
    'python',
  ]);
}

function findKeysFile(explicit) {
  if (explicit) return resolve(explicit);
  if (process.env.FGO_GAPFILL_KEYS) return resolve(process.env.FGO_GAPFILL_KEYS);
  const dir = join(repoRoot, 'story_assets', 'keys');
  if (!existsSync(dir)) return null;
  const files = readdirSync(dir).filter((name) => name.endsWith('.json'))
    .sort((a, b) => b.localeCompare(a, undefined, { numeric: true }));
  return files.length ? join(dir, files[0]) : null;
}

function readKeyTable(file) {
  if (!file || !existsSync(file)) {
    throw new GapFillError('keys_missing', 'No local assetbundle key table was found.');
  }
  const parsed = JSON.parse(readFileSync(file, 'utf8'));
  const keys = parsed.keys ?? parsed;
  if (!keys || typeof keys !== 'object' || Array.isArray(keys)) {
    throw new GapFillError('keys_invalid', 'Unsupported key table shape: ' + file);
  }
  return { file, version: parsed.version ?? null, keys };
}

function adbFailure(result, action) {
  const detail = commandText(result.stderr).trim() || commandText(result.stdout).trim() ||
    result.error?.message || 'unknown error';
  return new GapFillError('adb_error', `${action} failed: ${detail}`);
}

function cleanErrorOutput(text) {
  return String(text ?? '').replace(/\r/g, '').trim().slice(0, 1000);
}

function captureTimestamp() {
  return new Date().toISOString().replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z');
}

export async function captureGapFill(chapterId, gapFingerprintValue, {
  work = defaultWork,
  serial = defaultSerial,
  adb = null,
  python = null,
  keys = null,
  timeout = 30_000,
} = {}) {
  if (!gapFingerprintValue) throw new GapFillError('usage', '--gap-fingerprint is required');
  chapterId = canonicalChapterId(chapterId);
  const workDir = resolve(work);
  const approvalPath = join(workDir, 'gap-fill', chapterId, 'approvals', `${gapFingerprintValue}.json`);
  if (!existsSync(approvalPath)) {
    throw new GapFillError('approval_required', 'No approval record exists. Ask the user to approve the MuMu gap-fill scope before capture.');
  }
  const approval = JSON.parse(readFileSync(approvalPath, 'utf8'));
  if (approval.chapter_id !== chapterId || approval.gap_fingerprint !== gapFingerprintValue ||
      approval.status !== 'approved' || !Array.isArray(approval.approved_script_ids) ||
      !approval.approved_script_ids.length) {
    throw new GapFillError('approval_invalid', 'The MuMu gap-fill approval is not usable for this scope.');
  }
  if (!isLocalAdbSerial(serial)) {
    throw new GapFillError('unsafe_serial', 'MuMu capture accepts only a loopback ADB endpoint or an Android emulator serial.');
  }
  if (approval.mumu_serial && approval.mumu_serial !== serial) {
    throw new GapFillError('scope_changed', 'The MuMu serial differs from the approved instance. Request a fresh approval.');
  }

  const plan = await planGapFill(chapterId, { work: workDir, serial });
  if (!plan.needs_mumu_approval) {
    throw new GapFillError('scope_changed', 'No actionable gap remains in the current plan. Rerun plan before capture.');
  }
  if (plan.gap_fingerprint !== gapFingerprintValue ||
      JSON.stringify(plan.actionable_missing_script_ids) !== JSON.stringify(approval.approved_script_ids)) {
    throw new GapFillError('scope_changed', 'The approved IDs or Atlas revision changed. Request a fresh approval.');
  }
  const mappedIds = new Set(plan.required_bundles.flatMap((bundle) => bundle.script_ids));
  const unmapped = approval.approved_script_ids.filter((scriptId) => !mappedIds.has(scriptId));
  if (unmapped.length) {
    throw new GapFillError('bundle_unknown', 'Could not map these scripts to a script bundle: ' + unmapped.join(', '));
  }

  const adbPath = findAdb(adb);
  if (!adbPath) throw new GapFillError('adb_missing', 'adb was not found. Pass --adb or set FGO_ADB.');
  const pythonPath = findPython(python);
  if (!pythonPath) throw new GapFillError('python_missing', 'Python was not found. Pass --python or set FGO_GAPFILL_PYTHON.');
  const keyTable = readKeyTable(findKeysFile(keys));
  for (const bundle of plan.required_bundles) {
    if (!keyTable.keys[bundle.device_file]) {
      throw new GapFillError('key_missing', `The local key table does not cover bundle ${bundle.device_file}.`);
    }
  }

  const baseDir = join(workDir, 'gap-fill', chapterId);
  mkdirSync(baseDir, { recursive: true });
  let snapshotId = captureTimestamp();
  for (let suffix = 2; existsSync(join(baseDir, snapshotId)); suffix++) {
    snapshotId = `${captureTimestamp()}-${suffix}`;
  }
  const snapshotDir = join(baseDir, snapshotId);
  const tempDir = join(baseDir, `.tmp-${process.pid}-${Date.now()}`);
  mkdirSync(join(tempDir, 'captures'), { recursive: true });
  mkdirSync(join(tempDir, 'scripts_ja'), { recursive: true });

  try {
    if (serial.includes(':')) runCommand(adbPath, ['connect', serial], { timeout });
    runCommand(adbPath, ['-s', serial, 'root'], { timeout });
    await new Promise((resolveWait) => setTimeout(resolveWait, 800));
    if (serial.includes(':')) runCommand(adbPath, ['connect', serial], { timeout });
    const state = runCommand(adbPath, ['-s', serial, 'get-state'], { timeout });
    if (state.status !== 0 || !/device/.test(commandText(state.stdout))) {
      throw adbFailure(state, 'MuMu connection');
    }
    const uidResult = runCommand(adbPath, ['-s', serial, 'shell', 'id'], { timeout });
    const uid = commandText(uidResult.stdout).trim();
    const rootActive = /\buid=0\(root\)/.test(uid);
    const androidRelease = commandText(runCommand(adbPath, ['-s', serial, 'shell', 'getprop', 'ro.build.version.release'], { timeout }).stdout).trim();
    const packageDump = commandText(runCommand(adbPath, ['-s', serial, 'shell', 'dumpsys', 'package', packageName], { timeout }).stdout);
    const gameVersion = /versionName=([^\s]+)/.exec(packageDump)?.[1] ?? null;

    const bundles = [];
    for (const bundle of plan.required_bundles) {
      if (!bundle.device_file || !bundle.asset_name) {
        throw new GapFillError('bundle_unknown', 'Could not derive the script bundle filename for the missing scripts.');
      }
      const remote = `${deviceData}/${bundle.device_file}`;
      const pulled = runCommand(adbPath, ['-s', serial, 'exec-out', 'cat', remote], {
        binary: true,
        timeout: 60_000,
      });
      if (pulled.status !== 0 || !pulled.stdout?.length) {
        const detail = cleanErrorOutput(commandText(pulled.stderr));
        if (/No such file|not found|does not exist/i.test(detail)) {
          throw new GapFillError('needs_download', `The target script bundle is not downloaded in MuMu (${bundle.asset_name}). Open the relevant story in FGO normally, then retry the approved capture.`);
        }
        if (/Permission denied|Operation not permitted/i.test(detail) && !rootActive) {
          throw new GapFillError('root_required', 'MuMu did not grant read access. Enable root in the dedicated MuMu instance and retry the approved capture.');
        }
        throw adbFailure(pulled, `reading ${bundle.asset_name}`);
      }
      const filePath = join(tempDir, 'captures', bundle.device_file);
      writeFileSync(filePath, pulled.stdout);
      bundles.push({
        asset_name: bundle.asset_name,
        device_file: bundle.device_file,
        bytes: pulled.stdout.length,
        sha256: sha256Hex(pulled.stdout),
        script_ids: bundle.script_ids,
      });

      const decoded = runCommand(pythonPath, [
        decoderScript,
        '--bundle', filePath,
        '--bundle-filename', bundle.device_file,
        '--keys', keyTable.file,
        '--targets', bundle.script_ids.join(','),
        '--out-dir', join(tempDir, 'scripts_ja'),
      ], { timeout: 120_000 });
      if (decoded.status !== 0) {
        const reason = cleanErrorOutput(commandText(decoded.stderr) || commandText(decoded.stdout));
        throw new GapFillError('decode_failed', `Script decoding failed: ${reason}`);
      }
    }

    const targets = [];
    const validationRows = [];
    for (const scriptId of approval.approved_script_ids) {
      const file = scriptId + '.txt';
      const scriptPath = join(tempDir, 'scripts_ja', file);
      if (!existsSync(scriptPath)) {
        throw new GapFillError('target_missing', `The decoder did not produce script ${scriptId}.`);
      }
      const bytes = readFileSync(scriptPath);
      const text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
      let entries;
      try {
        entries = parseJapaneseScript(scriptId, text);
      } catch (error) {
        throw new GapFillError('parse_failed', `${scriptId}: ${error.message}`);
      }
      if (!entries.length) throw new GapFillError('parse_failed', `${scriptId}: parsed to zero entries`);
      const bundle = bundles.find((item) => item.script_ids.includes(scriptId));
      targets.push({
        script_id: scriptId,
        file,
        bytes: bytes.length,
        sha256: sha256Hex(bytes),
        chars: text.length,
        lines: text.split(/\r\n|\r|\n/).length,
        starts_with_bom: text.startsWith('\uFEFF'),
        crlf_lines: (text.match(/\r\n/g) ?? []).length,
        bundle_device_file: bundle?.device_file ?? null,
        bundle_asset_name: bundle?.asset_name ?? null,
      });
      validationRows.push({
        script_id: scriptId,
        bytes: bytes.length,
        sha256: sha256Hex(bytes),
        parsed_entries: entries.length,
        dialogue: entries.filter((entry) => entry.type === 'dialogue').length,
        choice: entries.filter((entry) => entry.type === 'choice').length,
      });
    }
    const dialogueCount = validationRows.reduce((sum, row) => sum + row.dialogue, 0);
    const choiceCount = validationRows.reduce((sum, row) => sum + row.choice, 0);
    const validation = {
      schema_version: 1,
      checked_at_utc: new Date().toISOString(),
      all_targets_present: targets.length === approval.approved_script_ids.length,
      all_nonempty: targets.every((row) => row.bytes > 0),
      all_parse_ok: targets.length === approval.approved_script_ids.length,
      total_entries: dialogueCount + choiceCount,
      dialogue_entries: dialogueCount,
      choice_entries: choiceCount,
      rows: validationRows,
    };
    const extraction = {
      schema_version: 1,
      snapshot_id: snapshotId,
      chapter_id: chapterId,
      region: 'JP',
      event_id: /^event-(\d+)$/.exec(chapterId)?.[1] ? Number(/^event-(\d+)$/.exec(chapterId)[1]) : null,
      gap_fingerprint: gapFingerprintValue,
      captured_at_utc: new Date().toISOString(),
      provider: 'mumu_local_bundle',
      emulator: {
        transport: 'adb loopback',
        serial,
        android_release: androidRelease || null,
        game_package: packageName,
        game_version: gameVersion,
        root_attempted: true,
        uid: uid || null,
        root_active: rootActive,
      },
      bundle: bundles.length === 1 ? bundles[0] : undefined,
      bundles,
      key_table: {
        file: keyTable.file.replaceAll('\\', '/').split('/').pop(),
        table_version: keyTable.version,
        bundle_entries_present: true,
      },
      decoder: { tool: 'story_builder/gap_fill/decode.py', unitypy: '1.25.4' },
      targets,
      written_at_utc: new Date().toISOString(),
    };
    writeFileSync(join(tempDir, 'extraction.json'), json(extraction), 'utf8');
    writeFileSync(join(tempDir, 'validation.json'), json(validation), 'utf8');
    renameSync(tempDir, snapshotDir);

    const fulfilled = {
      ...approval,
      status: 'fulfilled',
      fulfilled_at_utc: new Date().toISOString(),
      snapshot_id: snapshotId,
      snapshot_dir: snapshotId,
    };
    writeFileSync(approvalPath, json(fulfilled), 'utf8');
    return {
      ok: true,
      chapter_id: chapterId,
      snapshot_id: snapshotId,
      snapshot_path: snapshotDir,
      captured_script_ids: approval.approved_script_ids,
      validation,
      extraction: {
        bundles: bundles.map((bundle) => ({ asset_name: bundle.asset_name, sha256: bundle.sha256, bytes: bundle.bytes })),
        targets: targets.map((target) => ({ script_id: target.script_id, sha256: target.sha256, bytes: target.bytes })),
      },
    };
  } catch (error) {
    rmSync(tempDir, { recursive: true, force: true });
    if (error instanceof GapFillError) throw error;
    throw new GapFillError('capture_failed', error.message);
  }
}

async function main(argv) {
  if (!argv.length) throw new GapFillError('usage', usage);
  const [action, ...rest] = argv;
  const { positional, flags } = parseCli(rest);
  const chapterId = positional[0];
  if (!chapterId) throw new GapFillError('usage', usage);
  const work = resolve(flags.work ?? defaultWork);
  const serial = flags['mumu-serial'] ?? defaultSerial;
  if (action === 'plan') {
    const now = flags.now === undefined ? undefined : Number(flags.now);
    console.log(JSON.stringify(await planGapFill(chapterId, { work, serial, now }), null, 2));
    return;
  }
  if (action === 'approve') {
    if (!flags['gap-fingerprint']) throw new GapFillError('usage', usage);
    console.log(JSON.stringify(await approveGapFill(chapterId, flags['gap-fingerprint'], { work, serial }), null, 2));
    return;
  }
  if (action === 'capture') {
    if (!flags['gap-fingerprint']) throw new GapFillError('usage', usage);
    console.log(JSON.stringify(await captureGapFill(chapterId, flags['gap-fingerprint'], {
      work, serial, adb: flags.adb, python: flags.python, keys: flags.keys,
    }), null, 2));
    return;
  }
  throw new GapFillError('usage', usage);
}

const isEntryPoint = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntryPoint) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(json({ ok: false, error: error.code ?? 'error', message: error.message }));
    process.exitCode = 1;
  });
}
