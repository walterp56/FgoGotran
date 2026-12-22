import { createHash } from 'node:crypto';
import { readFile, readdir } from 'node:fs/promises';
import { basename, join } from 'node:path';
import { parseJapaneseScript } from '../japanese-script.mjs';

const utf8 = new TextDecoder('utf-8', { fatal: true });
const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

export function sha256Hex(value) {
  return sha256(Buffer.isBuffer(value) ? value : Buffer.from(String(value), 'utf8'));
}

export function canonicalChapterId(value) {
  const raw = String(value ?? '').trim();
  return /^\d+$/.test(raw) ? 'event-' + raw : raw;
}

/**
 * Fingerprint the exact Atlas revision and unresolved script scope a user is
 * asked to approve. Sorting makes it insensitive to API ordering.
 */
export function gapFingerprint({ chapterId, atlasRevision, expectedScriptIds, missingScriptIds }) {
  const normalized = {
    schema: 'story-gap-approval-v1',
    chapter_id: String(chapterId),
    atlas_hash: String(atlasRevision?.hash ?? ''),
    atlas_timestamp: atlasRevision?.timestamp ?? null,
    expected_script_ids: [...new Set(expectedScriptIds.map(String))].sort(),
    missing_script_ids: [...new Set(missingScriptIds.map(String))].sort(),
  };
  return sha256(Buffer.from(JSON.stringify(normalized), 'utf8'));
}

/**
 * Atlas JP script URLs identify the ScriptActionEncrypt resource group in
 * their directory path, e.g. /JP/Script/94/9416/<id>.txt -> 94/9416.
 */
export function scriptAssetNameFromScriptUrl(scriptId, scriptUrl) {
  const parts = new URL(scriptUrl).pathname.split('/').filter(Boolean).map(decodeURIComponent);
  if (parts.at(-1) !== scriptId + '.txt') {
    throw new Error('Atlas script ' + scriptId + ' URL does not end with its script file name');
  }
  const scriptAt = parts.indexOf('Script');
  const dirs = scriptAt >= 0 ? parts.slice(scriptAt + 1, -1) : [];
  if (!dirs.length) throw new Error('Atlas script ' + scriptId + ' URL has no resource group');
  return ['ScriptActionEncrypt', ...dirs].join('/');
}

/**
 * FGO caches a script bundle as SHA-1(asset-name-with-@-and-.unity3d) XOR 0xaa.
 * This is the same filename scheme used by story_assets/tools/import-assetbundle-keys.mjs.
 */
export function deviceFileFromAssetName(assetName) {
  if (typeof assetName !== 'string' || !assetName.trim()) {
    throw new Error('An AssetStorage asset name is required');
  }
  const logical = assetName.endsWith('.unity3d')
    ? assetName
    : assetName.replaceAll('/', '@') + '.unity3d';
  const digest = createHash('sha1').update(Buffer.from(logical, 'utf8')).digest();
  return Buffer.from(digest.map((byte) => byte ^ 0xaa)).toString('hex') + '.bin';
}

/**
 * Root capture is restricted to a local Android emulator transport. Reject
 * network hosts before any adb command is allowed to run.
 */
export function isLocalAdbSerial(serial) {
  return typeof serial === 'string' &&
    (/^(?:127(?:\.\d{1,3}){3}|localhost):\d+$/.test(serial) ||
      /^emulator-\d+$/.test(serial));
}

function snapshotBundles(extraction) {
  if (Array.isArray(extraction.bundles) && extraction.bundles.length) {
    return extraction.bundles;
  }
  return extraction.bundle && typeof extraction.bundle === 'object' ? [extraction.bundle] : [];
}

/**
 * Load only snapshots whose manifest, script files, hashes, UTF-8 and grammar
 * all verify. A malformed or stale snapshot never contributes source text.
 */
export async function loadVerifiedGapSnapshots(workDir, chapterId) {
  const root = join(workDir, 'gap-fill', chapterId);
  const snapshots = [];
  const rejected = [];
  let entries;
  try {
    entries = await readdir(root, { withFileTypes: true });
  } catch (error) {
    if (error.code === 'ENOENT') return { snapshots, rejected };
    throw error;
  }

  for (const entry of entries.filter((item) => item.isDirectory() && item.name !== 'approvals')
    .sort((a, b) => b.name.localeCompare(a.name))) {
    const dir = join(root, entry.name);
    try {
      const extraction = JSON.parse(await readFile(join(dir, 'extraction.json'), 'utf8'));
      const validation = JSON.parse(await readFile(join(dir, 'validation.json'), 'utf8'));
      if (!validation.all_targets_present || !validation.all_nonempty || !validation.all_parse_ok) {
        throw new Error('validation.json does not mark all targets verified');
      }
      const bundles = snapshotBundles(extraction);
      if (!bundles.length) throw new Error('snapshot has no bundle metadata');
      if (!Array.isArray(extraction.targets) || !extraction.targets.length) {
        throw new Error('snapshot has no targets');
      }
      const targets = new Map();
      for (const target of extraction.targets) {
        if (typeof target?.script_id !== 'string' || !/^\d+$/.test(target.script_id)) {
          throw new Error('snapshot contains an invalid script_id');
        }
        const file = target.file || target.script_id + '.txt';
        if (basename(file) !== file || file !== target.script_id + '.txt') {
          throw new Error('snapshot contains an unsafe target filename');
        }
        const bytes = await readFile(join(dir, 'scripts_ja', file));
        if (!bytes.length) throw new Error(target.script_id + ': snapshot script is empty');
        if (target.bytes !== undefined && Number(target.bytes) !== bytes.length) {
          throw new Error(target.script_id + ': snapshot byte count mismatch');
        }
        if (target.sha256 && sha256(bytes) !== target.sha256) {
          throw new Error(target.script_id + ': snapshot SHA-256 mismatch');
        }
        const text = utf8.decode(bytes);
        const entries = parseJapaneseScript(target.script_id, text);
        if (!entries.length) throw new Error(target.script_id + ': snapshot parsed to zero entries');
        const bundle = bundles.find((item) => item.device_file === target.bundle_device_file) ??
          (bundles.length === 1 ? bundles[0] : null);
        if (!bundle) throw new Error(target.script_id + ': no bundle metadata for target');
        if (targets.has(target.script_id)) throw new Error('duplicate script_id in snapshot');
        targets.set(target.script_id, {
          scriptId: target.script_id,
          file,
          bytes,
          sha256: sha256(bytes),
          text,
          bundle,
          extraction: target,
          parsedEntries: entries.length,
        });
      }
      snapshots.push({
        snapshotId: extraction.snapshot_id || entry.name,
        dir,
        extraction,
        validation,
        bundles,
        targets,
      });
    } catch (error) {
      if (error.code === 'ENOENT') continue;
      rejected.push({ name: entry.name, reason: error.message });
    }
  }
  return { snapshots, rejected };
}

/**
 * Choose the newest verified snapshot target for each script ID.
 */
export async function loadGapFillSources(workDir, chapterId) {
  const { snapshots, rejected } = await loadVerifiedGapSnapshots(workDir, chapterId);
  const sources = new Map();
  for (const snapshot of snapshots) {
    for (const [scriptId, target] of snapshot.targets) {
      if (!sources.has(scriptId)) sources.set(scriptId, { ...target, snapshot });
    }
  }
  return { sources, snapshots, rejected };
}
