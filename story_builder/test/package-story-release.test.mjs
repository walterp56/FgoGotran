import test from 'node:test';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { runProgress } from '../catalog-progress.mjs';
import {
  buildCatalogDocument,
  checkRelease,
  compareContentVersion,
  nextVersion,
} from '../package-story-release.mjs';
import { CATALOG_COLUMNS, PROGRESS_COLUMNS, readCatalog } from '../lib/story-catalog.mjs';

const execFileAsync = promisify(execFile);
const scriptDir = dirname(fileURLToPath(import.meta.url));
const packagerPath = resolve(scriptDir, '..', 'package-story-release.mjs');

function makeCatalogTsv(rows) {
  const header = 'chapter_id\tjp_title\tcn_title\ttw_title\ten_title\tcategory\tlatest\tstatus\torder';
  return [header, ...rows.map((r) => r.join('\t'))].join('\n') + '\n';
}

const labels = { jp: '第二節', cn: '第二节', tw: '第二節', en: 'Section 2' };
const dayTwo = '2026.12.18.1';
function dailyCatalog(status = 'progressing', fields = [...Object.values(labels), dayTwo]) {
  return [
    [...CATALOG_COLUMNS, ...PROGRESS_COLUMNS].join('\t'),
    ['event-80646', 'JP', 'CN', 'TW', 'EN', 'Events', '✓', status, '2026-12-17', ...fields].join('\t'),
  ].join('\n') + '\n';
}

test('progress labels require four locales and a version, legacy rows remain valid', () => {
  assert.equal(readCatalog(dailyCatalog('progressing', [])).get('event-80646').translatedThrough, undefined);
  for (const fields of [['JP', '', 'TW', 'EN', dayTwo], [...Object.values(labels)], [...Object.values(labels), 'foo']]) {
    assert.throws(() => readCatalog(dailyCatalog('progressing', fields)), /translated_through/);
  }
});

test('offline packaging emits a version-bound label and catalog-only can annotate an old manifest', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'story-daily-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const id = 'event-80646';
  const work = join(dir, 'work');
  const out = join(dir, 'out');
  const catalog = join(dir, 'catalog.tsv');
  const announcements = join(dir, 'announcements.json');
  const latest = join(out, 'story', id, 'latest.json');
  const menu = join(out, 'story', 'latest', 'catalog.json');
  const run = (...args) => execFileAsync(process.execPath, [
    packagerPath, ...args, '--offline', '--out', out, '--catalog', catalog, '--announcements', announcements,
  ]);
  await mkdir(join(work, id), { recursive: true });
  makeFakeStoryDb(join(work, id, id + '.db'));
  await writeFile(catalog, dailyCatalog());
  await writeFile(announcements, '[]');
  await run(id, work, '--version', dayTwo);
  const manifest = JSON.parse(await readFile(latest, 'utf8'));
  assert.deepEqual(manifest.translatedThrough, labels);
  assert.equal(manifest.schemaVersion, 1);
  assert.equal(manifest.status, 'progressing');
  delete manifest.translatedThrough;
  await writeFile(latest, JSON.stringify(manifest));
  await run('--catalog-only');
  const document = JSON.parse(await readFile(menu, 'utf8'));
  assert.deepEqual(document.chapters[0].translatedThrough, labels);
  assert.equal(document.chapters[0].dbSha256, manifest.dbSha256);
  assert.equal(document.schemaVersion, 1);
  await run(id, '--catalog-metadata-only', '--check');
  await assert.rejects(run(id, '--check'), e => e.stdout.includes('translatedThrough'));
  document.chapters[0].translatedThrough.tw = '第三節';
  await writeFile(menu, JSON.stringify(document));
  await assert.rejects(run(id, '--check'), (error) => error.stdout.includes('translatedThrough'));
});

