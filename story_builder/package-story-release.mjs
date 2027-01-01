#!/usr/bin/env node
/**
 * package-story-release.mjs — package one chapter DB for the story CDN and
 * regenerate the app menu catalog.
 *
 * Output (mirrors the terminology DB release layout):
 *   release/cdn/story/<chapter-id>/releases/<version>/story.db
 *   release/cdn/story/<chapter-id>/releases/<version>/story.db.sha256
 *   release/cdn/story/<chapter-id>/releases/<version>/story.db.gz
 *   release/cdn/story/<chapter-id>/latest.json
 *   release/cdn/story/latest/catalog.json
 *
 * Usage:
 *   node story_builder/package-story-release.mjs <chapter-id> [--version <ver>]
 *     [--out <release/cdn>] [--base-url <url>] [--minimum-app-version <ver>]
 *     [--check] [--pretty]
 *
 * `--check` verifies the published catalog against catalog.tsv and the files on
 * disk without writing anything.
 */

import { createHash } from 'node:crypto';
import { copyFile, mkdir, mkdtemp, readFile, readdir, rename, rm, stat, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import { gunzipSync, gzipSync } from 'node:zlib';
import { isDeepStrictEqual } from 'node:util';
import { loadCatalog, validTranslatedThrough } from './lib/story-catalog.mjs';
import { requireGate } from './lib/workflow-gates.mjs';

const scriptDir = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(scriptDir, '..');
const defaultWork = join(scriptDir, 'work');
const defaultCatalogPath = join(scriptDir, 'catalog.tsv');
const defaultAnnouncementsPath = join(scriptDir, 'announcements.json');
const MANIFEST_VERSION = 1;
const SCHEMA_VERSION = 1;
const ANNOUNCEMENT_LEVELS = ['info', 'success', 'warning'];

const usage = 'Usage: node story_builder/package-story-release.mjs <chapter-id> [--version <ver>] ' +
  '[--out <dir>] [--base-url <url>] [--minimum-app-version <ver>] ' +
  '[--keep-old-releases] [--offline] [--allow-unpublished] [--check] [--strict-local] [--pretty]\n' +
  '       node story_builder/package-story-release.mjs <chapter-id> --catalog-metadata-only [--offline] [--check]\n' +
  '       node story_builder/package-story-release.mjs --catalog-only [--out <dir>] ' +
  '[--base-url <url>] [--minimum-app-version <ver>] ' +
  '[--offline] [--allow-unpublished] [--check] [--strict-local] [--pretty]\n' +
  '       node story_builder/package-story-release.mjs --compress-existing [--out <dir>] ' +
  '[--base-url <url>] [--minimum-app-version <ver>] [--offline] [--pretty]';

const sha256 = (value) => createHash('sha256').update(value).digest('hex');

export function parseArgs(argv) {
  const flags = {
    version: '', out: join(repoRoot, 'release', 'cdn'), baseUrl: 'https://cdn.fgogotran.com',
    minimumAppVersion: '', metadataOnly: false, check: false, pretty: false, catalogOnly: false,
    compressExisting: false, keepOldReleases: false,
    catalogPath: defaultCatalogPath, announcementsPath: defaultAnnouncementsPath,
    offline: false, allowUnpublished: false, strictLocal: false,
  };
  const positional = [];
  const value = (index) => {
    const next = argv[index + 1];
    if (next === undefined || next.startsWith('--')) throw new Error(usage);
    return next;
  };
  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index];
    if (arg === '--version') { flags.version = value(index); index++; }
    else if (arg === '--out') { flags.out = resolve(value(index)); index++; }
    else if (arg === '--catalog') { flags.catalogPath = resolve(value(index)); index++; }
    else if (arg === '--announcements') { flags.announcementsPath = resolve(value(index)); index++; }
    else if (arg === '--base-url') { flags.baseUrl = value(index).replace(/\/+$/, ''); index++; }
    else if (arg === '--minimum-app-version') { flags.minimumAppVersion = value(index); index++; }
    else if (arg === '--check') flags.check = true;
    else if (arg === '--pretty') flags.pretty = true;
    else if (arg === '--catalog-metadata-only') flags.metadataOnly = true;
    else if (arg === '--catalog-only') flags.catalogOnly = true;
    else if (arg === '--compress-existing') flags.compressExisting = true;
    else if (arg === '--keep-old-releases') flags.keepOldReleases = true;
    else if (arg === '--offline') flags.offline = true;
    else if (arg === '--allow-unpublished') flags.allowUnpublished = true;
    else if (arg === '--strict-local') flags.strictLocal = true;
    else if (arg.startsWith('--')) throw new Error(usage);
    else positional.push(arg);
  }
  if ([flags.metadataOnly, flags.catalogOnly, flags.compressExisting].filter(Boolean).length > 1 ||
      (flags.metadataOnly && (positional.length !== 1 || flags.version || flags.allowUnpublished)) ||
      ((flags.catalogOnly || flags.compressExisting) && positional.length)) throw new Error(usage);
  return { positional, flags };
}

async function exists(path) {
  try { await stat(path); return true; } catch { return false; }
}

export function parseVersionTuple(version) {
  const match = /^(\d{4})\.(\d{2})\.(\d{2})\.(\d+)$/.exec(String(version ?? '').trim());
  if (!match) return null;
  return [Number(match[1]), Number(match[2]), Number(match[3]), Number(match[4])];
}

