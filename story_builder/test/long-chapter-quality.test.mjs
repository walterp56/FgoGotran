import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { classifyRubySpans, findRomajiRubyProblems } from '../lib/fgo-script-meta.mjs';
import {
  scaffoldChapterSheet,
  sheetSliceForBatch,
  validateSheetAdvisory,
} from '../lib/chapter-sheet.mjs';
import { buildGlossaryIndex } from '../lib/glossary-matcher.mjs';
import { personMappingsFor } from '../lib/person-mappings.mjs';
import { alignOfficialLocale } from '../lib/official-prefill.mjs';
import { validateTranslation } from '../story-translation.mjs';

const testDir = dirname(fileURLToPath(import.meta.url));
const sbDir = resolve(testDir, '..');
const libraryCli = join(sbDir, 'story-library.mjs');
const translationCli = join(sbDir, 'story-translation.mjs');
const gateCli = join(sbDir, 'story-gate.mjs');

const CN_CFG = { label: 'Simplified Chinese', name: 2, dialog: 3 };
const TW_CFG = { label: 'Traditional Chinese', name: 4, dialog: 5 };
const EN_CFG = { label: 'English', name: 6, dialog: 7 };
const emptyGlossary = buildGlossaryIndex({});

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

test('findRomajiRubyProblems catches spaced/macron/hiragana-source romaji and self-redundant ruby without false positives', () => {
  // CN/TW spaced & macron & hiragana-source romaji caught
  assert.equal(
    findRomajiRubyProblems('『家内安全〈か な い あ ん ぜ ん〉』', '『阖家平安〈ka na i a n ze n〉』', 'cn').romaji.length,
    1,
  );
  assert.equal(
    findRomajiRubyProblems('久遠寺〈く お ん じ〉邸', '久遠寺〈Kuonji〉邸', 'tw').romaji.length,
    1,
  );
  assert.equal(
    findRomajiRubyProblems('特異点〈そ れ〉は', '特異點〈So Re〉是', 'tw').romaji.length,
    1,
  );
  assert.equal(
    findRomajiRubyProblems('問答無用〈も ん ど う む よ う〉で', '二話不說〈Mondō Muyō〉', 'tw').romaji.length,
    1,
  );
  assert.equal(
    findRomajiRubyProblems('薔薇〈ば ら〉の猟犬', '其名為薔薇〈ba ra〉的獵犬', 'tw').romaji.length,
    1,
  );

  // EN spaced romaji caught, and self-redundant Kuonji〈Kuonji〉 warned
  assert.equal(
    findRomajiRubyProblems('自殺行為〈じ さ つ こ う い〉だった。', 'It was suicide〈ji-sa-tsu-ko-u-i〉.', 'en').romaji.length,
    1,
  );
  assert.equal(
    findRomajiRubyProblems('家内安全〈か な い あ ん ぜ ん〉', 'Household Safety〈ka na i a n ze n〉', 'en').romaji.length,
    1,
  );
  const red = findRomajiRubyProblems('久遠寺〈く お ん じ〉有珠', 'Kuonji〈Kuonji〉 Alice', 'en');
  assert.equal(red.redundant.length, 1);

  // Legitimate katakana foreign rubies & spaced English ALL-CAPS & true semantic rubies pass cleanly
  assert.deepEqual(
    findRomajiRubyProblems('星箱〈シャイニースター〉', '星箱〈Shiny Star〉', 'cn'),
    { romaji: [], redundant: [] },
  );
  assert.deepEqual(
    findRomajiRubyProblems('無垢〈ピュア〉', '无垢〈Pure〉', 'cn'),
    { romaji: [], redundant: [] },
  );
  assert.deepEqual(
    findRomajiRubyProblems('夜の饗宴〈ディドルディドル〉', '夜之饗宴〈Diddle Diddle〉', 'tw'),
    { romaji: [], redundant: [] },
  );
  assert.deepEqual(
    findRomajiRubyProblems('革新版に〈ア ッ プ デ ー ト〉', '升级成革新版〈U P D A T E〉', 'cn'),
    { romaji: [], redundant: [] },
  );
  assert.deepEqual(
    findRomajiRubyProblems('未来〈さ　き〉へ', 'toward the future〈ahead〉', 'en'),
    { romaji: [], redundant: [] },
  );

  // Hard error emitted via validateTranslation
  const row = ['蒼崎青子', '問答無用〈も ん ど う む よ う〉で切り離す。', '', '', '', '', '', '', 'dialogue', 's1'];
  const bad = validateTranslation(row, CN_CFG, { name: '苍崎青子', dialog: '不容分说〈mo n do u mu yo u〉地剥离。' }, emptyGlossary);
  assert.ok(bad.errors.some((e) => e.startsWith('dialog-romaji-in-ruby:')));
});

