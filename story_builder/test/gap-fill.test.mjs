import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  deviceFileFromAssetName,
  gapFingerprint,
  isLocalAdbSerial,
  loadVerifiedGapSnapshots,
  scriptAssetNameFromScriptUrl,
  sha256Hex,
} from '../lib/gap-fill.mjs';
import { canonicalQuestsForWar, downloadSources } from '../story-library.mjs';
import { approveGapFill, captureGapFill, planGapFill } from '../gap-fill.mjs';

const SCRIPT = '＄01\n＠A\nテスト\n[k]\n';

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'fgo-gap-fill-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function writeSnapshot(work, chapterId, snapshotId, scriptIds) {
  const snapshot = join(work, 'gap-fill', chapterId, snapshotId);
  mkdirSync(join(snapshot, 'scripts_ja'), { recursive: true });
  const bytes = Buffer.from(SCRIPT, 'utf8');
  const sha = sha256Hex(bytes);
  for (const id of scriptIds) writeFileSync(join(snapshot, 'scripts_ja', id + '.txt'), bytes);
  const bundle = {
    asset_name: 'ScriptActionEncrypt/94/9416',
    device_file: deviceFileFromAssetName('ScriptActionEncrypt/94/9416'),
    bytes: 1234,
    sha256: 'b'.repeat(64),
    script_ids: scriptIds,
  };
  writeFileSync(join(snapshot, 'extraction.json'), JSON.stringify({
    schema_version: 1,
    snapshot_id: snapshotId,
    chapter_id: chapterId,
    bundle,
    targets: scriptIds.map((script_id) => ({
      script_id,
      file: script_id + '.txt',
      bytes: bytes.length,
      sha256: sha,
    })),
  }));
  writeFileSync(join(snapshot, 'validation.json'), JSON.stringify({
    all_targets_present: true,
    all_nonempty: true,
    all_parse_ok: true,
  }));
  return snapshot;
}

function responseJson(value, status = 200) {
  return new Response(JSON.stringify(value), {
    status,
    headers: { 'content-type': 'application/json' },
  });
}

test('resource-name mapping matches the proven MuMu bundle and restricts adb to local emulators', () => {
  assert.equal(
    deviceFileFromAssetName('ScriptActionEncrypt/94/9416'),
    '38971c48cb9d221f5937833b891f64b2c00eb831.bin',
  );
  assert.equal(
    scriptAssetNameFromScriptUrl(
      '9416540510',
      'https://static.atlasacademy.io/JP/Script/94/9416/9416540510.txt',
    ),
    'ScriptActionEncrypt/94/9416',
  );
  assert.equal(scriptAssetNameFromScriptUrl(
    '9416540510',
    'https://static.atlasacademy.io/JP/Script/94/9416/9416540510.txt',
  ).replaceAll('/', '@') + '.unity3d', 'ScriptActionEncrypt@94@9416.unity3d');
  assert.equal(isLocalAdbSerial('127.0.0.1:16384'), true);
  assert.equal(isLocalAdbSerial('localhost:5555'), true);
  assert.equal(isLocalAdbSerial('emulator-5554'), true);
  assert.equal(isLocalAdbSerial('192.168.1.44:5555'), false);
  assert.equal(isLocalAdbSerial('example.com:5555'), false);
});

test('gap fingerprint is stable across ordering but binds revision and missing IDs', () => {
  const base = {
    chapterId: 'event-80646',
    atlasRevision: { hash: '0be78e', timestamp: 2751 },
    expectedScriptIds: ['3', '1', '2'],
    missingScriptIds: ['2', '1'],
  };
  assert.equal(gapFingerprint(base), gapFingerprint({
    ...base,
    expectedScriptIds: ['1', '2', '3'],
    missingScriptIds: ['1', '2'],
  }));
  assert.notEqual(gapFingerprint(base), gapFingerprint({ ...base, missingScriptIds: ['1'] }));
  assert.notEqual(gapFingerprint(base), gapFingerprint({
    ...base,
    atlasRevision: { hash: 'ff0000', timestamp: 2752 },
  }));
});

