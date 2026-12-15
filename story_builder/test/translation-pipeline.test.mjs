import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  classifyRubySpans,
  extractRawScriptMeta,
  genderControlTokens,
  isValidGenderControl,
  normalizeOfficialQuotes,
  sceneCutEntryOffsets,
} from '../lib/fgo-script-meta.mjs';
import {
  approxS2T,
  buildCrossServerNameChecks,
  buildGlossaryIndex,
  formatGenderNote,
  matchGlossaryForRow,
} from '../lib/glossary-matcher.mjs';
import {
  scaffoldChapterSheet,
  sheetSliceForBatch,
  validateRowAgainstSheet,
} from '../lib/chapter-sheet.mjs';
import { alignOfficialLocale } from '../lib/official-prefill.mjs';
import { fillServantNamesFromGlossary } from '../story-library.mjs';
import {
  formatReadableBatch,
  qaExtract,
  scriptBatchRanges,
  validateTranslation,
} from '../story-translation.mjs';

test('classifies ordinary furigana vs semantic, spaced, and foreign FGO ruby', () => {
  const line = '汝らに未来〈さ　き〉はなく、過去〈こ　こ〉で佇〈たたず〉み、剣士〈セイバー〉と珈琲〈コーヒー〉。';
  const { ordinary, semantic } = classifyRubySpans(line);
  assert.deepEqual(ordinary.map((x) => x.full), ['佇〈たたず〉', '珈琲〈コーヒー〉']);
  assert.deepEqual(semantic.map((x) => x.full), ['未来〈さ　き〉', '過去〈こ　こ〉', '剣士〈セイバー〉']);
});

test('handles normal and empty-side Atlas gender controls', () => {
  const tokens = genderControlTokens('この時期だけです[&:よ]。[%1][&:さん]、[&だ:]。');
  assert.deepEqual(tokens, ['[&:よ]', '[&:さん]', '[&だ:]']);
  assert.ok(tokens.every(isValidGenderControl));
  assert.equal(isValidGenderControl('[&:]'), false);
  assert.equal(isValidGenderControl('[&他:她]'), true);
});

test('normalizes official Atlas corner quotes to Story Library locale policy', () => {
  assert.equal(normalizeOfficialQuotes('cn', '「それ」は見えない。'), '『それ』は見えない。');
  assert.equal(normalizeOfficialQuotes('tw', '「外層『內層』」'), '“外層『內層』”');
  assert.equal(normalizeOfficialQuotes('en', 'He said 「hello」.'), 'He said "hello".');
});

test('extracts [charaSet] cast and [scene] cuts from raw FGO script', () => {
  const raw = [
    '＄01-00',
    '[charaSet A 1098001 1 マシュ]',
    '[charaSet V 98115000 1 エフェクト用]',
    '[scene 10000]',
    '＠マシュ',
    '先輩！',
    '[k]',
    '[fadeout black 1.0]',
    '[scene 20000]',
    '＠？？？',
    'ふむ。',
    '[k]',
  ].join('\n');
  const meta = extractRawScriptMeta(raw);
  assert.deepEqual(meta.cast.map((c) => c.label), ['マシュ']);
  const cuts = sceneCutEntryOffsets([6, 11], meta.sceneCutLines);
  assert.deepEqual([...cuts], [1]);
});

test('glossary matcher prioritizes speaker, sheet, TW overrides, and explicit unknown gender', () => {
  const index = buildGlossaryIndex({
    termsRows: [
      ['聖杯', '圣杯', 'Holy Grail', '', 'item', ''],
      ['宝具', '宝具', 'Noble Phantasm', '', 'game_term', ''],
      ['魔術', '魔术', 'Magecraft', '', 'game_term', ''],
      ['英霊', '英灵', 'Heroic Spirit', '', 'game_term', ''],
      ['令呪', '令咒', 'Command Spell', '', 'game_term', ''],
      ['特異点', '特异点', 'Singularity', '', 'place', ''],
    ],
    namesRows: [
      ['フォウ', '芙芙', 'Fou', '', '', 'Fou'],
      ['杉谷善住坊', '杉谷善住坊', 'Sugitani Zenjubou', '', '性別不明', ''],
    ],
    overrideRows: [
      ['アルトリア', '阿尔托莉雅', '阿爾托莉亞'],
      ['沖田総司', '冲田总司', '沖田總司'],
    ],
  });

  // Even when a row hits 6 terms, speaker フォウ and direct TW override アルトリア are never evicted.
  const text = 'フォウ\n聖杯と宝具と魔術と英霊と令呪と特異点とアルトリア・キャスター';
  const matched = matchGlossaryForRow(text, 'フォウ', 'tw', index);
  const fou = matched.find((m) => m.source === 'フォウ');
  const altria = matched.find((m) => m.source === 'アルトリア');
  assert.ok(fou, 'speaker フォウ must never be evicted');
  assert.match(fou.note, /gender: unknown/);
  assert.ok(altria, 'direct TW override アルトリア must match even without character_names row');
  assert.equal(altria.target, '阿爾托莉亞');

  // Cross-server detector flags 阿爾托莉雅 in TW but NOT identical names like 沖田總司 or 杉谷善住坊.
  const checks = buildCrossServerNameChecks([
    ['アルトリア', '阿尔托莉雅', '阿爾托莉亞'],
    ['沖田総司', '冲田总司', '沖田總司'],
  ]);
  assert.ok(checks.cnOnlyFormsInTw.has('阿爾托莉雅'));
  assert.equal(checks.cnOnlyFormsInTw.has('沖田總司'), false);
  assert.equal(formatGenderNote(''), 'gender: unknown (no gendered honorific)');
});