test('only the winning pack supplies progress when the TSV refers to another version', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'story-daily-merge-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const id = 'event-80646';
  const flags = { baseUrl: 'https://cdn.example', offline: false };
  const build = async (remote, status = 'progressing') => {
    const { document } = await buildCatalogDocument(readCatalog(dailyCatalog(status)), dir, flags,
      async () => Response.json({ chapters: [remote] }));
    return document.chapters[0];
  };
  const oldPack = makeManifest(id, '2026.12.17.1', { status: 'progressing' });
  assert.equal((await build(oldPack)).translatedThrough, undefined);
  await mkdir(join(dir, 'story', id), { recursive: true });
  await writeFile(join(dir, 'story', id, 'latest.json'), JSON.stringify(makeManifest(id, dayTwo, {
    status: 'progressing', translatedThrough: labels,
  })));
  const newer = makeManifest(id, '2026.12.19.1', { status: 'progressing' });
  assert.equal((await build(newer)).translatedThrough, undefined);
  newer.translatedThrough = { jp: '第三節', cn: '第三节', tw: '第三節', en: 'Section 3' };
  assert.deepEqual((await build(newer)).translatedThrough, newer.translatedThrough);
  // An older machine's TSV cannot promote a different version to finished.
  const merged = await build(newer, 'finished');
  assert.equal(merged.status, 'progressing');
  assert.deepEqual(merged.translatedThrough, newer.translatedThrough);
  const completed = await build({ ...newer, status: 'finished', translatedThrough: undefined });
  assert.equal(completed.status, 'finished');
  assert.equal(completed.translatedThrough, undefined);
});

function makeFakeStoryDb(dbPath, entryCount = 42) {
  const db = new DatabaseSync(dbPath);
  db.exec(`
    CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
    INSERT INTO meta(key, value) VALUES ('entry_count', '${entryCount}');
    INSERT INTO meta(key, value) VALUES ('coverage_cn', '1');
    INSERT INTO meta(key, value) VALUES ('coverage_tw', '1');
    INSERT INTO meta(key, value) VALUES ('coverage_en', '1');
  `);
  db.close();
}

function makeManifest(chapterId, version, overrides = {}) {
  return {
    manifestVersion: 1,
    schemaVersion: 1,
    minimumAppVersion: '5.0.2',
    generatedAt: '2026-12-15T06:00:00.000Z',
    chapterId,
    titles: { jp: 'JP', cn: 'CN', tw: 'TW', en: 'EN' },
    category: 'Valentine',
    latest: false,
    status: 'finished',
    order: '2026-02-14',
    available: true,
    contentVersion: version,
    dbUrl: `https://cdn.example/story/${chapterId}/releases/${version}/story.db`,
    dbSha256: 'a'.repeat(64),
    dbSize: 123456,
    dbGzUrl: `https://cdn.example/story/${chapterId}/releases/${version}/story.db.gz`,
    dbGzSize: 45678,
    dbGzSha256: 'b'.repeat(64),
    entryCount: 99,
    coverage: { cn: 1, tw: 1, en: 1 },
    ...overrides,
  };
}

async function withMockServer(handler, fn) {
  const server = createServer(handler);
  await new Promise((resolveListen) => server.listen(0, '127.0.0.1', resolveListen));
  const { port } = server.address();
  try {
    return await fn(`http://127.0.0.1:${port}`);
  } finally {
    server.close();
  }
}

