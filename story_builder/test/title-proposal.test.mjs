import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  applyProposal,
  buildContext,
  catalogHeader,
  findChapterRow,
  parseCatalog,
  validateProposal,
} from '../title-proposal.mjs';
import { PROGRESS_COLUMNS, readCatalog } from '../lib/story-catalog.mjs';

const row = (chapterId, jp, cn, tw, en) =>
  [chapterId, jp, cn, tw, en, 'Main Story', '', 'finished', '2026-12-05'].join('\t');

const catalog = (rows) => [catalogHeader.join('\t'), ...rows].join('\n') + '\n';

test('parses the catalog header and rows', () => {
  const parsed = parseCatalog(catalog([row('main-500', 'JP', 'CN', 'TW', 'EN')]));
  assert.equal(parsed.rows.length, 1);
  assert.equal(parsed.rows[0].chapter_id, 'main-500');
  assert.equal(parsed.rows[0].en_title, 'EN');
});

test('new daily events opt into progressing and latest while title-only edits retain metadata and quotes', () => {
  const text = catalog([row('main-500', 'J', 'C', 'T', 'E')]).replaceAll('\n', '\r\n');
  const proposal = { chapter_id: 'event-123', titles: { jp: 'J', cn: 'C', tw: 'T', en: 'The "Return"' } };
  const added = applyProposal(text, proposal, { status: 'progressing', latest: true, order: '2026-12-17' });
  assert.equal(added.text, text + 'event-123\tJ\tC\tT\t"The ""Return"""\tEvents\t✓\tprogressing\t2026-12-17\r\n');
  const entry = readCatalog(added.text).get('event-123');
  assert.equal(entry.status, 'progressing');
  assert.equal(entry.latest, 1);
  assert.equal(entry.enTitle, proposal.titles.en);
  const edited = applyProposal(added.text, { ...proposal, titles: { ...proposal.titles, en: 'Again' } });
  assert.equal(edited.text, added.text.replace('"The ""Return"""', '"Again"'));
  assert.throws(() => applyProposal(added.text, proposal, { status: 'finished' }), /new chapters only/);
  assert.throws(() => applyProposal(text, proposal, { status: 'unknown' }), /status/);
});

test('title edits and new rows preserve optional daily progress columns', () => {
  const text = [
    [...catalogHeader, ...PROGRESS_COLUMNS].join('\t'),
    row('main-500', 'JP', 'CN', 'TW', 'EN'),
    'event-80646\tJP\tCN\tTW\tEN\tEvents\t✓\tprogressing\t2026-12-17\t第二節\t第二节\t第二節\tSection 2\t2026.12.18.1',
  ].join('\n');
  const titles = { jp: 'JP2', cn: 'CN2', tw: 'TW2', en: 'EN2' };
  const edited = applyProposal(text, { chapter_id: 'event-80646', titles });
  const added = applyProposal(edited.text, { chapter_id: 'event-99999', titles });
  assert.equal(parseCatalog(added.text).rows.length, 3);
  const entry = readCatalog(added.text).get('event-80646');
  assert.equal(entry.enTitle, 'EN2');
  assert.equal(entry.translatedThrough.tw, '第二節');
  assert.equal(entry.translatedThroughVersion, '2026.12.18.1');
});

test('rejects duplicate chapter rows', () => {
  const text = catalog([
    row('main-500', 'JP', 'CN', 'TW', 'EN'),
    row('main-500', 'JP2', 'CN2', 'TW2', 'EN2'),
  ]);
  assert.throws(() => findChapterRow(parseCatalog(text), 'main-500'), /duplicate/);
});

test('validates a complete title proposal', () => {
  const proposal = {
    chapter_id: 'main-500',
    titles: {
      cn: '余时之始',
      tw: '餘時之始',
      en: 'The Beginning of Aftertime',
    },
  };
  assert.deepEqual(validateProposal(proposal, 'main-500'), []);
});

test('rejects an empty title, kana, or an English Han title', () => {
  assert.match(validateProposal({ chapter_id: 'main-500', titles: { cn: '', tw: 'TW', en: 'EN' } }, 'main-500').join('\n'), /cn: title is empty/);
  assert.match(validateProposal({ chapter_id: 'main-500', titles: { cn: '余时之始', tw: '餘時之始', en: 'After の Time' } }, 'main-500').join('\n'), /kana/);
  assert.match(validateProposal({ chapter_id: 'main-500', titles: { cn: '余时之始', tw: '餘時之始', en: '余时' } }, 'main-500').join('\n'), /Han/);
});