test('canonical quest selection excludes the duplicate alternate Section 4 quest', () => {
  const phase = (scriptId) => [{ phase: 1, scripts: [{ scriptId }] }];
  const canonical = {
    id: 94165404, name: '第四節', type: 'main', phaseScripts: phase('9416540410'),
    releaseConditions: [],
  };
  const duplicate = {
    id: 94165490, name: '第四節', type: 'main', phaseScripts: phase('9416540410'),
    releaseConditions: [],
  };
  const next = {
    id: 94165405, name: '第五節', type: 'main', phaseScripts: phase('9416540510'),
    releaseConditions: [{ type: 'questClear', targetId: 94165404 }],
  };
  const emptyA = { id: 94165407, name: '未開放', type: 'main', phaseScripts: [], releaseConditions: [] };
  const emptyB = { id: 94165510, name: '未開放', type: 'main', phaseScripts: [], releaseConditions: [] };
  const { quests, excluded } = canonicalQuestsForWar({
    spots: [{ quests: [canonical, duplicate, next, emptyA, emptyB] }],
  });
  assert.deepEqual(quests.map((quest) => quest.id), [94165404, 94165405, 94165407, 94165510]);
  assert.deepEqual(excluded, [{
    quest_id: 94165490,
    kept_quest_id: 94165404,
    script_ids: ['9416540410'],
  }]);
});

test('only fully verified gap snapshots contribute local script bodies', async (t) => {
  const work = fixture(t);
  writeSnapshot(work, 'event-80646', '20261222T141115Z', ['111', '222']);
  const loaded = await loadVerifiedGapSnapshots(work, 'event-80646');
  assert.equal(loaded.rejected.length, 0);
  assert.equal(loaded.snapshots.length, 1);
  assert.deepEqual([...loaded.snapshots[0].targets.keys()], ['111', '222']);
  assert.equal(loaded.snapshots[0].targets.get('111').parsedEntries, 1);

  const bad = writeSnapshot(work, 'event-80646', '20261223T000000Z', ['333']);
  writeFileSync(join(bad, 'validation.json'), JSON.stringify({
    all_targets_present: true, all_nonempty: true, all_parse_ok: false,
  }));
  const loadedAgain = await loadVerifiedGapSnapshots(work, 'event-80646');
  assert.equal(loadedAgain.snapshots.length, 1);
  assert.equal(loadedAgain.rejected.length, 1);
  assert.equal(loadedAgain.rejected[0].name, '20261223T000000Z');
});

