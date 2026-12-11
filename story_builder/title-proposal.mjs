#!/usr/bin/env node
/**
 * Title proposal workflow for Story Library catalog entries.
 *
 * The dialogue translation agent must not edit catalog.tsv. This tool keeps the
 * chapter-title decision separate: build a small context, validate a title
 * proposal, then apply the three localized titles deterministically.
 *
 * Usage:
 *   node story_builder/title-proposal.mjs context <chapter-id> [--pretty]
 *   node story_builder/title-proposal.mjs check <chapter-id> <proposal.json>
 *   node story_builder/title-proposal.mjs apply <chapter-id> <proposal.json>
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseTsv } from './lib/story-catalog.mjs';

const scriptDir = dirname(fileURLToPath(import.meta.url));
const catalogPath = join(scriptDir, 'catalog.tsv');
const workDir = join(scriptDir, 'work');

const usage =
  'Usage: node story_builder/title-proposal.mjs context <chapter-id> [--pretty] | ' +
  'check <chapter-id> <proposal.json> | apply <chapter-id> <proposal.json>';

export const catalogHeader = [
  'chapter_id',
  'jp_title',
  'cn_title',
  'tw_title',
  'en_title',
  'category',
  'latest',
  'status',
  'order',
];
const titleColumns = { jp: 1, cn: 2, tw: 3, en: 4 };

export function parseCatalog(text) {
  const lines = text.split(/\r?\n/).filter((line) => line.length > 0);
  if (lines.length === 0) throw new Error('catalog.tsv is empty');
  const header = lines[0].split('\t');
  if (header.join('\t') !== catalogHeader.join('\t')) throw new Error('unexpected catalog header');
  const rows = lines.slice(1).map((line, index) => {
    const columns = line.split('\t');
    if (columns.length !== header.length) {
      throw new Error('catalog.tsv row ' + (index + 2) + ' has ' + columns.length + ' columns');
    }
    return Object.fromEntries(header.map((name, column) => [name, columns[column]]));
  });
  return { header, rows };
}

export function findChapterRow(parsed, chapterId) {
  const matches = parsed.rows.filter((row) => row.chapter_id === chapterId);
  if (matches.length === 0) throw new Error('catalog.tsv has no row for ' + chapterId);
  if (matches.length > 1) throw new Error('catalog.tsv has duplicate rows for ' + chapterId);
  return matches[0];
}

function clean(value) {
  return String(value ?? '').replace(/\s+/g, ' ').trim();
}

function readTitles(path) {
  const rows = parseTsv(readFileSync(path, 'utf8'));
  if (rows.length === 0) return { header: [], rows: [] };
  const header = rows[0];
  return {
    header,
    rows: rows.slice(1).map((columns) => Object.fromEntries(header.map((name, index) => [name, columns[index] ?? '']))),
  };
}

function readInventory(chapterId, root = scriptDir) {
  try {
    return JSON.parse(readFileSync(join(root, 'work', chapterId, 'source-inventory.json'), 'utf8'));
  } catch {
    return null;
  }
}

function servantNamesForChapter(chapterId, root = scriptDir) {
  const inventory = readInventory(chapterId, root);
  return inventory?.servant?.names ?? null;
}

function withoutServantPrefix(value, servantName) {
  const prefix = servantName + ' — ';
  return value.startsWith(prefix) ? value.slice(prefix.length) : value;
}

export function buildContext(chapterId, root = scriptDir) {
  const catalog = parseCatalog(readFileSync(join(root, 'catalog.tsv'), 'utf8'));
  const row = findChapterRow(catalog, chapterId);
  const chapterDir = join(root, 'work', chapterId);
  const table = readTitles(join(chapterDir, chapterId + '.tsv'));
  const dialogs = table.rows
    .filter((entry) => entry.type !== 'choice')
    .map((entry) => clean(entry.jp_dialog))
    .filter(Boolean);
  const names = [...new Set(table.rows.map((entry) => clean(entry.jp_name)).filter(Boolean))];
  const inventory = readInventory(chapterId, root);
  const servant = inventory?.servant?.names ? inventory.servant : null;
  const isInterlude = chapterId.startsWith('interlude-');
  const constraints = [
    'One line per title; no tabs.',
    'Preserve official names, terminology, and any official localized title.',
    'Keep the title concise enough for the chapter menu.',
    'Explain the choice briefly for each locale.',
  ];
  if (isInterlude) {
    constraints.push(
      'Interlude titles must use "<localized servant name> — <localized chapter title>" in all locales.',
      'Use a single em dash U+2014 with one space on each side: " — ".',
      'For interludes, include jp, cn, tw, and en titles in the proposal.',
      'Add the servant class/form only when needed to disambiguate servants with the same name.'
    );
  }
  const localizedPrefixes = servant
    ? {
        jp: `${servant.names.jp} — `,
        cn: `${servant.names.cn} — `,
        tw: `${servant.names.tw} — `,
        en: `${servant.names.en} — `,
      }
    : null;
  const sourceTitle = servant
    ? withoutServantPrefix(row.jp_title, servant.names.jp)
    : row.jp_title;
  return {
    chapter_id: chapterId,
    source_title: sourceTitle,
    category: row.category,
    ...(isInterlude ? {
      servant,
      interlude_title_format: {
        separator: ' — ',
        localized_prefixes: localizedPrefixes,
      },
    } : {}),
    existing_titles: {
      jp: row.jp_title,
      cn: row.cn_title,
      tw: row.tw_title,
      en: row.en_title,
    },
    rows: table.rows.length,
    scripts: inventory?.sources?.length ?? null,
    speakers: names.slice(0, 40),
    opening_dialogues: dialogs.slice(0, 3),
    closing_dialogues: dialogs.slice(-3),
    instructions: {
      output: isInterlude
        ? 'Propose one menu title per locale: jp, cn, tw, en.'
        : 'Propose one menu title per locale: cn, tw, en.',
      constraints,
    },
  };
}

function hasKana(value) {
  return /[\u3040-\u30ff\u31f0-\u31ff]/.test(value);
}

function hasHan(value) {
  return /[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]/.test(value);
}

export function validateProposal(proposal, chapterId, servantNames = null) {
  const problems = [];
  if (!proposal || typeof proposal !== 'object') return ['proposal must be an object'];
  if (proposal.chapter_id !== chapterId) problems.push('chapter_id does not match ' + chapterId);
  const titles = proposal.titles;
  if (!titles || typeof titles !== 'object') return problems.concat('titles is required');

  if (Object.hasOwn(titles, 'jp')) {
    const value = titles.jp;
    if (typeof value !== 'string' || !value.trim()) {
      problems.push('jp: title is empty');
    } else {
      if (/[\t\r\n]/.test(value)) problems.push('jp: title contains a tab or newline');
      if (value !== value.trim()) problems.push('jp: title has leading or trailing whitespace');
      if (value.length > 100) problems.push('jp: title is longer than 100 characters');
    }
  }

  for (const locale of ['cn', 'tw', 'en']) {
    const value = titles[locale];
    if (typeof value !== 'string' || !value.trim()) {
      problems.push(locale + ': title is empty');
      continue;
    }
    if (/[\t\r\n]/.test(value)) problems.push(locale + ': title contains a tab or newline');
    if (value !== value.trim()) problems.push(locale + ': title has leading or trailing whitespace');
    if (value.length > 100) problems.push(locale + ': title is longer than 100 characters');
    if (hasKana(value)) problems.push(locale + ': title contains kana');
    if (locale === 'en' && hasHan(value)) problems.push('en: title contains Han characters');
  }

  if (servantNames) {
    for (const locale of ['jp', 'cn', 'tw', 'en']) {
      const value = titles[locale];
      if (typeof value !== 'string' || !value.trim()) {
        problems.push(locale + ': interlude title is required');
        continue;
      }
      const servantName = servantNames[locale] || servantNames.jp;
      const prefix = servantName + ' — ';
      if (!value.startsWith(prefix)) {
        problems.push(locale + ': interlude title must start with "' + prefix + '"');
      }
    }
  }

  return problems;
}

export function applyProposal(text, proposal) {
  const parsed = parseCatalog(text);
  const row = findChapterRow(parsed, proposal.chapter_id);
  const lines = text.split(/\r?\n/);
  let changed = false;
  for (let index = 0; index < lines.length; index++) {
    if (!lines[index].startsWith(proposal.chapter_id + '\t')) continue;
    const columns = lines[index].split('\t');
    if (columns.length !== catalogHeader.length) throw new Error('catalog row has an unexpected shape');
    if (typeof proposal.titles.jp === 'string') columns[titleColumns.jp] = proposal.titles.jp;
    columns[titleColumns.cn] = proposal.titles.cn;
    columns[titleColumns.tw] = proposal.titles.tw;
    columns[titleColumns.en] = proposal.titles.en;
    lines[index] = columns.join('\t');
    changed = true;
  }
  if (!changed) throw new Error('catalog row for ' + proposal.chapter_id + ' was not found');
  return { text: lines.join('\n'), row };
}

function readProposal(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

function main(argv) {
  const [command, chapterId, proposalPath, ...rest] = argv;
  if (!command || !chapterId) throw new Error(usage);
  if (command === 'context') {
    const context = buildContext(chapterId);
    process.stdout.write(JSON.stringify(context, null, rest.includes('--pretty') ? 2 : 0) + '\n');
    return;
  }
  if (command !== 'check' && command !== 'apply') throw new Error(usage);
  if (!proposalPath) throw new Error(usage);
  const proposal = readProposal(proposalPath);
  const problems = validateProposal(
    proposal,
    chapterId,
    servantNamesForChapter(chapterId)
  );
  if (problems.length) {
    process.stderr.write(problems.join('\n') + '\n');
    process.exitCode = 1;
    return;
  }
  const text = readFileSync(catalogPath, 'utf8');
  if (command === 'check') {
    process.stdout.write(JSON.stringify({ ok: true, chapterId, titles: proposal.titles }) + '\n');
    return;
  }
  const result = applyProposal(text, proposal);
  writeFileSync(catalogPath, result.text, 'utf8');
  process.stdout.write(JSON.stringify({ ok: true, chapterId, titles: proposal.titles }) + '\n');
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  try {
    main(process.argv.slice(2));
  } catch (error) {
    process.stderr.write(error.message + '\n');
    process.exitCode = 1;
  }
}