test('validator catches ungendered honorific, S2T mainland name in TW, semantic ruby drop, and allows empty-side gender control', () => {
  const index = buildGlossaryIndex({
    namesRows: [['フォウ', '芙芙', 'Fou', '', '', '']],
    overrideRows: [['アルトリア', '阿尔托莉雅', '阿爾托莉亞']],
  });
  const twConfig = { label: 'Traditional Chinese' };

  // 1. Ungendered honorific + S2T mainland name leak
  const row1 = ['マシュ', 'フォウさんとアルトリアです', '', '', '', '', '', '', 'dialogue', 's1'];
  const res1 = validateTranslation(row1, twConfig, {
    name: '瑪修',
    dialog: '是芙芙先生和阿爾托莉雅',
  }, index);
  assert.equal(res1.errors.length, 0);
  assert.ok(res1.warnings.some((w) => w.startsWith('ungendered-honorific: 芙芙先生')));
  assert.ok(res1.warnings.some((w) => w.startsWith('cn-name-form-in-tw: 阿爾托莉雅')));

  // 2. Empty-side gender control [&:よ] passes with 0 errors and 0 ascii-punctuation warnings
  const row2 = ['マシュ', 'この時期だけです[&:よ]。', '', '', '', '', '', '', 'dialogue', 's1'];
  const res2 = validateTranslation(row2, twConfig, {
    name: '瑪修',
    dialog: '只有這個時期而已[&:喔]。',
  }, index);
  assert.deepEqual(res2.errors, []);
  assert.deepEqual(res2.warnings, []);

  // 3. Ordinary furigana drop does not warn, whereas semantic ruby drop DOES warn
  const rowFuri = ['マシュ', '佇〈たたず〉む。', '', '', '', '', '', '', 'dialogue', 's1'];
  const resFuri = validateTranslation(rowFuri, twConfig, { name: '瑪修', dialog: '佇立。' }, index);
  assert.deepEqual(resFuri.warnings, []);
  assert.equal(resFuri.stats.furiganaDropped, 1);

  const rowSem = ['マシュ', '未来〈さ　き〉を見る。', '', '', '', '', '', '', 'dialogue', 's1'];
  const resSem = validateTranslation(rowSem, twConfig, { name: '瑪修', dialog: '看向未來。' }, index);
  assert.ok(resSem.warnings.includes('dialog-semantic-ruby-dropped'));
});

test('alignOfficialLocale normalizes official quotes (Option A) and isolates small structural fixups', () => {
  const rows = [
    ['マシュ', '「それ」は見えない。', '', '', '', '', '', '', 'dialogue', 's1'],
    ['マシュ', '[&自分:わたし]も行きます！', '', '', '', '', '', '', 'dialogue', 's1'],
  ];
  const entries = [
    { entry_id: '1:1:1:1:s1:5', script_id: 's1', position: 1 },
    { entry_id: '1:1:1:1:s1:6', script_id: 's1', position: 2 },
  ];
  const scriptsById = new Map([
    ['s1', {
      entries: [
        { type: 'dialogue', name: '瑪修', dialog: '看不見「那個」。' },
        { type: 'dialogue', name: '瑪修', dialog: '我也要去！' },
      ],
    }],
  ]);
  const index = buildGlossaryIndex({});
  const twConfig = { label: 'Traditional Chinese' };
  const res = alignOfficialLocale({
    locale: 'tw',
    rows,
    entries,
    scriptsById,
    validateRow: (row, item) => validateTranslation(row, twConfig, item, index),
  });
  assert.equal(res.status, 'official_with_fixups');
  assert.equal(res.usable_with_fixups, true);
  assert.equal(res.valid_official_rows, 1);
  assert.equal(res.translations[0].dialog, '看不見『那個』。');
  assert.equal(res.fixups.length, 1);
  assert.equal(res.fixups[0].entry_id, '1:1:1:1:s1:6');
  assert.deepEqual(res.fixups[0].problems, ['gender-controls-changed']);
});

test('scaffoldChapterSheet and sheetSliceForBatch lock ungendered honorifics and gender controls', () => {
  const index = buildGlossaryIndex({
    namesRows: [
      ['フォウ', '芙芙', 'Fou', '', '', ''],
      ['マシュ', '瑪修', 'Mash', '', '女性', ''],
    ],
  });
  const rows = [
    ['マシュ', 'フォウさんは[&彼:彼女]と一緒です。', '', '', '', '', '', '', 'dialogue', 's1'],
    ['？？？', '再起動〈い　け　る〉！', '', '', '', '', '', '', 'dialogue', 's1'],
  ];
  const entries = [
    { entry_id: '1:1:1:1:s1:1', script_id: 's1', position: 1 },
    { entry_id: '1:1:1:1:s1:2', script_id: 's1', position: 2 },
  ];
  const rawMeta = new Map([['s1', { cast: [{ label: 'オルガマリー' }], sceneCutLines: [] }]]);
  const sheet = scaffoldChapterSheet({
    chapterId: 'main-999',
    rows,
    entries,
    inventory: {},
    rawMetaByScript: rawMeta,
    glossaryIndex: index,
  });
  assert.equal(sheet.addresses[0].addressee, 'フォウ');
  assert.equal(sheet.addresses[0].cn, '芙芙');
  assert.equal(sheet.gender_controls[0].cn, '[&他:她]');
  assert.equal(sheet.wordplay[0].jp, '再起動〈い　け　る〉');

  const slice = sheetSliceForBatch(sheet, {
    speakers: ['？？？'],
    text: '再起動〈い　け　る〉！',
    scriptId: 's1',
    locale: 'cn',
  });
  assert.deepEqual(slice.cast_hint_do_not_reveal_name, ['オルガマリー']);
  assert.deepEqual(validateRowAgainstSheet({ characters: [{ jp: 'マシュ', cn: '玛修' }] }, 'マシュ', '马修', 'cn'),
    ['sheet-speaker-mismatch: expected 玛修']);
});