test('plan classifies opened missing scripts for approval and defers future placeholders', async (t) => {
  const work = fixture(t);
  const inventory = {
    story_library_id: 'event-80646',
    region: 'JP',
    script_occurrences: [
      { war_id: 1, quest_id: 101, phase: 1, script_slot: 1, script_id: '111',
        script_url: 'https://static.atlasacademy.io/JP/Script/94/9416/111.txt' },
      { war_id: 1, quest_id: 102, phase: 1, script_slot: 1, script_id: '222',
        script_url: 'https://static.atlasacademy.io/JP/Script/94/9416/222.txt' },
      { war_id: 1, quest_id: 103, phase: 1, script_slot: 1, script_id: '333',
        script_url: 'https://static.atlasacademy.io/JP/Script/94/9416/333.txt' },
    ],
  };
  const info = { JP: { hash: 'abc123', timestamp: 1000 } };
  const fetchImpl = async (url) => {
    const value = String(url);
    if (value.endsWith('/info')) return responseJson(info);
    if (value.includes('/nice/JP/script/111')) return responseJson({
      scriptId: '111', scriptSizeBytes: 20,
      script: 'https://static.atlasacademy.io/JP/Script/94/9416/111.txt',
    });
    if (value.includes('/nice/JP/script/222')) return responseJson({
      scriptId: '222', scriptSizeBytes: 0,
      script: 'https://static.atlasacademy.io/JP/Script/94/9416/222.txt',
    });
    if (value.includes('/nice/JP/script/333')) return responseJson({
      scriptId: '333', scriptSizeBytes: 0,
      script: 'https://static.atlasacademy.io/JP/Script/94/9416/333.txt',
    });
    if (value.includes('/nice/JP/quest/101')) return responseJson({ openedAt: 900 });
    if (value.includes('/nice/JP/quest/102')) return responseJson({ openedAt: 900 });
    if (value.includes('/nice/JP/quest/103')) return responseJson({ openedAt: 2000 });
    if (value.includes('/Script/94/9416/111.txt')) return new Response(SCRIPT, { status: 200 });
    return new Response('', { status: 404 });
  };

  const first = await planGapFill('event-80646', {
    work, now: 1000, fetchImpl, inventory,
  });
  assert.equal(first.expected_script_count, 3);
  assert.deepEqual(first.atlas_ready_script_ids, ['111']);
  assert.deepEqual(first.actionable_missing_script_ids, ['222']);
  assert.deepEqual(first.future_placeholder_script_ids, ['333']);
  assert.equal(first.needs_mumu_approval, true);
  assert.equal(first.tsv_ready, false);
  assert.equal(first.next_gate, 'approve mumu gap-fill');
  assert.match(first.gap_fingerprint, /^[a-f0-9]{64}$/);
  assert.equal(first.required_bundles[0].device_file, deviceFileFromAssetName('ScriptActionEncrypt/94/9416'));

  const approval = await approveGapFill('event-80646', first.gap_fingerprint, {
    work, fetchImpl, inventory, now: 1000,
  });
  assert.deepEqual(approval.approved_script_ids, ['222']);
  const record = JSON.parse(readFileSync(approval.approval_path, 'utf8'));
  assert.equal(record.status, 'approved');
  assert.equal(record.gap_fingerprint, first.gap_fingerprint);
  await assert.rejects(
    () => captureGapFill('event-80646', first.gap_fingerprint, {
      work, serial: '192.168.1.10:5555',
    }),
    (error) => error.code === 'unsafe_serial',
  );
  await assert.rejects(
    () => captureGapFill('event-80646', first.gap_fingerprint, {
      work, serial: '127.0.0.1:5555',
    }),
    (error) => error.code === 'scope_changed',
  );

  writeSnapshot(work, 'event-80646', '20261223T000001Z', ['222']);
  const second = await planGapFill('event-80646', {
    work, now: 1000, fetchImpl, inventory,
  });
  assert.deepEqual(second.locally_covered_script_ids, ['222']);
  assert.equal(second.needs_mumu_approval, false);
  assert.equal(second.tsv_ready, false);
  assert.equal(second.next_gate, 'wait_for_release');

  writeSnapshot(work, 'event-80646', '20261223T000002Z', ['333']);
  const third = await planGapFill('event-80646', {
    work, now: 1000, fetchImpl, inventory,
  });
  assert.equal(third.needs_mumu_approval, false);
  assert.equal(third.tsv_ready, true);
  assert.equal(third.next_gate, 'approve tsv');
});

test('prepare fallback records local provenance only when Atlas cannot supply the body', async () => {
  const gapText = SCRIPT;
  const bytes = Buffer.from(gapText, 'utf8');
  const url = 'https://static.atlasacademy.io/JP/Script/94/9416/222.txt';
  const inventory = {
    story_library_id: 'event-80646',
    script_occurrences: [{ script_id: '222', script_url: url }],
  };
  const gap = {
    bytes,
    text: gapText,
    sha256: sha256Hex(bytes),
    snapshot: { snapshotId: 'snap-1' },
    bundle: {
      asset_name: 'ScriptActionEncrypt/94/9416',
      device_file: deviceFileFromAssetName('ScriptActionEncrypt/94/9416'),
      sha256: 'a'.repeat(64),
    },
  };
  const originalFetch = globalThis.fetch;
  try {
    globalThis.fetch = async () => new Response('', { status: 404 });
    const fallback = await downloadSources(inventory, new Map([['222', gap]]));
    const metadata = fallback.sources.get('222').metadata;
    assert.equal(metadata.acquisition_provider, 'mumu_local_bundle');
    assert.equal(metadata.gap_fill_snapshot, 'snap-1');
    assert.equal(metadata.source_url, url);
    assert.equal(fallback.gapUsed.size, 1);

    globalThis.fetch = async () => new Response(SCRIPT, { status: 200 });
    const atlas = await downloadSources(inventory, new Map([['222', gap]]));
    assert.equal(atlas.sources.get('222').metadata.acquisition_provider, undefined);
    assert.equal(atlas.gapUsed.size, 0);

    globalThis.fetch = async () => new Response(SCRIPT.replace('テスト', '別の'), { status: 200 });
    await assert.rejects(
      () => downloadSources(inventory, new Map([['222', gap]])),
      /disagree for script IDs: 222/,
    );
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('capture refuses to proceed without an explicit approval record', async (t) => {
  const work = fixture(t);
  await assert.rejects(
    () => captureGapFill('event-80646', 'a'.repeat(64), { work }),
    (error) => error.code === 'approval_required',
  );
});