export function compareContentVersion(a, b) {
  const tupleA = parseVersionTuple(a?.contentVersion);
  const tupleB = parseVersionTuple(b?.contentVersion);
  if (tupleA && tupleB) {
    for (let i = 0; i < 4; i++) {
      if (tupleA[i] !== tupleB[i]) return tupleA[i] - tupleB[i];
    }
  } else if (tupleA) {
    return 1;
  } else if (tupleB) {
    return -1;
  }
  const genA = String(a?.generatedAt ?? '');
  const genB = String(b?.generatedAt ?? '');
  if (genA && genB) return genA.localeCompare(genB);
  return 0;
}

export function isValidChapterManifest(manifest, expectedChapterId = '') {
  if (!manifest || typeof manifest !== 'object') return false;
  if (expectedChapterId && manifest.chapterId && manifest.chapterId !== expectedChapterId) {
    return false;
  }
  return (
    typeof manifest.contentVersion === 'string' && manifest.contentVersion.trim().length > 0 &&
    typeof manifest.dbUrl === 'string' && manifest.dbUrl.trim().length > 0 &&
    typeof manifest.dbSha256 === 'string' && manifest.dbSha256.trim().length > 0 &&
    Number.isInteger(manifest.dbSize) && manifest.dbSize > 0 &&
    Number.isInteger(manifest.entryCount) && manifest.entryCount > 0
  );
}

const validId = (id) => typeof id === 'string' && /^[a-z0-9][a-z0-9-]*$/.test(id);

function validatePack(chapter) {
  const id = chapter.chapterId;
  if (!validId(id) || !isValidChapterManifest(chapter, id) || !parseVersionTuple(chapter.contentVersion) ||
      !/^[a-f0-9]{64}$/i.test(chapter.dbSha256) ||
      !['progressing', 'finished'].includes(chapter.status) ||
      (chapter.dbGzUrl && (!Number.isSafeInteger(chapter.dbGzSize) || chapter.dbGzSize <= 0 ||
          !/^[a-f0-9]{64}$/i.test(chapter.dbGzSha256))) ||
      (chapter.translatedThrough !== undefined &&
        (chapter.status !== 'progressing' || !validTranslatedThrough(chapter.translatedThrough)))) {
    throw new Error('Invalid chapter manifest for ' + id);
  }
  if (chapter.coverage && ['cn', 'tw', 'en'].some(language => {
    const n = chapter.coverage[language];
    return !Number.isFinite(n) || n < 0 || n > 1 || (chapter.status === 'finished' && n !== 1);
  })) throw new Error(id + ': invalid coverage for ' + chapter.status);
}

function indexCatalog(document, { allowUnavailable = false } = {}) {
  if (!Array.isArray(document?.chapters) || (document.schemaVersion ?? 1) !== SCHEMA_VERSION ||
      (document.manifestVersion ?? 1) !== MANIFEST_VERSION) throw new Error('Invalid catalog structure or schema');
  const byId = new Map();
  for (const chapter of document.chapters) {
    const id = chapter?.chapterId;
    if (!validId(id)) throw new Error('Invalid catalog chapter id');
    if (byId.has(id)) throw new Error('Duplicate catalog chapter ' + id);
    if (chapter.available === true) validatePack(chapter);
    else if (!allowUnavailable || chapter.available !== false) throw new Error('Invalid or unavailable chapter ' + id);
    byId.set(id, chapter);
  }
  return byId;
}

async function readManifestIfValid(path, expectedChapterId) {
  if (!(await exists(path))) return null;
  const parsed = JSON.parse(await readFile(path, 'utf8'));
  validatePack(parsed);
  if (parsed.chapterId !== expectedChapterId) throw new Error('Wrong chapter in ' + path);
  return parsed;
}

export async function fetchRemoteCatalog(baseUrl, fetchImpl = fetch) {
  if (!baseUrl || typeof fetchImpl !== 'function') {
    return { byId: new Map(), ok: false, error: 'missing baseUrl or fetch' };
  }
  const url = `${baseUrl}/story/latest/catalog.json?t=${Date.now()}`;
  try {
    const response = await fetchImpl(url, {
      headers: { 'Cache-Control': 'no-cache', Pragma: 'no-cache' },
      signal: AbortSignal.timeout(10_000),
    });
    if (response.status === 404) return { byId: new Map(), ok: true, error: '' };
    if (!response.ok) return { byId: new Map(), ok: false, error: `HTTP ${response.status} from ${url}` };
    const document = await response.json();
    const byId = indexCatalog(document, { allowUnavailable: true });
    return { document, byId, ok: true, error: '' };
  } catch (error) {
    return { byId: new Map(), ok: false, error: `${url}: ${error.message}` };
  }
}

export async function fetchRemoteManifest(baseUrl, chapterId, fetchImpl = fetch) {
  if (!baseUrl || typeof fetchImpl !== 'function') return { manifest: null, ok: false, error: 'missing baseUrl or fetch' };
  const url = `${baseUrl}/story/${encodeURIComponent(chapterId)}/latest.json?t=${Date.now()}`;
  try {
    const response = await fetchImpl(url, {
      headers: { 'Cache-Control': 'no-cache', Pragma: 'no-cache' },
      signal: AbortSignal.timeout(10_000),
    });
    // S3/CloudFront returns 403 for a missing object when bucket listing is not
    // public. Treat that as "no manifest" just like a direct 404.
    if (response.status === 404 || response.status === 403) return { manifest: null, ok: true, error: '' };
    if (!response.ok) return { manifest: null, ok: false, error: `HTTP ${response.status} from ${url}` };
    const parsed = await response.json();
    validatePack(parsed);
    if (parsed.chapterId !== chapterId) throw new Error('Wrong chapter returned for ' + chapterId);
    return { manifest: parsed, ok: true, error: '' };
  } catch (error) {
    return { manifest: null, ok: false, error: `${url}: ${error.message}` };
  }
}