test('readable-v2 batch formatter emits one line per entry and end-to-end wave + repeat + QA CLI flow works', async () => {
  const tmp = await mkdtemp(join(tmpdir(), 'fgo-story-pipeline-'));
  try {
    const ch = 'interlude-99999';
    const chDir = join(tmp, ch);
    await mkdir(chDir, { recursive: true });
    const header = 'jp_name\tjp_dialog\tcn_name\tcn_dialog\ttw_name\ttw_dialog\ten_name\ten_dialog\ttype\tscript';
    const r1 = 'マシュ\tこれは繰り返しの長い台詞ですね。\t\t\t\t\t\t\tdialogue\ts1';
    const r2 = 'マシュ\tフォウさん、未来〈さ　き〉へ行こう！\t\t\t\t\t\t\tdialogue\ts1';
    const r3 = 'マシュ\tこれは繰り返しの長い台詞ですね。\t\t\t\t\t\t\tdialogue\ts2';
    await writeFile(join(chDir, ch + '.tsv'), [header, r1, r2, r3].join('\n') + '\n', 'utf8');
    const inventory = {
      schema_version: 2,
      story_library_id: ch,
      script_occurrences: [
        { war_id: 1, quest_id: 99999, phase: 1, script_slot: 1, script_id: 's1', script_url: 'https://static.atlasacademy.io/JP/Script/s1.txt' },
        { war_id: 1, quest_id: 99999, phase: 2, script_slot: 1, script_id: 's2', script_url: 'https://static.atlasacademy.io/JP/Script/s2.txt' },
      ],
      entries: [
        { tsv_row: 1, entry_id: '1:99999:1:1:s1:10', script_id: 's1', scene_id: '1:99999:1:1:s1', position: 1, branch_id: '1:99999:1:1:s1:5.1' },
        { tsv_row: 2, entry_id: '1:99999:1:1:s1:20', script_id: 's1', scene_id: '1:99999:1:1:s1', position: 2 },
        { tsv_row: 3, entry_id: '1:99999:2:1:s2:10', script_id: 's2', scene_id: '1:99999:2:1:s2', position: 1 },
      ],
    };
    await writeFile(join(chDir, 'source-inventory.json'), JSON.stringify(inventory, null, 2), 'utf8');

    const cli = (args) => JSON.parse(execFileSync(process.execPath, ['story_builder/story-translation.mjs', ...args], { encoding: 'utf8' }));

    // 1. sheet-init
    const sheetRes = cli(['sheet-init', ch, tmp]);
    assert.equal(sheetRes.created, true);
    assert.equal(sheetRes.summary.repeated_long_lines, 1);

    // 2. next-wave exports readable-v2 batches (2 batches: s1 and s2)
    const wave1 = cli(['next-wave', ch, 'cn', tmp, '--size', '1']);
    assert.equal(wave1.batch_count, 2);
    assert.equal(wave1.wave_size, 1);
    const b1Text = await readFile(join(tmp, ch, 'translation', 'cn', 'batch-001.json'), 'utf8');
    assert.ok(b1Text.split('\n').length > 10, 'readable-v2 must be multi-line, not 1-line minified');
    const b1 = JSON.parse(b1Text);
    assert.equal(b1.format, 'readable-v2');
    assert.equal(b1.entries[0][5].branch, '5.1');
    assert.deepEqual(b1.entries[1][5].ruby_keep, ['未来〈さ　き〉']);

    // 3. Write response for batch-001 (with an intentional semantic ruby drop to test qa-extract + qa-apply)
    const respDir = join(tmp, ch, 'translation', 'cn', 'responses');
    await mkdir(respDir, { recursive: true });
    await writeFile(join(respDir, 'batch-001.json'), JSON.stringify({
      event_id: null,
      locale: 'cn',
      translations: [
        { entry_id: '1:99999:1:1:s1:10', name: '玛修', dialog: '这是重复的长台词呢。' },
        { entry_id: '1:99999:1:1:s1:20', name: '玛修', dialog: '芙芙，去未来吧！' },
      ],
      term_proposals: [{ source: 'テスト語', target: '测试词', category: 'game_term', note: 'test' }],
    }), 'utf8');

    // 4. next-wave propagates exact repeat into s2 -> chapter becomes done automatically!
    const wave2 = cli(['next-wave', ch, 'cn', tmp]);
    assert.equal(wave2.repeats_propagated, 1);
    assert.equal(wave2.done, true);
    assert.equal(wave2.ledger_synced.added, 1);

    // 5. qa-extract catches the dropped semantic ruby row; qa-apply patches it cleanly
    const qa = cli(['qa-extract', ch, 'cn', tmp]);
    assert.ok(qa.candidate_count >= 1);
    const patchPath = join(tmp, ch, 'translation', 'cn', 'qa-patch.json');
    await writeFile(patchPath, JSON.stringify({
      locale: 'cn',
      fixes: [{ entry_id: '1:99999:1:1:s1:20', name: '玛修', dialog: '芙芙，去未来〈前方〉吧！', reason: 'keep semantic ruby' }],
    }), 'utf8');
    const patched = cli(['qa-apply', ch, 'cn', patchPath, tmp]);
    assert.equal(patched.patched_rows, 1);
    assert.equal(patched.check_ok, true);

    // 6. apply fills all 3 rows
    const applied = cli(['apply', ch, 'cn', respDir, tmp]);
    assert.equal(applied.applied, true);
    assert.equal(applied.applied_rows, 3);
    assert.equal(applied.pending, 0);

    // 7. formatReadableBatch & scriptBatchRanges sanity
    assert.equal(scriptBatchRanges(inventory.entries, 85).length, 2);
    assert.ok(formatReadableBatch({ a: 1, entries: [[1, 2]] }).includes('"entries": [\n    [1,2]\n  ]'));
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});

test('alignOfficialLocale collapses repeated per-row script failures by (script_id, reason)', () => {
  const rows = [
    ['マシュ', '台詞1', '', '', '', '', '', '', 'dialogue', 's1'],
    ['マシュ', '台詞2', '', '', '', '', '', '', 'dialogue', 's1'],
    ['マシュ', '台詞3', '', '', '', '', '', '', 'dialogue', 's1'],
    ['マシュ', '台詞4', '', '', '', '', '', '', 'dialogue', 's2'],
    ['マシュ', '台詞5', '', '', '', '', '', '', 'dialogue', 's2'],
  ];
  const entries = rows.map((row, idx) => ({
    entry_id: `1:1:1:1:${row[9]}:${idx + 1}`,
    script_id: row[9],
    position: idx + 1,
  }));
  const scriptsById = new Map([
    ['s1', { error: 'HTTP 404' }],
    ['s2', { error: 'HTTP 404' }],
  ]);
  const res = alignOfficialLocale({ locale: 'cn', rows, entries, scriptsById });
  assert.equal(res.status, 'needs_ai');
  assert.equal(res.failure_count, 5);
  assert.equal(res.failed_scripts, 2);
  assert.equal(res.failures.length, 2);
  assert.deepEqual(res.failures[0], {
    script_id: 's1',
    reason: 'HTTP 404',
    affected_rows: 3,
    first_entry_id: '1:1:1:1:s1:1',
  });
  assert.deepEqual(res.failures[1], {
    script_id: 's2',
    reason: 'HTTP 404',
    affected_rows: 2,
    first_entry_id: '1:1:1:1:s2:4',
  });
});

test('validateTranslation accepts plural 貴様ら / てめえら while keeping singular enforcement strict', () => {
  const index = buildGlossaryIndex({});
  const cnConfig = { label: 'Simplified Chinese' };
  const twConfig = { label: 'Traditional Chinese' };

  // Plural 貴様ら accepted in CN and TW
  const rowKisamaPlural = ['敵', '貴様らに用はない！', '', '', '', '', '', '', 'dialogue', 's1'];
  assert.deepEqual(
    validateTranslation(rowKisamaPlural, cnConfig, { name: '敌人', dialog: '你们这些家伙我没空理会！' }, index).warnings,
    [],
  );
  assert.deepEqual(
    validateTranslation(rowKisamaPlural, twConfig, { name: '敵人', dialog: '你們這些傢伙我沒空理會！' }, index).warnings,
    [],
  );

  // Plural てめえら accepted in CN and TW
  const rowTemeePlural = ['敵', 'てめえら黙れ！', '', '', '', '', '', '', 'dialogue', 's1'];
  assert.deepEqual(
    validateTranslation(rowTemeePlural, cnConfig, { name: '敌人', dialog: '你们这帮混蛋闭嘴！' }, index).warnings,
    [],
  );
  assert.deepEqual(
    validateTranslation(rowTemeePlural, twConfig, { name: '敵人', dialog: '你們這幫混蛋閉嘴！' }, index).warnings,
    [],
  );

  // Singular 貴様 still requires 你这家伙
  const rowKisamaSingular = ['敵', '貴様に用はない！', '', '', '', '', '', '', 'dialogue', 's1'];
  const resSing = validateTranslation(rowKisamaSingular, cnConfig, { name: '敌人', dialog: '你们这些家伙我没空理会！' }, index);
  assert.ok(resSing.warnings.includes('person-mapping-missed: 貴様 -> 你这家伙'));

  // Mixed plural + singular in the same line still requires singular 你这家伙
  const rowMixed = ['敵', '貴様ら……いや、貴様だ！', '', '', '', '', '', '', 'dialogue', 's1'];
  const resMixed = validateTranslation(rowMixed, cnConfig, { name: '敌人', dialog: '你们这些家伙……不，就是你！' }, index);
  assert.ok(resMixed.warnings.includes('person-mapping-missed: 貴様 -> 你这家伙'));
});

test('qaExtract flags sheet_wordplay, tone_size, and long_em_dash without flagging normal 2/3-dash bars', async () => {
  const tmp = await mkdtemp(join(tmpdir(), 'fgo-story-qa-triggers-'));
  try {
    const ch = 'chocolate-99999';
    const chDir = join(tmp, ch);
    const respDir = join(chDir, 'translation', 'tw', 'responses');
    await mkdir(respDir, { recursive: true });
    const header = 'jp_name\tjp_dialog\tcn_name\tcn_dialog\ttw_name\ttw_dialog\ten_name\ten_dialog\ttype\tscript';
    const rows = [
      'イプシロン\t普通の台詞です―――確認。\t\t\t\t\t\t\tdialogue\ts1',
      'イプシロン\t⟬L⟭すごく大きい声！\t\t\t\t\t\t\tdialogue\ts1',
      'イプシロン\tＷでかいチョコだよ。\t\t\t\t\t\t\tdialogue\ts1',
      'イプシロン\t星が見えるすたーーーーー\t\t\t\t\t\t\tdialogue\ts1',
      'イプシロン\t普通の台詞その二。\t\t\t\t\t\t\tdialogue\ts1',
    ];
    await writeFile(join(chDir, ch + '.tsv'), [header, ...rows].join('\n') + '\n', 'utf8');
    await writeFile(join(chDir, 'source-inventory.json'), JSON.stringify({
      schema_version: 2,
      story_library_id: ch,
      script_occurrences: [{ war_id: 1, quest_id: 1, phase: 1, script_slot: 1, script_id: 's1' }],
      entries: [
        { tsv_row: 1, entry_id: 'shop:1:1:1:s1:1', script_id: 's1', scene_id: 'shop:1:1:1:s1', position: 1 },
        { tsv_row: 2, entry_id: 'shop:1:1:1:s1:2', script_id: 's1', scene_id: 'shop:1:1:1:s1', position: 2 },
        { tsv_row: 3, entry_id: 'shop:1:1:1:s1:3', script_id: 's1', scene_id: 'shop:1:1:1:s1', position: 3 },
        { tsv_row: 4, entry_id: 'shop:1:1:1:s1:4', script_id: 's1', scene_id: 'shop:1:1:1:s1', position: 4 },
        { tsv_row: 5, entry_id: 'shop:1:1:1:s1:5', script_id: 's1', scene_id: 'shop:1:1:1:s1', position: 5 },
      ],
    }, null, 2), 'utf8');
    await writeFile(join(chDir, 'translation', 'chapter-sheet.json'), JSON.stringify({
      schema_version: 2,
      chapterId: ch,
      status: 'locked',
      characters: [{ jp: 'イプシロン', cn: '伊普西龙', tw: '伊普西龍', en: 'Epsilon' }],
      wordplay: [
        { entry_id: 'shop:1:1:1:s1:4', jp: '星が見えるすたーーーーー' },
        { jp: 'Ｗでかい / Ｗテュフォン' },
      ],
    }, null, 2), 'utf8');
    await writeFile(join(respDir, 'batch-001.json'), JSON.stringify({
      event_id: null,
      locale: 'tw',
      translations: [
        { entry_id: 'shop:1:1:1:s1:1', name: '伊普西龍', dialog: '普通台詞——確認―――完成。' },
        { entry_id: 'shop:1:1:1:s1:2', name: '伊普西龍', dialog: '非常大聲！' },
        { entry_id: 'shop:1:1:1:s1:3', name: '伊普西龍', dialog: '雙倍的大巧克力喔。' },
        { entry_id: 'shop:1:1:1:s1:4', name: '伊普西龍', dialog: '看得見星星耶，star——————' },
        { entry_id: 'shop:1:1:1:s1:5', name: '伊普西龍', dialog: '普通台詞第二句。' },
      ],
    }, null, 2), 'utf8');

    const res = await qaExtract(ch, 'tw', tmp, { spotRate: 0.001 });
    const extracted = JSON.parse(await readFile(res.qa_candidates_path, 'utf8'));
    const byId = new Map(extracted.candidates.map((c) => [c.entry_id, c.reasons]));

    assert.ok(byId.get('shop:1:1:1:s1:2')?.includes('tone_size:large'));
    assert.ok(byId.get('shop:1:1:1:s1:3')?.includes('sheet_wordplay'));
    assert.ok(byId.get('shop:1:1:1:s1:4')?.includes('sheet_wordplay'));
    assert.ok(byId.get('shop:1:1:1:s1:4')?.includes('long_em_dash'));
    // Row 1 has standard Chinese `——` (2) and FGO bar `―――` (3) -> must NOT trigger long_em_dash/tone_size/sheet_wordplay
    const row1Reasons = byId.get('shop:1:1:1:s1:1') ?? [];
    assert.equal(row1Reasons.includes('long_em_dash'), false);
    assert.equal(row1Reasons.includes('sheet_wordplay'), false);
    assert.equal(row1Reasons.some((r) => r.startsWith('tone_size:')), false);
    // Row 5 is plain normal -> not flagged
    assert.equal(byId.has('shop:1:1:1:s1:5'), false);
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});

test('classifyRubySpans captures compound ノ kanji bases and validateTranslation respects sheet-approved ruby drops', () => {
  const { semantic } = classifyRubySpans('剣儀ノ十七〈け ん ぎ の じ ゅ う な な〉！');
  assert.deepEqual(semantic.map((x) => x.full), ['剣儀ノ十七〈け ん ぎ の じ ゅ う な な〉']);

  const index = buildGlossaryIndex({});
  const cnConfig = { label: 'Simplified Chinese' };
  const sheet = {
    status: 'locked',
    wordplay: [
      { jp: '十七〈け ん ぎ の じ ゅ う な な〉', cn: '剑仪之十七', tw: '劍儀之十七', en: 'Sword Rite Seventeen' },
      { jp: '夢界浄天〈む か い じ ょ う て ん〉', cn: '梦界净天', tw: '夢界淨天', en: 'Dream Realm' },
      { jp: 'エラン・ヴィタール〈命　よ〉', cn: 'Élan Vital〈生命啊〉', tw: 'Élan Vital〈生命啊〉', en: 'Élan Vital〈O life〉' },
      { jp: '未来〈さ　き〉', cn: '', tw: '', en: '' },
    ],
  };

  // 1. Sheet-approved phonetic ruby drop -> 0 warnings (even when existing sheet entry stored shorter suffix `十七〈...〉`)
  const rowDrop = ['ジュネス', '剣儀ノ十七〈け ん ぎ の じ ゅ う な な〉、夢界浄天〈む か い じ ょ う て ん〉！', '', '', '', '', '', '', 'dialogue', 's1'];
  const resDrop = validateTranslation(rowDrop, cnConfig, { name: '热内斯', dialog: '剑仪之十七，梦界净天！' }, index, sheet);
  assert.deepEqual(resDrop.warnings, []);

  // 2. Sheet-locked ruby with 〈〉 that translator dropped -> STILL warns
  const rowKeep = ['ジュネス', 'エラン・ヴィタール〈命　よ〉！', '', '', '', '', '', '', 'dialogue', 's1'];
  const resKeep = validateTranslation(rowKeep, cnConfig, { name: '热内斯', dialog: '生命啊！' }, index, sheet);
  assert.ok(resKeep.warnings.includes('dialog-semantic-ruby-dropped'));

  // 3. Undecided draft sheet entry (empty target) -> STILL warns if dropped
  const rowUndecided = ['ジュネス', '未来〈さ　き〉を見る。', '', '', '', '', '', '', 'dialogue', 's1'];
  const resUndecided = validateTranslation(rowUndecided, cnConfig, { name: '热内斯', dialog: '看向未来。' }, index, sheet);
  assert.ok(resUndecided.warnings.includes('dialog-semantic-ruby-dropped'));
});

test('qaExtract flags TW mainland particle 的哦 in tw_mainland_watchlist', async () => {
  const tmp = await mkdtemp(join(tmpdir(), 'fgo-story-tw-watch-'));
  try {
    const ch = 'chocolate-99998';
    const chDir = join(tmp, ch);
    const respDir = join(chDir, 'translation', 'tw', 'responses');
    await mkdir(respDir, { recursive: true });
    const header = 'jp_name\tjp_dialog\tcn_name\tcn_dialog\ttw_name\ttw_dialog\ten_name\ten_dialog\ttype\tscript';
    const row1 = 'ジュネス\t大丈夫だよ。\t\t\t\t\t\t\tdialogue\ts1';
    await writeFile(join(chDir, ch + '.tsv'), [header, row1].join('\n') + '\n', 'utf8');
    await writeFile(join(chDir, 'source-inventory.json'), JSON.stringify({
      schema_version: 2,
      story_library_id: ch,
      script_occurrences: [{ war_id: 1, quest_id: 1, phase: 1, script_slot: 1, script_id: 's1' }],
      entries: [{ tsv_row: 1, entry_id: 'shop:1:1:1:s1:1', script_id: 's1', scene_id: 'shop:1:1:1:s1', position: 1 }],
    }, null, 2), 'utf8');
    await writeFile(join(respDir, 'batch-001.json'), JSON.stringify({
      event_id: null,
      locale: 'tw',
      translations: [{ entry_id: 'shop:1:1:1:s1:1', name: '熱內斯', dialog: '沒問題的哦。' }],
    }, null, 2), 'utf8');
    const res = await qaExtract(ch, 'tw', tmp, { spotRate: 0.001 });
    assert.ok(res.reason_counts['tw_mainland_watchlist:的哦'] === 1);
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});

test('next-wave excludes propagated repeats from pending, explicit batch supersedes repeats.json, and check all works', async () => {
  const tmp = await mkdtemp(join(tmpdir(), 'fgo-story-repeats-all-'));
  try {
    const ch = 'chocolate-99997';
    const chDir = join(tmp, ch);
    await mkdir(chDir, { recursive: true });
    const header = 'jp_name\tjp_dialog\tcn_name\tcn_dialog\ttw_name\ttw_dialog\ten_name\ten_dialog\ttype\tscript';
    const r1 = '蛇女房\tこれは繰り返しの長い台詞ですね。\t\t\t\t\t\t\tdialogue\ts1';
    const r2 = '蛇女房\tこれは繰り返しの長い台詞ですね。\t\t\t\t\t\t\tdialogue\ts2';
    const r3 = '蛇女房\t新しい台詞だよ。\t\t\t\t\t\t\tdialogue\ts2';
    await writeFile(join(chDir, ch + '.tsv'), [header, r1, r2, r3].join('\n') + '\n', 'utf8');
    await writeFile(join(chDir, 'source-inventory.json'), JSON.stringify({
      schema_version: 2,
      story_library_id: ch,
      script_occurrences: [
        { war_id: 1, quest_id: 1, phase: 1, script_slot: 1, script_id: 's1' },
        { war_id: 1, quest_id: 1, phase: 2, script_slot: 1, script_id: 's2' },
      ],
      entries: [
        { tsv_row: 1, entry_id: '1:1:1:1:s1:10', script_id: 's1', scene_id: '1:1:1:1:s1', position: 1 },
        { tsv_row: 2, entry_id: '1:1:2:1:s2:10', script_id: 's2', scene_id: '1:1:2:1:s2', position: 1 },
        { tsv_row: 3, entry_id: '1:1:2:1:s2:20', script_id: 's2', scene_id: '1:1:2:1:s2', position: 2 },
      ],
    }, null, 2), 'utf8');

    const cli = (args) => JSON.parse(execFileSync(process.execPath, ['story_builder/story-translation.mjs', ...args], { encoding: 'utf8' }));

    // 1. Export & translate batch-001 (cn)
    cli(['next-wave', ch, 'cn', tmp, '--size', '1']);
    const cnResp = join(chDir, 'translation', 'cn', 'responses');
    await mkdir(cnResp, { recursive: true });
    await writeFile(join(cnResp, 'batch-001.json'), JSON.stringify({
      event_id: null,
      locale: 'cn',
      translations: [{ entry_id: '1:1:1:1:s1:10', name: '蛇女房', dialog: '这是重复的长台词呢。' }],
    }), 'utf8');

    // 2. next-wave propagates s2:10 into repeats.json AND excludes s2:10 from batch-002 pending
    const w2 = cli(['next-wave', ch, 'cn', tmp, '--size', '1']);
    assert.equal(w2.repeats_propagated, 1);
    const b2 = JSON.parse(await readFile(join(chDir, 'translation', 'cn', 'batch-002.json'), 'utf8'));
    assert.deepEqual(b2.pending, ['1:1:2:1:s2:20']);
    assert.equal(b2.existing['1:1:2:1:s2:10'].dialog, '这是重复的长台词呢。');

    // 3. Worker writes batch-002 INCLUDING s2:10 -> NO duplicate-entry-id error vs repeats.json
    await writeFile(join(cnResp, 'batch-002.json'), JSON.stringify({
      event_id: null,
      locale: 'cn',
      translations: [
        { entry_id: '1:1:2:1:s2:10', name: '蛇女房', dialog: '这是重复的长台词呢。' },
        { entry_id: '1:1:2:1:s2:20', name: '蛇女房', dialog: '这是新台词哦。' },
      ],
    }), 'utf8');
    const cnCheck = cli(['check', ch, 'cn', cnResp, tmp]);
    assert.equal(cnCheck.ok, true);
    assert.equal(cnCheck.error_count, 0);
    assert.equal(cnCheck.entries, 3);

    // 4. Two explicit batch files duplicating the same entry_id MUST still fail
    await writeFile(join(cnResp, 'batch-003.json'), JSON.stringify({
      event_id: null,
      locale: 'cn',
      translations: [{ entry_id: '1:1:2:1:s2:20', name: '蛇女房', dialog: '重复冲突。' }],
    }), 'utf8');
    assert.throws(() => cli(['check', ch, 'cn', cnResp, tmp]), /Command failed/);
    await rm(join(cnResp, 'batch-003.json'));

    // 5. Fill tw and en responses and verify `check <id> all` succeeds in one call
    for (const [loc, nm, d1, d2] of [
      ['tw', '蛇女房', '這是重複的長台詞呢。', '這是新台詞喔。'],
      ['en', 'Hebi Nyōbō', 'This is a long repeated line.', 'This is a new line.'],
    ]) {
      const rdir = join(chDir, 'translation', loc, 'responses');
      await mkdir(rdir, { recursive: true });
      await writeFile(join(rdir, 'batch-001.json'), JSON.stringify({
        event_id: null,
        locale: loc,
        translations: [
          { entry_id: '1:1:1:1:s1:10', name: nm, dialog: d1 },
          { entry_id: '1:1:2:1:s2:10', name: nm, dialog: d1 },
          { entry_id: '1:1:2:1:s2:20', name: nm, dialog: d2 },
        ],
      }), 'utf8');
    }
    const allCheck = cli(['check', ch, 'all', tmp]);
    assert.equal(allCheck.ok, true);
    assert.equal(allCheck.complete, true);
    assert.equal(allCheck.error_count, 0);
    assert.equal(allCheck.missing_from_required, 0);
    assert.deepEqual(Object.keys(allCheck.locales).sort(), ['cn', 'en', 'tw']);
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});

test('fillServantNamesFromGlossary fills JP-only Atlas gaps from local glossary and TW overrides', () => {
  const maps = {
    byJp: new Map([
      ['蛇女房', { cn: '蛇女房', en: 'Hebi Nyōbō' }],
      ['アルトリア', { cn: '阿尔托莉雅', en: 'Altria Pendragon' }],
    ]),
    byNorm: new Map(),
    twOverrides: new Map([
      ['アルトリア', '阿爾托莉亞'],
    ]),
  };
  assert.deepEqual(
    fillServantNamesFromGlossary({ jp: '蛇女房', cn: '', tw: '', en: '' }, maps),
    { jp: '蛇女房', cn: '蛇女房', tw: '蛇女房', en: 'Hebi Nyōbō' },
  );
  assert.deepEqual(
    fillServantNamesFromGlossary({ jp: 'アルトリア', cn: '', tw: '', en: '' }, maps),
    { jp: 'アルトリア', cn: '阿尔托莉雅', tw: '阿爾托莉亞', en: 'Altria Pendragon' },
  );
  assert.equal(approxS2T('芙萝拉'), '芙蘿拉');
  assert.equal(approxS2T('热内斯·克莱恩'), '熱內斯·克萊恩');
  assert.equal(approxS2T('雏鹤'), '雛鶴');
});

test('scaffoldChapterSheet adds Master address locks and qaExtract catches per-speaker 你/您 mixing without flagging plural 你们', async () => {
  const index = buildGlossaryIndex({
    namesRows: [['フローラ', '芙萝拉', 'Flora', '', '女性', '']],
  });
  const sheet = scaffoldChapterSheet({
    chapterId: 'chocolate-1002000',
    rows: [
      ['フローラ', 'あなたに贈ります。', '', '', '', '', '', '', 'dialogue', 's1'],
      ['フローラ', 'マスター、いかがですか？', '', '', '', '', '', '', 'dialogue', 's1'],
    ],
    entries: [
      { entry_id: 'shop:1:1:1:s1:1', script_id: 's1', position: 1 },
      { entry_id: 'shop:1:1:1:s1:2', script_id: 's1', position: 2 },
    ],
    inventory: {},
    glossaryIndex: index,
  });
  const masterAddr = sheet.addresses.find((a) => a.speaker === 'フローラ' && a.addressee === 'マスター');
  assert.ok(masterAddr, 'top speaker addressing Master must get a TODO_LOCK address entry');
  assert.equal(masterAddr.count, 2);

  const tmp = await mkdtemp(join(tmpdir(), 'fgo-story-pronoun-mix-'));
  try {
    const ch = 'chocolate-99996';
    const chDir = join(tmp, ch);
    const respDir = join(chDir, 'translation', 'tw', 'responses');
    await mkdir(respDir, { recursive: true });
    const header = 'jp_name\tjp_dialog\tcn_name\tcn_dialog\ttw_name\ttw_dialog\ten_name\ten_dialog\ttype\tscript';
    const rows = [
      'フローラ\tあなたへ。1\t\t\t\t\t\t\tdialogue\ts1',
      'フローラ\tあなたへ。2\t\t\t\t\t\t\tdialogue\ts1',
      'フローラ\tあなたへ。3\t\t\t\t\t\t\tdialogue\ts1',
      'マシュ\t先輩と皆さんへ。1\t\t\t\t\t\t\tdialogue\ts1',
      'マシュ\t皆さんへ。2\t\t\t\t\t\t\tdialogue\ts1',
    ];
    await writeFile(join(chDir, ch + '.tsv'), [header, ...rows].join('\n') + '\n', 'utf8');
    await writeFile(join(chDir, 'source-inventory.json'), JSON.stringify({
      schema_version: 2,
      story_library_id: ch,
      script_occurrences: [{ war_id: 1, quest_id: 1, phase: 1, script_slot: 1, script_id: 's1' }],
      entries: rows.map((_, i) => ({
        tsv_row: i + 1,
        entry_id: `shop:1:1:1:s1:${i + 1}`,
        script_id: 's1',
        scene_id: 'shop:1:1:1:s1',
        position: i + 1,
      })),
    }, null, 2), 'utf8');
    await writeFile(join(respDir, 'batch-001.json'), JSON.stringify({
      event_id: null,
      locale: 'tw',
      translations: [
        { entry_id: 'shop:1:1:1:s1:1', name: '芙蘿拉', dialog: '送給你。' },
        { entry_id: 'shop:1:1:1:s1:2', name: '芙蘿拉', dialog: '再次送給你。' },
        { entry_id: 'shop:1:1:1:s1:3', name: '芙蘿拉', dialog: '只有您知道呢。' },
        // Mash uses 您 + plural 你們 -> must NOT trigger pronoun_register_mix
        { entry_id: 'shop:1:1:1:s1:4', name: '瑪修', dialog: '交給您了。' },
        { entry_id: 'shop:1:1:1:s1:5', name: '瑪修', dialog: '交給你們大家了。' },
      ],
    }, null, 2), 'utf8');

    const res = await qaExtract(ch, 'tw', tmp, { spotRate: 0.001 });
    const extracted = JSON.parse(await readFile(res.qa_candidates_path, 'utf8'));
    const byId = new Map(extracted.candidates.map((c) => [c.entry_id, c.reasons]));
    assert.ok(byId.get('shop:1:1:1:s1:3')?.includes('pronoun_register_mix'));
    assert.equal(byId.get('shop:1:1:1:s1:4')?.includes('pronoun_register_mix') ?? false, false);
    assert.equal(byId.get('shop:1:1:1:s1:5')?.includes('pronoun_register_mix') ?? false, false);
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
});

test('local glossary overrides censored Atlas CN names and validator blocks cn-censored-name without false positives', () => {
  const maps = {
    byJp: new Map([
      ['呼延灼', { cn: '呼延灼', en: 'Huyan Zhuo' }],
    ]),
    byNorm: new Map(),
    twOverrides: new Map(),
  };
  // Atlas CN returned censored 吾绰, but curated character_names.tsv wins with 呼延灼
  assert.deepEqual(
    fillServantNamesFromGlossary({ jp: '呼延灼', cn: '吾绰', tw: '呼延灼', en: 'Huyan Zhuo' }, maps),
    { jp: '呼延灼', cn: '呼延灼', tw: '呼延灼', en: 'Huyan Zhuo' },
  );

  const index = buildGlossaryIndex({});
  const cnConfig = { label: 'Simplified Chinese' };

  // 1. Censored speaker name 吾绰 -> hard error
  const r1 = ['呼延灼', '夏！！', '', '', '', '', '', '', 'dialogue', 's1'];
  const res1 = validateTranslation(r1, cnConfig, { name: '吾绰', dialog: '夏天！！' }, index);
  assert.ok(res1.errors.some((e) => e.startsWith('cn-censored-name: 吾绰')));

  // 2. Censored dialogue mention 吾绰 -> hard error
  const r2 = ['', '呼延灼ならやりかねない。', '', '', '', '', '', '', 'choice', 's1'];
  const res2 = validateTranslation(r2, cnConfig, { name: '', dialog: '我觉得吾绰的话说不定做得出来。' }, index);
  assert.ok(res2.errors.some((e) => e.startsWith('cn-censored-name: 吾绰')));

  // 3. Numbered class censorship code 暗匿者042 -> hard error
  const r3 = ['荊軻', '一杯やろう。', '', '', '', '', '', '', 'dialogue', 's1'];
  const res3 = validateTranslation(r3, cnConfig, { name: '暗匿者042', dialog: '来喝一杯吧。' }, index);
  assert.ok(res3.errors.some((e) => e.startsWith('cn-censored-name: 暗匿者042')));

  // 4. Ordinary idiom without 呂布 in JP -> zero false positive
  const r4 = ['マシュ', '敵は猛獣のようです！', '', '', '', '', '', '', 'dialogue', 's1'];
  const res4 = validateTranslation(r4, cnConfig, { name: '玛修', dialog: '敌人如虎狼般凶猛！' }, index);
  assert.deepEqual(res4.errors, []);

  // 5. Descriptive 重瞳 alongside uncensored 项羽 -> zero false positive
  const r5 = ['項羽', '項羽の瞳が光る。', '', '', '', '', '', '', 'dialogue', 's1'];
  const res5 = validateTranslation(r5, cnConfig, { name: '项羽', dialog: '项羽那双威严的重瞳闪耀着光芒。' }, index);
  assert.deepEqual(res5.errors, []);
});