test('chapter-sheet slim wordplay, quoted term candidates, and validateSheetAdvisory eliminate EN false positives', () => {
  const { semantic } = classifyRubySpans('久遠寺〈く お ん じ〉と星箱〈シャイニースター〉');
  assert.equal(semantic[0].kind, 'spaced_hiragana');
  assert.equal(semantic[1].kind, 'foreign_or_mixed');

  const rows = [
    ['蒼崎青子', '『願い星箱』は『願い星箱』で『願い星箱』よ。プロイキッシャーとプロイキッシャー。久遠寺〈く お ん じ〉。', '', '', '', '', '', '', 'dialogue', 's1'],
  ];
  const entries = [{ entry_id: 'e:1:1:1:s1:1', script_id: 's1' }];
  const sheet = scaffoldChapterSheet({ chapterId: 'event-99010', rows, entries, inventory: {}, glossaryIndex: emptyGlossary });
  assert.ok(typeof sheet.wordplay_policy === 'string' && sheet.wordplay_policy.includes('decision: "drop"'));
  assert.equal(sheet.wordplay[0].kind, 'spaced_hiragana');
  assert.equal(sheet.wordplay[0].note, undefined);
  assert.ok(sheet.unmatched_candidates.some((c) => c.jp === 'プロイキッシャー' && c.kind === 'katakana'));
  assert.ok(sheet.unmatched_candidates.some((c) => c.jp === '願い星箱' && c.kind === 'quoted'));

  // sheetSliceForBatch skips verbose >80-char boilerplate decisions
  const noisySheet = {
    wordplay: [
      { jp: '久遠寺〈く お ん じ〉', cn: '', tw: '', en: '', decision: 'Preserve semantic, foreign, or spaced-out ruby layers per batch meta.ruby_keep; drop ordinary furigana when base collapses.' },
      { jp: '星箱〈シャイニースター〉', cn: '星箱〈Shiny Star〉', tw: '星箱〈Shiny Star〉', en: 'Star Box〈Shiny Star〉', note: 'verbose note' },
    ],
  };
  const slice = sheetSliceForBatch(noisySheet, { speakers: ['蒼崎青子'], text: '久遠寺〈く お ん じ〉星箱〈シャイニースター〉', scriptId: 's1', locale: 'cn' });
  assert.equal(slice.wordplay.length, 1);
  assert.equal(slice.wordplay[0].jp, '星箱〈シャイニースター〉');
  assert.equal(slice.wordplay[0].note, undefined);

  // validateSheetAdvisory false-positive fixes
  const lockedSheet = {
    terms: [
      { jp: '魔術', cn: '魔术', tw: '魔術', en: 'Magecraft' },
      { jp: '特異点', cn: '特异点', tw: '特異點', en: 'Singularity' },
    ],
    gender_controls: [
      { speaker: '蒼崎青子', token: '[&:さん]', en: '[&:Ms.]' },
      { speaker: '木乃美芳助', token: '[&:ちゃん]', en: '[&:chan]' },
    ],
  };
  // 魔術師 -> Magus / Mage / Magi must NOT false-warn `魔術 -> Magecraft`
  assert.deepEqual(validateSheetAdvisory(lockedSheet, 'カルデアの魔術師', 'a Chaldea Magus', 'en'), []);
  // Standalone 魔術 missing Magecraft STILL warns
  assert.ok(validateSheetAdvisory(lockedSheet, '青子さんの魔術は凄い', 'Aoko has great sorcery', 'en').some((w) => w.includes('魔術')));
  // Plural Singularities satisfies Singularity
  assert.deepEqual(validateSheetAdvisory(lockedSheet, '幾つもの特異点', 'several Singularities', 'en'), []);
  // EN [&:Ms. ] and [&:-chan] match [&:Ms.] and [&:chan]
  assert.deepEqual(validateSheetAdvisory(lockedSheet, '[%1][&:さん]の準備', 'Once [&:Ms. ][%1] is ready', 'en'), []);
  assert.deepEqual(validateSheetAdvisory(lockedSheet, '[%1][&:ちゃん]', '[%1][&:-chan]', 'en'), []);
  // Real gender-control drift STILL warns
  assert.ok(validateSheetAdvisory(lockedSheet, '[%1][&:さん]', '[&:Miss ][%1]', 'en').some((w) => w.includes('sheet-gender-control-drift')));
});