test('MacBook package checks just the target manifest and merges the menu without other DBs', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'story-pkg-mac-'));
  const remoteInterlude = makeManifest('interlude-91205101', '2026.12.11.1', {
    category: 'Interludes',
    order: '2026-12-11',
  });
  let catalogRequests = 0;
  let perChapterRequests = 0;

  try {
    await withMockServer(
      (req, res) => {
        if (req.url && req.url.startsWith('/story/latest/catalog.json')) {
          catalogRequests++;
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ chapters: [remoteInterlude] }));
          return;
        }
        if (req.url && req.url.startsWith('/story/')) {
          perChapterRequests++;
        }
        res.writeHead(404);
        res.end('not found');
      },
      async (baseUrl) => {
        const workDir = join(dir, 'work');
        const outDir = join(dir, 'out');
        const catalogFile = join(dir, 'catalog.tsv');
        const announcementsFile = join(dir, 'announcements.json');
        await mkdir(join(workDir, 'chocolate-705200'), { recursive: true });

        await writeFile(
          catalogFile,
          makeCatalogTsv([
            ['interlude-91205101', '杉谷', '杉谷', '杉谷', 'Sugitani', 'Interludes', '', 'finished', '2026-12-11'],
            ['chocolate-705200', '呼延灼', '呼延灼', '呼延灼', 'Huyan Zhuo', 'Valentine', '', 'finished', '2026-02-14'],
          ]),
          'utf8'
        );
        await writeFile(announcementsFile, '[]\n', 'utf8');
        makeFakeStoryDb(join(workDir, 'chocolate-705200', 'chocolate-705200.db'), 88);

        const { stdout } = await execFileAsync(process.execPath, [
          packagerPath,
          'chocolate-705200',
          workDir,
          '--version', '2026.12.16.1',
          '--out', outDir,
          '--base-url', baseUrl,
          '--catalog', catalogFile,
          '--announcements', announcementsFile,
          '--minimum-app-version', '5.0.2',
        ]);
        const report = JSON.parse(stdout);
        assert.equal(report.ok, true);
        assert.deepEqual(report.published.sort(), ['chocolate-705200', 'interlude-91205101']);
        assert.equal(report.manifestSources['interlude-91205101'], 'remote-catalog');
        assert.equal(report.manifestSources['chocolate-705200'], 'local');
        assert.equal(catalogRequests, 1);
        assert.equal(perChapterRequests, 1);

        const catalogJson = JSON.parse(await readFile(join(outDir, 'story', 'latest', 'catalog.json'), 'utf8'));
        assert.equal(catalogJson.chapters.length, 2);
        for (const ch of catalogJson.chapters) {
          assert.equal(ch.available, true);
          assert.equal(typeof ch.dbSize, 'number');
          assert.equal(typeof ch.dbGzSize, 'number');
          assert.equal(typeof ch.entryCount, 'number');
        }

        const checkOut = await execFileAsync(process.execPath, [
          packagerPath,
          'chocolate-705200',
          '--check',
          '--out', outDir,
          '--catalog', catalogFile,
          '--announcements', announcementsFile,
        ]);
        const checkResult = JSON.parse(checkOut.stdout);
        assert.equal(checkResult.ok, true);
        assert.deepEqual(checkResult.localDbChecked, ['chocolate-705200']);
        assert.deepEqual(checkResult.metadataOnlyChecked, ['interlude-91205101']);
      }
    );
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('self-heals from per-chapter latest.json when live catalog.json has broken null entries', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'story-pkg-heal-'));
  const remoteManifest = makeManifest('event-80639', '2026.12.11.1', { category: 'Events', order: '2026-11-11' });
  try {
    await withMockServer(
      (req, res) => {
        if (req.url && req.url.startsWith('/story/latest/catalog.json')) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({
            chapters: [{ chapterId: 'event-80639', available: false, dbSize: null, entryCount: null }],
          }));
          return;
        }
        if (req.url && req.url.startsWith('/story/event-80639/latest.json')) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(remoteManifest));
          return;
        }
        res.writeHead(404);
        res.end('not found');
      },
      async (baseUrl) => {
        const catalog = readCatalog(makeCatalogTsv([
          ['event-80639', 'JP', 'CN', 'TW', 'EN', 'Events', '', 'finished', '2026-11-11'],
        ]));
        const { document, manifestSources } = await buildCatalogDocument(catalog, join(dir, 'out'), {
          baseUrl,
          minimumAppVersion: '5.0.2',
          offline: false,
          allowUnpublished: false,
        });
        assert.equal(manifestSources['event-80639'], 'remote-latest');
        assert.equal(document.chapters[0].available, true);
        assert.equal(document.chapters[0].contentVersion, '2026.12.11.1');
        assert.equal(document.chapters[0].dbSize, 123456);
      }
    );
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('newer live CDN version beats stale local release/cdn manifest and bumps same-day nextVersion', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'story-pkg-ver-'));
  const newerRemote = makeManifest('main-501', '2026.12.16.1', { dbSize: 999999 });
  try {
    await withMockServer(
      (req, res) => {
        if (req.url && req.url.startsWith('/story/latest/catalog.json')) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ chapters: [newerRemote] }));
          return;
        }
        res.writeHead(404);
        res.end('not found');
      },
      async (baseUrl) => {
        const outDir = join(dir, 'out');
        await mkdir(join(outDir, 'story', 'main-501', 'releases', '2026.12.01.1'), { recursive: true });
        await writeFile(
          join(outDir, 'story', 'main-501', 'latest.json'),
          JSON.stringify(makeManifest('main-501', '2026.12.01.1')),
          'utf8'
        );

        const catalog = readCatalog(makeCatalogTsv([
          ['main-501', 'JP', 'CN', 'TW', 'EN', 'Main Story', '', 'finished', '2026-12-01'],
        ]));
        const { document, manifestSources } = await buildCatalogDocument(catalog, outDir, {
          baseUrl,
          minimumAppVersion: '5.0.2',
          offline: false,
          allowUnpublished: false,
        });
        assert.equal(manifestSources['main-501'], 'remote-catalog');
        assert.equal(document.chapters[0].contentVersion, '2026.12.16.1');
        assert.equal(document.chapters[0].dbSize, 999999);

        assert.ok(compareContentVersion({ contentVersion: '2026.12.16.10' }, { contentVersion: '2026.12.16.2' }) > 0);
        const bumped = await nextVersion(
          join(outDir, 'story', 'main-501', 'releases'),
          newerRemote,
          new Date('2026-12-16T12:00:00.000Z')
        );
        assert.equal(bumped, '2026.12.16.2');
      }
    );
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});

