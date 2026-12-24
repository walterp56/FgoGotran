import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { refreshChapter, verifyAtlas } from '../story-library.mjs';

const translationCli = fileURLToPath(new URL('../story-translation.mjs', import.meta.url));

function makeWork(t) {
  const dir = mkdtempSync(join(tmpdir(), 'fgo-story-p1-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function runTranslation(args) {
  const out = execFileSync(process.execPath, [translationCli, ...args], {
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  return JSON.parse(out);
}

test('verifyAtlas succeeds when all scripts are ready and hash is stable', async () => {
  const inventory = {
    story_library_id: 'event-99999',
    story_kind: 'event',
    event_id: 99999,
    script_occurrences: [
      { script_id: '9400000110', script_url: 'https://static.atlasacademy.io/JP/Script/94/9400000110.txt' },
      { script_id: '9400000120', script_url: 'https://static.atlasacademy.io/JP/Script/94/9400000120.txt' },
    ],
  };
  const fetchImpl = async (url) => {
    const u = String(url);
    if (u.endsWith('/info')) {
      return { ok: true, status: 200, json: async () => ({ JP: { hash: 'abcdef12', timestamp: 1700000000 } }) };
    }
    if (u.includes('/nice/JP/script/')) {
      const id = u.split('/').pop();
      return {
        ok: true,
        status: 200,
        json: async () => ({ scriptSizeBytes: 42, script: `https://static.atlasacademy.io/JP/Script/94/${id}.txt` }),
      };
    }
    if (u.includes('static.atlasacademy.io')) {
      return { ok: true, status: 200, text: async () => '＄01\n＠マシュ\n先輩。\n[k]\n' };
    }
    if (u.includes('git.atlasacademy.io')) {
      return { ok: true, status: 200, json: async () => [{ sha: 'abcdef1234567890', created: '2026-12-24T00:00:00Z', commit: { message: 'update' } }] };
    }
    return { ok: false, status: 404, text: async () => '' };
  };

  const result = await verifyAtlas('event-99999', { fetchImpl, inventory });
  assert.equal(result.ok, true);
  assert.equal(result.atlas_stable, true);
  assert.equal(result.hash_matches_latest_commit, true);
  assert.equal(result.unique_scripts, 2);
  assert.equal(result.ready_scripts, 2);
  assert.deepEqual(result.missing_script_ids, []);
});

test('verifyAtlas fails when a script body is missing or empty', async () => {
  const inventory = {
    story_library_id: 'event-99999',
    story_kind: 'event',
    event_id: 99999,
    script_occurrences: [
      { script_id: '9400000110', script_url: 'https://static.atlasacademy.io/JP/Script/94/9400000110.txt' },
    ],
  };
  const fetchImpl = async (url) => {
    const u = String(url);
    if (u.endsWith('/info')) {
      return { ok: true, status: 200, json: async () => ({ JP: { hash: 'abcdef12', timestamp: 1700000000 } }) };
    }
    if (u.includes('/nice/JP/script/')) {
      return { ok: true, status: 200, json: async () => ({ scriptSizeBytes: 0, script: '' }) };
    }
    if (u.includes('git.atlasacademy.io')) {
      return { ok: true, status: 200, json: async () => [{ sha: 'abcdef1234567890' }] };
    }
    return { ok: false, status: 404, text: async () => '' };
  };

  const result = await verifyAtlas('event-99999', { fetchImpl, inventory });
  assert.equal(result.ok, false);
  assert.deepEqual(result.missing_script_ids, ['9400000110']);
});

test('refreshChapter preserves unchanged translations, resets changed JP rows, backs up, and updates manifests', async (t) => {
  const work = makeWork(t);
  const id = 'event-99998';
  const dir = join(work, id);
  const locDir = join(dir, 'translation', 'cn');
  mkdirSync(locDir, { recursive: true });

  const s1Url = 'https://static.atlasacademy.io/JP/Script/94/9400000110.txt';
  const s2Url = 'https://static.atlasacademy.io/JP/Script/94/9400000120.txt';
  const s1TextOld = '＄01\n＠マシュ\n先輩、準備できました。\n[k]\n\n＠マシュ\n古い台詞。\n[k]\n';
  const s1TextNew = '＄01\n＠マシュ\n先輩、準備できました。\n[k]\n\n＠マシュ\n新しい台詞。\n[k]\n';
  const s2TextNew = '＄01\n＠マシュ\n追加された節です。\n[k]\n';

  // Seed Day 1 prepared chapter using build via initial files
  const day1Inventory = {
    schema_version: 2,
    region: 'JP',
    story_library_id: id,
    story_kind: 'event',
    atlas_source_kind: 'event',
    atlas_event_id: 99998,
    script_occurrences: [
      { war_id: 9001, quest_id: 10, phase: 1, script_slot: 1, script_id: '9400000110', script_url: s1Url },
    ],
  };
  const day1Sources = new Map([
    ['9400000110', {
      text: s1TextOld,
      bytes: Buffer.from(s1TextOld, 'utf8'),
      metadata: { script_id: '9400000110', file: '9400000110.txt', bytes: Buffer.byteLength(s1TextOld), sha256: 'a'.repeat(64), source_url: s1Url },
    }],
  ]);

  // First create Day 1 via CLI build from a local source dir
  const seedSrc = join(work, '_seed');
  mkdirSync(seedSrc, { recursive: true });
  writeFileSync(join(seedSrc, '9400000110.txt'), s1TextOld, 'utf8');
  writeFileSync(join(work, `atlas-${id}.json`), JSON.stringify(day1Inventory, null, 2), 'utf8');
  execFileSync(process.execPath, [fileURLToPath(new URL('../story-library.mjs', import.meta.url)), 'build', id, seedSrc, work]);

  // Fill Day 1 CN translations in TSV and seed a manifest.json
  const tsvPath = join(dir, `${id}.tsv`);
  const tsvLines = readFileSync(tsvPath, 'utf8').trimEnd().split('\n');
  const row1 = tsvLines[1].split('\t');
  row1[2] = '玛修';
  row1[3] = '前辈，准备好了。';
  const row2 = tsvLines[2].split('\t');
  row2[2] = '玛修';
  row2[3] = '旧台词。';
  writeFileSync(tsvPath, [tsvLines[0], row1.join('\t'), row2.join('\t')].join('\n') + '\n', 'utf8');
  mkdirSync(locDir, { recursive: true });
  writeFileSync(join(locDir, 'manifest.json'), JSON.stringify({ source_tsv_sha256: 'stale', pending_rows: 0 }), 'utf8');

  // Refresh to Day 2: row 1 unchanged, row 2 JP changed, script 2 added
  const day2Inventory = {
    ...day1Inventory,
    script_occurrences: [
      ...day1Inventory.script_occurrences,
      { war_id: 9001, quest_id: 11, phase: 1, script_slot: 1, script_id: '9400000120', script_url: s2Url },
    ],
  };
  const day2Sources = new Map([
    ['9400000110', {
      text: s1TextNew,
      bytes: Buffer.from(s1TextNew, 'utf8'),
      metadata: { script_id: '9400000110', file: '9400000110.txt', bytes: Buffer.byteLength(s1TextNew), sha256: 'b'.repeat(64), source_url: s1Url },
    }],
    ['9400000120', {
      text: s2TextNew,
      bytes: Buffer.from(s2TextNew, 'utf8'),
      metadata: { script_id: '9400000120', file: '9400000120.txt', bytes: Buffer.byteLength(s2TextNew), sha256: 'c'.repeat(64), source_url: s2Url },
    }],
  ]);

  const report = await refreshChapter(id, { work, inventory: day2Inventory, sources: day2Sources });
  assert.equal(report.previous_script_count, 1);
  assert.equal(report.new_script_count, 2);
  assert.deepEqual(report.added_scripts, ['9400000120']);
  assert.equal(report.preserved_entries, 1);
  assert.equal(report.preserved_translated_entries, 1);
  assert.equal(report.changed_entries_count, 1);
  assert.equal(report.added_entries_count, 1);
  assert.equal(report.removed_entries_count, 0);
  assert.deepEqual(report.refreshed_manifests, ['cn']);
  assert.ok(existsSync(report.backup_dir));
  assert.ok(readdirSync(report.backup_dir).includes(`${id}.tsv`));

  // Verify merged TSV preserved row 1 translation, cleared changed row 2, and added row 3
  const merged = readFileSync(tsvPath, 'utf8').trimEnd().split('\n').slice(1).map((line) => line.split('\t'));
  assert.equal(merged.length, 3);
  assert.equal(merged[0][2], '玛修');
  assert.equal(merged[0][3], '前辈，准备好了。');
  assert.equal(merged[1][2], '');
  assert.equal(merged[1][3], '');
  assert.equal(merged[2][2], '');
  assert.equal(merged[2][3], '');

  // Verify locale manifest hash & pending_rows were refreshed
  const manifest = JSON.parse(readFileSync(join(locDir, 'manifest.json'), 'utf8'));
  assert.equal(manifest.source_tsv_sha256, report.tsv_sha256);
  assert.equal(manifest.pending_rows, 2);
});

test('story-translation report, qa-apply metadata, and apply provenance warnings work end-to-end', async (t) => {
  const work = makeWork(t);
  const id = 'event-99997';
  const dir = join(work, id);
  const seedSrc = join(work, '_seed');
  mkdirSync(seedSrc, { recursive: true });
  const scriptText = '＄01\n＠マシュ\n先輩、準備できました。\n[k]\n';
  writeFileSync(join(seedSrc, '9400000210.txt'), scriptText, 'utf8');
  writeFileSync(join(work, `atlas-${id}.json`), JSON.stringify({
    schema_version: 2,
    region: 'JP',
    story_library_id: id,
    story_kind: 'event',
    atlas_source_kind: 'event',
    atlas_event_id: 99997,
    script_occurrences: [
      { war_id: 9002, quest_id: 20, phase: 1, script_slot: 1, script_id: '9400000210', script_url: 'https://static.atlasacademy.io/JP/Script/94/9400000210.txt' },
    ],
  }), 'utf8');
  execFileSync(process.execPath, [fileURLToPath(new URL('../story-library.mjs', import.meta.url)), 'build', id, seedSrc, work]);

  const inventory = JSON.parse(readFileSync(join(dir, 'source-inventory.json'), 'utf8'));
  const entryId = inventory.entries[0].entry_id;

  // Stage minimal valid responses for all three locales
  const sample = {
    cn: { name: '玛修', dialog: '前辈，准备好了。' },
    tw: { name: '瑪修', dialog: '前輩，準備好了。' },
    en: { name: 'Mash', dialog: 'Senpai, I am ready.' },
  };
  for (const [loc, tr] of Object.entries(sample)) {
    const respDir = join(dir, 'translation', loc, 'responses');
    mkdirSync(respDir, { recursive: true });
    writeFileSync(join(respDir, 'batch-001.json'), JSON.stringify({
      event_id: 99997,
      locale: loc,
      translations: [{ entry_id: entryId, ...tr }],
    }), 'utf8');
  }

  // qa-apply with --qa-model and --qa-harness records qa-review.json
  const patchPath = join(dir, 'translation', 'cn', 'qa-patch.json');
  writeFileSync(patchPath, JSON.stringify({
    locale: 'cn',
    fixes: [{ entry_id: entryId, name: '玛修', dialog: '前辈，已经准备好了。', reason: 'tone' }],
  }), 'utf8');
  const qaRes = runTranslation(['qa-apply', id, 'cn', patchPath, work, '--qa-model', 'DeepSeek-V4.1-Flash', '--qa-harness', 'DSH@0.3']);
  assert.equal(qaRes.patched_rows, 1);
  assert.equal(qaRes.qa_model, 'DeepSeek-V4.1-Flash');
  assert.equal(qaRes.qa_harness, 'DSH@0.3');

  // apply without provenance flags warns; --strict-provenance fails
  const twResp = join(dir, 'translation', 'tw', 'responses');
  assert.throws(() => runTranslation(['apply', id, 'tw', twResp, work, '--strict-provenance']));
  const twApplied = runTranslation(['apply', id, 'tw', twResp, work]);
  assert.deepEqual(twApplied.provenance.missing, ['model', 'harness']);
  assert.ok(twApplied.provenance_warning.includes('model'));

  // apply with provenance flags clears warning
  const cnApplied = runTranslation(['apply', id, 'cn', join(dir, 'translation', 'cn', 'responses'), work, '--model', 'DeepSeek-V4.1-Flash', '--harness', 'DSH@0.3']);
  assert.deepEqual(cnApplied.provenance.missing, []);
  assert.equal(cnApplied.provenance_warning, undefined);

  const enApplied = runTranslation(['apply', id, 'en', join(dir, 'translation', 'en', 'responses'), work, '--model', 'GPT-6.3', '--harness', 'Codex']);
  assert.deepEqual(enApplied.provenance.missing, []);

  // report generates standardized JSON and surfaces both missing-provenance and same-model QA advisories
  const outPath = join(dir, 'translation', 'standard-report.json');
  const rep = runTranslation(['report', id, work, '--out', outPath]);
  assert.equal(rep.schema_version, 1);
  assert.equal(rep.final_check.ok, true);
  assert.equal(rep.final_check.complete, true);
  assert.equal(rep.locales.cn.qa.qa_model, 'DeepSeek-V4.1-Flash');
  assert.ok(rep.provenance_warnings.some((w) => w.startsWith('tw: missing applied')));
  assert.ok(rep.provenance_warnings.some((w) => w.startsWith('cn: qa_model matches')));
  assert.ok(existsSync(outPath));
});
