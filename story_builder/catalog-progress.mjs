#!/usr/bin/env node
/** Preview and apply an operator-reviewed Story Library progress edit. */
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';
import {
  PROGRESS_COLUMNS, STATUSES, commitCatalog, readCatalog, replaceCatalogCells,
} from './lib/story-catalog.mjs';

const defaultCatalog = fileURLToPath(new URL('./catalog.tsv', import.meta.url));
const usage = 'Usage: node story_builder/catalog-progress.mjs show|check|apply <chapter-id> [--catalog <path>] ' +
  '[--status finished | --status progressing --version YYYY.MM.DD.N ' +
  '(--jp <label> --cn <label> --tw <label> --en <label> | --clear)] ' +
  '[--latest true|false] [--expect <fingerprint> (required for apply)]';
const fingerprint = (text) => createHash('sha256').update(text).digest('hex');

function progressChanges(values) {
  const changes = {};
  if (values.latest !== undefined) {
    if (!['true', 'false'].includes(values.latest)) throw new Error('--latest must be true or false');
    changes.latest = values.latest === 'true' ? '✓' : '';
  }
  const locales = ['jp', 'cn', 'tw', 'en'];
  const supplied = locales.filter((locale) => values[locale] !== undefined);
  if (values.status === undefined && changes.latest !== undefined && !supplied.length &&
      values.version === undefined && !values.clear) return changes;
  if (!STATUSES.has(values.status)) throw new Error(usage);
  changes.status = values.status;
  if (values.status === 'finished') {
    if (values.version !== undefined || supplied.length || values.clear) throw new Error(usage);
    for (const column of PROGRESS_COLUMNS) changes[column] = '';
    return changes;
  }
  if (!/^\d{4}\.\d{2}\.\d{2}\.\d+$/.test(values.version ?? '')) throw new Error('expected --version YYYY.MM.DD.N');
  if (values.clear ? supplied.length !== 0 : supplied.length !== locales.length) {
    throw new Error('supply all four labels or --clear');
  }
  changes.translated_through_version = values.version;
  for (const locale of locales) {
    const label = values[locale];
    if (!values.clear && (!label.trim() || label !== label.trim())) throw new Error('invalid --' + locale + ' label');
    changes['translated_through_' + locale] = label ?? '';
  }
  return changes;
}

export function runProgress([command, chapterId, ...args]) {
  if (!['show', 'check', 'apply'].includes(command) || !chapterId) throw new Error(usage);
  const options = { catalog: { type: 'string' } };
  if (command !== 'show') {
    for (const key of ['status', 'latest', 'version', 'jp', 'cn', 'tw', 'en', 'expect']) {
      options[key] = { type: 'string' };
    }
    options.clear = { type: 'boolean' };
  }
  const { values, tokens } = parseArgs({ args, options, tokens: true });
  if (new Set(tokens.map((token) => token.name)).size !== tokens.length) throw new Error('duplicate argument');
  const path = values.catalog ?? defaultCatalog;
  const text = readFileSync(path, 'utf8');
  const before = readCatalog(text).get(chapterId);
  if (!before) throw new Error('catalog.tsv has no row for ' + chapterId);
  const report = { ok: true, chapterId, fingerprint: fingerprint(text), before };
  if (command === 'show') return report;
  if (command === 'apply' && !values.expect) throw new Error('apply requires --expect from check');
  if (values.expect !== undefined && values.expect !== report.fingerprint) throw new Error('stale fingerprint, check again');
  const updated = replaceCatalogCells(text, chapterId, progressChanges(values));
  const after = readCatalog(updated).get(chapterId);
  const changed = updated !== text;
  if (command === 'apply' && changed) commitCatalog(path, text, updated);
  return { ...report, after, changed, applied: command === 'apply' && changed, nextFingerprint: fingerprint(updated) };
}

if (fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    console.log(JSON.stringify(runProgress(process.argv.slice(2)), null, 2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