test('applies only the three title columns and preserves the row shape', () => {
  const text = catalog([row('main-499', 'JP0', 'CN0', 'TW0', 'EN0'), row('main-500', 'JP', 'CN', 'TW', 'EN')]);
  const result = applyProposal(text, {
    chapter_id: 'main-500',
    titles: { cn: '余时之始', tw: '餘時之始', en: 'The Beginning of Aftertime' },
  });
  assert.deepEqual(result.row, {
    chapter_id: 'main-500',
    jp_title: 'JP',
    cn_title: 'CN',
    tw_title: 'TW',
    en_title: 'EN',
    category: 'Main Story',
    latest: '',
    status: 'finished',
    order: '2026-12-05',
  });
  const rows = parseCatalog(result.text).rows;
  assert.equal(rows[0].en_title, 'EN0');
  assert.equal(rows[1].cn_title, '余时之始');
  assert.equal(rows[1].tw_title, '餘時之始');
  assert.equal(rows[1].en_title, 'The Beginning of Aftertime');
  assert.equal(rows[1].jp_title, 'JP');
});

test('requires the localized servant prefix for an interlude', () => {
  const servantNames = {
    jp: '渡辺綱',
    cn: '渡边纲',
    tw: '渡邊綱',
    en: 'Watanabe-no-Tsuna',
  };
  const good = {
    chapter_id: 'interlude-91104701',
    titles: {
      jp: '渡辺綱 — 鬼と修羅と華と華',
      cn: '渡边纲 — 鬼与修罗与花与花',
      tw: '渡邊綱 — 鬼與修羅與華與華',
      en: 'Watanabe-no-Tsuna — Oni, Shura, and Two Blossoms',
    },
  };
  assert.deepEqual(validateProposal(good, 'interlude-91104701', servantNames), []);

  const bad = {
    chapter_id: 'interlude-91104701',
    titles: {
      jp: '鬼と修羅と華と華',
      cn: '鬼与修罗与花与花',
      tw: '鬼與修羅與華與華',
      en: 'Oni, Shura, and Two Blossoms',
    },
  };
  assert.match(
    validateProposal(bad, 'interlude-91104701', servantNames).join('\n'),
    /interlude title must start with/
  );
});

test('applies an interlude jp title when the proposal supplies it', () => {
  const text = catalog([row('interlude-91104701', '鬼と修羅と華と華', 'CN', 'TW', 'EN')]);
  const result = applyProposal(text, {
    chapter_id: 'interlude-91104701',
    titles: {
      jp: '渡辺綱 — 鬼と修羅と華と華',
      cn: '渡边纲 — 鬼与修罗与花与花',
      tw: '渡邊綱 — 鬼與修羅與華與華',
      en: 'Watanabe-no-Tsuna — Oni, Shura, and Two Blossoms',
    },
  });
  assert.equal(parseCatalog(result.text).rows[0].jp_title, '渡辺綱 — 鬼と修羅と華と華');
});

test('validates chocolate titles with unlocalized JP en fallback and class disambiguation suffixes', () => {
  const jpOnlyServant = { jp: '蛇女房', cn: '蛇女房', tw: '蛇女房', en: '蛇女房' };
  assert.deepEqual(
    validateProposal({
      chapter_id: 'chocolate-605200',
      titles: {
        jp: '蛇女房 — ごく普通のカレー',
        cn: '蛇女房 — 普通的咖喱',
        tw: '蛇女房 — 普通的咖哩',
        en: 'Hebi Nyōbō — Just an Ordinary Curry',
      },
    }, 'chocolate-605200', jpOnlyServant),
    [],
  );

  // Missing separator in EN still fails loudly even with JP fallback
  assert.match(
    validateProposal({
      chapter_id: 'chocolate-605200',
      titles: {
        jp: '蛇女房 — ごく普通のカレー',
        cn: '蛇女房 — 普通的咖喱',
        tw: '蛇女房 — 普通的咖哩',
        en: 'Just an Ordinary Curry',
      },
    }, 'chocolate-605200', jpOnlyServant).join('\n'),
    /chocolate title must use/,
  );

  // Class suffix in parentheses is accepted
  const lilith = { jp: 'リリス', cn: '莉莉丝', tw: '莉莉絲', en: 'Lilith' };
  assert.deepEqual(
    validateProposal({
      chapter_id: 'chocolate-705100',
      titles: {
        jp: 'リリス（バーサーカー） — イノセント・ダーク',
        cn: '莉莉丝（Berserker） — 纯真之暗',
        tw: '莉莉絲（Berserker） — 純真之闇',
        en: 'Lilith (Berserker) — Innocent Dark',
      },
    }, 'chocolate-705100', lilith),
    [],
  );

  // Simplified fallback in inventory servant.names.tw (e.g. 芙萝拉) normalizes to TW 芙蘿拉
  const floraOldInv = { jp: 'フローラ', cn: '芙萝拉', tw: '芙萝拉', en: 'Flora' };
  assert.deepEqual(
    validateProposal({
      chapter_id: 'chocolate-1002000',
      titles: {
        jp: 'フローラ — チョコレートの花園',
        cn: '芙萝拉 — 巧克力花园',
        tw: '芙蘿拉 — 巧克力花園',
        en: 'Flora — Chocolate Garden',
      },
    }, 'chocolate-1002000', floraOldInv),
    [],
  );

  // Raw JP kana fallback in inventory servant.names.tw accepts valid TW `<servant> — <title>`
  const jpFallbackTw = { jp: 'フローラ', cn: '芙萝拉', tw: 'フローラ', en: 'フローラ' };
  assert.deepEqual(
    validateProposal({
      chapter_id: 'chocolate-1002000',
      titles: {
        jp: 'フローラ — チョコレートの花園',
        cn: '芙萝拉 — 巧克力花园',
        tw: '芙蘿拉 — 巧克力花園',
        en: 'Flora — Chocolate Garden',
      },
    }, 'chocolate-1002000', jpFallbackTw),
    [],
  );
});