test('fails fast when live CDN is unreachable unless --offline, and emits 0 instead of null', async () => {
  const dir = await mkdtemp(join(tmpdir(), 'story-pkg-guard-'));
  try {
    const finishedCatalog = readCatalog(makeCatalogTsv([
      ['chocolate-999999', 'JP', 'CN', 'TW', 'EN', 'Valentine', '', 'finished', '2026-02-14'],
    ]));
    const failingFetch = async () => { throw new Error('network down'); };
    await assert.rejects(
      () => buildCatalogDocument(finishedCatalog, join(dir, 'out'), {
        baseUrl: 'https://cdn.example',
        minimumAppVersion: '5.0.2',
        offline: false,
        allowUnpublished: false,
      }, failingFetch),
      /Failed to fetch live catalog/
    );

    await assert.rejects(
      () => buildCatalogDocument(finishedCatalog, join(dir, 'out'), {
        baseUrl: 'https://cdn.example',
        minimumAppVersion: '5.0.2',
        offline: true,
        allowUnpublished: false,
      }),
      /finished chapter\(s\) have no published manifest.*chocolate-999999/
    );

    const progressingCatalog = readCatalog(makeCatalogTsv([
      ['event-99999', 'JP', 'CN', 'TW', 'EN', 'Events', '', 'progressing', '2026-12-20'],
    ]));
    const { document } = await buildCatalogDocument(progressingCatalog, join(dir, 'out'), {
      baseUrl: 'https://cdn.example',
      minimumAppVersion: '5.0.2',
      offline: true,
      allowUnpublished: false,
    });
    assert.equal(document.chapters[0].available, false);
    assert.equal(document.chapters[0].dbSize, 0);
    assert.equal(document.chapters[0].dbGzSize, 0);
    assert.equal(document.chapters[0].entryCount, 0);

    // checkRelease rejects null numeric fields in catalog.json
    const outDir = join(dir, 'out-bad');
    await mkdir(join(outDir, 'story', 'latest'), { recursive: true });
    await writeFile(join(outDir, 'story', 'latest', 'announcements.json'), '{"announcements":[]}\n', 'utf8');
    await writeFile(
      join(outDir, 'story', 'latest', 'catalog.json'),
      JSON.stringify({
        chapters: [{
          chapterId: 'event-99999',
          titles: { jp: 'JP', cn: 'CN', tw: 'TW', en: 'EN' },
          category: 'Events',
          latest: false,
          status: 'progressing',
          order: '2026-12-20',
          available: false,
          dbSize: null,
          dbGzSize: 0,
          entryCount: null,
        }],
      }),
      'utf8'
    );
    const check = await checkRelease(progressingCatalog, outDir, {
      announcementsPath: join(dir, 'missing-announcements.json'),
      allowUnpublished: false,
      strictLocal: false,
    });
    assert.equal(check.ok, false);
    assert.ok(check.problems.some((p) => p.includes('dbSize must be a non-negative integer')));
    assert.ok(check.problems.some((p) => p.includes('entryCount must be a non-negative integer')));
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
});


test('check reports broken remote-only rows and malformed menus without crashing', async () => {
  const flags = { metadataOnly: true };
  const catalog = readCatalog(dailyCatalog());
  const target = makeManifest('event-80646', dayTwo, { status: 'progressing' });
  const other = makeManifest('main-501', dayTwo, { dbSize: null });
  const result = await checkRelease(catalog, 'unused', flags, target.chapterId, { chapters: [target, other] });
  assert.ok(result.problems.some(problem => problem.includes('main-501: dbSize')));
  for (const menu of [{}, { chapters: [null] }]) {
    const check = await checkRelease(catalog, 'unused', flags, target.chapterId, menu);
    assert.equal(check.ok, false);
    assert.match(check.problems[0], /invalid catalog/i);
  }
});

test('remote-only entries survive and damaged snapshots or conflicting bytes stop a merge', async (t) => {
  const dir = await mkdtemp(join(tmpdir(), 'story-merge-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const id = 'event-80646';
  const row = makeManifest(id, dayTwo, { status: 'progressing' });
  const other = makeManifest('main-501', dayTwo);
  const build = (snapshot) => buildCatalogDocument(readCatalog(dailyCatalog()), dir,
    { baseUrl: 'https://cdn.example' }, async () => Response.json(snapshot));
  const { document } = await build({ chapters: [row, other], minimumAppVersion: '5.1.0' });
  assert.deepEqual(document.chapters.find(ch => ch.chapterId === other.chapterId), other);
  assert.equal(document.minimumAppVersion, '5.1.0');
  await assert.rejects(build({ chapters: [row, row] }), /duplicate/i);
  await assert.rejects(build({ error: 'oops' }), /catalog/i);
  await assert.rejects(build({ chapters: [row, { ...other, dbSize: null }] }), /invalid/i);
  await mkdir(join(dir, 'story', id), { recursive: true });
  await writeFile(join(dir, 'story', id, 'latest.json'), JSON.stringify({ ...row, dbSha256: 'c'.repeat(64) }));
  await assert.rejects(build({ chapters: [row] }), /conflict/i);
});

async function isolatedPack(t) {
  const dir = await mkdtemp(join(tmpdir(), 'story-safety-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  const id = 'event-80646';
  const work = join(dir, 'work');
  const out = join(dir, 'out');
  const catalog = join(dir, 'catalog.tsv');
  const db = join(work, id, id + '.db');
  const latest = join(out, 'story', id, 'latest.json');
  const menu = join(out, 'story', 'latest', 'catalog.json');
  const board = join(out, 'story', 'latest', 'announcements.json');
  const run = (...args) => execFileAsync(process.execPath, [
    packagerPath, ...args, '--out', out, '--catalog', catalog, '--announcements', join(dir, 'absent.json'),
  ]);
  await mkdir(dirname(db), { recursive: true });
  await mkdir(dirname(menu), { recursive: true });
  await writeFile(catalog, dailyCatalog());
  await writeFile(board, 'owner managed');
  makeFakeStoryDb(db);
  return { run, id, db, work, latest, menu, board, catalog };
}

test('metadata-only edits one chapter and can retract labels without touching pack or board', async (t) => {
  const { run, id, work, latest, menu, board, catalog, db } = await isolatedPack(t);
  const original = await readFile(db);
  await run(id, work, '--offline', '--version', dayTwo);
  assert.equal(await readFile(board, 'utf8'), 'owner managed');
  assert.deepEqual(await readFile(db), original);
  const initial = JSON.parse(await readFile(menu));
  const manifest = await readFile(latest, 'utf8');
  initial.minimumAppVersion = '5.1.0';
  initial.chapters.push(makeManifest('event-80639', '2026.12.11.1'));
  await writeFile(menu, JSON.stringify(initial));
  const metadata = (...args) => run(id, '--offline', '--catalog-metadata-only', ...args);
  await writeFile(catalog, dailyCatalog('progressing', ['', '', '', '', dayTwo]));
  await metadata();
  await metadata('--check');
  const updated = JSON.parse(await readFile(menu));
  assert.equal(updated.chapters[0].translatedThrough, undefined);
  delete initial.chapters[0].translatedThrough;
  assert.deepEqual({ ...updated, generatedAt: initial.generatedAt }, initial);
  assert.equal(await readFile(latest, 'utf8'), manifest);
  await writeFile(catalog, dailyCatalog());
  await metadata();
  await metadata('--check');
  assert.deepEqual(JSON.parse(await readFile(menu)).chapters[0].translatedThrough, labels);
  const saved = await readFile(menu, 'utf8');
  await writeFile(catalog, dailyCatalog().replace(dayTwo, '2026.12.19.1'));
  await assert.rejects(metadata(), /version/i);
  await assert.rejects(metadata('--check'), e => (e.stdout + e.stderr).includes('version'));
  assert.equal(await readFile(menu, 'utf8'), saved);
  assert.equal(await readFile(board, 'utf8'), 'owner managed');
});

test('explicit version is checked before any local output is replaced', async (t) => {
  const { run, id, work, latest, menu, board, db } = await isolatedPack(t);
  const before = await readFile(db);
  await withMockServer((req, res) => {
    res.end(JSON.stringify({ chapters: [makeManifest(id, '2026.12.19.1')] }));
  }, async (url) => {
    await assert.rejects(run(id, work, '--version', dayTwo, '--base-url', url), /newer|rollback|older/i);
  });
  await assert.rejects(readFile(menu), { code: 'ENOENT' });
  await assert.rejects(readFile(latest), { code: 'ENOENT' });
  await run(id, work, '--offline', '--version', dayTwo);
  const saved = await readFile(menu);
  await assert.rejects(run(id, work, '--offline', '--version', dayTwo), /immutable|already|newer/i);
  assert.deepEqual(await readFile(menu), saved);
  assert.deepEqual(await readFile(db), before);
  assert.equal(await readFile(board, 'utf8'), 'owner managed');
});


test('day one to day two to final keeps older bytes, rolls back on errors and detects staged tampering', async t => {
  const { run, id, work, latest, menu, board, catalog } = await isolatedPack(t);
  const dayOne = '2026.12.17.1';
  await writeFile(catalog, dailyCatalog('progressing', []));
  const set = (...args) => {
    const check = runProgress(['check', id, '--catalog', catalog, ...args]);
    runProgress(['apply', id, '--catalog', catalog, ...args, '--expect', check.fingerprint]);
  };
  set('--status', 'progressing', '--version', dayOne,
    '--jp', '第一節', '--cn', '第一节', '--tw', '第一節', '--en', 'Section 1');
  const pack = async version => JSON.parse((await run(id, work, '--offline', '--version', version)).stdout);
  const first = await pack(dayOne);
  const original = await readFile(first.db);
  assert.equal(first.translatedThrough.tw, '第一節');
  assert.equal(JSON.parse(await readFile(menu)).chapters[0].latest, true);
  set('--status', 'progressing', '--version', dayTwo,
    '--jp', labels.jp, '--cn', labels.cn, '--tw', labels.tw, '--en', labels.en);
  const second = await pack(dayTwo);
  await run(id, '--check', '--version', dayTwo);
  assert.deepEqual(second.translatedThrough, labels);
  const savedMenu = await readFile(menu);
  const savedLatest = await readFile(latest);
  await writeFile(catalog, (await readFile(catalog, 'utf8')) +
    'main-555\tJP\tCN\tTW\tEN\tMain Story\t\tfinished\t2026-12-17\n');
  set('--status', 'finished');
  await assert.rejects(pack('2026.12.19.1'), /main-555/);
  assert.deepEqual(await readFile(menu), savedMenu);
  assert.deepEqual(await readFile(latest), savedLatest);
  await writeFile(catalog, dailyCatalog());
  set('--status', 'finished');
  const last = await pack('2026.12.19.1');
  const entry = JSON.parse(await readFile(menu)).chapters[0];
  assert.equal(entry.status, 'finished');
  assert.ok(!('translatedThrough' in entry));
  assert.deepEqual(await readFile(first.db), original);
  assert.equal(await readFile(board, 'utf8'), 'owner managed');
  await writeFile(last.db + '.sha256', '0'.repeat(64) + '  story.db\n');
  await assert.rejects(run(id, '--check'), e => e.stdout.includes('story.db.sha256'));
});

test('an interrupted upload with newer remote latest.json cannot be reused by explicit version', async t => {
  const { run, id, db, work, menu } = await isolatedPack(t);
  const before = await readFile(db);
  await withMockServer((req, res) => {
    const manifest = makeManifest(id, dayTwo, { status: 'progressing' });
    res.end(JSON.stringify(req.url.startsWith('/story/latest/') ? { chapters: [] } : manifest));
  }, async url => {
    await assert.rejects(run(id, work, '--version', dayTwo, '--base-url', url), /immutable|newer/);
  });
  await assert.rejects(readFile(menu), { code: 'ENOENT' });
  assert.deepEqual(await readFile(db), before);
});
