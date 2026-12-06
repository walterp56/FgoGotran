#!/usr/bin/env node
/**
 * Strip Atlas choice-control suffixes from existing Story Library TSVs.
 *
 * Atlas stores choice flags in the visible option text, for example
 * `マシュとの仲について；hide_sel1` or `ライブラリで映画鑑賞を；flag_1000`.
 * The parser now removes them, but chapters prepared before that fix keep the
 * suffix in every translated column. This tool rewrites those cells without
 * touching the rest of the table.
 *
 * Usage:
 *   node story_builder/scrub-choice-commands.mjs <chapter-id...> [--write]
 *
 * Without `--write` it only prints the rows it would change.
 */

import { readFile, writeFile, rename } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseTsv } from './lib/story-catalog.mjs';
import { stripChoiceCommands } from './japanese-script.mjs';

const scriptDir = dirname(fileURLToPath(import.meta.url));
const defaultWork = join(scriptDir, 'work');
const usage = 'Usage: node story_builder/scrub-choice-commands.mjs <chapter-id...> ' +
  '[--work <dir>] [--write]';
const DIALOG_COLUMNS = ['jp_dialog', 'cn_dialog', 'tw_dialog', 'en_dialog'];

function formatTsv(rows) {
  const field = (value) => /["\t\r\n]/.test(value) ? '"' + value.replaceAll('"', '""') + '"' : value;
  return rows.map((row) => row.map(field).join('\t')).join('\n') + '\n';
}

async function scrub(chapterId, work, write) {
  const path = join(work, chapterId, chapterId + '.tsv');
  const rows = parseTsv(await readFile(path, 'utf8'));
  const header = rows[0];
  const at = Object.fromEntries(header.map((key, index) => [key, index]));
  for (const column of [...DIALOG_COLUMNS, 'type']) {
    if (!header.includes(column)) throw new Error(path + ': missing ' + column + ' column');
  }

  let cells = 0;
  const changedRows = new Set();
  for (let index = 1; index < rows.length; index++) {
    const row = rows[index];
    if ((row[at.type] ?? '').trim() !== 'choice') continue;
    for (const column of DIALOG_COLUMNS) {
      const before = row[at[column]] ?? '';
      const after = stripChoiceCommands(before);
      if (after === before) continue;
      console.log(chapterId + ' row ' + (index + 1) + ' ' + column + ': ' +
        JSON.stringify(before) + ' -> ' + JSON.stringify(after));
      row[at[column]] = after;
      cells++;
      changedRows.add(index + 1);
    }
  }

  console.log(chapterId + ': rows=' + changedRows.size + ' cells=' + cells +
    (write ? '' : ' (dry-run)'));
  if (write && cells) {
    const temporary = path + '.tmp-' + process.pid;
    await writeFile(temporary, formatTsv(rows));
    await rename(temporary, path);
  }
  return cells;
}

const args = process.argv.slice(2);
let write = false;
let work = defaultWork;
const chapterIds = [];
for (let index = 0; index < args.length; index++) {
  const arg = args[index];
  if (arg === '--write') {
    write = true;
  } else if (arg === '--work') {
    const value = args[++index];
    if (!value) throw new Error(usage);
    work = resolve(value);
  } else if (arg.startsWith('--')) {
    throw new Error(usage);
  } else {
    chapterIds.push(arg);
  }
}
if (!chapterIds.length) throw new Error(usage);

for (const chapterId of chapterIds) {
  if (!/^[a-z0-9][a-z0-9-]*$/i.test(chapterId)) throw new Error('Invalid chapter id: ' + chapterId);
}
for (const chapterId of chapterIds) {
  await scrub(chapterId, work, write);
}
