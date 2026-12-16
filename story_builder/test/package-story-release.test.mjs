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
import {
  buildCatalogDocument,
  checkRelease,
  compareContentVersion,
  nextVersion,
} from '../package-story-release.mjs';
import { readCatalog } from '../lib/story-catalog.mjs';

const execFileAsync = promisify(execFile);
const scriptDir = dirname(fileURLToPath(import.meta.url));
const packagerPath = resolve(scriptDir, '..', 'package-story-release.mjs');

function makeCatalogTsv(rows) {
  const header = 'chapter_id\tjp_title\tcn_title\ttw_title\ten_title\tcategory\tlatest\tstatus\torder';
  return [header, ...rows.map((r) => r.join('\t'))].join('\n') + '\n';
}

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

test('MacBook package merges live CDN catalog in one request and passes single-chapter --check without old DBs', async () => {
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
        assert.equal(perChapterRequests, 0);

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
