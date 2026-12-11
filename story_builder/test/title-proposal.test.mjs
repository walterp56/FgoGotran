import test from 'node:test';
import assert from 'node:assert/strict';
import {
  applyProposal,
  catalogHeader,
  findChapterRow,
  parseCatalog,
  validateProposal,
} from '../title-proposal.mjs';

const row = (chapterId, jp, cn, tw, en) =>
  [chapterId, jp, cn, tw, en, 'Main Story', '', 'finished', '2026-12-05'].join('\t');

const catalog = (rows) => [catalogHeader.join('\t'), ...rows].join('\n') + '\n';

test('parses the catalog header and rows', () => {
  const parsed = parseCatalog(catalog([row('main-500', 'JP', 'CN', 'TW', 'EN')]));
  assert.equal(parsed.rows.length, 1);
  assert.equal(parsed.rows[0].chapter_id, 'main-500');
  assert.equal(parsed.rows[0].en_title, 'EN');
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