export async function nextVersion(releasesDir, remoteManifest = null, now = new Date()) {
  const day = now.toISOString().slice(0, 10).replace(/-/g, '.');
  let patch = 0;
  if (await exists(releasesDir)) {
    for (const name of await readdir(releasesDir)) {
      const match = /^(\d{4}\.\d{2}\.\d{2})\.(\d+)$/.exec(name);
      if (match && match[1] === day) patch = Math.max(patch, Number(match[2]));
    }
  }
  const remoteMatch = /^(\d{4}\.\d{2}\.\d{2})\.(\d+)$/.exec(String(remoteManifest?.contentVersion ?? ''));
  if (remoteMatch && remoteMatch[1] === day) {
    patch = Math.max(patch, Number(remoteMatch[2]));
  }
  return day + '.' + (patch + 1);
}

function readMeta(db) {
  const meta = {};
  for (const row of db.prepare('SELECT key, value FROM meta').all()) meta[row.key] = row.value;
  return meta;
}

// A TSV correction can annotate an existing pack during --catalog-only.
// Otherwise keep only the selected manifest's own label, never another version's.
function translatedThroughFor(row, manifest) {
  if ((manifest.status ?? row.status) !== 'progressing' || !manifest.contentVersion || manifest.available === false) return undefined;
  if (row.translatedThroughVersion === manifest.contentVersion) return row.translatedThrough;
  return validTranslatedThrough(manifest.translatedThrough) ? manifest.translatedThrough : undefined;
}

function catalogEntry(row, extra) {
  return {
    chapterId: row.chapterId,
    titles: { jp: row.jpTitle, cn: row.cnTitle, tw: row.twTitle, en: row.enTitle },
    category: row.category,
    latest: row.latest === 1,
    status: row.status,
    order: row.order,
    ...extra,
  };
}

async function mapWithConcurrency(items, limit, fn) {
  const results = new Array(items.length);
  let cursor = 0;
  const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
    while (cursor < items.length) {
      const index = cursor++;
      results[index] = await fn(items[index], index);
    }
  });
  await Promise.all(workers);
  return results;
}

function minimumVersion(...values) {
  const versions = values.filter(Boolean);
  if (versions.some(v => !/^\d+\.\d+\.\d+$/.test(v))) throw new Error('Invalid minimumAppVersion');
  return versions.sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))[0] || '5.0.2';
}

function assertSamePack(a, b) {
  if (a?.contentVersion && a.contentVersion === b?.contentVersion &&
      (a.dbSha256 !== b.dbSha256 || a.dbSize !== b.dbSize || a.entryCount !== b.entryCount)) {
    throw new Error(a.chapterId + ': conflicting bytes or counts for version ' + a.contentVersion);
  }
}

const menuPath = (out) => join(out, 'story', 'latest', 'catalog.json');

async function catalogSources(out, flags, fetchImpl) {
  const local = await exists(menuPath(out)) ? JSON.parse(await readFile(menuPath(out), 'utf8')) : null;
  const localById = local ? indexCatalog(local, { allowUnavailable: true }) : new Map();
  const remote = flags.offline ? null : await fetchRemoteCatalog(flags.baseUrl, fetchImpl);
  if (remote && (!remote.ok || !remote.document)) {
    throw new Error('Failed to fetch live catalog: ' + (remote.error || 'missing catalog'));
  }
  const remoteById = remote?.byId ?? new Map();
  for (const [id, chapter] of remoteById) assertSamePack(chapter, localById.get(id));
  return {
    local, localById, remoteById, live: remote?.document,
    minimum: minimumVersion(flags.minimumAppVersion, local?.minimumAppVersion, remote?.document?.minimumAppVersion),
  };
}

