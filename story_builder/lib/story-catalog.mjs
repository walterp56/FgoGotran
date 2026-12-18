/**
 * Shared parsing for the Story Library menu catalog (story_builder/catalog.tsv).
 *
 * The catalog is the editable source of truth for the app menu: one row per
 * chapter with its four locale titles, category, newest flag, translation
 * status, and menu order. `build-story-db.mjs` and `package-story-release.mjs`
 * both read it through this module so the rules cannot drift.
 */

import { readFile } from 'node:fs/promises';
import { closeSync, openSync, readFileSync, renameSync, unlinkSync, writeFileSync } from 'node:fs';

export const CATALOG_COLUMNS = [
  'chapter_id', 'jp_title', 'cn_title', 'tw_title', 'en_title',
  'category', 'latest', 'status', 'order',
];
const locales = ['jp', 'cn', 'tw', 'en'];
export const PROGRESS_COLUMNS = [
  ...locales.map((locale) => 'translated_through_' + locale), 'translated_through_version',
];
export const CATEGORIES = new Set(['Main Story', 'Events', 'Interludes', 'Valentine']);
export const STATUSES = new Set(['finished', 'progressing']);

export function validTranslatedThrough(labels) {
  return locales.every((locale) => typeof labels?.[locale] === 'string' &&
    labels[locale].trim() !== '' && !/[\t\r\n]/.test(labels[locale]));
}

export function parseTsv(text) {
  const rows = [];
  let row = [];
  let field = '';
  let quoted = false;
  let index = 0;
  while (index < text.length) {
    const char = text[index];
    if (quoted) {
      if (char === '"') {
        if (text[index + 1] === '"') { field += '"'; index += 2; continue; }
        quoted = false; index++; continue;
      }
      field += char; index++; continue;
    }
    if (char === '"') { quoted = true; index++; continue; }
    if (char === '\t') { row.push(field); field = ''; index++; continue; }
    if (char === '\n') { row.push(field); rows.push(row); row = []; field = ''; index++; continue; }
    if (char === '\r') { index++; continue; }
    field += char; index++;
  }
  if (quoted) throw new Error('TSV ends inside a quoted field');
  if (field.length || row.length) { row.push(field); rows.push(row); }
  if (!rows.length) throw new Error('TSV is empty');
  return rows;
}

const truthy = (value) => /^(✓|✔|1|yes|y|true)$/i.test(value.trim());
const falsy = (value) => value.trim() === '' || /^(0|no|n|false)$/i.test(value.trim());

// Catalog cells are single-line. Keep the original bytes of untouched cells,
// comments and line endings. Dialogue TSVs use the separate parseTsv above.
function decodeCell(raw) {
  if (!raw.startsWith('"')) return raw;
  if (!/^"(?:[^"]|"")*"$/.test(raw)) throw new Error('catalog.tsv contains an invalid quoted cell');
  return raw.slice(1, -1).replaceAll('""', '"');
}

export function catalogCell(value, original = '') {
  if (typeof value !== 'string' || /[\t\r\n]/.test(value)) throw new Error('expected a single-line catalog cell');
  return original.startsWith('"') || value.includes('"') ? '"' + value.replaceAll('"', '""') + '"' : value;
}

export function catalogTable(text) {
  const lines = text.split(/(\r?\n)/);
  const header = lines[0].replace(/^\uFEFF/, '').split('\t').map(decodeCell);
  const extended = [...CATALOG_COLUMNS, ...PROGRESS_COLUMNS];
  if (header.join('\t') !== CATALOG_COLUMNS.join('\t') && header.join('\t') !== extended.join('\t')) {
    throw new Error('unexpected catalog header: expected nine columns with optional translated_through columns');
  }
  const records = [];
  for (let i = 2; i < lines.length; i += 2) {
    if (!lines[i].trim() || lines[i].trimStart().startsWith('#')) continue;
    const cells = lines[i].split('\t');
    if (cells.length !== CATALOG_COLUMNS.length && cells.length !== header.length) {
      throw new Error('catalog.tsv row ' + (i / 2 + 1) + ' has invalid column count for translated_through');
    }
    const values = cells.map(decodeCell);
    if (!values[0].trim()) throw new Error('catalog.tsv missing chapter_id on row ' + (i / 2 + 1));
    records.push({ index: i, cells, values });
  }
  return { header, records, lines };
}