test('personMappingsFor and plural first-person checks avoid 余る, 手前〈てめえ〉, and アタシたち false positives', () => {
  // Verb 余る must NOT trigger archaic first-person 余
  assert.deepEqual(personMappingsFor('解体ツールが一つ、余っていた事に気がついた。', 'cn'), []);
  assert.deepEqual(personMappingsFor('まだ余りがある。', 'tw'), []);
  assert.equal(personMappingsFor('余は許さぬぞ！', 'cn')[0]?.target, '余');

  // Humble ruby 手前〈てめえ〉 must NOT trigger hostile second-person てめえ -> 你这混蛋
  assert.deepEqual(personMappingsFor('一足先に手前〈てめえ〉の日常に戻るとすらぁ。', 'cn'), []);
  assert.equal(personMappingsFor('てめえの顔は見た！', 'cn')[0]?.target, '你这混蛋');

  // Plural アタシたち accepts 我们/我們 without false warning, while singular アタシ requires 人家
  const pluralRow = ['隈乃院ヨシスケ', 'アタシたちはそういう世界を作っちまった。', '', '', '', '', '', '', 'dialogue', 's1'];
  const pluralOk = validateTranslation(pluralRow, CN_CFG, { name: '隈乃院方莇', dialog: '我们这些人造就了这样的世界。' }, emptyGlossary);
  assert.equal(pluralOk.warnings.some((w) => w.includes('person-mapping-missed')), false);

  const singRow = ['隈乃院ヨシスケ', 'アタシはそう思うよ。', '', '', '', '', '', '', 'dialogue', 's1'];
  const singWarn = validateTranslation(singRow, CN_CFG, { name: '隈乃院方莇', dialog: '我也是这么想的。' }, emptyGlossary);
  assert.ok(singWarn.warnings.some((w) => w.includes('person-mapping-missed: アタシ')));
});