export async function buildCatalogDocument(catalog, out, flags, fetchImpl = fetch, options = {}) {
  const sources = options.sources ?? await catalogSources(out, flags, fetchImpl);
  const { localById, remoteById } = sources;
  const pending = options.pending;
  const sortedRows = [...catalog.values()].sort((a, b) =>
    (b.order || '').localeCompare(a.order || '') || a.chapterId.localeCompare(b.chapterId));

  const resolvedRows = await mapWithConcurrency(sortedRows, 8, async (row) => {
    const id = row.chapterId;
    if (!validId(id)) throw new Error('Invalid chapterId: ' + id);
    if (pending?.chapterId === id) return { row, manifest: pending, source: 'local' };

    const local = await readManifestIfValid(join(out, 'story', id, 'latest.json'), id);
    const previous = localById.get(id);
    assertSamePack(local, previous);
    let manifest = local;
    let source = 'local';
    if (previous?.available && (!local || previous.contentVersion === local.contentVersion ||
        compareContentVersion(previous, local) > 0)) {
      manifest = previous;
      source = 'local-catalog';
    }
    let remote = remoteById.get(id);
    let remoteSource = 'remote-catalog';
    if (!flags.offline && !remote?.available) {
      const fetched = await fetchRemoteManifest(flags.baseUrl, id, fetchImpl);
      if (!fetched.ok) return { row, remoteError: fetched.error };
      remote = fetched.manifest;
      remoteSource = 'remote-latest';
    }
    assertSamePack(local, remote);
    assertSamePack(manifest, remote);
    if (remote && (!manifest || remote.contentVersion === manifest.contentVersion ||
        compareContentVersion(remote, manifest) > 0)) {
      manifest = remote;
      source = remoteSource;
    }
    if (flags.compressExisting && local?.dbGzUrl && local.contentVersion === manifest?.contentVersion) {
      manifest = { ...manifest, dbGzUrl: local.dbGzUrl, dbGzSize: local.dbGzSize, dbGzSha256: local.dbGzSha256 };
    }
    return { row, manifest, source: manifest ? source : 'none' };
  });

  const remoteErrors = resolvedRows
    .filter((entry) => entry.remoteError)
    .map((entry) => entry.row.chapterId + ' (' + entry.remoteError + ')');
  if (remoteErrors.length > 0 && !flags.offline) {
    throw new Error(
      'Failed to fetch remote chapter manifest(s): ' + remoteErrors.join('; ') +
      '. Pass --offline only if you intentionally want a local-only catalog.'
    );
  }

  const chapters = [];
  const manifestSources = {};
  const missingFinished = [];
  for (const { row, manifest, source } of resolvedRows) {
    manifestSources[row.chapterId] = source;
    if (manifest) {
      // Publishing one new pack must not roll another machine's menu edits back.
      if (pending && row.chapterId !== pending.chapterId && source === 'remote-catalog') {
        chapters.push(manifest);
        continue;
      }
      chapters.push(catalogEntry(row, {
        status: manifest.status,
        available: true,
        contentVersion: manifest.contentVersion,
        translatedThrough: translatedThroughFor(row, manifest),
        dbUrl: manifest.dbUrl,
        dbSha256: manifest.dbSha256,
        dbSize: Number(manifest.dbSize),
        dbGzUrl: manifest.dbGzUrl ?? null,
        dbGzSize: Number(manifest.dbGzSize ?? 0),
        dbGzSha256: manifest.dbGzSha256 ?? null,
        entryCount: Number(manifest.entryCount),
        coverage: manifest.coverage ?? null,
      }));
    } else {
      if (row.status === 'finished') missingFinished.push(row.chapterId);
      chapters.push(catalogEntry(row, {
        available: false, contentVersion: null, dbUrl: null, dbSha256: null,
        dbSize: 0, dbGzUrl: null, dbGzSize: 0, dbGzSha256: null,
        entryCount: 0, coverage: null,
      }));
    }
  }
  // A checkout may predate a chapter published from another machine.
  for (const [id, chapter] of new Map([...localById, ...remoteById])) {
    if (catalog.has(id)) continue;
    if (!chapter.available) throw new Error('Cannot restore unavailable chapter ' + id);
    chapters.push(chapter);
    manifestSources[id] = remoteById.has(id) ? 'remote-catalog' : 'local-catalog';
  }
  if (missingFinished.length > 0 && !flags.allowUnpublished) {
    throw new Error(
      'Refusing to write catalog.json: finished chapter(s) have no published manifest locally or on ' +
      flags.baseUrl + ': ' + missingFinished.join(', ') +
      '. Package/upload those chapter(s) first (or pass --allow-unpublished to override).'
    );
  }
  return {
    document: {
      manifestVersion: MANIFEST_VERSION,
      schemaVersion: SCHEMA_VERSION,
      minimumAppVersion: sources.minimum,
      baseUrl: flags.baseUrl,
      generatedAt: new Date().toISOString(),
      chapters,
    },
    manifestSources,
  };
}

/**
 * The announcement board source. A missing file means "no announcements"; the
 * array shape is the one the native catalogue used, so migrated entries keep
 * working. Wrapped in `{schemaVersion, generatedAt, announcements}` for the CDN.
 */
async function readAnnouncements(announcementsFile = defaultAnnouncementsPath) {
  if (!(await exists(announcementsFile))) return [];
  const parsed = JSON.parse(await readFile(announcementsFile, 'utf8'));
  const items = Array.isArray(parsed) ? parsed : parsed?.announcements;
  if (!Array.isArray(items)) throw new Error('announcements.json must be an array');
  const ids = new Set();
  for (const item of items) {
    const id = String(item?.id ?? '').trim();
    if (!id) throw new Error('announcement is missing id');
    if (ids.has(id)) throw new Error('duplicate announcement id ' + id);
    ids.add(id);
    if (item.title == null) throw new Error(id + ': missing title');
    if (item.body == null) throw new Error(id + ': missing body');
    if (!String(item.date ?? '').trim()) throw new Error(id + ': missing date');
    if (!ANNOUNCEMENT_LEVELS.includes(item.level ?? 'info')) {
      throw new Error(id + ': level must be ' + ANNOUNCEMENT_LEVELS.join(', '));
    }
  }
  return items.map((item) => ({
    id: String(item.id),
    title: item.title,
    body: item.body,
    date: String(item.date),
    level: item.level ?? 'info',
  }));
}

async function buildAnnouncementsDocument(announcementsFile = defaultAnnouncementsPath) {
  return {
    schemaVersion: SCHEMA_VERSION,
    generatedAt: new Date().toISOString(),
    announcements: await readAnnouncements(announcementsFile),
  };
}

// Stage each replacement next to its destination. Publish the catalog last.
async function writeJson(path, data) {
  await mkdir(dirname(path), { recursive: true });
  const temp = await mkdtemp(join(dirname(path), '.story-json-'));
  try {
    await writeFile(join(temp, 'new.json'), JSON.stringify(data, null, 2) + '\n', 'utf8');
    await rename(join(temp, 'new.json'), path);
  } finally {
    await rm(temp, { recursive: true, force: true });
  }
}

async function writeCatalog(catalog, flags) {
  const { document, manifestSources } = await buildCatalogDocument(catalog, flags.out, flags);
  let announcements;
  if (flags.catalogOnly) {
    announcements = await buildAnnouncementsDocument(flags.announcementsPath);
    await writeJson(join(flags.out, 'story', 'latest', 'announcements.json'), announcements);
  }
  await writeJson(menuPath(flags.out), document);
  return { document, manifestSources, announcements };
}

