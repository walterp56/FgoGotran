import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  DEFAULT_STORY_WORK,
  VALID_GATES,
  approveGate,
  assertValidGate,
  gateStatus,
  readGateState,
  resetGates,
  shouldEnforceGates,
} from '../lib/workflow-gates.mjs';
import { buildGlossaryIndex, matchGlossaryForRow } from '../lib/glossary-matcher.mjs';

const testDir = dirname(fileURLToPath(import.meta.url));
const sbDir = resolve(testDir, '..');
const repoRoot = resolve(sbDir, '..');
const gateCli = join(sbDir, 'story-gate.mjs');
const libraryCli = join(sbDir, 'story-library.mjs');
const translationCli = join(sbDir, 'story-translation.mjs');
const titleCli = join(sbDir, 'title-proposal.mjs');
const buildDbCli = join(sbDir, 'build-story-db.mjs');
const packageCli = join(sbDir, 'package-story-release.mjs');

function runNode(script, args, { env = {} } = {}) {
  try {
    const stdout = execFileSync(process.execPath, [script, ...args], {
      encoding: 'utf8',
      env: { ...process.env, ...env },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    return { ok: true, status: 0, stdout, stderr: '' };
  } catch (error) {
    return {
      ok: false,
      status: error.status ?? 1,
      stdout: String(error.stdout ?? ''),
      stderr: String(error.stderr ?? ''),
    };
  }
}

function makeFixtureChapter(work, chapterId, { filled = false } = {}) {
  const numId = Number(chapterId.replace(/^\D+/, '')) || 99001;
  const seedSrc = join(work, '_seed-' + chapterId);
  mkdirSync(seedSrc, { recursive: true });
  writeFileSync(
    join(seedSrc, '9409900110.txt'),
    '＄01\n＠マシュ\nシバの観測結果を確認しました。\n[k]\n？1：了解した。\n？！\n',
    'utf8',
  );
  writeFileSync(
    join(work, `atlas-${chapterId}.json`),
    JSON.stringify({
      schema_version: 2,
      region: 'JP',
      story_library_id: chapterId,
      story_kind: 'event',
      atlas_source_kind: 'event',
      atlas_event_id: numId,
      event_name: 'テストイベント',
      script_occurrences: [
        {
          war_id: 9009,
          quest_id: 10,
          phase: 1,
          script_slot: 1,
          script_id: '9409900110',
          script_url: 'https://static.atlasacademy.io/JP/Script/94/9409900110.txt',
        },
      ],
    }),
    'utf8',
  );
  const built = runNode(libraryCli, ['build', chapterId, seedSrc, work]);
  assert.equal(built.ok, true, built.stderr);

  const dir = join(work, chapterId);
  if (filled) {
    const tsvPath = join(dir, `${chapterId}.tsv`);
    const lines = readFileSync(tsvPath, 'utf8').trimEnd().split(/\r?\n/);
    const filledLines = [lines[0]];
    for (let i = 1; i < lines.length; i++) {
      const cols = lines[i].split('\t');
      if (cols[8] === 'choice') {
        cols[2] = '';
        cols[3] = '明白了。';
        cols[4] = '';
        cols[5] = '明白了。';
        cols[6] = '';
        cols[7] = 'Understood.';
      } else {
        cols[2] = '玛修';
        cols[3] = '我确认了示巴的观测结果。';
        cols[4] = '瑪修';
        cols[5] = '我確認了示巴的觀測結果。';
        cols[6] = 'Mash';
        cols[7] = 'I confirmed SHEBA’s observation results.';
      }
      filledLines.push(cols.join('\t'));
    }
    writeFileSync(tsvPath, filledLines.join('\n') + '\n', 'utf8');
  }
  return dir;
}

test('workflow-gates accepts only tsv, translation, db; rejects publish; cascades resets', (t) => {
  const tmp = mkdtempSync(join(tmpdir(), 'fgo-gates-unit-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));

  assert.deepEqual(VALID_GATES, ['tsv', 'translation', 'db']);
  assert.throws(() => assertValidGate('publish'), /no "publish" gate/i);
  assert.throws(() => assertValidGate('unknown'), /Unknown gate/);

  const pubCli = runNode(gateCli, ['approve', 'event-99001', 'publish', tmp]);
  assert.equal(pubCli.ok, false);
  assert.match(pubCli.stderr, /no "publish" gate/i);

  const initial = gateStatus(tmp, 'event-99001');
  assert.equal(initial.next_gate, 'approve tsv');
  assert.equal(initial.gates.tsv, null);

  const g1 = approveGate(tmp, 'event-99001', 'tsv');
  assert.equal(g1.gates.tsv.approved, true);
  assert.equal(g1.next_gate, 'approve translation');

  const g2 = approveGate(tmp, 'event-99001', 'translation');
  assert.equal(g2.gates.translation.approved, true);
  assert.equal(g2.next_gate, 'approve db');

  const g3 = approveGate(tmp, 'event-99001', 'db');
  assert.equal(g3.gates.db.approved, true);
  assert.match(g3.next_gate, /owner handles publication manually/i);

  // Day-by-day refresh: re-approving tsv resets downstream translation and db
  const refreshed = approveGate(tmp, 'event-99001', 'tsv');
  assert.equal(refreshed.gates.tsv.approved, true);
  assert.equal(refreshed.gates.translation, null);
  assert.equal(refreshed.gates.db, null);
  assert.equal(refreshed.next_gate, 'approve translation');

  // Re-approving translation resets downstream db
  approveGate(tmp, 'event-99001', 'translation');
  approveGate(tmp, 'event-99001', 'db');
  const reTr = approveGate(tmp, 'event-99001', 'translation');
  assert.equal(reTr.gates.db, null);
  assert.equal(reTr.next_gate, 'approve db');

  resetGates(tmp, 'event-99001');
  const afterReset = readGateState(tmp, 'event-99001');
  assert.equal(afterReset.gates.tsv, null);
  assert.equal(afterReset.gates.translation, null);
  assert.equal(afterReset.gates.db, null);

  // Default enforcement scope check
  const prevEnv = process.env.FGO_ENFORCE_GATES;
  try {
    delete process.env.FGO_ENFORCE_GATES;
    assert.equal(shouldEnforceGates(tmp), false);
    assert.equal(shouldEnforceGates(DEFAULT_STORY_WORK), true);
    process.env.FGO_ENFORCE_GATES = '1';
    assert.equal(shouldEnforceGates(tmp), true);
    process.env.FGO_ENFORCE_GATES = '0';
    assert.equal(shouldEnforceGates(DEFAULT_STORY_WORK), false);
  } finally {
    if (prevEnv === undefined) delete process.env.FGO_ENFORCE_GATES;
    else process.env.FGO_ENFORCE_GATES = prevEnv;
  }
});

test('3-gate CLI enforcement blocks premature stages and allows read-only checks', (t) => {
  const tmp = mkdtempSync(join(tmpdir(), 'fgo-gates-cli-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));

  const work = join(tmp, 'work');
  const id = 'event-99001';
  makeFixtureChapter(work, id, { filled: true });
  const env = { FGO_ENFORCE_GATES: '1' };

  // Gate 1 (tsv): prepare and refresh blocked before approve tsv
  const prepBlocked = runNode(libraryCli, ['prepare', '99001', work], { env });
  assert.equal(prepBlocked.ok, false);
  assert.match(prepBlocked.stderr, /GATE BLOCKED.*approve tsv/s);

  const refBlocked = runNode(libraryCli, ['refresh', id, work], { env });
  assert.equal(refBlocked.ok, false);
  assert.match(refBlocked.stderr, /GATE BLOCKED.*approve tsv/s);

  // Gate 2 (translation): read-only status & report allowed; write actions blocked
  const statusOk = runNode(translationCli, ['status', id, work], { env });
  assert.equal(statusOk.ok, true, statusOk.stderr);

  const reportOk = runNode(translationCli, ['report', id, work], { env });
  assert.equal(reportOk.ok, true, reportOk.stderr);

  for (const args of [
    ['sheet-init', id, work],
    ['export', id, 'cn', work],
    ['next-wave', id, 'cn', work],
    ['propagate-repeats', id, 'cn', work],
    ['review-export', id, 'cn', work],
  ]) {
    const res = runNode(translationCli, args, { env });
    assert.equal(res.ok, false, `Expected ${args[0]} to be blocked`);
    assert.match(res.stderr, /GATE BLOCKED.*approve translation/s);
  }

  // Approve translation via CLI -> sheet-init & export unblock
  const approveTr = runNode(gateCli, ['approve', id, 'translation', work], { env });
  assert.equal(approveTr.ok, true, approveTr.stderr);
  assert.equal(JSON.parse(approveTr.stdout).approved_gate, 'translation');

  const sheetOk = runNode(translationCli, ['sheet-init', id, work], { env });
  assert.equal(sheetOk.ok, true, sheetOk.stderr);

  // Gate 3 (db): title-proposal, build-story-db, package-story-release blocked before approve db
  const titleCtxBlocked = runNode(titleCli, ['context', id, '--work', work], { env });
  assert.equal(titleCtxBlocked.ok, false);
  assert.match(titleCtxBlocked.stderr, /GATE BLOCKED.*approve db/s);

  const proposalPath = join(tmp, 'proposal.json');
  writeFileSync(
    proposalPath,
    JSON.stringify({ chapter_id: id, titles: { jp: 'テスト', cn: '测试', tw: '測試', en: 'Test' } }),
    'utf8',
  );
  const titleChkBlocked = runNode(titleCli, ['check', id, proposalPath, '--work', work], { env });
  assert.equal(titleChkBlocked.ok, false);
  assert.match(titleChkBlocked.stderr, /GATE BLOCKED.*approve db/s);

  const dbBlocked = runNode(buildDbCli, [id, work], { env });
  assert.equal(dbBlocked.ok, false);
  assert.match(dbBlocked.stderr, /GATE BLOCKED.*approve db/s);

  const catPath = join(tmp, 'catalog.tsv');
  writeFileSync(
    catPath,
    'chapter_id\tjp_title\tcn_title\ttw_title\ten_title\tcategory\tlatest\tstatus\torder\n' +
    `${id}\tテスト\t测试\t測試\tTest\tEvents\t\tfinished\t2026-12-20\n`,
    'utf8',
  );
  const pkgBlocked = runNode(
    packageCli,
    [id, work, '--offline', '--out', join(tmp, 'out'), '--catalog', catPath],
    { env },
  );
  assert.equal(pkgBlocked.ok, false);
  assert.match(pkgBlocked.stderr, /GATE BLOCKED.*approve db/s);

  // Approve db -> build-story-db and package-story-release are no longer gate-blocked
  const approveDb = runNode(gateCli, ['approve', id, 'db', work], { env });
  assert.equal(approveDb.ok, true, approveDb.stderr);

  const dbAfterApprove = runNode(buildDbCli, [id, work], { env });
  assert.doesNotMatch(dbAfterApprove.stderr, /GATE BLOCKED/);
  assert.match(dbAfterApprove.stderr, /catalog\.tsv has no row/);

  // Reset gates and verify build-story-db --check still bypasses gate enforcement (read-only)
  runNode(gateCli, ['reset', id, work], { env });
  const dbCheckAfterReset = runNode(buildDbCli, [id, work, '--check'], { env });
  assert.doesNotMatch(dbCheckAfterReset.stderr, /GATE BLOCKED/);
});

test('review-export + qa-apply detects chapter-sheet changes and flags unversioned model labels', (t) => {
  const tmp = mkdtempSync(join(tmpdir(), 'fgo-sheet-fresh-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));

  const work = join(tmp, 'work');
  const id = 'event-99002';
  const dir = makeFixtureChapter(work, id, { filled: false });

  assert.equal(runNode(translationCli, ['sheet-init', id, work]).ok, true);
  const expRes = runNode(translationCli, ['export', id, 'cn', work]);
  assert.equal(expRes.ok, true, expRes.stderr);
  const expJson = JSON.parse(expRes.stdout);
  const batchPath = expJson.files?.[0] ?? join(dir, 'translation', 'cn', 'batch-001.json');

  const respDir = join(dir, 'translation', 'cn', 'responses');
  mkdirSync(respDir, { recursive: true });
  const batch001 = JSON.parse(readFileSync(batchPath, 'utf8'));
  const translations = batch001.entries.map(([entryId, type]) => ({
    entry_id: entryId,
    name: type === 'choice' ? '' : '玛修',
    dialog: type === 'choice' ? '明白了。' : '我确认了示巴的观测结果。',
  }));
  writeFileSync(
    join(respDir, 'batch-001.json'),
    JSON.stringify({ event_id: 99002, locale: 'cn', translations }, null, 2),
    'utf8',
  );

  const rev = runNode(translationCli, ['review-export', id, 'cn', work]);
  assert.equal(rev.ok, true, rev.stderr);
  const revJson = JSON.parse(rev.stdout);
  assert.ok(revJson.sheet_sha256);
  const meta = JSON.parse(readFileSync(revJson.review_meta_path, 'utf8'));
  assert.equal(meta.sheet_sha256, revJson.sheet_sha256);

  const patchPath = join(dir, 'translation', 'cn', 'qa-patch.json');
  writeFileSync(patchPath, JSON.stringify({ locale: 'cn', fixes: [] }), 'utf8');

  // Clean qa-apply with unchanged sheet and versioned model
  const qaClean = runNode(translationCli, [
    'qa-apply', id, 'cn', patchPath, work,
    '--qa-model', 'DeepSeek-V4.1-Flash', '--qa-harness', 'DSH',
  ]);
  assert.equal(qaClean.ok, true, qaClean.stderr);
  const qaCleanJson = JSON.parse(qaClean.stdout);
  assert.equal(qaCleanJson.sheet_changed_since_review, false);
  assert.equal(qaCleanJson.sheet_change_warning, undefined);
  assert.equal(qaCleanJson.qa_model_version_warning, undefined);

  // Edit chapter-sheet.json AFTER review-export and pass unversioned model label
  const sheetPath = join(dir, 'translation', 'chapter-sheet.json');
  const sheet = JSON.parse(readFileSync(sheetPath, 'utf8'));
  sheet.status = 'locked';
  sheet.notes = 'Updated after review-export';
  writeFileSync(sheetPath, JSON.stringify(sheet, null, 2), 'utf8');

  const qaStale = runNode(translationCli, [
    'qa-apply', id, 'cn', patchPath, work,
    '--qa-model', 'DeepSeek Flash', '--qa-harness', 'DSH',
  ]);
  assert.equal(qaStale.ok, true, qaStale.stderr);
  const qaStaleJson = JSON.parse(qaStale.stdout);
  assert.equal(qaStaleJson.sheet_changed_since_review, true);
  assert.match(qaStaleJson.sheet_change_warning, /chapter-sheet\.json changed/);
  assert.match(qaStaleJson.qa_model_version_warning, /no version number/);

  // Apply with unversioned model -> succeeds with advisory, surfaces in report
  const applyUnver = runNode(translationCli, [
    'apply', id, 'cn', respDir, work,
    '--model', 'DeepSeek Flash', '--harness', 'DSH',
  ]);
  assert.equal(applyUnver.ok, true, applyUnver.stderr);
  const applyUnverJson = JSON.parse(applyUnver.stdout);
  assert.match(applyUnverJson.model_version_warning, /no version number/);

  const rep = JSON.parse(runNode(translationCli, ['report', id, work]).stdout);
  assert.ok(rep.provenance_warnings.some((w) => w.includes('cn: applied model "DeepSeek Flash" lacks a version number')));
  assert.ok(rep.provenance_warnings.some((w) => w.includes('cn: qa_model "DeepSeek Flash" lacks a version number')));
  assert.ok(rep.provenance_warnings.some((w) => w.includes('cn: chapter-sheet.json changed after review-export')));

  // Re-export review + apply with versioned model labels clears those advisories
  assert.equal(runNode(translationCli, ['review-export', id, 'cn', work]).ok, true);
  assert.equal(
    runNode(translationCli, ['qa-apply', id, 'cn', patchPath, work, '--qa-model', 'GPT-6.3', '--qa-harness', 'Codex']).ok,
    true,
  );
  const applyVer = runNode(translationCli, [
    'apply', id, 'cn', respDir, work, '--replace',
    '--model', 'DeepSeek-V4.1-Flash', '--harness', 'DSH',
  ]);
  assert.equal(applyVer.ok, true, applyVer.stderr);
  assert.equal(JSON.parse(applyVer.stdout).model_version_warning, undefined);

  const repClean = JSON.parse(runNode(translationCli, ['report', id, work]).stdout);
  assert.equal(repClean.provenance_warnings.some((w) => w.includes('lacks a version number')), false);
  assert.equal(repClean.provenance_warnings.some((w) => w.includes('chapter-sheet.json changed')), false);
});

test('term_builder/term.tsv standalone シバ matches 示巴/SHEBA without colliding with シバの女王', () => {
  const loadTsv = (rel) =>
    readFileSync(join(repoRoot, rel), 'utf8').trim().split(/\r?\n/).slice(1).map((line) => line.split('\t'));
  const idx = buildGlossaryIndex({
    termsRows: loadTsv('term_builder/term.tsv'),
    namesRows: loadTsv('term_builder/character_names.tsv'),
    overrideRows: loadTsv('term_builder/traditional_glossary_overrides.tsv'),
  });

  // Standalone シバ
  assert.equal(matchGlossaryForRow('シバの観測結果はどうだ？', '', 'cn', idx)[0]?.target, '示巴');
  assert.equal(matchGlossaryForRow('シバの観測結果はどうだ？', '', 'tw', idx)[0]?.target, '示巴');
  assert.equal(matchGlossaryForRow('シバの観測結果はどうだ？', '', 'en', idx)[0]?.target, 'SHEBA');

  // Full compound term does not also emit duplicate standalone シバ
  const compoundEn = matchGlossaryForRow('近未来観測レンズ・シバを起動する', '', 'en', idx);
  assert.equal(compoundEn.length, 1);
  assert.equal(compoundEn[0].source, '近未来観測レンズ・シバ');

  // Queen of Sheba (both as speaker and in dialogue) does not collide with standalone シバ
  for (const speaker of ['シバの女王', '']) {
    const queenEn = matchGlossaryForRow('シバの女王が来た', speaker, 'en', idx);
    assert.equal(queenEn.some((e) => e.source === 'シバの女王' && e.target === 'Queen of Sheba'), true);
    assert.equal(queenEn.some((e) => e.source === 'シバ'), false);
  }
});