test('wave-status, qa-merge, atomic qa-apply rejection, sheet drop export, and ledger ruby filtering work end-to-end', (t) => {
  const tmp = mkdtempSync(join(tmpdir(), 'fgo-long-ch-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));

  const work = join(tmp, 'work');
  const id = 'event-99020';
  const seedSrc = join(work, '_seed');
  mkdirSync(seedSrc, { recursive: true });
  writeFileSync(
    join(seedSrc, '9409902010.txt'),
    '＄01\n＠マシュ\n久遠寺〈く お ん じ〉さんのプロイキッシャーですね。\n[k]\n＠蒼崎青子\n未来〈さ　き〉へ進もう！\n[k]\n',
    'utf8',
  );
  writeFileSync(
    join(work, `atlas-${id}.json`),
    JSON.stringify({
      schema_version: 2,
      region: 'JP',
      story_library_id: id,
      story_kind: 'event',
      atlas_source_kind: 'event',
      atlas_event_id: 99020,
      event_name: 'テスト長編',
      script_occurrences: [
        { war_id: 9020, quest_id: 1, phase: 1, script_slot: 1, script_id: '9409902010', script_url: 'https://static.atlasacademy.io/JP/Script/94/9409902010.txt' },
      ],
    }),
    'utf8',
  );
  assert.equal(runNode(libraryCli, ['build', id, seedSrc, work]).ok, true);

  const dir = join(work, id);
  const env = { FGO_ENFORCE_GATES: '1' };

  // Approve translation gate
  assert.equal(runNode(gateCli, ['approve', id, 'translation', work], { env }).ok, true);
  assert.equal(runNode(translationCli, ['sheet-init', id, work], { env }).ok, true);

  // Mark spaced phonetic ruby 久遠寺〈く お ん じ〉 as decision: "drop", lock 未来〈さ　き〉
  const sheetPath = join(dir, 'translation', 'chapter-sheet.json');
  const sheet = JSON.parse(readFileSync(sheetPath, 'utf8'));
  for (const ch of sheet.characters) {
    if (ch.jp === 'マシュ') { ch.cn = '玛修'; ch.tw = '瑪修'; ch.en = 'Mash'; }
    if (ch.jp === '蒼崎青子') { ch.cn = '苍崎青子'; ch.tw = '蒼崎青子'; ch.en = 'Aozaki Aoko'; }
  }
  for (const wp of sheet.wordplay) {
    if (wp.jp === '久遠寺〈く お ん じ〉') wp.decision = 'drop';
    if (wp.jp === '未来〈さ　き〉') { wp.cn = '未来〈前方〉'; wp.tw = '未來〈前方〉'; wp.en = 'future〈ahead〉'; }
  }
  sheet.status = 'locked';
  writeFileSync(sheetPath, JSON.stringify(sheet, null, 2), 'utf8');

  // Export verifies sheet-dropped ruby is omitted from meta.ruby_keep
  const expRes = runNode(translationCli, ['export', id, 'tw', work], { env });
  assert.equal(expRes.ok, true, expRes.stderr);
  const b1 = JSON.parse(readFileSync(join(dir, 'translation', 'tw', 'batch-001.json'), 'utf8'));
  assert.equal(b1.entries[0][5]?.ruby_keep, undefined);
  assert.deepEqual(b1.entries[1][5]?.ruby_keep, ['未来〈さ　き〉']);

  // Stage valid TW response with mixed term_proposals (ruby & short generic filtered, valid kept)
  const respDir = join(dir, 'translation', 'tw', 'responses');
  mkdirSync(respDir, { recursive: true });
  const respFile = join(respDir, 'batch-001.json');
  writeFileSync(
    respFile,
    JSON.stringify({
      event_id: 99020,
      locale: 'tw',
      translations: [
        { entry_id: b1.entries[0][0], name: '瑪修', dialog: '是久遠寺小姐的童話怪物呢。' },
        { entry_id: b1.entries[1][0], name: '蒼崎青子', dialog: '朝著未來〈前方〉前進吧！' },
      ],
      term_proposals: [
        { source: 'プロイキッシャー', target: '童話怪物〈PLOY Kickshaw〉', category: 'game_term' }, // ruby -> skipped
        { source: '久遠寺〈く お ん じ〉', target: '久遠寺〈Kuonji〉', category: 'character' }, // ruby -> skipped
        { source: '除霊', target: '除靈', category: 'game_term' }, // short non-katakana generic -> skipped
        { source: 'シバ', target: '示巴', category: 'game_term' }, // short katakana proper noun -> kept
        { source: '隈乃', target: '隈乃', category: 'place' }, // short place -> kept
        { source: 'シャイニースター', target: '閃耀之星', category: 'game_term' }, // normal -> kept
      ],
    }, null, 2),
    'utf8',
  );

  // wave-status works read-only even with gates reset
  assert.equal(runNode(gateCli, ['reset', id, work], { env }).ok, true);
  const ws = runNode(translationCli, ['wave-status', id, 'tw', work], { env });
  assert.equal(ws.ok, true, ws.stderr);
  const wsJson = JSON.parse(ws.stdout);
  assert.equal(wsJson.locales.tw.completed_batches, 1);
  assert.equal(wsJson.locales.tw.error_count, 0);
  assert.equal(wsJson.locales.tw.warning_count, 0);

  // Re-approve translation for qa-merge, qa-apply, apply
  assert.equal(runNode(gateCli, ['approve', id, 'translation', work], { env }).ok, true);
  assert.equal(runNode(translationCli, ['review-export', id, 'tw', work], { env }).ok, true);

  // Write two wave patches (second introduces a broken simplified char + romaji-in-ruby)
  const reviewDir = join(dir, 'translation', 'tw', 'review');
  writeFileSync(
    join(reviewDir, 'qa-patch-001-001.json'),
    JSON.stringify({
      locale: 'tw',
      fixes: [{ entry_id: b1.entries[0][0], name: '瑪修', dialog: '這就是久遠寺小姐的童話怪物呢。', reason: 'polish' }],
    }),
    'utf8',
  );
  writeFileSync(
    join(reviewDir, 'qa-patch-002-002.json'),
    JSON.stringify({
      locale: 'tw',
      fixes: [{ entry_id: b1.entries[1][0], name: '蒼崎青子', dialog: '朝着未来〈mi ra i〉前进吧！', reason: 'bad' }],
    }),
    'utf8',
  );

  const mergedRes = runNode(translationCli, ['qa-merge', id, 'tw', work], { env });
  assert.equal(mergedRes.ok, true, mergedRes.stderr);
  const mergedJson = JSON.parse(mergedRes.stdout);
  assert.equal(mergedJson.wave_files, 2);
  assert.equal(mergedJson.total_fixes, 2);

  // Atomic qa-apply REJECTS the broken patch without modifying batch-001.json or writing qa-review.json
  const beforeBytes = readFileSync(respFile, 'utf8');
  const qaBad = runNode(translationCli, ['qa-apply', id, 'tw', mergedJson.merged_path, work, '--qa-model', 'DeepSeek-V4.1-Flash', '--qa-harness', 'DSH'], { env });
  assert.equal(qaBad.ok, false);
  const qaBadJson = JSON.parse(qaBad.stdout);
  assert.equal(qaBadJson.applied, false);
  assert.equal(qaBadJson.rejected_fix_count, 1);
  assert.ok(qaBadJson.rejected_fixes[0].errors.includes('simplified-chars-in-tw'));
  assert.ok(qaBadJson.rejected_fixes[0].errors.some((e) => e.startsWith('dialog-romaji-in-ruby:')));
  assert.equal(readFileSync(respFile, 'utf8'), beforeBytes);
  assert.equal(existsSync(join(dir, 'translation', 'tw', 'qa-review.json')), false);

  // Fix wave 2 patch, re-merge, re-apply -> succeeds cleanly
  writeFileSync(
    join(reviewDir, 'qa-patch-002-002.json'),
    JSON.stringify({
      locale: 'tw',
      fixes: [{ entry_id: b1.entries[1][0], name: '蒼崎青子', dialog: '朝著未來〈前方〉勇敢前進吧！', reason: 'good' }],
    }),
    'utf8',
  );
  assert.equal(runNode(translationCli, ['qa-merge', id, 'tw', work], { env }).ok, true);
  const qaGood = runNode(translationCli, ['qa-apply', id, 'tw', mergedJson.merged_path, work, '--qa-model', 'DeepSeek-V4.1-Flash', '--qa-harness', 'DSH'], { env });
  assert.equal(qaGood.ok, true, qaGood.stderr);
  assert.equal(JSON.parse(qaGood.stdout).check_ok, true);

  // Apply and verify ledger filtered out ruby and generic 2-char entries
  const appRes = runNode(translationCli, ['apply', id, 'tw', respDir, work, '--model', 'DeepSeek-V4.1-Flash', '--harness', 'DSH'], { env });
  assert.equal(appRes.ok, true, appRes.stderr);
  const appJson = JSON.parse(appRes.stdout);
  assert.equal(appJson.chapter_ledger.skipped_ruby, 2);
  assert.equal(appJson.chapter_ledger.skipped_short, 1);
  const terms = JSON.parse(readFileSync(join(dir, 'translation', 'tw', 'terms.json'), 'utf8'));
  assert.deepEqual(terms.map((t) => t.source).sort(), ['シバ', 'シャイニースター', '隈乃'].sort());
});

test('corrupt/truncated JSON files in responses, repeats, and review patches fail gracefully without crashing', (t) => {
  const tmp = mkdtempSync(join(tmpdir(), 'fgo-corrupt-res-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));

  const work = join(tmp, 'work');
  const id = 'event-99021';
  const seedSrc = join(work, '_seed');
  mkdirSync(seedSrc, { recursive: true });
  writeFileSync(join(seedSrc, '9409902110.txt'), '＄01\n＠マシュ\n先輩、準備できました。\n[k]\n', 'utf8');
  writeFileSync(
    join(work, `atlas-${id}.json`),
    JSON.stringify({
      schema_version: 2,
      region: 'JP',
      story_library_id: id,
      story_kind: 'event',
      atlas_source_kind: 'event',
      atlas_event_id: 99021,
      event_name: '耐障害テスト',
      script_occurrences: [
        { war_id: 9021, quest_id: 1, phase: 1, script_slot: 1, script_id: '9409902110', script_url: 'https://static.atlasacademy.io/JP/Script/94/9409902110.txt' },
      ],
    }),
    'utf8',
  );
  assert.equal(runNode(libraryCli, ['build', id, seedSrc, work]).ok, true);
  assert.equal(runNode(translationCli, ['export', id, 'cn', work]).ok, true);

  const dir = join(work, id);
  const respDir = join(dir, 'translation', 'cn', 'responses');
  mkdirSync(respDir, { recursive: true });
  // Simulate mid-write crash leaving truncated batch-001.json and truncated repeats.json
  writeFileSync(join(respDir, 'batch-001.json'), '{"event_id":99021,"translations":[{', 'utf8');
  writeFileSync(join(respDir, 'repeats.json'), '{"truncated":', 'utf8');

  // check reports corrupt_files cleanly instead of crashing with uncaught SyntaxError
  const chk = runNode(translationCli, ['check', id, 'cn', respDir, work]);
  assert.equal(chk.ok, false);
  const chkJson = JSON.parse(chk.stdout);
  assert.equal(chkJson.corrupt_files.length, 2);
  assert.ok(chkJson.corrupt_files.some((c) => c.file === 'batch-001.json'));
  assert.ok(chkJson.errors.some((e) => e.problems[0].startsWith('corrupt-response-json:')));

  // wave-status surfaces corrupt_files cleanly
  const ws = runNode(translationCli, ['wave-status', id, 'cn', work]);
  assert.equal(ws.ok, true, ws.stderr);
  const wsJson = JSON.parse(ws.stdout);
  assert.equal(wsJson.locales.cn.corrupt_files.length, 2);

  // propagate-repeats recovers cleanly from truncated repeats.json
  const prop = runNode(translationCli, ['propagate-repeats', id, 'cn', work]);
  assert.equal(prop.ok, true, prop.stderr);

  // qa-merge reports corrupt review patch cleanly without crashing
  const reviewDir = join(dir, 'translation', 'cn', 'review');
  mkdirSync(reviewDir, { recursive: true });
  writeFileSync(join(reviewDir, 'qa-patch-001-004.json'), '{"locale":"cn","fixes":[', 'utf8');
  const qm = runNode(translationCli, ['qa-merge', id, 'cn', work]);
  assert.equal(qm.ok, false);
  const qmJson = JSON.parse(qm.stdout);
  assert.equal(qmJson.ok, false);
  assert.equal(qmJson.corrupt_files[0].file, 'qa-patch-001-004.json');
});

test('P2 script-level hybrid alignOfficialLocale keeps 100%-clean official scripts and isolates mismatched ones for AI', () => {
  const rows = [
    ['マシュ', '先輩、こんにちは。', '', '', '', '', '', '', 'dialogue', 's1'],
    ['', 'おはよう', '', '', '', '', '', '', 'choice', 's1'],
    ['蒼崎青子', 'ここは温泉よ。', '', '', '', '', '', '', 'dialogue', 's2'],
    ['久遠寺有珠', 'そうね。', '', '', '', '', '', '', 'dialogue', 's2'],
  ];
  const entries = [
    { entry_id: 'e:1:1:1:s1:1', script_id: 's1', position: 1 },
    { entry_id: 'e:1:1:1:s1:2', script_id: 's1', position: 2 },
    { entry_id: 'e:1:2:1:s2:1', script_id: 's2', position: 1 },
    { entry_id: 'e:1:2:1:s2:2', script_id: 's2', position: 2 },
  ];
  const scriptsById = new Map([
    ['s1', {
      entries: [
        { type: 'dialogue', name: '玛修', dialog: '前辈，「你好」。' },
        { type: 'choice', name: '', dialog: '早上好' },
      ],
    }],
    ['s2', {
      entries: [
        // Misaligned: missing position 2
        { type: 'dialogue', name: '苍崎青子', dialog: '这里是温泉。' },
      ],
    }],
  ]);

  // Default (hybrid: false) stays backwards-compatible `needs_ai`, while reporting hybrid_eligible
  const normal = alignOfficialLocale({ locale: 'cn', rows, entries, scriptsById });
  assert.equal(normal.status, 'needs_ai');
  assert.equal(normal.hybrid_eligible, true);
  assert.equal(normal.hybrid_applied, false);
  assert.deepEqual(normal.clean_official_scripts, ['s1']);
  assert.deepEqual(normal.ai_needed_scripts, ['s2']);
  assert.equal(normal.clean_official_rows, 2);
  assert.equal(normal.ai_needed_rows, 2);

  // With hybrid: true, stages ONLY 100%-clean script s1 (with normalized 『』 quotes) and excludes partial s2
  const hyb = alignOfficialLocale({ locale: 'cn', rows, entries, scriptsById, hybrid: true });
  assert.equal(hyb.status, 'official_hybrid');
  assert.equal(hyb.hybrid_applied, true);
  assert.equal(hyb.translations.length, 2);
  assert.equal(hyb.translations[0].entry_id, 'e:1:1:1:s1:1');
  assert.equal(hyb.translations[0].dialog, '前辈，『你好』。');
  assert.equal(hyb.translations.some((t) => t.entry_id.includes(':s2:')), false);
});