// A correction is scoped to an existing pack. The live catalog (offline: the
// staged catalog) owns every other field, including any future schema-1 keys.
async function updateMetadata(catalog, flags, id) {
  const row = catalog.get(id);
  if (!row || !validId(id)) throw new Error('Unknown chapter: ' + id);
  const sources = await catalogSources(flags.out, flags, fetch);
  const document = flags.offline ? sources.local : sources.live;
  if (!document) throw new Error('Missing catalog baseline for metadata update');
  const chapter = indexCatalog(document).get(id);
  if (!chapter) throw new Error('Missing chapter in catalog: ' + id);
  const manifest = await readManifestIfValid(join(flags.out, 'story', id, 'latest.json'), id);
  for (const candidate of [manifest, sources.localById.get(id)]) {
    if (!candidate || candidate.available === false) continue;
    assertSamePack(chapter, candidate);
    if (candidate.contentVersion !== chapter.contentVersion &&
        compareContentVersion(candidate, chapter) > 0) throw new Error(id + ': newer local version');
  }
  if (row.status !== chapter.status ||
      (row.translatedThroughVersion && row.translatedThroughVersion !== chapter.contentVersion)) {
    throw new Error(id + ': status or progress does not match the selected version');
  }
  chapter.titles = catalogEntry(row).titles;
  chapter.latest = row.latest === 1;
  const labels = translatedThroughFor(row, chapter);
  if (labels) chapter.translatedThrough = labels;
  else delete chapter.translatedThrough;
  document.generatedAt = new Date().toISOString();
  const check = await checkRelease(catalog, flags.out, flags, id, document);
  if (!check.ok) throw new Error(check.problems.join('\n'));
  await writeJson(menuPath(flags.out), document);
  return { ok: true, chapterId: id, version: chapter.contentVersion, translatedThrough: labels,
    catalog: menuPath(flags.out), chaptersInCatalog: document.chapters.length };
}

const isNonNegativeInt = (value) => typeof value === 'number' && Number.isInteger(value) && value >= 0;

