import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  scaffoldChapterSheet,
  sheetSliceForBatch,
  validateSheetAdvisory,
} from '../lib/chapter-sheet.mjs';
import {
  buildGlossaryIndex,
  matchGlossaryForRow,
} from '../lib/glossary-matcher.mjs';
import {
  buildCharacterContextIndex,
  characterContextsForSpeakers,
} from '../lib/character-context.mjs';
import { punctuationProblems } from '../lib/punctuation-policy.mjs';
import { validateTranslation } from '../story-translation.mjs';

const translationCli = fileURLToPath(new URL('../story-translation.mjs', import.meta.url));
const libraryCli = fileURLToPath(new URL('../story-library.mjs', import.meta.url));

function makeWork(t) {
  const dir = mkdtempSync(join(tmpdir(), 'fgo-qfdsh-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function cli(args) {
  return JSON.parse(execFileSync(process.execPath, [translationCli, ...args], {
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
  }));
}

test('chapter-sheet preserves Master address lock without literal マスター, scaffolds solo chapters, and slices voices', () => {
  const index = buildGlossaryIndex({
    namesRows: [['フローラ', '芙萝拉', 'Flora', '', '女性', '']],
  });
  // Solo chapter with zero explicit Master keywords still scaffolds a Master address lock & voice slot
  const soloSheet = scaffoldChapterSheet({
    chapterId: 'chocolate-1002000',
    rows: [
      ['フローラ', 'お花が咲きましたよ。', '', '', '', '', '', '', 'dialogue', 's1'],
      ['フローラ', 'どうぞ受け取ってください。', '', '', '', '', '', '', 'dialogue', 's1'],
    ],
    entries: [
      { entry_id: '1:1:1:1:s1:1', script_id: 's1', position: 1 },
      { entry_id: '1:1:1:1:s1:2', script_id: 's1', position: 2 },
    ],
    inventory: {},
    glossaryIndex: index,
  });
  assert.ok(soloSheet.addresses.some((a) => a.speaker === 'フローラ' && a.addressee === 'マスター'));
  assert.equal(soloSheet.characters[0].voice, '');

  // Locked Master address + per-locale voice MUST survive in batches without literal マスター
  soloSheet.characters[0].voice = {
    cn: '温柔礼貌的花神口吻',
    tw: '溫柔有禮的花神口吻',
    en: 'Gentle, polite floral goddess tone',
  };
  soloSheet.addresses[0].tw = '您';
  const slice = sheetSliceForBatch(soloSheet, {
    speakers: ['フローラ'],
    text: 'お花が咲きましたよ。',
    scriptId: 's1',
    locale: 'tw',
  });
  assert.equal(slice.addresses.length, 1);
  assert.equal(slice.addresses[0].target, '您');
  assert.equal(slice.voices.length, 1);
  assert.equal(slice.voices[0].voice, '溫柔有禮的花神口吻');

  // validateSheetAdvisory flags missed locked terms and drifted gender controls
  const lockedSheet = {
    terms: [{ jp: 'シバ', cn: '示巴', tw: '示巴', en: 'SHEBA' }],
    gender_controls: [{ token: '[&彼:彼女]', cn: '[&他:她]', tw: '[&他:她]', en: '[&he:she] (or [&He:She])' }],
  };
  const missed = validateSheetAdvisory(lockedSheet, 'シバと[&彼:彼女]', '希巴和[&他:他]', 'cn');
  assert.ok(missed.some((w) => w.startsWith('sheet-term-missed: シバ')));
  assert.ok(missed.some((w) => w.startsWith('sheet-gender-control-drift: [&彼:彼女]')));
  const clean = validateSheetAdvisory(lockedSheet, 'シバと[&彼:彼女]', '示巴和[&他:她]', 'cn');
  assert.deepEqual(clean, []);
});

test('glossary matcher blocks katakana substring garbage (チン inside ナイチンゲール, マリー inside オルガマリー) and compacts TW notes', () => {
  const index = buildGlossaryIndex({
    namesRows: [
      ['ナイチンゲール・サンタ', '南丁格尔·圣诞', 'Nightingale (Santa)', '', '女性', ''],
      ['ナイチンゲール', '南丁格尔', 'Nightingale', '', '女性', ''],
      ['チン', '陈', 'Chen', '', '男性', ''],
      ['オルガマリー', '奥尔加玛丽', 'Olga Marie', '', '女性', ''],
      ['オルガ', '奥尔加', 'Olga', '', '女性', ''],
      ['マリー', '玛丽', 'Marie', '', '女性', ''],
    ],
    overrideRows: [
      ['アルトリア', '阿尔托莉雅', '阿爾托莉亞'],
    ],
  });

  const text = 'ナイチンゲール・サンタとオルガマリーとアルトリア・キャスター';
  const matchedTw = matchGlossaryForRow(text, '', 'tw', index);
  const sources = matchedTw.map((m) => m.source);

  assert.ok(sources.includes('ナイチンゲール・サンタ'));
  assert.ok(sources.includes('オルガマリー'));
  assert.ok(sources.includes('アルトリア'), 'separated component before ・ must still match');
  assert.equal(sources.includes('チン'), false, 'must NEVER match チン inside ナイチンゲール');
  assert.equal(sources.includes('ナイチンゲール'), false, 'must not duplicate substring covered by longer compound');
  assert.equal(sources.includes('マリー'), false, 'must NEVER match マリー inside オルガマリー');
  assert.equal(sources.includes('オルガ'), false, 'must NEVER match オルガ inside オルガマリー');

  // TW non-override target is pre-converted S2T with compact tag (no 74-char boilerplate)
  const olga = matchedTw.find((m) => m.source === 'オルガマリー');
  assert.equal(olga.target, '奧爾加瑪麗');
  assert.ok(olga.note.includes('s2t ref'));
  assert.equal(olga.note.includes('render in Traditional Chinese'), false);
});

test('characterContextsForSpeakers filters by locale and batchText when options are provided', () => {
  const index = buildCharacterContextIndex([
    ['speaker_id', 'aliases', 'base_general', 'base_english', 'source_pattern', 'conditional_general', 'conditional_english', 'prompt_sakura'],
    ['紅閻魔', '紅閻魔,ベニ', '礼貌认真', 'Polite and earnest', 'でち|まちゅ', '保留句末啾', 'Use occasional chirp', 'sakura'],
  ]);

  const enNoTic = characterContextsForSpeakers(index, ['紅閻魔'], { locale: 'en', batchText: '普通の会話です。' });
  assert.deepEqual(enNoTic, [{ speaker: '紅閻魔', base: 'Polite and earnest' }]);

  const enWithTic = characterContextsForSpeakers(index, ['紅閻魔'], { locale: 'en', batchText: 'お帰りなさいでち！' });
  assert.deepEqual(enWithTic, [{
    speaker: '紅閻魔',
    base: 'Polite and earnest',
    source_pattern: 'でち|まちゅ',
    conditional: 'Use occasional chirp',
  }]);
});

test('punctuation-policy catches EN multi-dot ellipsis and validator catches expanded S/T chars without homograph false positives', () => {
  assert.ok(punctuationProblems('en', '……', 'Wait......').warnings.includes('multi-dot-ellipsis-in-english'));
  assert.deepEqual(punctuationProblems('en', '……', 'Wait...').warnings, []);

  const index = buildGlossaryIndex({});
  const twConfig = { label: 'Traditional Chinese' };
  const cnConfig = { label: 'Simplified Chinese' };

  const simpLeak = validateTranslation(['マシュ', '来てください', '', '', '', '', '', '', 'dialogue', 's1'], twConfig, {
    name: '瑪修', dialog: '请来这里见一个朋友。',
  }, index);
  assert.ok(simpLeak.errors.includes('simplified-chars-in-tw'));

  // Shared homographs valid in TW (里, 制, 划, 后, 面, 台) must NOT trigger simplified-chars-in-tw
  const validTw = validateTranslation(['マシュ', 'テスト', '', '', '', '', '', '', 'dialogue', 's1'], twConfig, {
    name: '瑪修', dialog: '一里路、制度、划船、皇后、面前、台北。',
  }, index);
  assert.deepEqual(validTw.errors, []);

  const tradLeak = validateTranslation(['マシュ', '来てください', '', '', '', '', '', '', 'dialogue', 's1'], cnConfig, {
    name: '玛修', dialog: '請來見一個朋友。',
  }, index);
  assert.ok(tradLeak.errors.includes('traditional-chars-in-cn'));
});

test('end-to-end cross-script context, scene_recap, incremental next-wave, qa-extract --new-only, and Pass-2 review-export', (t) => {
  const work = makeWork(t);
  const id = 'event-99990';
  const seed = join(work, '_seed');
  mkdirSync(seed, { recursive: true });
  writeFileSync(join(seed, '9400000310.txt'), '＄01\n＠マシュ\n最初の節です。\n[k]\n\n＠マシュ\nシバを確認します。\n[k]\n', 'utf8');
  writeFileSync(join(seed, '9400000320.txt'), '＄01\n＠マシュ\n次の節に入りました。\n[k]\n', 'utf8');
  writeFileSync(join(work, `atlas-${id}.json`), JSON.stringify({
    schema_version: 2,
    region: 'JP',
    story_library_id: id,
    story_kind: 'event',
    atlas_source_kind: 'event',
    atlas_event_id: 99990,
    script_occurrences: [
      { war_id: 9010, quest_id: 1, phase: 1, script_slot: 1, script_id: '9400000310', script_url: 'https://static.atlasacademy.io/JP/Script/94/9400000310.txt' },
      { war_id: 9010, quest_id: 2, phase: 1, script_slot: 1, script_id: '9400000320', script_url: 'https://static.atlasacademy.io/JP/Script/94/9400000320.txt' },
    ],
  }), 'utf8');
  execFileSync(process.execPath, [libraryCli, 'build', id, seed, work]);

  // 1. sheet-init + lock voice and term
  cli(['sheet-init', id, work]);
  const sheetPath = join(work, id, 'translation', 'chapter-sheet.json');
  const sheet = JSON.parse(readFileSync(sheetPath, 'utf8'));
  sheet.status = 'locked';
  sheet.characters[0].voice = { cn: '礼貌认真的后辈口吻', tw: '有禮認真的後輩口吻', en: 'Polite, earnest kouhai' };
  sheet.terms.push({ jp: 'シバ', cn: '示巴', tw: '示巴', en: 'SHEBA' });
  writeFileSync(sheetPath, JSON.stringify(sheet, null, 2), 'utf8');

  // 2. First next-wave exports both batches; batch-002 has cross-script previous_context
  const w1 = cli(['next-wave', id, 'en', work]);
  assert.equal(w1.wave_size, 2);
  const b1Path = join(work, id, 'translation', 'en', 'batch-001.json');
  const b2Path = join(work, id, 'translation', 'en', 'batch-002.json');
  const b1 = JSON.parse(readFileSync(b1Path, 'utf8'));
  const b2Before = JSON.parse(readFileSync(b2Path, 'utf8'));
  assert.equal(b2Before.previous_context_from_prev_script, true);
  assert.equal(b2Before.previous_context.length, 2);
  assert.equal(b1.chapter_sheet.voices[0].voice, 'Polite, earnest kouhai');

  // 3. Write batch-001 response WITH scene_recap and an EN -kun honorific to verify flagging
  const respDir = join(work, id, 'translation', 'en', 'responses');
  mkdirSync(respDir, { recursive: true });
  writeFileSync(join(respDir, 'batch-001.json'), JSON.stringify({
    event_id: 99990,
    locale: 'en',
    scene_recap: 'Mash opened section 1 and checked SHEBA.',
    translations: [
      { entry_id: b1.entries[0][0], name: 'Mash', dialog: 'This is the first section, Senpai-kun.' },
      { entry_id: b1.entries[1][0], name: 'Mash', dialog: 'Checking SHEBA now.' },
    ],
  }), 'utf8');

  // 4. Second next-wave skips rewriting completed batch-001 and injects scene_recap into batch-002
  const b1MtimeBefore = statSync(b1Path).mtimeMs;
  const w2 = cli(['next-wave', id, 'en', work]);
  assert.equal(w2.completed_batches, 1);
  assert.equal(w2.wave_size, 1);
  assert.equal(statSync(b1Path).mtimeMs, b1MtimeBefore, 'completed batch-001 should not be rewritten');
  const b2After = JSON.parse(readFileSync(b2Path, 'utf8'));
  assert.equal(b2After.previous_scene_recap, 'Mash opened section 1 and checked SHEBA.');
  assert.equal(b2After.previous_context[1][4], 'Checking SHEBA now.');

  // 5. Complete batch-002 and run review-export (100% side-by-side Pass-2 packets)
  writeFileSync(join(respDir, 'batch-002.json'), JSON.stringify({
    event_id: 99990,
    locale: 'en',
    translations: [
      { entry_id: b2After.entries[0][0], name: 'Mash', dialog: 'We have entered the next section.' },
    ],
  }), 'utf8');

  const rev = cli(['review-export', id, 'en', work]);
  assert.equal(rev.packet_count, 2);
  assert.equal(rev.total_rows, 3);
  assert.ok(rev.flagged_rows >= 1);
  const p1 = JSON.parse(readFileSync(rev.packets[0].review_file, 'utf8'));
  assert.equal(p1.format, 'review-v1');
  assert.equal(p1.entries[0][5], 'This is the first section, Senpai-kun.');
  assert.ok(p1.entries[0][6].includes('en_jp_honorific'));

  // 6. Apply batch-001..002, verify report flags missing qa-review.json, then verify --new-only skips applied rows
  cli(['apply', id, 'en', respDir, work, '--model', 'DeepSeek-V4.1-Flash', '--harness', 'DSH']);
  const repNoQa = cli(['report', id, work]);
  assert.ok(repNoQa.provenance_warnings.some((w) => w.includes('en: no qa-review.json')));

  const qaNewOnly = cli(['qa-extract', id, 'en', work, '--new-only']);
  assert.equal(qaNewOnly.new_only, true);
  assert.equal(qaNewOnly.skipped_already_applied, 3);
  assert.equal(qaNewOnly.candidate_count, 0);

  const revNewOnly = cli(['review-export', id, 'en', work, '--new-only']);
  assert.equal(revNewOnly.packet_count, 0);
  assert.equal(revNewOnly.skipped_already_applied_packets, 2);
});