export function replaceCatalogCells(text, chapterId, changes) {
  const { header, records, lines } = catalogTable(text);
  const matches = records.filter((record) => record.values[0].trim() === chapterId);
  if (matches.length !== 1) throw new Error('expected one catalog row for ' + chapterId);
  const { index, cells } = matches[0];
  if (header.length === CATALOG_COLUMNS.length && PROGRESS_COLUMNS.some((key) => changes[key])) {
    lines[0] += '\t' + PROGRESS_COLUMNS.join('\t');
    header.push(...PROGRESS_COLUMNS);
  }
  for (const [key, value] of Object.entries(changes)) {
    const position = header.indexOf(key);
    if (position < 0) continue;
    cells[position] = catalogCell(value, cells[position]);
  }
  if (PROGRESS_COLUMNS.every((key) => changes[key] === '')) cells.length = CATALOG_COLUMNS.length;
  lines[index] = cells.join('\t');
  return lines.join('');
}

// Both writers use the same exclusive staging file. Refuse to overwrite edits
// made since the preview and never truncate the source in place.
export function commitCatalog(path, original, updated) {
  readCatalog(updated);
  const temp = path + '.tmp';
  const fd = openSync(temp, 'wx');
  let replaced = false;
  try {
    try { writeFileSync(fd, updated, 'utf8'); } finally { closeSync(fd); }
    if (readFileSync(path, 'utf8') !== original) throw new Error('catalog changed, check again');
    renameSync(temp, path);
    replaced = true;
  } finally {
    if (!replaced) unlinkSync(temp);
  }
}

/** Parse catalog.tsv text into a Map keyed by chapter_id. */
export function readCatalog(text) {
  const { header, records } = catalogTable(text);
  const at = Object.fromEntries(header.map((key, index) => [key, index]));
  const entries = new Map();
  for (const { values: row } of records) {
    const id = (row[at.chapter_id] ?? '').trim();
    if (!id || id.startsWith('#')) continue;
    const pick = (key) => (row[at[key]] ?? '').trim();
    const latestCell = pick('latest');
    const category = pick('category');
    const status = pick('status');
    if (entries.has(id)) throw new Error('catalog.tsv has a duplicate row for ' + id);
    if (!CATEGORIES.has(category)) {
      throw new Error('catalog.tsv ' + id + ': category must be Main Story, Events, Interludes, or Valentine');
    }
    if (!STATUSES.has(status)) {
      throw new Error('catalog.tsv ' + id + ': status must be finished or progressing');
    }
    if (!truthy(latestCell) && !falsy(latestCell)) {
      throw new Error('catalog.tsv ' + id + ': latest must be ✓ or blank');
    }
    const progress = {};
    if (status === 'progressing' && PROGRESS_COLUMNS.some((column) => pick(column))) {
      const labels = Object.fromEntries(locales.map((locale) => [locale, pick('translated_through_' + locale)]));
      const version = pick('translated_through_version');
      const cleared = Object.values(labels).every((label) => !label);
      if ((!cleared && !validTranslatedThrough(labels)) || !/^\d{4}\.\d{2}\.\d{2}\.\d+$/.test(version)) {
        throw new Error('catalog.tsv ' + id + ': translated_through requires four single-line labels and a YYYY.MM.DD.N version');
      }
      if (!cleared) progress.translatedThrough = labels;
      progress.translatedThroughVersion = version;
    }
    entries.set(id, {
      chapterId: id,
      jpTitle: pick('jp_title'),
      cnTitle: pick('cn_title'),
      twTitle: pick('tw_title'),
      enTitle: pick('en_title'),
      category,
      latest: truthy(latestCell) ? 1 : 0,
      status,
      order: pick('order'),
      ...progress,
    });
  }
  return entries;
}

export async function loadCatalog(path) {
  return readCatalog(await readFile(path, 'utf8'));
}