export async function checkRelease(catalog, out, flags, targetChapterId = '', candidate = null) {
  const problems = [];
  if (flags.catalogOnly || !targetChapterId) problems.push(...await checkAnnouncements(out, flags.announcementsPath));
  if (targetChapterId && !catalog.has(targetChapterId)) {
    problems.push('catalog.tsv has no row for ' + targetChapterId);
  }
  const catalogJsonPath = join(out, 'story', 'latest', 'catalog.json');
  if (!candidate && !(await exists(catalogJsonPath))) {
    return { ok: false, problems: ['missing ' + catalogJsonPath] };
  }
  const document = candidate ?? JSON.parse(await readFile(catalogJsonPath, 'utf8'));
  try { indexCatalog(document, { allowUnavailable: true }); } catch (e) { problems.push(e.message); }
  if (!Array.isArray(document?.chapters) || document.chapters.some(chapter => !chapter)) {
    return { ok: false, problems };
  }
  const byId = new Map(document.chapters.map((chapter) => [chapter.chapterId, chapter]));
  const localDbChecked = [];
  const metadataOnlyChecked = [];
  if (!flags.metadataOnly) {
    for (const id of catalog.keys()) if (!byId.has(id)) problems.push('catalog.json is missing ' + id);
  }
  if (targetChapterId && !byId.has(targetChapterId)) problems.push('Missing chapter ' + targetChapterId);
  for (const chapter of document.chapters) {
    const id = chapter.chapterId;
    if (!validId(id)) { problems.push('Invalid chapterId'); continue; }
    const target = targetChapterId === id;
    const row = catalog.get(id);
    const checkSource = row && (target || !targetChapterId);
    if (checkSource) {
      if (!isDeepStrictEqual(chapter.titles, catalogEntry(row).titles)) problems.push(id + ': catalog.json titles differ from catalog.tsv');
      if (!flags.metadataOnly && chapter.category !== row.category) problems.push(id + ': category differs');
      if (chapter.latest !== (row.latest === 1)) problems.push(id + ': latest differs');
      if (target && chapter.status !== row.status) problems.push(id + ': status differs');
      if (target && row.translatedThroughVersion && row.translatedThroughVersion !== chapter.contentVersion) {
        problems.push(id + ': progress version differs from catalog');
      }
      if (row.translatedThroughVersion === chapter.contentVersion && chapter.status === 'progressing' &&
          !isDeepStrictEqual(chapter.translatedThrough, row.translatedThrough)) {
        problems.push(id + ': translatedThrough differs from catalog.tsv for this version');
      }
    }
    if (chapter.available && !parseVersionTuple(chapter.contentVersion)) {
      problems.push(id + ': invalid contentVersion');
      continue;
    }
    if (!isNonNegativeInt(chapter.dbSize)) {
      problems.push(id + ': dbSize must be a non-negative integer, got ' + JSON.stringify(chapter.dbSize));
    }
    if (!isNonNegativeInt(chapter.dbGzSize)) {
      problems.push(id + ': dbGzSize must be a non-negative integer, got ' + JSON.stringify(chapter.dbGzSize));
    }
    if (!isNonNegativeInt(chapter.entryCount)) {
      problems.push(id + ': entryCount must be a non-negative integer, got ' + JSON.stringify(chapter.entryCount));
    }
    if (!chapter.available) {
      if (target || (chapter.status === 'finished' && !flags.allowUnpublished)) {
        problems.push(id + ': chapter is available=false in catalog.json');
      }
      continue;
    }
    if (target && flags.version && flags.version !== chapter.contentVersion) problems.push(id + ': unexpected version');
    const manifest = await readManifestIfValid(join(out, 'story', id, 'latest.json'), id);
    if (manifest?.contentVersion === chapter.contentVersion) {
      for (const key of ['dbSha256', 'dbSize', 'entryCount', 'status']) {
        if (chapter[key] !== manifest[key]) problems.push(id + ': ' + key + ' differs from chapter manifest');
      }
      if (target && !flags.metadataOnly) {
        for (const key of ['translatedThrough', 'titles', 'latest', 'category', 'order', 'dbUrl',
          'dbGzUrl', 'dbGzSize', 'dbGzSha256', 'coverage']) {
          if (!isDeepStrictEqual(chapter[key], manifest[key])) problems.push(id + ': ' + key + ' differs from chapter manifest');
        }
      }
    } else if (target && !flags.metadataOnly) problems.push(id + ': chapter manifest version missing or different');
    if (!chapter.contentVersion) problems.push(id + ': missing contentVersion');
    if (!chapter.dbUrl) problems.push(id + ': missing dbUrl');
    if (!chapter.dbSha256) problems.push(id + ': missing dbSha256');
    if (!(chapter.dbSize > 0)) problems.push(id + ': dbSize must be > 0 when available');
    if (!(chapter.entryCount > 0)) problems.push(id + ': entryCount must be > 0 when available');

    const dbPath = join(out, 'story', id, 'releases', String(chapter.contentVersion ?? ''), 'story.db');
    const hasLocalDb = Boolean(chapter.contentVersion) && await exists(dbPath);
    const requireLocalDb = Boolean(flags.strictLocal || (target && !flags.metadataOnly));
    if (!hasLocalDb) {
      if (requireLocalDb) {
        problems.push(id + ': missing ' + dbPath);
      } else {
        metadataOnlyChecked.push(id);
      }
      continue;
    }
    localDbChecked.push(id);
    const bytes = await readFile(dbPath);
    if (sha256(bytes) !== chapter.dbSha256) problems.push(id + ': dbSha256 mismatch');
    if (bytes.length !== chapter.dbSize) problems.push(id + ': dbSize mismatch');
    if (target && !flags.metadataOnly) {
      const checksum = dbPath + '.sha256';
      if (!(await exists(checksum)) || (await readFile(checksum, 'utf8')).trim() !== chapter.dbSha256 + '  story.db') {
        problems.push(id + ': story.db.sha256 differs from catalog');
      }
    }
    if (chapter.dbGzUrl) {
      const gzPath = join(out, 'story', id, 'releases', chapter.contentVersion, 'story.db.gz');
      if (!(await exists(gzPath))) {
        problems.push(id + ': missing ' + gzPath);
      } else {
        const gzBytes = await readFile(gzPath);
        if (Number(chapter.dbGzSize ?? 0) !== gzBytes.length) {
          problems.push(id + ': dbGzSize mismatch');
        }
        if (chapter.dbGzSha256 && sha256(gzBytes) !== chapter.dbGzSha256) {
          problems.push(id + ': dbGzSha256 mismatch');
        }
        try {
          const unzipped = gunzipSync(gzBytes);
          if (unzipped.length !== chapter.dbSize) {
            problems.push(id + ': gzip payload size mismatch');
          }
          if (sha256(unzipped) !== chapter.dbSha256) {
            problems.push(id + ': gzip payload sha mismatch');
          }
        } catch (error) {
          problems.push(id + ': gzip is unreadable (' + error.message + ')');
        }
      }
    }
    const db = new DatabaseSync(dbPath, { readOnly: true });
    try {
      const meta = readMeta(db);
      if (meta.chapter_id && meta.chapter_id !== id) problems.push(id + ': DB belongs to another chapter');
      if (meta.status && meta.status !== chapter.status) problems.push(id + ': DB status differs');
      if (Number(meta.entry_count) !== chapter.entryCount) {
        problems.push(id + ': entryCount differs from DB meta');
      }
      // New packs describe the rendered side of `[&male:female]` rows. The table is
      // optional for older packs, but when the pack claims variants they must exist.
      const variantCount = Number(meta.variant_count ?? 0);
      if (variantCount > 0) {
        const hasVariants = db.prepare(
          "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'entry_variants'"
        ).get();
        if (!hasVariants) {
          problems.push(id + ': variant_count is set but entry_variants is missing');
        } else {
          const actual = db.prepare('SELECT COUNT(1) AS count FROM entry_variants').get();
          if (Number(actual?.count) !== variantCount) {
            problems.push(id + ': entry_variants count differs from meta');
          }
        }
      }
      if (meta.content_version !== chapter.contentVersion) {
        problems.push(id + ': DB content_version differs from catalog');
      }
      const integrity = db.prepare('PRAGMA integrity_check').get();
      if (!integrity || Object.values(integrity)[0] !== 'ok') {
        problems.push(id + ': integrity_check failed');
      }
    } finally {
      db.close();
    }
  }
  return { ok: problems.length === 0, problems, localDbChecked, metadataOnlyChecked };
}

