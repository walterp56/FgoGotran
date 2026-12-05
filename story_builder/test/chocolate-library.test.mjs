import test from 'node:test';
import assert from 'node:assert/strict';
import {
  buildManifest,
  chapterIdForServant,
  parseChapterId,
  validateManifest,
} from '../chocolate-library.mjs';

const owner = (ceId, servantId, servantName, ceName) => ({
  ce_id: ceId,
  ce_name: ceName,
  servant_id: servantId,
  servant_name: servantName,
});

const shop = (id, ceId, scriptId, scriptName) => ({
  id,
  targetIds: [ceId],
  scriptId,
  scriptName,
  slot: 1,
  priority: 1,
});

test('maps chocolate CEs to their owning servant, not the CE id', () => {
  const events = [{
    id: 80603,
    name: 'Valentine 2026',
    startedAt: 1000,
    shop: [shop(1, 9805010, '9403352350', '特製お団子')],
  }];
  const manifest = buildManifest(events, new Map([[9805010, owner(9805010, 101700, '宮本武蔵', '特製お団子')]]), 'now');
  assert.equal(manifest.chapters.length, 1);
  assert.equal(manifest.chapters[0].chapter_id, 'chocolate-101700');
  assert.equal(manifest.chapters[0].servant_id, 101700);
  assert.equal(manifest.chapters[0].canonical.ce_id, 9805010);
  assert.equal(manifest.chapters[0].canonical.script_id, '9403352350');
});

test('selects the latest event as canonical and keeps older variants', () => {
  const events = [
    { id: 80043, name: 'Valentine 2016', startedAt: 100, shop: [shop(1, 9800001, '9400000001', 'old')] },
    { id: 80603, name: 'Valentine 2026', startedAt: 900, shop: [shop(2, 9800002, '9400000002', 'new')] },
  ];
  const manifest = buildManifest(events, new Map([
    [9800001, owner(9800001, 101700, '宮本武蔵', 'old')],
    [9800002, owner(9800002, 101700, '宮本武蔵', 'new')],
  ]), 'now');
  assert.equal(manifest.chapters[0].variants.length, 2);
  assert.equal(manifest.chapters[0].canonical.event_id, 80603);
  assert.equal(manifest.chapters[0].canonical.script_id, '9400000002');
});

test('ignores shops without a script or without a CE owner', () => {
  const events = [{
    id: 80603,
    name: 'Valentine 2026',
    startedAt: 900,
    shop: [
      shop(1, 9800001, 'NONE', 'none'),
      shop(2, 9800002, '9400000002', 'unowned'),
    ],
  }];
  const manifest = buildManifest(events, new Map(), 'now');
  assert.equal(manifest.chapters.length, 0);
});

test('chapter ids are stable and parse back to the servant id', () => {
  assert.equal(chapterIdForServant(101700), 'chocolate-101700');
  assert.equal(parseChapterId('chocolate-101700'), 101700);
  assert.throws(() => parseChapterId('valentine-80603'));
  assert.throws(() => chapterIdForServant(0));
});

test('manifest validation catches duplicate chapter ids', () => {
  const manifest = {
    version: 1,
    chapters: [
      { chapter_id: 'chocolate-101700', servant_id: 101700, canonical: { event_id: 1, script_id: '1' }, variants: [{}] },
      { chapter_id: 'chocolate-101700', servant_id: 101700, canonical: { event_id: 1, script_id: '1' }, variants: [{}] },
    ],
  };
  assert.match(validateManifest(manifest).join('\n'), /duplicate chapter/);
});
