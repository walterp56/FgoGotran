import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runProgress } from '../catalog-progress.mjs';
import { CATALOG_COLUMNS, PROGRESS_COLUMNS, commitCatalog, readCatalog } from '../lib/story-catalog.mjs';

const script = fileURLToPath(new URL('../catalog-progress.mjs', import.meta.url));
const id = 'event-123';
const version = '2026.12.18.1';
const header = CATALOG_COLUMNS.join('\t');
const nextHeader = [...CATALOG_COLUMNS, ...PROGRESS_COLUMNS].join('\t');
const row = '"event-123"\tJP\tCN\tTW\t"The ""Return"""\tEvents\t\t"progressing"\t2026-12-17';
const other = 'event-456\tJ\tC\tT\tE\tEvents\t✓\tfinished\t2026-01-01';
const initial = '\uFEFF' + header + '\r\n# comment\r\n' + row + '\r\n\n' + other;
const progressing = ['--status', 'progressing', '--version', version];
const update = [...progressing, '--jp', '第二節', '--cn', '第二节', '--tw', '第二節', '--en', 'Section "2"'];

function fixture(t) {
  const dir = mkdtempSync(join(tmpdir(), 'catalog-progress-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const path = join(dir, 'catalog.tsv');
  writeFileSync(path, initial);
  return {
    dir, path,
    read: () => readFileSync(path, 'utf8'),
    run: (cmd, ...args) => runProgress([cmd, id, '--catalog', path, ...args]),
  };
}

test('CLI show and check are read-only, apply preserves quotes, BOM, mixed endings and neighboring bytes', (t) => {
  const { path, read, dir } = fixture(t);
  const run = (cmd, ...args) => JSON.parse(execFileSync(process.execPath, [
    script, cmd, id, '--catalog', path, ...args,
  ], { encoding: 'utf8' }));
  const shown = run('show');
  const checked = run('check', ...update);
  assert.equal(shown.before.enTitle, 'The "Return"');
  assert.equal(shown.fingerprint, checked.fingerprint);
  assert.equal(checked.applied, false);
  assert.equal(checked.after.translatedThrough.tw, '第二節');
  assert.equal(read(), initial);
  const applied = run('apply', ...update, '--expect', checked.fingerprint);
  assert.equal(applied.applied, true);
  assert.equal(read(), initial.replace(header, nextHeader)
    .replace(row, row + '\t第二節\t第二节\t第二節\t"Section ""2"""\t' + version));
  assert.deepEqual(applied.after, readCatalog(read()).get(id));
  assert.equal(applied.nextFingerprint, run('show').fingerprint);
  assert.deepEqual(readdirSync(dir), ['catalog.tsv']);
});

test('clear is version-bound, latest-only keeps progress, finished removes all optional cells', (t) => {
  const { run, read } = fixture(t);
  const apply = (...args) => run('apply', ...args, '--expect', run('check', ...args).fingerprint);
  apply(...update);
  assert.equal(apply(...update).changed, false);
  const latest = apply('--latest', 'true').after;
  assert.equal(latest.latest, 1);
  assert.equal(latest.translatedThrough.en, 'Section "2"');
  const cleared = apply(...progressing, '--clear').after;
  assert.equal(cleared.translatedThroughVersion, version);
  assert.equal(cleared.translatedThrough, undefined);
  assert.equal(cleared.status, 'progressing');
  assert.ok(read().includes('\t\t\t\t""\t' + version));
  const finished = apply('--status', 'finished', '--latest', 'false').after;
  assert.equal(finished.translatedThroughVersion, undefined);
  assert.equal(finished.latest, 0);
  assert.equal(read(), initial.replace(header, nextHeader).replace('"progressing"', '"finished"'));
});

test('invalid or stale requests never change the file', (t) => {
  const { run, path, read, dir } = fixture(t);
  for (const args of [[], progressing, update.slice(0, -2), [...update, '--clear'],
    [...update, '--jp', '別'], [...update.slice(0, -1), ''], [...update.slice(0, -1), 'x\ty'],
    ['--status', 'finished', '--clear'], ['--latest', 'maybe'], ['--status', 'progressing', '--clear']]) {
    assert.throws(() => run('check', ...args));
  }
  assert.throws(() => run('apply', ...update), /--expect/);
  assert.equal(read(), initial);
  const { fingerprint } = run('check', ...update);
  const edited = initial.replace(other, other.replace('456', '457'));
  writeFileSync(path, edited);
  assert.throws(() => run('apply', ...update, '--expect', fingerprint), /stale/);
  assert.throws(() => commitCatalog(path, initial, initial), /changed/);
  assert.equal(read(), edited);
  assert.deepEqual(readdirSync(dir), ['catalog.tsv']);
});

test('rejects duplicate chapters and progress cells under a legacy header', () => {
  assert.throws(() => readCatalog(initial + '\n' + row), /duplicate/);
  assert.throws(() => readCatalog(initial + '\t\t\t\t\t' + version), /column count/);
});