/** `--check`: the published announcement board must match its source file. */
async function checkAnnouncements(out, announcementsFile = defaultAnnouncementsPath) {
  const problems = [];
  const source = await readAnnouncements(announcementsFile);
  const publishedPath = join(out, 'story', 'latest', 'announcements.json');
  if (!(await exists(publishedPath))) {
    problems.push('missing ' + publishedPath);
    return problems;
  }
  const published = JSON.parse(await readFile(publishedPath, 'utf8'));
  const items = Array.isArray(published?.announcements) ? published.announcements : [];
  const sourceIds = source.map((item) => item.id);
  const publishedIds = items.map((item) => String(item?.id ?? ''));
  if (sourceIds.join('\u0000') !== publishedIds.join('\u0000')) {
    problems.push('announcements.json is stale: published ' + JSON.stringify(publishedIds) +
      ' != source ' + JSON.stringify(sourceIds));
  }
  for (const item of items) {
    if (!ANNOUNCEMENT_LEVELS.includes(item?.level ?? 'info')) {
      problems.push('announcement ' + item?.id + ': unknown level ' + JSON.stringify(item?.level));
    }
  }
  return problems;
}

/**
 * `--compress-existing`: add `story.db.gz` next to every already-published DB and record
 * its URL/size/sha in that chapter's `latest.json`, then regenerate the catalog. The raw
 * file stays the source of truth and the version does not change.
 */
async function compressExisting(catalog, flags) {
  const chapters = [];
  for (const row of [...catalog.values()].sort((a, b) => a.chapterId.localeCompare(b.chapterId))) {
    const latestPath = join(flags.out, 'story', row.chapterId, 'latest.json');
    if (!(await exists(latestPath))) {
      chapters.push({ chapterId: row.chapterId, skipped: 'no published release' });
      continue;
    }
    const latest = JSON.parse(await readFile(latestPath, 'utf8'));
    const version = latest.contentVersion;
    const dbPath = join(flags.out, 'story', row.chapterId, 'releases', version, 'story.db');
    if (!version || !latest.dbUrl || !(await exists(dbPath))) {
      chapters.push({ chapterId: row.chapterId, skipped: 'missing published database' });
      continue;
    }
    const bytes = await readFile(dbPath);
    const digest = sha256(bytes);
    if (latest.dbSha256 && latest.dbSha256 !== digest) {
      throw new Error(row.chapterId + ': published story.db does not match latest.json sha256');
    }
    const gzBytes = gzipSync(bytes, { level: 9 });
    await writeFile(join(flags.out, 'story', row.chapterId, 'releases', version, 'story.db.gz'), gzBytes);
    latest.dbGzUrl = latest.dbUrl + '.gz';
    latest.dbGzSize = gzBytes.length;
    latest.dbGzSha256 = sha256(gzBytes);
    await writeFile(latestPath, JSON.stringify(latest, null, 2) + '\n', 'utf8');
    chapters.push({
      chapterId: row.chapterId,
      version,
      dbBytes: bytes.length,
      gzBytes: gzBytes.length,
      gzPercentage: Number(((gzBytes.length / bytes.length) * 100).toFixed(1)),
    });
  }
  const written = await writeCatalog(catalog, flags);
  return {
    ok: true,
    compressExisting: true,
    chapters,
    catalog: join(flags.out, 'story', 'latest', 'catalog.json'),
    catalogChapters: written.document.chapters.length,
  };
}

// Validate explicit versions as well as automatically allocated ones before
// creating a release. Version identity never depends on generatedAt.
async function selectVersion(chapterId, releasesDir, flags, sources) {
  const known = [
    sources.remoteById.get(chapterId), sources.localById.get(chapterId),
    await readManifestIfValid(join(dirname(releasesDir), 'latest.json'), chapterId),
  ].filter(x => x?.contentVersion);
  if (await exists(releasesDir)) {
    for (const name of await readdir(releasesDir)) {
      if (parseVersionTuple(name)) known.push({ contentVersion: name });
    }
  }
  if (!flags.offline && (!flags.version || !known.some(pack =>
    compareContentVersion(pack, { contentVersion: flags.version }) >= 0))) {
    // latest.json can be ahead of the shared menu after an interrupted upload.
    const fetched = await fetchRemoteManifest(flags.baseUrl, chapterId);
    if (!fetched.ok) throw new Error('Failed to verify latest.json: ' + fetched.error);
    if (fetched.manifest) known.push(fetched.manifest);
  }
  const newest = known.sort((a, b) => compareContentVersion(b, a))[0];
  const version = flags.version || await nextVersion(releasesDir, newest);
  if (!parseVersionTuple(version)) throw new Error('Invalid version: ' + version);
  if (newest && compareContentVersion({ contentVersion: version }, newest) <= 0) {
    throw new Error(chapterId + ': immutable pack requires a newer version than ' + newest.contentVersion);
  }
  return version;
}

function stampCopy(path, row, version) {
  const db = new DatabaseSync(path);
  try {
    const meta = readMeta(db);
    if (meta.chapter_id && meta.chapter_id !== row.chapterId) throw new Error('Database belongs to a different chapter');
    if (meta.status && meta.status !== row.status) throw new Error('DB status differs from catalog, rebuild first');
    const stamp = db.prepare('INSERT OR REPLACE INTO meta(key, value) VALUES (?, ?)');
    stamp.run('content_version', version);
    stamp.run('packaged_at', new Date().toISOString());
    if (db.prepare('PRAGMA integrity_check').get()?.integrity_check !== 'ok') throw new Error('DB integrity_check failed');
    return {
      entryCount: Number(meta.entry_count),
      coverage: { cn: Number(meta.coverage_cn), tw: Number(meta.coverage_tw), en: Number(meta.coverage_en) },
    };
  } finally {
    db.close();
  }
}