test('buildContext and applyProposal support brand-new chapters not yet in catalog.tsv', () => {
  const tmp = mkdtempSync(join(tmpdir(), 'fgo-title-new-'));
  try {
    const ch = 'chocolate-605200';
    const workCh = join(tmp, 'work', ch);
    mkdirSync(workCh, { recursive: true });
    writeFileSync(join(tmp, 'catalog.tsv'), catalog([row('main-500', 'JP', 'CN', 'TW', 'EN')]), 'utf8');
    writeFileSync(
      join(workCh, ch + '.tsv'),
      'jp_name\tjp_dialog\tcn_name\tcn_dialog\ttw_name\ttw_dialog\ten_name\ten_dialog\ttype\tscript\n' +
      '蛇女房\tテスト\t\t\t\t\t\t\tdialogue\t9403358510\n',
      'utf8',
    );
    writeFileSync(join(workCh, 'source-inventory.json'), JSON.stringify({
      story_library_id: ch,
      servant: { id: 605200, names: { jp: '蛇女房', cn: '蛇女房', tw: '蛇女房', en: 'Hebi Nyōbō' } },
      script_occurrences: [{ script_id: '9403358510', script_name: 'ごく普通のカレー' }],
      sources: [{}],
    }), 'utf8');

    const ctx = buildContext(ch, tmp);
    assert.equal(ctx.catalog_row_exists, false);
    assert.equal(ctx.category, 'Valentine');
    assert.equal(ctx.source_title, 'ごく普通のカレー');
    assert.equal(ctx.existing_titles, null);
    assert.equal(ctx.chocolate_title_format.localized_prefixes.en, 'Hebi Nyōbō — ');

    const proposal = {
      chapter_id: ch,
      titles: {
        jp: '蛇女房 — ごく普通のカレー',
        cn: '蛇女房 — 普通的咖喱',
        tw: '蛇女房 — 普通的咖哩',
        en: 'Hebi Nyōbō — Just an Ordinary Curry',
      },
    };
    const appended = applyProposal(catalog([row('main-500', 'JP', 'CN', 'TW', 'EN')]), proposal);
    assert.equal(appended.created, true);
    const parsed = parseCatalog(appended.text);
    assert.equal(parsed.rows.length, 2);
    assert.equal(parsed.rows[1].chapter_id, ch);
    assert.equal(parsed.rows[1].category, 'Valentine');
    assert.equal(parsed.rows[1].order, '2026-02-14');
    assert.equal(parsed.rows[1].en_title, 'Hebi Nyōbō — Just an Ordinary Curry');

    // Re-applying updates in place without creating duplicates
    const updated = applyProposal(appended.text, {
      ...proposal,
      titles: { ...proposal.titles, en: 'Hebi Nyōbō — Ordinary Curry' },
    });
    assert.equal(updated.created, false);
    assert.equal(parseCatalog(updated.text).rows.length, 2);
    assert.equal(parseCatalog(updated.text).rows[1].en_title, 'Hebi Nyōbō — Ordinary Curry');
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
});