async function main(argv) {
  const { positional, flags } = parseArgs(argv);
  const catalog = await loadCatalog(flags.catalogPath);

  if (flags.check) {
    const targetChapterId = positional[0] && !positional[0].startsWith('--') ? positional[0] : '';
    const result = await checkRelease(catalog, flags.out, flags, targetChapterId);
    console.log(flags.pretty ? JSON.stringify(result, null, 2) : JSON.stringify(result));
    if (!result.ok) process.exitCode = 1;
    return;
  }

  if (flags.metadataOnly) {
    const result = await updateMetadata(catalog, flags, positional[0]);
    console.log(JSON.stringify(result, null, flags.pretty ? 2 : 0));
    return;
  }

  // Catalog and announcement board only: no chapter database is packaged or
  // versioned, so a translation update can be announced without a release.
  if (flags.catalogOnly) {
    const written = await writeCatalog(catalog, flags);
    const report = {
      ok: true,
      catalogOnly: true,
      chaptersInCatalog: written.document.chapters.length,
      published: written.document.chapters.filter((chapter) => chapter.available)
        .map((chapter) => chapter.chapterId),
      manifestSources: written.manifestSources,
      announcements: written.announcements.announcements.length,
      catalog: join(flags.out, 'story', 'latest', 'catalog.json'),
      announcementsFile: join(flags.out, 'story', 'latest', 'announcements.json'),
    };
    console.log(flags.pretty ? JSON.stringify(report, null, 2) : JSON.stringify(report));
    return;
  }

  if (flags.compressExisting) {
    const result = await compressExisting(catalog, flags);
    console.log(flags.pretty ? JSON.stringify(result, null, 2) : JSON.stringify(result));
    return;
  }

  const chapterId = positional[0];
  if (!/^[a-z0-9][a-z0-9-]*$/i.test(chapterId ?? '')) throw new Error(usage);
  const work = resolve(positional[1] && !positional[1].startsWith('--') ? positional[1] : defaultWork);
  requireGate(work, chapterId, 'db', 'package-story-release.mjs');
  const row = catalog.get(chapterId);
  if (!row) throw new Error('catalog.tsv has no row for ' + chapterId);

  const dbPath = join(work, chapterId, chapterId + '.db');
  if (!(await exists(dbPath))) {
    throw new Error('missing chapter database ' + dbPath + '; run build-story-db.mjs first');
  }

  const chapterRoot = join(flags.out, 'story', chapterId);
  const releasesDir = join(chapterRoot, 'releases');
  const sources = await catalogSources(flags.out, flags, fetch);
  const version = await selectVersion(chapterId, releasesDir, flags, sources);
  if (row.translatedThroughVersion && row.translatedThroughVersion !== version) {
    throw new Error(chapterId + ': progress version differs from package version ' + version);
  }

  const releaseDir = join(releasesDir, version);
  const publishedDb = join(releaseDir, 'story.db');
  const latestPath = join(chapterRoot, 'latest.json');
  const previous = await exists(latestPath) ? await readFile(latestPath, 'utf8') : null;
  await mkdir(releasesDir, { recursive: true });
  const stage = await mkdtemp(join(releasesDir, '.pack-'));
  try {
    const stagedDb = join(stage, 'story.db');
    await copyFile(dbPath, stagedDb);
    const { entryCount, coverage } = stampCopy(stagedDb, row, version);
    const bytes = await readFile(stagedDb);
    const digest = sha256(bytes);
    await writeFile(join(stage, 'story.db.sha256'), digest + '  story.db\n', 'utf8');
    const gzBytes = gzipSync(bytes, { level: 9 });
    const gzDigest = sha256(gzBytes);
    await writeFile(join(stage, 'story.db.gz'), gzBytes);
    const dbUrl = flags.baseUrl + '/story/' + chapterId + '/releases/' + version + '/story.db';
    const chapterManifest = catalogEntry(row, {
      manifestVersion: MANIFEST_VERSION, schemaVersion: SCHEMA_VERSION,
      minimumAppVersion: sources.minimum, generatedAt: new Date().toISOString(),
      contentVersion: version,
      translatedThrough: translatedThroughFor(row, { contentVersion: version }),
      dbUrl, dbSha256: digest, dbSize: bytes.length,
      dbGzUrl: dbUrl + '.gz', dbGzSize: gzBytes.length, dbGzSha256: gzDigest,
      entryCount, coverage,
    });
    validatePack(chapterManifest);
    const { document, manifestSources } = await buildCatalogDocument(catalog, flags.out, flags, fetch,
      { pending: chapterManifest, sources });
    indexCatalog(document, { allowUnavailable: true });
    await rename(stage, releaseDir);
    try {
      await writeJson(latestPath, chapterManifest);
      const check = await checkRelease(catalog, flags.out, flags, chapterId, document);
      if (!check.ok) throw new Error(check.problems.join('\n'));
      await writeJson(menuPath(flags.out), document);
    } catch (error) {
      if (previous === null) await rm(latestPath, { force: true });
      else await writeJson(latestPath, JSON.parse(previous));
      await rename(releaseDir, stage);
      throw error;
    }
    const report = {
      ok: true, chapterId, version, db: publishedDb, dbBytes: bytes.length, dbSha256: digest, dbUrl,
      dbGz: publishedDb + '.gz', dbGzBytes: gzBytes.length, dbGzSha256: gzDigest, entryCount,
      status: row.status, translatedThrough: chapterManifest.translatedThrough, latest: row.latest === 1,
      prunedReleases: [], chaptersInCatalog: document.chapters.length,
      published: document.chapters.filter(chapter => chapter.available).map(chapter => chapter.chapterId),
      manifestSources,
    };
    console.log(JSON.stringify(report, null, flags.pretty ? 2 : 0));
  } finally {
    await rm(stage, { recursive: true, force: true });
  }
}

const isMain = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
