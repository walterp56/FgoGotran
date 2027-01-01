import { createHash } from 'node:crypto';
import { mkdir, readFile, readdir, rename, stat, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { dialogueSizeOf, stripDialogueMarker } from './lib/dialogue-size.mjs';
import { punctuationProblems } from './lib/punctuation-policy.mjs';
import {
  buildCharacterContextIndex,
  characterContextsForSpeakers,
} from './lib/character-context.mjs';
import { personMappingsFor } from './lib/person-mappings.mjs';
import {
  GENDER_CONTROL_RE,
  GENDER_CONTROL_SHAPE,
  classifyRubySpans,
  extractRawScriptMeta,
  findRomajiRubyProblems,
  genderControlTokens,
  isValidGenderControl,
  sceneCutEntryOffsets,
} from './lib/fgo-script-meta.mjs';
import {
  buildGlossaryIndex,
  matchGlossaryForRow,
} from './lib/glossary-matcher.mjs';
import {
  loadChapterSheet,
  scaffoldChapterSheet,
  sheetSliceForBatch,
  validateRowAgainstSheet,
  validateSheetAdvisory,
} from './lib/chapter-sheet.mjs';
import { prefillOfficialLocale } from './lib/official-prefill.mjs';
import { requireGate } from './lib/workflow-gates.mjs';

// Translation handoff for the Story Library TSV.
//
// sheet-init:        auto-scaffolds chapter-sheet.json (speakers, genders, cast,
//                    addresses, [&male:female] controls, semantic ruby, repeats).
// official-prefill:  checks Atlas CN/TW/NA scripts per locale (Option A), aligns
//                    complete official locales, normalizes quotes, writes responses.
// export:            writes readable FGO-enriched locale batches (with live
//                    chapter-sheet, rolling terms, 12-row + cross-script context,
//                    and rolling scene_recap).
// next-wave:         syncs rolling terms from completed responses, propagates exact
//                    repeats, incrementally re-exports pending batches, and returns
//                    the next wave (default 4 batches for sharp worker focus).
// propagate-repeats: copies verified translations to exact repeated scripts/lines.
// check:             validates responses (read-only) with zero false-positive floods.
// qa-extract:        extracts high-risk rows (supports --new-only for daily runs).
// review-export:     exports 100% full-scene side-by-side JP + draft review packets
//                    for Pass-2 independent editor subagents (supports --new-only).
// qa-apply:          patches reviewed QA fixes back into responses/*.json.
// apply:             validates and merges complete responses into the chapter TSV.
// report:            outputs a standardized JSON chapter summary + provenance checks.
// status:            reports per-locale coverage and applied state.
//
// The canonical Japanese rows, row order, entry IDs, and `type` never change here.

const scriptDir = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(scriptDir, '..');
const defaultWork = join(scriptDir, 'work');

const COLUMNS = [
  'jp_name', 'jp_dialog', 'cn_name', 'cn_dialog',
  'tw_name', 'tw_dialog', 'en_name', 'en_dialog', 'type', 'script',
];
const JP_NAME = 0;
const JP_DIALOG = 1;
const TYPE = 8;
const SCRIPT = 9;
const LOCALES = {
  cn: { label: 'Simplified Chinese', name: 2, dialog: 3, playbook: 'translation-agent-cn.md' },
  tw: { label: 'Traditional Chinese', name: 4, dialog: 5, playbook: 'translation-agent-tw.md' },
  en: { label: 'English', name: 6, dialog: 7, playbook: 'translation-agent-en.md' },
};

// A batch never straddles two subchapters (`script_id`). Raising the scene-split
// cap from 60 -> 85 keeps most FGO subchapters intact as one batch (~30% fewer
// turns/quota on 5h-limited plans) while staying well inside attention limits.
const DEFAULT_MAX_BATCH_SIZE = 85;
const PREVIOUS_CONTEXT_ROWS = 12;
const PREV_SCRIPT_TAIL_ROWS = 6;
const DEFAULT_WAVE_SIZE = 4;
const BATCH_FORMAT = 'readable-v2';
const MIN_REPEAT_DIALOG_LEN = 8;

// Mainland-Chinese lexical terms and erhua/colloquialisms that frequently slip
// into TW translations even when rendered in Traditional characters. Used by
// `qa-extract` and `review-export` flags (advisory QA).
const TW_MAINLAND_LEXICON_WATCH = [
  '信息', '視頻', '質量', '軟件', '默認', '聯繫', '網絡', '數據', '程序',
  '反饋', '激光', '水平', '土豆', '出租車', '公交', '地鐵', '手機', '電腦',
  '的哦', '搞定', '玩意兒', '一會兒', '這會兒', '行吧', '啥', '咋', '咱',
  '咱們', '靠譜', '壓根', '立馬', '作案', '大夥', '哪兒', '這兒', '那兒', '事兒',
  '達·芬奇', '阿爾托莉雅', '瑪修·基列萊特', '奧伯龍', '庫·丘林', '梵高',
];

const sha256 = (value) => createHash('sha256').update(value).digest('hex');
const json = (value) => JSON.stringify(value, null, 2) + '\n';

async function writeFileAtomic(filePath, content) {
  await mkdir(dirname(filePath), { recursive: true });
  const tmp = `${filePath}.tmp-${process.pid}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  await writeFile(tmp, content, 'utf8');
  await rename(tmp, filePath);
}

const usage =
  'Usage: node story-translation.mjs sheet-init <chapter-id> [work-dir] [--force]\n' +
  '       node story-translation.mjs official-prefill <chapter-id> [cn|tw|en|all] [work-dir] [--refresh] [--dry-run] [--hybrid]\n' +
  '       node story-translation.mjs export <chapter-id> <cn|tw|en> [work-dir] [--pretty] [--compact] [--max-rows N]\n' +
  '       node story-translation.mjs next-wave <chapter-id> <cn|tw|en> [work-dir] [--size N] [--max-rows N]\n' +
  '       node story-translation.mjs wave-status <chapter-id> [cn|tw|en|all] [work-dir]\n' +
  '       node story-translation.mjs propagate-repeats <chapter-id> <cn|tw|en> [work-dir]\n' +
  '       node story-translation.mjs check <chapter-id> <cn|tw|en|all> [response-file-or-dir] [work-dir]\n' +
  '       node story-translation.mjs qa-extract <chapter-id> <cn|tw|en> [work-dir] [--spot-rate 0.03] [--new-only]\n' +
  '       node story-translation.mjs review-export <chapter-id> <cn|tw|en> [work-dir] [--max-rows N] [--new-only]\n' +
  '       node story-translation.mjs qa-merge <chapter-id> <cn|tw|en> [work-dir] [--out <file>]\n' +
  '       node story-translation.mjs qa-apply <chapter-id> <cn|tw|en> <qa-patch.json> [work-dir] [--qa-model <label>] [--qa-harness <label>] [--force]\n' +
  '       node story-translation.mjs apply <chapter-id> <cn|tw|en> <response-file-or-dir> [work-dir] [--allow-partial] [--replace] [--model <label>] [--harness <label>] [--strict-provenance]\n' +
  '       node story-translation.mjs report <chapter-id> [work-dir] [--out <file>]\n' +
  '       node story-translation.mjs status <chapter-id> [work-dir]';

// ─── TSV ─────────────────────────────────────────────────────────────────────

function parseTsv(text) {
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

function formatTsv(rows) {
  const field = (value) => /["\t\r\n]/.test(value) ? '"' + value.replaceAll('"', '""') + '"' : value;
  return rows.map((row) => row.map(field).join('\t')).join('\n') + '\n';
}

async function readTsv(path) {
  const text = await readFile(path, 'utf8');
  const rows = parseTsv(text);
  if (JSON.stringify(rows[0]) !== JSON.stringify(COLUMNS)) {
    throw new Error('Unexpected TSV header at ' + path);
  }
  return { text, header: rows[0], rows: rows.slice(1) };
}

async function readOptionalTsv(path) {
  try {
    const text = await readFile(path, 'utf8');
    const rows = parseTsv(text);
    return { header: rows[0] ?? [], rows: rows.slice(1) };
  } catch (error) {
    if (error.code === 'ENOENT') return { header: [], rows: [] };
    throw error;
  }
}

function chapterKey(value) {
  const raw = String(value ?? '');
  if (/^\d+$/.test(raw)) return 'event-' + Number(raw);
  if (/^[a-z0-9][a-z0-9-]*$/.test(raw)) return raw;
  throw new Error('Invalid chapter ID: ' + raw);
}

function numericEventId(value) {
  return /^\d+$/.test(String(value ?? '')) ? Number(value) : null;
}

function eventPaths(work, eventId) {
  const id = chapterKey(eventId);
  return {
    work,
    id,
    tsv: join(work, id, id + '.tsv'),
    inventory: join(work, id, 'source-inventory.json'),
    translation: join(work, id, 'translation'),
    sheet: join(work, id, 'translation', 'chapter-sheet.json'),
    sourcesDir: join(work, 'sources', id),
  };
}

async function readChapter(work, eventId) {
  const paths = eventPaths(work, eventId);
  const chapter = await readTsv(paths.tsv);
  const inventory = JSON.parse(await readFile(paths.inventory, 'utf8'));
  const entries = inventory.entries;
  if (!Array.isArray(entries) || entries.length !== chapter.rows.length) {
    throw new Error('TSV rows do not match source-inventory entries; rerun prepare for ' + eventId);
  }
  for (let index = 0; index < entries.length; index++) {
    if (entries[index].tsv_row !== index + 1) {
      throw new Error('source-inventory entries are out of order at row ' + (index + 1));
    }
    if ((chapter.rows[index][SCRIPT] ?? '') !== entries[index].script_id) {
      throw new Error('row ' + (index + 1) + ': script ' + JSON.stringify(chapter.rows[index][SCRIPT] ?? '') +
        ' != source-inventory ' + entries[index].script_id);
    }
  }
  return { paths, chapter, entries, inventory };
}

// ─── Glossary, Sheet, and Raw FGO Stage Metadata ─────────────────────────────

function isCleanLedgerProposal(source, target, category = '') {
  if (!source || !target) return { ok: false, reason: 'empty' };
  // Never store ruby `〈…〉` annotations in the rolling terms ledger — doing so
  // injects `〈…〉` into non-ruby lines (`dialog-invented-ruby`) and propagates
  // per-line wordplay across unrelated batches.
  if (/[〈〉]/.test(source) || /[〈〉]/.test(target)) {
    return { ok: false, reason: 'ruby' };
  }
  // Reject very short generic 1-2 char proposals (e.g. 除霊, 旧館, 悪霊) unless
  // they are an explicit character/place or a katakana proper noun (e.g. シバ, ベオ).
  const cat = String(category ?? '').trim().toLowerCase();
  if (source.length <= 2 && cat !== 'character' && cat !== 'place' && !/^[ァ-ヴー]{2,}$/.test(source)) {
    return { ok: false, reason: 'short' };
  }
  return { ok: true, reason: '' };
}

async function loadGlossary(overlayPath, sheet = null, extraOverlay = []) {
  const terms = await readOptionalTsv(join(repoRoot, 'term_builder', 'term.tsv'));
  const names = await readOptionalTsv(join(repoRoot, 'term_builder', 'character_names.tsv'));
  const overrides = await readOptionalTsv(
    join(repoRoot, 'term_builder', 'traditional_glossary_overrides.tsv'));
  let overlayEntries = [];
  try {
    overlayEntries = JSON.parse(await readFile(overlayPath, 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  if (!Array.isArray(overlayEntries)) {
    throw new Error('Chapter term overlay must be a JSON array: ' + overlayPath);
  }
  for (const entry of overlayEntries) {
    if (!entry || typeof entry !== 'object' ||
      typeof entry.source !== 'string' || !entry.source.trim() ||
      typeof entry.target !== 'string' || !entry.target.trim()) {
      throw new Error('Chapter term overlay entries need nonempty "source" and "target" strings');
    }
  }
  // Merge in-flight term proposals (first decision wins, never overriding ledger).
  const mergedOverlay = [...overlayEntries];
  const seenSources = new Set(mergedOverlay.map((e) => e.source.trim()));
  for (const entry of extraOverlay) {
    const src = entry?.source?.trim();
    const tgt = entry?.target?.trim();
    const cat = entry?.category?.trim() ?? '';
    if (!src || !tgt || seenSources.has(src)) continue;
    if (!isCleanLedgerProposal(src, tgt, cat).ok) continue;
    seenSources.add(src);
    mergedOverlay.push({
      source: src,
      target: tgt,
      category: cat,
      note: entry.note?.trim() ?? '',
    });
  }
  const index = buildGlossaryIndex({
    termsRows: terms.rows,
    namesRows: names.rows,
    overrideRows: overrides.rows,
    overlayEntries: mergedOverlay,
    sheet,
  });
  return { terms, names, overrides, overlayEntries: mergedOverlay, index };
}

async function loadCharacterContexts() {
  const source = await readOptionalTsv(
    join(repoRoot, 'term_builder', 'character_context_prompts.tsv'));
  return buildCharacterContextIndex([source.header, ...source.rows]);
}

async function loadRawScriptMetaMap(paths, inventory) {
  const metaByScript = new Map();
  const scriptIds = [...new Set((inventory.script_occurrences ?? []).map((o) => o.script_id))];
  // Prefer metadata already persisted in source-inventory.json when available.
  if (inventory.script_cast || inventory.scene_cut_lines) {
    for (const id of scriptIds) {
      metaByScript.set(id, {
        cast: inventory.script_cast?.[id] ?? [],
        sceneCutLines: inventory.scene_cut_lines?.[id] ?? [],
      });
    }
    return metaByScript;
  }
  // Fall back to locally staged raw Atlas scripts under work/sources/<chapter-id>/.
  for (const id of scriptIds) {
    try {
      const text = await readFile(join(paths.sourcesDir, id + '.txt'), 'utf8');
      metaByScript.set(id, extractRawScriptMeta(text));
    } catch {
      // Raw script not staged locally; skip gracefully.
    }
  }
  return metaByScript;
}

/**
 * Read already-written response files under `translation/<locale>/responses/`
 * (best-effort; ignores non-JSON or missing directory) to feed live translated
 * `previous_context`, rolling `terms.json`, and wave progress.
 */
async function loadExistingResponses(responsesDir) {
  const byEntry = new Map();
  const proposals = [];
  const recapsByBatch = new Map();
  const corruptFiles = [];
  let files = [];
  try {
    files = (await readdir(responsesDir))
      .filter((name) => name.endsWith('.json'))
      .sort()
      .map((name) => join(responsesDir, name));
  } catch (error) {
    if (error.code === 'ENOENT') return { byEntry, proposals, recapsByBatch, files: [], corruptFiles };
    throw error;
  }
  for (const file of files) {
    try {
      const payload = JSON.parse(await readFile(file, 'utf8'));
      const items = Array.isArray(payload)
        ? payload
        : payload.translations ?? payload.entries ?? [];
      if (Array.isArray(items)) {
        for (const item of items) {
          if (item && typeof item.entry_id === 'string' && !byEntry.has(item.entry_id)) {
            byEntry.set(item.entry_id, {
              name: item.name ?? '',
              dialog: item.dialog ?? '',
              file,
            });
          }
        }
      }
      if (Array.isArray(payload?.term_proposals)) {
        for (const p of payload.term_proposals) {
          if (p?.source?.trim() && p?.target?.trim()) {
            proposals.push({ ...p, response_file: file });
          }
        }
      }
      if (typeof payload?.scene_recap === 'string' && payload.scene_recap.trim()) {
        recapsByBatch.set(batchLabel(file), payload.scene_recap.trim());
      }
    } catch (error) {
      // Track corrupt/in-progress file instead of crashing; `check`/`wave-status` report it loudly.
      corruptFiles.push({ file: batchLabel(file), error: error.message });
    }
  }
  return { byEntry, proposals, recapsByBatch, files, corruptFiles };
}

/**
 * Format a batch body as line-per-row valid JSON (`readable-v2`).
 * Every glossary entry, previous_context row, and dialogue entry sits on its
 * own short line so agent `read` tools read the batch directly with zero
 * truncation and zero `pretty.mjs` helper scripts.
 */
export function formatReadableBatch(body) {
  const lines = ['{'];
  const keys = Object.keys(body);
  keys.forEach((key, idx) => {
    const comma = idx < keys.length - 1 ? ',' : '';
    const value = body[key];
    if (key === 'entries' || key === 'glossary' || key === 'previous_context' || key === 'character_context') {
      if (!Array.isArray(value) || value.length === 0) {
        lines.push(`  ${JSON.stringify(key)}: []${comma}`);
      } else {
        lines.push(`  ${JSON.stringify(key)}: [`);
        value.forEach((item, i) => {
          const itemComma = i < value.length - 1 ? ',' : '';
          lines.push(`    ${JSON.stringify(item)}${itemComma}`);
        });
        lines.push(`  ]${comma}`);
      }
    } else if (key === 'chapter_sheet' || key === 'existing') {
      const serialized = JSON.stringify(value, null, 2)
        .split('\n')
        .map((line, i) => (i === 0 ? line : '  ' + line))
        .join('\n');
      lines.push(`  ${JSON.stringify(key)}: ${serialized}${comma}`);
    } else {
      lines.push(`  ${JSON.stringify(key)}: ${JSON.stringify(value)}${comma}`);
    }
  });
  lines.push('}');
  return lines.join('\n') + '\n';
}

// ─── Sheet Init ──────────────────────────────────────────────────────────────

async function initChapterSheet(eventId, work, flags) {
  const book = await readChapter(work, eventId);
  if (!flags.force) {
    const existing = await loadChapterSheet(book.paths.sheet);
    if (existing) {
      return {
        created: false,
        reason: 'already_exists (pass --force to overwrite)',
        chapter_id: book.paths.id,
        sheet_path: book.paths.sheet,
        status: existing.status ?? 'existing',
        summary: existing.summary ?? {
          speakers: (existing.characters ?? []).length,
          addresses: (existing.addresses ?? []).length,
          terms: (existing.terms ?? []).length,
        },
      };
    }
  }
  const glossary = await loadGlossary(join(book.paths.translation, 'cn', 'terms.json'));
  const rawMetaByScript = await loadRawScriptMetaMap(book.paths, book.inventory);
  const sheet = scaffoldChapterSheet({
    chapterId: book.paths.id,
    rows: book.chapter.rows,
    entries: book.entries,
    inventory: book.inventory,
    rawMetaByScript,
    glossaryIndex: glossary.index,
  });
  await writeFileAtomic(book.paths.sheet, json(sheet));
  return {
    created: true,
    chapter_id: book.paths.id,
    sheet_path: book.paths.sheet,
    summary: sheet.summary,
  };
}

// ─── Export ──────────────────────────────────────────────────────────────────

/**
 * Splits the chapter into batch ranges that never straddle a subchapter.
 *
 * Each range is one part of one `script_id`: consecutive rows that share the id,
 * split evenly when the scene is longer than [maxRows]. Returns
 * `{start, end, script, scriptStart, part, parts}` with a zero-based `end`.
 */
export function scriptBatchRanges(entries, maxRows = DEFAULT_MAX_BATCH_SIZE) {
  const ranges = [];
  let scriptStart = 0;
  while (scriptStart < entries.length) {
    const script = entries[scriptStart].script_id;
    let end = scriptStart;
    while (end < entries.length && entries[end].script_id === script) end++;
    const size = end - scriptStart;
    const parts = Math.max(1, Math.ceil(size / maxRows));
    const perPart = Math.ceil(size / parts);
    for (let part = 1, at = scriptStart; at < end; part++) {
      const stop = Math.min(end, at + perPart);
      ranges.push({ start: at, end: stop, script, scriptStart, part, parts });
      at = stop;
    }
    scriptStart = end;
  }
  return ranges;
}

function shortIdSuffix(value, sceneId) {
  if (!value) return null;
  if (sceneId && value.startsWith(sceneId + ':')) return value.slice(sceneId.length + 1);
  return value;
}

function sourceLineFromEntryId(entryId) {
  const tail = String(entryId ?? '').split(':').pop();
  const num = Number(tail);
  return Number.isSafeInteger(num) ? num : 0;
}

/**
 * Build a map of exact repeated rows (index -> firstOccurrenceEntryId) for rows
 * with `jp_dialog.length >= MIN_REPEAT_DIALOG_LEN` or from repeated script_ids.
 */
function buildRepeatMap(rows, entries) {
  const firstByKey = new Map();
  const repeatOf = new Map(); // rowIndex -> firstEntryId
  const seenScripts = new Set();
  let lastScript = null;
  const repeatedScriptSet = new Set();
  for (const e of entries) {
    if (e.script_id !== lastScript) {
      if (seenScripts.has(e.script_id)) repeatedScriptSet.add(e.script_id);
      seenScripts.add(e.script_id);
      lastScript = e.script_id;
    }
  }
  for (let i = 0; i < rows.length; i++) {
    const jpName = (rows[i][JP_NAME] ?? '').trim();
    const jpDialog = stripDialogueMarker(rows[i][JP_DIALOG] ?? '');
    const type = rows[i][TYPE] ?? 'dialogue';
    const isRepeatScript = repeatedScriptSet.has(entries[i].script_id);
    if (!isRepeatScript && jpDialog.length < MIN_REPEAT_DIALOG_LEN) continue;
    const key = `${type}\u0000${jpName}\u0000${jpDialog}`;
    const first = firstByKey.get(key);
    if (first !== undefined) {
      repeatOf.set(i, first);
    } else {
      firstByKey.set(key, entries[i].entry_id);
    }
  }
  return repeatOf;
}

async function exportBatches(eventId, locale, work, flags) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const dir = join(book.paths.translation, locale);
  const overlayPath = join(dir, 'terms.json');
  const responsesDir = join(dir, 'responses');
  const sheet = await loadChapterSheet(book.paths.sheet);
  const existingResp = await loadExistingResponses(responsesDir);
  const glossary = await loadGlossary(overlayPath, sheet, existingResp.proposals);
  const characterContexts = await loadCharacterContexts();
  const rawMetaByScript = await loadRawScriptMetaMap(book.paths, book.inventory);
  const repeatMap = buildRepeatMap(rows, book.entries);

  const maxRows = flags.maxRows > 0 ? flags.maxRows : DEFAULT_MAX_BATCH_SIZE;
  const jpDialog = (row) => stripDialogueMarker(row[JP_DIALOG] ?? '');

  // Precompute scene-cut flags per row index from raw script [scene]/[fadeout].
  const sceneCutRows = new Set();
  let cursor = 0;
  while (cursor < book.entries.length) {
    const sid = book.entries[cursor].script_id;
    let end = cursor;
    while (end < book.entries.length && book.entries[end].script_id === sid) end++;
    const rawMeta = rawMetaByScript.get(sid);
    if (rawMeta?.sceneCutLines?.length) {
      const entryLines = book.entries.slice(cursor, end).map((e) => sourceLineFromEntryId(e.entry_id));
      for (const rel of sceneCutEntryOffsets(entryLines, rawMeta.sceneCutLines)) {
        sceneCutRows.add(cursor + rel);
      }
    }
    cursor = end;
  }

  const resolvedTranslation = (index) => {
    const row = rows[index];
    const tsvName = (row[config.name] ?? '').trim();
    const tsvDialog = (row[config.dialog] ?? '').trim();
    if (tsvDialog) return { name: tsvName, dialog: tsvDialog };
    const fromResp = existingResp.byEntry.get(book.entries[index].entry_id);
    if (fromResp && fromResp.dialog?.trim()) {
      return { name: (fromResp.name ?? '').trim(), dialog: fromResp.dialog.trim() };
    }
    return null;
  };

  const contextItem = (index) => {
    const base = [book.entries[index].entry_id, rows[index][JP_NAME], jpDialog(rows[index])];
    const tr = resolvedTranslation(index);
    return tr ? [...base, tr.name, tr.dialog] : base;
  };

  const needsTranslation = (row) =>
    !row[config.dialog].trim() || (!!row[JP_NAME].trim() && !row[config.name].trim());
  const pending = rows.filter(needsTranslation).length;
  const batches = [];

  for (const range of scriptBatchRanges(book.entries, maxRows)) {
    const { start, end, script, scriptStart, part, parts } = range;
    const isScriptOpening = start === scriptStart;
    const fromPrevScript = isScriptOpening && start > 0;
    const previousStart = fromPrevScript
      ? Math.max(0, start - PREV_SCRIPT_TAIL_ROWS)
      : Math.max(scriptStart, start - PREVIOUS_CONTEXT_ROWS);
    const glossaryEntries = [];
    const glossaryIndex = new Map();
    const entries = [];
    const pendingIds = [];
    const existing = {};
    const scenes = [];
    const controls = new Map();
    const speakers = new Set();
    const batchTextParts = [];

    rows.slice(start, end).forEach((row, offset) => {
      const index = start + offset;
      const entry = book.entries[index];
      const dialogClean = jpDialog(row);
      const text = [row[JP_NAME], dialogClean, entry.scene_id].join('\n');
      batchTextParts.push(row[JP_NAME], dialogClean);
      const refs = [];
      for (const match of matchGlossaryForRow(text, row[JP_NAME], locale, glossary.index)) {
        const key = match.source + '\u0000' + match.target;
        let at = glossaryIndex.get(key);
        if (at === undefined) {
          at = glossaryEntries.length;
          glossaryEntries.push({
            source: match.source,
            target: match.target,
            category: match.category,
            note: match.note,
            ...(match.policy_id ? { policy_id: match.policy_id } : {}),
          });
          glossaryIndex.set(key, at);
        }
        refs.push(at);
      }
      const resolved = resolvedTranslation(index);
      const isPending = !resolved || (!!row[JP_NAME].trim() && !resolved.name);
      if (isPending) pendingIds.push(entry.entry_id);
      if (row[JP_NAME].trim()) speakers.add(row[JP_NAME].trim());
      if (resolved) {
        existing[entry.entry_id] = { name: resolved.name, dialog: resolved.dialog };
      }
      const last = scenes[scenes.length - 1];
      if (last && last[0] === entry.scene_id) last[2] = offset + 1;
      else scenes.push([entry.scene_id, offset + 1, offset + 1]);

      const source = row[JP_NAME] + '\n' + dialogClean;
      const bump = (label, count) => { if (count) controls.set(label, (controls.get(label) ?? 0) + count); };
      bump('master_name', countMatches(source, /\[%\d+\]/g));
      bump('gender_control', genderControlTokens(source).length);
      const { ordinary, semantic } = classifyRubySpans(source);
      bump('ruby_furigana', ordinary.length);
      bump('ruby_semantic', semantic.length);
      bump('emphasis', countMatches(source, /⟦/g));

      // Per-row FGO context cues (read-only metadata, omitted when empty).
      const meta = {};
      if (entry.branch_id) meta.branch = shortIdSuffix(entry.branch_id, entry.scene_id);
      if (entry.choice_group && entry.choice_slot != null) {
        meta.choice = [shortIdSuffix(entry.choice_group, entry.scene_id), entry.choice_slot];
      }
      if (sceneCutRows.has(index)) meta.scene_cut = true;
      const size = dialogueSizeOf(row[JP_DIALOG] ?? '');
      if (size === 'large' || size === 'xlarge') meta.tone = 'shout';
      else if (size === 'small') meta.tone = 'whisper';
      const activeSemantic = semantic.filter((s) => !isRubyDroppedBySheet(s, sheet, locale));
      if (activeSemantic.length) meta.ruby_keep = activeSemantic.map((s) => s.full);
      const rep = repeatMap.get(index);
      if (rep) meta.repeat_of = rep;

      const tuple = [entry.entry_id, row[TYPE], row[JP_NAME], dialogClean, refs];
      if (Object.keys(meta).length) tuple.push(meta);
      entries.push(tuple);
    });

    const batchText = batchTextParts.join('\n');
    const sheetSlice = sheetSliceForBatch(sheet, {
      speakers,
      text: batchText,
      scriptId: script,
      locale,
    });

    batches.push({
      previous_context: start > previousStart ? rows.slice(previousStart, start)
        .map((row, offset) => contextItem(previousStart + offset)) : [],
      previous_context_from_prev_script: fromPrevScript,
      character_context: characterContextsForSpeakers(characterContexts, speakers, { locale, batchText }),
      chapter_sheet: sheetSlice,
      glossary: glossaryEntries,
      entries,
      pending: pendingIds.length === entries.length ? 'all' : pendingIds,
      has_pending: pendingIds.length > 0,
      existing,
      scenes,
      scripts: [script],
      ...(parts > 1 ? { script_part: [part, parts] } : {}),
      controls: Object.fromEntries(controls),
    });
  }

  await mkdir(dir, { recursive: true });
  const manifest = {
    schema_version: 2,
    event_id: numericEventId(eventId),
    chapter_id: book.paths.id,
    story_library_id: book.paths.id,
    locale,
    label: config.label,
    agent_playbook: config.playbook,
    source_tsv: book.paths.tsv,
    source_tsv_sha256: sha256(book.chapter.text),
    rows: rows.length,
    dialogue_rows: rows.filter((row) => row[TYPE] === 'dialogue').length,
    choice_rows: rows.filter((row) => row[TYPE] === 'choice').length,
    pending_rows: pending,
    batch_align: 'script',
    batch_max_rows: maxRows,
    batch_format: flags.compact ? 'compact-v1' : BATCH_FORMAT,
    batch_count: batches.length,
    chapter_sheet_present: Boolean(sheet),
    repeat_rows_detected: repeatMap.size,
    glossary: {
      terms: glossary.terms.rows.length,
      character_names: glossary.names.rows.length,
      traditional_overrides: glossary.overrides.rows.length,
      chapter_ledger: glossary.overlayEntries.length,
    },
    character_context: {
      profiles: characterContexts.profiles.length,
    },
    created_at_utc: new Date().toISOString(),
  };

  const names = [];
  const onlyPending = Boolean(flags.onlyPending);
  for (let index = 0; index < batches.length; index++) {
    const name = 'batch-' + String(index + 1).padStart(3, '0') + '.json';
    const prevBatchName = index > 0 ? 'batch-' + String(index).padStart(3, '0') + '.json' : null;
    const prevRecap = prevBatchName ? existingResp.recapsByBatch.get(prevBatchName) : null;
    const batch = batches[index];
    names.push(name);
    if (onlyPending && !batch.has_pending) {
      try {
        await stat(join(dir, name));
        continue;
      } catch (error) {
        if (error.code !== 'ENOENT') throw error;
      }
    }
    const body = {
      event_id: numericEventId(eventId),
      chapter_id: book.paths.id,
      story_library_id: book.paths.id,
      locale,
      batch: index + 1,
      batch_count: batches.length,
      source_tsv_sha256: manifest.source_tsv_sha256,
      format: manifest.batch_format,
      fields: ['entry_id', 'type', 'jp_name', 'jp_dialog', 'glossary_indexes', 'meta?'],
      scripts: batch.scripts,
      ...(batch.script_part ? { script_part: batch.script_part } : {}),
      scenes: batch.scenes,
      pending: batch.pending,
      ...(Object.keys(batch.controls).length ? { controls: batch.controls } : {}),
      ...(batch.chapter_sheet ? { chapter_sheet: batch.chapter_sheet } : {}),
      glossary: batch.glossary,
      ...(batch.character_context.length ? { character_context: batch.character_context } : {}),
      ...(prevRecap ? { previous_scene_recap: prevRecap } : {}),
      ...(batch.previous_context_from_prev_script && batch.previous_context.length
        ? { previous_context_from_prev_script: true }
        : {}),
      previous_context: batch.previous_context,
      ...(Object.keys(batch.existing).length ? { existing: batch.existing } : {}),
      entries: batch.entries,
    };
    const serialized = flags.compact
      ? JSON.stringify(body) + '\n'
      : flags.pretty
        ? json(body)
        : formatReadableBatch(body);
    await writeFileAtomic(join(dir, name), serialized);
  }
  manifest.batches = names;
  await writeFileAtomic(join(dir, 'manifest.json'), json(manifest));
  return {
    story_library_id: book.paths.id,
    locale,
    label: config.label,
    directory: dir,
    rows: manifest.rows,
    pending_rows: pending,
    batch_count: manifest.batch_count,
    batch_max_rows: maxRows,
    batch_format: manifest.batch_format,
    chapter_sheet_present: manifest.chapter_sheet_present,
    chapter_ledger: manifest.glossary.chapter_ledger,
    repeat_rows_detected: manifest.repeat_rows_detected,
    agent_playbook: config.playbook,
    source_tsv_sha256: manifest.source_tsv_sha256,
  };
}

// ─── Repeat Propagation & Resumable Wave Relay ───────────────────────────────

async function propagateRepeats(eventId, locale, work) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const dir = join(book.paths.translation, locale);
  const responsesDir = join(dir, 'responses');
  const existingResp = await loadExistingResponses(responsesDir);
  const repeatMap = buildRepeatMap(rows, book.entries);
  const byEntryIndex = new Map(book.entries.map((e, i) => [e.entry_id, i]));

  const lookupTranslation = (entryId) => {
    const resp = existingResp.byEntry.get(entryId);
    if (resp && resp.dialog?.trim()) return { name: resp.name ?? '', dialog: resp.dialog };
    const idx = byEntryIndex.get(entryId);
    if (idx !== undefined && (rows[idx][config.dialog] ?? '').trim()) {
      return { name: rows[idx][config.name] ?? '', dialog: rows[idx][config.dialog] ?? '' };
    }
    return null;
  };

  // Load existing repeats.json if present so propagation is additive & idempotent.
  const repeatsPath = join(responsesDir, 'repeats.json');
  let existingRepeats = [];
  try {
    const raw = JSON.parse(await readFile(repeatsPath, 'utf8'));
    if (Array.isArray(raw?.translations)) existingRepeats = raw.translations;
  } catch (error) {
    // Rebuild cleanly if missing or truncated after a mid-write crash/sleep.
    if (error.code !== 'ENOENT' && !(error instanceof SyntaxError)) throw error;
  }
  const repeatsById = new Map(existingRepeats.map((t) => [t.entry_id, t]));

  let added = 0;
  for (const [rowIdx, firstEntryId] of repeatMap.entries()) {
    const entryId = book.entries[rowIdx].entry_id;
    // Never overwrite a row that already has a translation in responses or TSV.
    if (existingResp.byEntry.has(entryId) || (rows[rowIdx][config.dialog] ?? '').trim()) continue;
    const sourceTr = lookupTranslation(firstEntryId);
    if (!sourceTr) continue;
    repeatsById.set(entryId, {
      entry_id: entryId,
      name: sourceTr.name,
      dialog: sourceTr.dialog,
    });
    added++;
  }

  if (repeatsById.size > 0 && added > 0) {
    const payload = {
      event_id: numericEventId(eventId),
      chapter_id: book.paths.id,
      locale,
      provenance: { source: 'exact_repeat_propagation' },
      translations: [...repeatsById.values()],
      term_proposals: [],
    };
    await writeFileAtomic(repeatsPath, json(payload));
  }

  return {
    chapter_id: book.paths.id,
    locale,
    total_repeat_rows: repeatMap.size,
    newly_propagated: added,
    total_propagated: repeatsById.size,
    repeats_path: repeatsById.size ? repeatsPath : null,
  };
}

/**
 * Sync rolling `terms.json` from completed responses, propagate exact repeats,
 * re-export batches with live translated `previous_context` and updated ledger,
 * and return the next wave of up to `waveSize` unfinished batches.
 *
 * Built for 5h-limited subscriptions (Google AI Pro / GPT Plus): each wave is a
 * clean, self-contained chunk of ~6-10 batches with zero lost continuity across
 * session or quota-window resets.
 */
async function nextWave(eventId, locale, work, flags) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const dir = join(book.paths.translation, locale);
  const responsesDir = join(dir, 'responses');
  const existingResp = await loadExistingResponses(responsesDir);

  // Roll accepted proposals from completed responses into terms.json.
  const ledgerUpdate = await updateLedger(dir, existingResp.proposals);
  // Propagate exact repeats from already-translated rows.
  const repeats = await propagateRepeats(eventId, locale, work);
  // Re-export only unfinished batches so the next wave gets fresh translated
  // previous_context + terms.json + scene_recap without rewriting completed files.
  const exported = await exportBatches(eventId, locale, work, { ...flags, onlyPending: true });

  // Re-read responses (including any newly propagated repeats).
  const latestResp = await loadExistingResponses(responsesDir);
  const manifest = JSON.parse(await readFile(join(dir, 'manifest.json'), 'utf8'));
  const indexByEntryId = new Map(book.entries.map((e, i) => [e.entry_id, i]));
  const pendingBatches = [];
  let completedBatches = 0;

  for (const batchFile of manifest.batches) {
    const batchData = JSON.parse(await readFile(join(dir, batchFile), 'utf8'));
    const entryIds = batchData.entries.map((e) => e[0]);
    const stillMissing = entryIds.filter((id) => {
      if (latestResp.byEntry.has(id)) return false;
      const entryIdx = indexByEntryId.get(id);
      if (entryIdx !== undefined && (book.chapter.rows[entryIdx][config.dialog] ?? '').trim()) return false;
      return true;
    });
    if (stillMissing.length === 0) {
      completedBatches++;
    } else {
      pendingBatches.push({
        batch_file: join(dir, batchFile),
        response_file: join(responsesDir, batchFile),
        script: batchData.scripts[0],
        script_part: batchData.script_part ?? [1, 1],
        rows: entryIds.length,
        pending_in_batch: stillMissing.length,
      });
    }
  }

  const waveSize = flags.size > 0 ? flags.size : DEFAULT_WAVE_SIZE;
  const wave = pendingBatches.slice(0, waveSize);
  return {
    chapter_id: book.paths.id,
    locale,
    batch_count: manifest.batch_count,
    completed_batches: completedBatches,
    remaining_batches: pendingBatches.length,
    done: pendingBatches.length === 0,
    ledger_synced: ledgerUpdate,
    repeats_propagated: repeats.newly_propagated,
    chapter_sheet: book.paths.sheet,
    chapter_sheet_present: exported.chapter_sheet_present,
    wave_size: wave.length,
    wave,
  };
}

// ─── Validation (Shared by check & apply) ────────────────────────────────────

const masterNameToken = /\[%\d+\]/g;
const brackets = /[\[\]]/g;
const kana = /[\u3040-\u30FF\u31F0-\u31FF\uFF66-\uFF9D]/;
const han = /[\u3400-\u9FFF\uF900-\uFAFF]/;
// Characters whose simplified and traditional forms differ. They enforce the
// script of the official server a locale belongs to (CN Simplified, TW
// Traditional); using the other server's forms is a localization fit defect.
const twOnlyChars =
  /[們這嗎說時會對為與從國學靈寶術無劍戰龍聖轉還麼啟動變擊強選擇顯現實間關係條約證驗經歷處樣數電車東兒妳臺灣瑪爾亞奧羅達貝賽澤貢剛絲維測試譯語話請謝讓錯誤讀寫聽響開閉問題題機關門長隊軍給統壞載運過遠進遲適邊遞確認識議護費貨賣買資質財貴賓賢賜贈贏購贊麗樂愛願覺張鐘錢鐵銀鋼錄鍵藥藝節簡續織繪終組細紛紅紀級糧腦臉臨舉舊範築簽籌幫帶幣廣廠廢庫應憶態慣慮慶憂憐憑戲擔據擠擺擬擴攜敗敵斷曉暫書極標樹橋權歡殺氣決沒淚淺湯準滅滿漢潔濃濟牆獨獲環產畫異當療發盤眾間禮禍種稱穩窮競筆類紙結絕綠綱網緊線練縮績罷聲職聯聰脅脫艙個來見體萬習親僅傳黨興養獸農淨劉創刪劑劇勸辦務勵勢單衛壓厭縣參雙葉嘆員團園圍圖圓場堅壯備奪奮獎婦媽娛嬰孫寧審寬尋導壽將塵盡層屆屬屢歲島嶺峽帥師帳簾廟龐歸徹懷總懇惡惱懸慘懲慚憤懶執掃揚擾擁攔撥擇擋掙揮損撿換搗擲攪搖攤撐斂齋曠晉構槍楓櫃棧棟欄棲檢樓檻橫櫻歐殘毀畢匯溝滄溫濕滾濫濱灘潛燈爐煉燒熱爺牽猶狹獅獄獵豬獻現瓊暢瘋癢監碼礙礎礦竊竅籠繼羅罰艦蘇藍虛號蟲雖補複襲觀規覽觸訊記講許論設訪評訴詞詩誠詳諸諾課誰調談謀謹貝貞負責貪貧賀賞賠賴賺趙趕躍跡軌輪軟輕較輔輛輩輝輯輸辭辯遷邁違連遺遙鄭鄰醫釋針鎖錦鎮鏡閃閒聞陽陰陣階際陸陳險隨隱難雜離霧靜頁頂項順須顧領頭頻顆額顏風飄飛飯飲飾馬驅駐駕騎騙魚魯鮮鳥鳴鳳鴻鶴鷹黃齊齒齡龜]/;
const cnOnlyChars =
  /[们这吗说时会对为与从国学灵宝术无剑战龙圣转还么启动变击强选择显现实间关系条约证验经历处样数电车东儿湾玛尔亚奥罗达贝赛泽贡刚丝维测试译语话请谢让错误读写听响开闭问题题机关门长队军给统坏载运过远进迟适边递确认识议护费货卖买资质财贵宾贤赐赠赢购赞丽乐爱愿觉张钟钱铁银钢录键药艺节简续织绘终组细纷红纪级粮脑脸临举旧范筑签筹帮带币广厂废库应忆态惯虑庆忧怜凭戏担据挤摆拟扩携败敌断晓暂书极标树桥权欢杀气决没泪浅汤准灭满汉洁浓济墙独获环产画异当疗发盘众间礼祸种称稳穷竞笔类纸结绝绿纲网紧线练缩绩罢声职联聪胁脱舱个来见体万习亲仅传党兴养兽农净刘创删剂剧劝办务励势单卫压厌县参双叶叹员团园围图圆场坚壮备夺奋奖妇妈娱婴孙宁审宽寻导寿将尘尽层届属屡岁岛岭峡帅师帐帘庙庞归彻怀总恳恶恼悬惨惩惭愤懒执扫扬扰拥拦拨择挡挣挥损捡换捣掷搅摇摊撑敛斋旷晋构枪枫柜栈栋栏栖检楼槛横樱欧残毁毕汇沟沧温湿滚滥滨滩潜灯炉炼烧热爷牵犹狭狮狱猎猪献现琼畅疯痒监码碍础矿窃窍笼继罗罚舰苏蓝虚号虫虽补复袭观规览触讯记讲许论设访评诉词诗诚详诸诺课谁调谈谋谨贝贞负责贪贫贺赏赔赖赚赵赶跃迹轨轮软轻较辅辆辈辉辑输辞辩迁迈违连遗遥郑邻医释针锁锦镇镜闪闲闻阳阴阵阶际陆陈险随隐难杂离雾静页顶项顺须顾领头频颗额颜风飘飞饭饮饰马驱驻驾骑骗鱼鲁鲜鸟鸣凤鸿鹤鹰黄齐齿龄龟]/;

function countMatches(value, pattern) {
  return (value.match(pattern) ?? []).length;
}

function masterNameTokens(value) {
  return (value.match(masterNameToken) ?? []).sort();
}

// Visible text with controls stripped to their content: [%1] disappears, while
// both [&male:female] variants (including empty-side [&:female] / [&male:]) stay
// so untranslated variants are detected without leaking raw `:`.
export function visibleControlText(value) {
  return String(value ?? '')
    .replace(masterNameToken, '')
    .replace(GENDER_CONTROL_RE, (token) => {
      const match = GENDER_CONTROL_SHAPE.exec(token);
      if (!match) return token;
      return [match[1], match[2]].filter(Boolean).join(' ');
    })
    .replace(brackets, '');
}

// Plural alternatives for hostile second-person pronouns (`貴様ら` / `てめえら`)
// where natural Chinese pluralizes `你这…` into `你们这些…` / `你们这帮…` / `你们这群…`.
// Accepted ONLY when every occurrence of the source pronoun in the row carries a
// Japanese plural suffix (`ら`/`ラ`/`等`/`たち`/`タチ`/`達`), keeping singular
// enforcement strict.
const PLURAL_PERSON_ALTERNATIVES = {
  'first_person.atashi': {
    cn: ['我们', '咱们'],
    tw: ['我們', '咱們'],
  },
  'first_person.ateshi': {
    cn: ['我们', '咱们'],
    tw: ['我們', '咱們'],
  },
  'second_person.kisama': {
    cn: ['你们这些家伙', '你们这帮家伙', '你们这群家伙', '你们几个家伙'],
    tw: ['你們這些傢伙', '你們這幫傢伙', '你們這群傢伙', '你們幾個傢伙'],
  },
  'second_person.temee': {
    cn: ['你们这些混蛋', '你们这帮混蛋', '你们这群混蛋', '你们几个混蛋'],
    tw: ['你們這些混蛋', '你們這幫混蛋', '你們這群混蛋', '你們幾個混蛋'],
  },
};

function hasOnlyPluralOccurrences(sourceDialog, sourceForm) {
  const pluralSuffix = /^(?:ら|ラ|等|たち|タチ|達)/;
  let pos = sourceDialog.indexOf(sourceForm);
  let found = false;
  while (pos >= 0) {
    found = true;
    if (!pluralSuffix.test(sourceDialog.slice(pos + sourceForm.length))) return false;
    pos = sourceDialog.indexOf(sourceForm, pos + 1);
  }
  return found;
}

function personMappingSatisfied(sourceDialog, targetVisible, mapping, locale) {
  if (targetVisible.includes(mapping.target)) return true;
  const pluralAlts = PLURAL_PERSON_ALTERNATIVES[mapping.policy_id]?.[locale];
  if (pluralAlts && hasOnlyPluralOccurrences(sourceDialog, mapping.source)) {
    return pluralAlts.some((alt) => targetVisible.includes(alt));
  }
  return false;
}

function isRubyDroppedBySheet(span, sheet, locale) {
  if (!sheet || !Array.isArray(sheet.wordplay) || !span?.full) return false;
  const readingTag = `〈${span.reading}〉`;
  for (const item of sheet.wordplay) {
    if (!item || typeof item !== 'object' || typeof item.jp !== 'string') continue;
    const jp = item.jp.trim();
    if (!jp.endsWith(readingTag)) continue;
    if (jp !== span.full && !span.full.endsWith(jp) && !jp.endsWith(span.full)) continue;
    if (item.keep_ruby === false) return true;
    if (typeof item.decision === 'string' && /^(?:drop|omit|none)$/i.test(item.decision.trim())) {
      return true;
    }
    const target = item[locale];
    if (typeof target === 'string' && target.trim() !== '' && !target.includes('〈')) {
      return true;
    }
    return false;
  }
  return false;
}

// Bilibili CN server censorship codes (e.g. 暗匿者042, 狂战士226, 裁定者229)
// and censored historical Servant pseudo-names that must NEVER replace the
// uncensored historical names in term_builder/character_names.tsv.
const CN_CENSORED_CODE_RE =
  /(?:暗匿者|狂战士|狂阶|裁定者|降临者|剑士|剑阶|枪兵|枪阶|弓兵|弓阶|骑兵|骑阶|魔术师|术阶|杀阶|复仇者|秤阶|盾阶)\s*\d{3}/;
const CN_CENSORED_SERVANT_ALIASES = [
  { jp: /呼延灼/, bad: '吾绰', expected: '呼延灼' },
  { jp: /荊軻|荆轲/, bad: '匕见', expected: '荆轲' },
  { jp: /呂布|吕布/, bad: '虎狼', expected: '吕布' },
  { jp: /武則天|武则天|不夜城のアサシン/, bad: '周照', expected: '武则天' },
  { jp: /哪吒/, bad: '莲偶', expected: '哪吒' },
  { jp: /項羽|项羽/, bad: '重瞳', expected: '项羽' },
  { jp: /始皇帝/, bad: '祖政', expected: '始皇帝' },
  { jp: /虞美人/, bad: '雏罂', expected: '虞美人' },
  { jp: /赤兎馬|赤兔馬/, bad: '丹驹', expected: '赤兔马' },
  { jp: /楊貴妃|杨贵妃/, bad: '琰女', expected: '杨贵妃' },
];

function findCnCensoredName(sourceText, targetVisibleAll) {
  const codeHit = CN_CENSORED_CODE_RE.exec(targetVisibleAll);
  if (codeHit) return { bad: codeHit[0], expected: 'uncensored historical name' };
  for (const rule of CN_CENSORED_SERVANT_ALIASES) {
    if (
      rule.jp.test(sourceText) &&
      targetVisibleAll.includes(rule.bad) &&
      !targetVisibleAll.includes(rule.expected)
    ) {
      return { bad: rule.bad, expected: rule.expected };
    }
  }
  return null;
}

function findUngenderedHonorific(targetText, locale, ungenderedNames) {
  if (!ungenderedNames?.size || !targetText) return null;
  if (locale === 'cn' || locale === 'tw') {
    for (const name of ungenderedNames) {
      if (!targetText.includes(name)) continue;
      for (const suffix of ['先生', '小姐', '女士']) {
        if (targetText.includes(name + suffix)) return name + suffix;
      }
    }
  } else if (locale === 'en') {
    for (const name of ungenderedNames) {
      if (!targetText.includes(name)) continue;
      for (const prefix of ['Mr. ', 'Ms. ', 'Mrs. ', 'Miss ']) {
        if (targetText.includes(prefix + name)) return prefix + name;
      }
    }
  }
  return null;
}

export function validateTranslation(row, config, translation, glossaryIndex, sheet = null) {
  const errors = [];
  const warnings = [];
  const stats = { furiganaDropped: 0, semanticRubyDropped: 0 };
  const source = { name: row[JP_NAME], dialog: stripDialogueMarker(row[JP_DIALOG] ?? '') };
  const target = { name: translation.name ?? '', dialog: translation.dialog ?? '' };
  const type = row[TYPE];
  const sourceText = source.name + '\n' + source.dialog;
  const targetText = target.name + '\n' + target.dialog;
  const locale = config.label === 'English'
    ? 'en'
    : config.label === 'Traditional Chinese' ? 'tw' : 'cn';

  for (const field of ['name', 'dialog']) {
    if (target[field] !== target[field].trim()) errors.push(field + '-has-edge-whitespace');
    if (/[\r\n]/.test(target[field]) && field === 'name') errors.push('name-has-line-break');
  }
  if (!target.dialog.trim()) errors.push('empty-dialog');
  if (type === 'choice' && target.name.trim()) errors.push('choice-has-name');
  if (!!source.name.trim() !== !!target.name.trim()) {
    errors.push(source.name.trim() ? 'missing-translated-name' : 'name-added-for-unnamed-row');
  }

  // [%1] Master-name placeholders must survive byte-identical.
  if (JSON.stringify(masterNameTokens(sourceText)) !== JSON.stringify(masterNameTokens(targetText))) {
    errors.push('master-name-placeholder-changed');
  }

  // [&male:female] gender controls (including valid Atlas empty-side forms such
  // as `[&:よ]`, `[&:さん]`, `[&だ:]`; `[&:]` with both sides empty is rejected).
  const sourceGender = genderControlTokens(sourceText);
  const targetGender = genderControlTokens(targetText);
  if (sourceGender.length !== targetGender.length) errors.push('gender-controls-changed');
  for (const token of targetGender) {
    if (!isValidGenderControl(token)) {
      errors.push('gender-control-malformed');
      break;
    }
  }

  const kanaTarget = visibleControlText(target.name) + '\n' + visibleControlText(target.dialog);
  if (kana.test(kanaTarget)) errors.push('untranslated-kana-remains');

  for (const field of ['name', 'dialog']) {
    const open = countMatches(target[field], /〈/g);
    const close = countMatches(target[field], /〉/g);
    if (open !== close) errors.push(field + '-unbalanced-ruby');
    const sourceOpen = countMatches(source[field], /〈/g);
    if (open > sourceOpen) warnings.push(field + '-invented-ruby');
    if (open < sourceOpen) {
      const { ordinary, semantic } = classifyRubySpans(source[field]);
      const requiredSemantic = semantic.filter((span) => !isRubyDroppedBySheet(span, sheet, locale));
      if (requiredSemantic.length > 0 && open < requiredSemantic.length) {
        stats.semanticRubyDropped += requiredSemantic.length - Math.min(open, requiredSemantic.length);
        warnings.push(field + '-semantic-ruby-dropped');
      } else {
        // Pure furigana drop (or chapter-sheet-approved ruby drop) is expected per policy.
        stats.furiganaDropped += Math.max(1, ordinary.length + (semantic.length - requiredSemantic.length));
      }
    }
    if (open > 0) {
      const rubyIssues = findRomajiRubyProblems(source[field], target[field], locale);
      for (const span of rubyIssues.romaji) {
        errors.push(`${field}-romaji-in-ruby: ${span}`);
      }
      for (const span of rubyIssues.redundant) {
        warnings.push(`${field}-self-redundant-ruby: ${span}`);
      }
    }
    const markOpen = countMatches(target[field], /⟦/g);
    const markClose = countMatches(target[field], /⟧/g);
    if (markOpen !== markClose) errors.push(field + '-unbalanced-emphasis');
    const sourceMark = countMatches(source[field], /⟦/g);
    if (markOpen !== sourceMark) warnings.push(field + '-emphasis-changed');
  }

  if (target.dialog === source.dialog && kana.test(source.dialog)) errors.push('dialog-not-translated');
  const targetVisible = visibleControlText(target.dialog);
  const targetVisibleAll = visibleControlText(target.name) + '\n' + visibleControlText(target.dialog);
  const punctuation = punctuationProblems(locale, sourceText, targetVisibleAll);
  errors.push(...punctuation.errors);
  warnings.push(...punctuation.warnings);

  if (locale === 'en') {
    if (han.test(targetVisible)) warnings.push('han-remains-in-english');
  } else if (!han.test(targetVisible) && han.test(source.dialog)) {
    warnings.push('no-han-in-chinese');
  }

  // Official-server fit: check script AND genuine cross-server divergent names
  // (from traditional_glossary_overrides.tsv only — zero false positives on
  // names identical in CN and TW, while catching S2T mainland leaks like 阿爾托莉雅).
  if (locale === 'tw') {
    if (cnOnlyChars.test(targetVisibleAll)) errors.push('simplified-chars-in-tw');
    for (const [badForm, info] of glossaryIndex?.crossServer?.cnOnlyFormsInTw ?? []) {
      if (targetVisibleAll.includes(badForm)) {
        warnings.push(`cn-name-form-in-tw: ${badForm} (expected ${info.expected})`);
        break;
      }
    }
  } else if (locale === 'cn') {
    if (twOnlyChars.test(targetVisibleAll)) errors.push('traditional-chars-in-cn');
    const censored = findCnCensoredName(sourceText, targetVisibleAll);
    if (censored) {
      errors.push(`cn-censored-name: ${censored.bad} (use uncensored ${censored.expected})`);
    }
    for (const [badForm, info] of glossaryIndex?.crossServer?.twOnlyFormsInCn ?? []) {
      if (targetVisibleAll.includes(badForm)) {
        warnings.push(`tw-name-form-in-cn: ${badForm} (expected ${info.expected})`);
        break;
      }
    }
  }

  // First/second-person fixed mapping compliance (CN/TW).
  if (locale === 'cn' || locale === 'tw') {
    for (const mapping of personMappingsFor(source.dialog, locale)) {
      if (!personMappingSatisfied(source.dialog, targetVisible, mapping, locale)) {
        warnings.push(`person-mapping-missed: ${mapping.source} -> ${mapping.target}`);
      }
    }
  }

  // Ungendered / 性別不明 character must not receive gendered honorifics (先生/小姐/Mr./Ms.).
  const ungenderedSet = new Set(glossaryIndex?.ungenderedTargets?.[locale] ?? []);
  for (const ch of sheet?.characters ?? []) {
    if (ch?.no_gendered_honorific && ch[locale]) ungenderedSet.add(ch[locale]);
  }
  const badHonorific = findUngenderedHonorific(targetVisibleAll, locale, ungenderedSet);
  if (badHonorific) warnings.push('ungendered-honorific: ' + badHonorific);

  // Chapter-sheet locked speaker-name verification & advisory term/gender-control check.
  if (sheet) {
    const sheetMismatches = validateRowAgainstSheet(sheet, source.name, target.name, locale);
    if (sheetMismatches.length) {
      if (sheet.status === 'locked') errors.push(...sheetMismatches);
      else warnings.push(...sheetMismatches);
    }
    const advisory = validateSheetAdvisory(sheet, sourceText, targetText, locale);
    if (advisory.length) warnings.push(...advisory);
  }

  if (target.name === source.name && kana.test(source.name)) errors.push('name-not-translated');
  if (target.dialog.length > source.dialog.length * 3 + 40) warnings.push('dialog-suspiciously-long');
  return { errors, warnings, stats };
}

async function readResponses(input) {
  const info = await stat(input);
  const files = info.isDirectory()
    ? (await readdir(input))
      .filter((name) => name.endsWith('.json'))
      .sort((a, b) => (a === 'repeats.json') - (b === 'repeats.json') || a.localeCompare(b))
      .map((name) => join(input, name))
    : [input];
  const translations = [];
  const proposals = [];
  const corruptFiles = [];
  for (const file of files) {
    let payload;
    try {
      payload = JSON.parse(await readFile(file, 'utf8'));
    } catch (error) {
      corruptFiles.push({ file: batchLabel(file), error: error.message });
      continue;
    }
    const isAutoRepeat =
      batchLabel(file) === 'repeats.json' ||
      payload?.provenance?.source === 'exact_repeat_propagation';
    const items = Array.isArray(payload)
      ? payload
      : payload?.translations ?? payload?.entries ?? [payload];
    if (!Array.isArray(items)) {
      corruptFiles.push({ file: batchLabel(file), error: 'Response file has no translations array' });
      continue;
    }
    let badItem = false;
    for (const item of items) {
      if (!item || typeof item !== 'object' || typeof item.entry_id !== 'string') {
        corruptFiles.push({ file: batchLabel(file), error: 'Response item without entry_id' });
        badItem = true;
        break;
      }
      translations.push({
        ...item,
        response_file: file,
        locale: payload.locale,
        is_auto_repeat: isAutoRepeat,
      });
    }
    if (badItem) continue;
    if (payload.term_proposals !== undefined) {
      if (!Array.isArray(payload.term_proposals)) {
        corruptFiles.push({ file: batchLabel(file), error: 'term_proposals must be an array' });
        continue;
      }
      for (const proposal of payload.term_proposals) {
        if (!proposal || typeof proposal !== 'object' ||
          typeof proposal.source !== 'string' || !proposal.source.trim() ||
          typeof proposal.target !== 'string' || !proposal.target.trim()) {
          corruptFiles.push({ file: batchLabel(file), error: 'term_proposals entries need nonempty "source" and "target" strings' });
          break;
        }
        proposals.push({ ...proposal, response_file: file });
      }
    }
  }
  return { translations, proposals, corruptFiles };
}

function batchLabel(file) {
  return typeof file === 'string' ? file.split(/[\\/]/).pop() : 'unknown';
}

// Shared validation used by both `check` (read-only) and `apply` (writes TSV).
async function collectResponses(book, config, input, locale) {
  const rows = book.chapter.rows;
  const sheet = await loadChapterSheet(book.paths.sheet);
  const glossary = await loadGlossary(join(book.paths.translation, locale, 'terms.json'), sheet);
  const byEntry = new Map(book.entries.map((entry, index) => [entry.entry_id, { entry, index }]));
  const { translations: responses, proposals, corruptFiles } = await readResponses(input);
  const errors = [];
  const warnings = [];
  for (const corrupt of corruptFiles) {
    errors.push({
      entry_id: null,
      problems: [`corrupt-response-json: ${corrupt.error}`],
      batch: corrupt.file,
    });
  }
  const chosen = new Map();
  const seenExplicit = new Set();
  let furiganaDropped = 0;
  let semanticRubyDropped = 0;

  for (const translation of responses) {
    const batch = batchLabel(translation.response_file);
    // An explicit batch/official response always supersedes auto-propagated
    // repeats.json (even if the explicit entry failed validation, never let
    // repeats.json silently mask it or raise a spurious duplicate-entry-id).
    if (translation.is_auto_repeat && seenExplicit.has(translation.entry_id)) {
      continue;
    }
    if (!translation.is_auto_repeat) {
      seenExplicit.add(translation.entry_id);
    }
    if (translation.locale && translation.locale !== locale) {
      errors.push({ entry_id: translation.entry_id, problems: ['response-locale-mismatch'], batch });
      continue;
    }
    const known = byEntry.get(translation.entry_id);
    if (!known) {
      errors.push({ entry_id: translation.entry_id, problems: ['unknown-entry-id'], batch });
      continue;
    }
    if (chosen.has(translation.entry_id)) {
      errors.push({ entry_id: translation.entry_id, problems: ['duplicate-entry-id'], batch });
      continue;
    }
    const result = validateTranslation(rows[known.index], config, translation, glossary.index, sheet);
    furiganaDropped += result.stats.furiganaDropped;
    semanticRubyDropped += result.stats.semanticRubyDropped;
    if (result.errors.length) {
      errors.push({ entry_id: translation.entry_id, problems: result.errors, batch });
      continue;
    }
    if (result.warnings.length) {
      warnings.push({ entry_id: translation.entry_id, problems: result.warnings, batch });
    }
    chosen.set(translation.entry_id, { translation, index: known.index });
  }
  const required = rows
    .map((row, index) => ({ row, index }))
    .filter(({ row }) => !row[config.dialog].trim() ||
      (!!row[JP_NAME].trim() && !row[config.name].trim()))
    .map(({ index }) => book.entries[index].entry_id);
  const missing = required.filter((entryId) => !chosen.has(entryId));
  return { chosen, errors, warnings, missing, proposals, responses, corruptFiles, furiganaDropped, semanticRubyDropped };
}

// Check a response set without touching the TSV: per-entry validation, coverage,
// cross-batch term/speaker/duplicate-JP consistency, and source anomalies.
async function checkResponses(eventId, locale, input, work) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const collected = await collectResponses(book, config, input, locale);
  const errors = [...collected.errors];
  const warnings = [...collected.warnings];

  const termTargets = new Map();
  for (const proposal of collected.proposals) {
    const source = proposal.source.trim();
    if (!termTargets.has(source)) termTargets.set(source, new Set());
    termTargets.get(source).add(proposal.target.trim());
  }
  const termConflicts = [...termTargets.entries()].filter(([, targets]) => targets.size > 1)
    .map(([source, targets]) => ({ source, targets: [...targets] }));
  for (const conflict of termConflicts) {
    errors.push({
      entry_id: null,
      problems: ['term-target-conflict: ' + conflict.source],
      batch: null,
      targets: conflict.targets,
    });
  }

  const nameTargets = new Map();
  for (const { translation, index } of collected.chosen.values()) {
    const jpName = rows[index][JP_NAME].trim();
    if (!jpName) continue;
    if (!nameTargets.has(jpName)) nameTargets.set(jpName, new Set());
    nameTargets.get(jpName).add((translation.name ?? '').trim());
  }
  const speakerNameConflicts = [...nameTargets.entries()].filter(([, targets]) => targets.size > 1)
    .map(([jpName, targets]) => ({ jp_name: jpName, targets: [...targets] }));
  for (const conflict of speakerNameConflicts) {
    errors.push({
      entry_id: null,
      problems: ['speaker-name-conflict: ' + conflict.jp_name],
      batch: null,
      targets: conflict.targets,
    });
  }

  // Cross-batch exact duplicate JP consistency check (>= 8 chars, same speaker & type).
  const byExactJp = new Map();
  for (const [entryId, { translation, index }] of collected.chosen.entries()) {
    const jpName = rows[index][JP_NAME].trim();
    const jpDialog = stripDialogueMarker(rows[index][JP_DIALOG] ?? '');
    if (jpDialog.length < MIN_REPEAT_DIALOG_LEN) continue;
    const key = `${rows[index][TYPE]}\u0000${jpName}\u0000${jpDialog}`;
    if (!byExactJp.has(key)) byExactJp.set(key, []);
    byExactJp.get(key).push({ entry_id: entryId, dialog: (translation.dialog ?? '').trim() });
  }
  const duplicateJpDrifts = [];
  for (const items of byExactJp.values()) {
    if (items.length < 2) continue;
    const distinct = new Set(items.map((x) => x.dialog));
    if (distinct.size > 1) {
      duplicateJpDrifts.push({
        entry_ids: items.map((x) => x.entry_id),
        variants: distinct.size,
      });
    }
  }
  for (const drift of duplicateJpDrifts.slice(0, 20)) {
    warnings.push({
      entry_id: drift.entry_ids[0],
      problems: [`duplicate-jp-drift (${drift.variants} variants across ${drift.entry_ids.length} rows)`],
      batch: null,
    });
  }

  let sourceAnomalies = 0;
  for (const [entryId, { index }] of collected.chosen) {
    const row = rows[index];
    if (/[\uE000-\uF8FF]/.test(row[JP_NAME] + row[JP_DIALOG])) {
      sourceAnomalies++;
      warnings.push({ entry_id: entryId, problems: ['source-private-use-glyph'], batch: null });
    }
  }

  const batches = new Map();
  const bucket = (batch) => {
    const key = batchLabel(batch);
    if (!batches.has(key)) batches.set(key, { batch: key, entries: 0, errors: 0, warnings: 0 });
    return batches.get(key);
  };
  for (const item of errors) bucket(item.batch).errors++;
  for (const item of warnings) bucket(item.batch).warnings++;
  for (const { translation } of collected.chosen.values()) bucket(translation.response_file).entries++;

  return {
    check: true,
    ok: errors.length === 0,
    locale,
    event_id: numericEventId(eventId),
    chapter_id: book.paths.id,
    entries: collected.chosen.size,
    missing_from_required: collected.missing.length,
    error_count: errors.length,
    warning_count: warnings.length,
    ...(collected.corruptFiles.length ? { corrupt_files: collected.corruptFiles } : {}),
    furigana_dropped_count: collected.furiganaDropped,
    semantic_ruby_dropped_count: collected.semanticRubyDropped,
    duplicate_jp_drift_count: duplicateJpDrifts.length,
    term_conflicts: termConflicts,
    speaker_name_conflicts: speakerNameConflicts,
    source_anomalies: sourceAnomalies,
    batches: [...batches.values()].sort((a, b) => a.batch.localeCompare(b.batch)),
    errors: errors.slice(0, 50),
    warnings: warnings.slice(0, 50),
  };
}

// ─── Official Atlas Pre-Fill (Option A) ──────────────────────────────────────

async function runOfficialPrefill(eventId, localeArg, work, flags) {
  const book = await readChapter(work, eventId);
  const sheet = await loadChapterSheet(book.paths.sheet);
  const locales = localeArg === 'all' ? ['cn', 'tw', 'en'] : [localeArg];
  const results = {};
  for (const locale of locales) {
    const config = LOCALES[locale];
    const glossary = await loadGlossary(join(book.paths.translation, locale, 'terms.json'), sheet);
    results[locale] = await prefillOfficialLocale({
      chapterId: book.paths.id,
      eventId: numericEventId(eventId),
      locale,
      rows: book.chapter.rows,
      entries: book.entries,
      inventory: book.inventory,
      workDir: work,
      validateRow: (row, item) => validateTranslation(row, config, item, glossary.index, sheet),
      refresh: flags.refresh,
      dryRun: flags.dryRun,
      hybrid: flags.hybrid,
    });
  }
  const officialReady = Object.entries(results).filter(([, r]) => r.ok).map(([l]) => l);
  const officialWithFixups = Object.entries(results).filter(([, r]) => r.usable_with_fixups).map(([l]) => l);
  const officialHybrid = Object.entries(results).filter(([, r]) => r.hybrid_applied).map(([l]) => l);
  const needsAi = Object.entries(results).filter(([, r]) => !r.ok && !r.usable_with_fixups).map(([l]) => l);
  return {
    chapter_id: book.paths.id,
    dry_run: flags.dryRun,
    hybrid: flags.hybrid,
    official_ready: officialReady,
    official_with_fixups: officialWithFixups,
    ...(officialHybrid.length ? { official_hybrid: officialHybrid } : {}),
    needs_ai_translation: needsAi,
    locales: results,
  };
}

// ─── Stage-3 High-Risk QA Extract & Patch Apply ──────────────────────────────

export async function qaExtract(eventId, locale, work, flags = {}) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const dir = join(book.paths.translation, locale);
  const responsesDir = join(dir, 'responses');
  const sheet = await loadChapterSheet(book.paths.sheet);
  const charCtx = await loadCharacterContexts();
  const collected = await collectResponses(book, config, responsesDir, locale);

  const warningsById = new Map();
  for (const w of collected.warnings) {
    warningsById.set(w.entry_id, w.problems);
  }

  // Collect locked/annotated wordplay rows from chapter-sheet.json (by entry_id
  // and/or JP key phrases, including slash-separated alternatives like "A / B").
  const wordplayEntryIds = new Set();
  const wordplayJpNeedles = [];
  for (const item of sheet?.wordplay ?? []) {
    if (!item || typeof item !== 'object') continue;
    if (typeof item.entry_id === 'string' && item.entry_id.trim()) {
      wordplayEntryIds.add(item.entry_id.trim());
    }
    if (Array.isArray(item.entry_ids)) {
      for (const id of item.entry_ids) {
        if (typeof id === 'string' && id.trim()) wordplayEntryIds.add(id.trim());
      }
    }
    if (typeof item.jp === 'string' && item.jp.trim()) {
      const parts = item.jp.split(/\s*\/\s*/).map((s) => s.trim()).filter(Boolean);
      for (const part of parts) {
        if (part.length >= 2 || parts.length === 1) wordplayJpNeedles.push(part);
      }
    }
  }

  // Identify duplicate JP drifts.
  const byExactJp = new Map();
  for (const [entryId, { translation, index }] of collected.chosen.entries()) {
    const jpDialog = stripDialogueMarker(rows[index][JP_DIALOG] ?? '');
    if (jpDialog.length < MIN_REPEAT_DIALOG_LEN) continue;
    const key = `${rows[index][TYPE]}\u0000${rows[index][JP_NAME].trim()}\u0000${jpDialog}`;
    if (!byExactJp.has(key)) byExactJp.set(key, []);
    byExactJp.get(key).push({ entryId, dialog: (translation.dialog ?? '').trim() });
  }
  const driftEntryIds = new Set();
  for (const items of byExactJp.values()) {
    if (items.length >= 2 && new Set(items.map((x) => x.dialog)).size > 1) {
      for (const item of items) driftEntryIds.add(item.entryId);
    }
  }

  // Detect per-speaker singular 你/妳 vs 您 register mixing in CN/TW (ignoring
  // plural 你们/你們, which legitimately coexists with polite singular 您).
  const pronounMixEntryIds = new Set();
  if (locale === 'cn' || locale === 'tw') {
    const bySpeakerPronoun = new Map();
    for (const [entryId, { translation, index }] of collected.chosen.entries()) {
      const jpName = (rows[index][JP_NAME] ?? '').trim();
      if (!jpName || rows[index][TYPE] === 'choice') continue;
      const dlg = translation.dialog ?? '';
      const hasSingularNi = /(?:你|妳)(?![们們])/.test(dlg);
      const hasNin = dlg.includes('您');
      if (!hasSingularNi && !hasNin) continue;
      if (!bySpeakerPronoun.has(jpName)) bySpeakerPronoun.set(jpName, { ni: [], nin: [] });
      const bucket = bySpeakerPronoun.get(jpName);
      if (hasSingularNi) bucket.ni.push(entryId);
      if (hasNin) bucket.nin.push(entryId);
    }
    for (const { ni, nin } of bySpeakerPronoun.values()) {
      if (ni.length > 0 && nin.length > 0) {
        const minority = nin.length <= ni.length ? nin : ni;
        for (const id of minority.slice(0, 12)) pronounMixEntryIds.add(id);
      }
    }
  }

  const spotRate = flags.spotRate > 0 ? flags.spotRate : 0.03;
  const spotStride = Math.max(10, Math.round(1 / spotRate));
  const newOnly = Boolean(flags.newOnly);
  const candidates = [];
  const reasonCounts = {};
  let skippedApplied = 0;
  const addReason = (reasons, tag) => {
    reasons.push(tag);
    reasonCounts[tag] = (reasonCounts[tag] ?? 0) + 1;
  };

  for (const [entryId, { translation, index }] of collected.chosen.entries()) {
    const row = rows[index];
    const targetName = translation.name ?? '';
    const targetDialog = translation.dialog ?? '';
    if (newOnly && (row[config.dialog] ?? '').trim() === targetDialog.trim() &&
        (row[config.name] ?? '').trim() === targetName.trim() &&
        (row[config.dialog] ?? '').trim() !== '') {
      skippedApplied++;
      continue;
    }
    const jpName = row[JP_NAME] ?? '';
    const jpDialog = stripDialogueMarker(row[JP_DIALOG] ?? '');
    const sourceText = jpName + '\n' + jpDialog;
    const targetText = targetName + '\n' + targetDialog;
    const reasons = [];

    if (warningsById.has(entryId)) addReason(reasons, 'validator_warning:' + warningsById.get(entryId).join(','));
    if (driftEntryIds.has(entryId)) addReason(reasons, 'duplicate_jp_drift');
    if (pronounMixEntryIds.has(entryId)) addReason(reasons, 'pronoun_register_mix');
    if (genderControlTokens(sourceText).length) addReason(reasons, 'gender_control');
    const { semantic } = classifyRubySpans(sourceText);
    const activeSemantic = semantic.filter((s) => !isRubyDroppedBySheet(s, sheet, locale));
    if (activeSemantic.length) addReason(reasons, 'semantic_ruby');
    if (wordplayEntryIds.has(entryId) || wordplayJpNeedles.some((needle) => jpDialog.includes(needle))) {
      addReason(reasons, 'sheet_wordplay');
    }
    const size = dialogueSizeOf(row[JP_DIALOG] ?? '');
    if (size !== 'normal') addReason(reasons, 'tone_size:' + size);
    if (/[—―]{4,}/.test(targetDialog)) addReason(reasons, 'long_em_dash');
    if (personMappingsFor(jpDialog, locale).length) addReason(reasons, 'person_mapping');
    if (jpName && characterContextsForSpeakers(charCtx, [jpName]).length) {
      addReason(reasons, 'character_context');
    }
    if (locale === 'tw') {
      const hit = TW_MAINLAND_LEXICON_WATCH.find((word) => targetText.includes(word));
      if (hit) addReason(reasons, 'tw_mainland_watchlist:' + hit);
    }
    if (locale === 'en' && /[A-Za-z]-(?:san|kun|chan|sama|dono)\b/.test(targetText)) {
      addReason(reasons, 'en_jp_honorific');
    }
    if (!reasons.length && index % spotStride === 0) {
      addReason(reasons, 'spot_check');
    }
    if (!reasons.length) continue;

    const prevIdx = index > 0 && book.entries[index - 1].script_id === book.entries[index].script_id
      ? index - 1 : -1;
    const nextIdx = index + 1 < rows.length && book.entries[index + 1].script_id === book.entries[index].script_id
      ? index + 1 : -1;

    candidates.push({
      entry_id: entryId,
      batch: batchLabel(translation.response_file),
      type: row[TYPE],
      reasons,
      jp_name: jpName,
      jp_dialog: jpDialog,
      current_name: targetName,
      current_dialog: targetDialog,
      ...(prevIdx >= 0 ? { prev_jp: [rows[prevIdx][JP_NAME], stripDialogueMarker(rows[prevIdx][JP_DIALOG])] } : {}),
      ...(nextIdx >= 0 ? { next_jp: [rows[nextIdx][JP_NAME], stripDialogueMarker(rows[nextIdx][JP_DIALOG])] } : {}),
    });
  }

  const outPath = join(dir, 'qa-candidates.json');
  const reviewedTotal = collected.chosen.size - skippedApplied;
  const payload = {
    chapter_id: book.paths.id,
    locale,
    new_only: newOnly,
    total_rows: reviewedTotal,
    skipped_already_applied: skippedApplied,
    candidate_count: candidates.length,
    candidate_ratio: reviewedTotal ? +(candidates.length / reviewedTotal).toFixed(4) : 0,
    reason_counts: reasonCounts,
    instructions: 'Review each candidate for FGO voice, honorifics, semantic ruby, [&male:female], and locale fit. Write ONLY changed rows to qa-patch.json as {"locale":"' + locale + '","fixes":[{"entry_id":"...","name":"...","dialog":"...","reason":"..."}]}.',
    candidates,
  };
  await writeFileAtomic(outPath, json(payload));
  return {
    chapter_id: book.paths.id,
    locale,
    new_only: newOnly,
    total_rows: payload.total_rows,
    skipped_already_applied: skippedApplied,
    candidate_count: payload.candidate_count,
    candidate_ratio: payload.candidate_ratio,
    reason_counts: reasonCounts,
    qa_candidates_path: outPath,
  };
}

/**
 * Export 100% full-scene side-by-side JP + draft review packets for Pass-2
 * independent editor subagents. Preserves scene reading order and embeds the
 * relevant `chapter_sheet` slice plus any deterministic QA risk flags per row.
 */
async function fileSha256OrNull(filePath) {
  try {
    return sha256(await readFile(filePath, 'utf8'));
  } catch (error) {
    if (error.code === 'ENOENT') return null;
    throw error;
  }
}

function isUnversionedModelLabel(model) {
  const trimmed = String(model ?? '').trim();
  if (!trimmed) return false;
  if (/^(?:official|atlas)\b/i.test(trimmed)) return false;
  return !/\d/.test(trimmed);
}

/**
 * Full-scene Pass-2 review export for independent editor subagents.
 * Preserves scene reading order and embeds the relevant `chapter_sheet` slice
 * plus any deterministic QA risk flags per row.
 */
export async function reviewExport(eventId, locale, work, flags = {}) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const dir = join(book.paths.translation, locale);
  const responsesDir = join(dir, 'responses');
  const reviewDir = join(dir, 'review');
  const sheet = await loadChapterSheet(book.paths.sheet);
  const sheetSha256 = await fileSha256OrNull(book.paths.sheet);
  const existingResp = await loadExistingResponses(responsesDir);
  const qaSummary = await qaExtract(eventId, locale, work, { ...flags, spotRate: 0.0001 });
  const qaDoc = JSON.parse(await readFile(qaSummary.qa_candidates_path, 'utf8'));
  const flagsByEntryId = new Map();
  for (const cand of qaDoc.candidates ?? []) {
    const realFlags = (cand.reasons ?? []).filter((r) => r !== 'spot_check');
    if (realFlags.length) flagsByEntryId.set(cand.entry_id, realFlags);
  }

  const resolvedPair = (idx) => {
    const entryId = book.entries[idx].entry_id;
    const resp = existingResp.byEntry.get(entryId);
    if (resp && resp.dialog?.trim()) {
      return { name: (resp.name ?? '').trim(), dialog: resp.dialog.trim() };
    }
    const row = rows[idx];
    if ((row[config.dialog] ?? '').trim()) {
      return { name: (row[config.name] ?? '').trim(), dialog: (row[config.dialog] ?? '').trim() };
    }
    return null;
  };

  const isAlreadyApplied = (idx, pair) => {
    if (!pair) return false;
    const row = rows[idx];
    const tsvDialog = (row[config.dialog] ?? '').trim();
    const tsvName = (row[config.name] ?? '').trim();
    return Boolean(tsvDialog) && tsvDialog === pair.dialog && tsvName === pair.name;
  };

  const maxRows = flags.maxRows > 0 ? flags.maxRows : DEFAULT_MAX_BATCH_SIZE;
  const newOnly = Boolean(flags.newOnly);
  const ranges = scriptBatchRanges(book.entries, maxRows);
  await mkdir(reviewDir, { recursive: true });

  const packets = [];
  let totalExportedRows = 0;
  let totalFlaggedRows = 0;
  let skippedPackets = 0;

  for (let idx = 0; idx < ranges.length; idx++) {
    const { start, end, script, part, parts } = ranges[idx];
    const packetRows = [];
    const speakers = new Set();
    const textParts = [];
    let hasUnapplied = false;
    let flaggedInPacket = 0;

    for (let i = start; i < end; i++) {
      const row = rows[i];
      const entry = book.entries[i];
      const jpName = row[JP_NAME] ?? '';
      const jpDialog = stripDialogueMarker(row[JP_DIALOG] ?? '');
      const pair = resolvedPair(i);
      if (!pair) continue;
      if (!isAlreadyApplied(i, pair)) hasUnapplied = true;
      if (jpName.trim()) speakers.add(jpName.trim());
      textParts.push(jpName, jpDialog);
      const rowFlags = flagsByEntryId.get(entry.entry_id);
      if (rowFlags?.length) flaggedInPacket++;
      const tuple = [entry.entry_id, row[TYPE], jpName, jpDialog, pair.name, pair.dialog];
      if (rowFlags?.length) tuple.push(rowFlags);
      packetRows.push(tuple);
    }

    if (!packetRows.length) continue;
    if (newOnly && !hasUnapplied) {
      skippedPackets++;
      continue;
    }

    const prevStart = Math.max(0, start - PREV_SCRIPT_TAIL_ROWS);
    const prevContext = [];
    for (let i = prevStart; i < start; i++) {
      const pair = resolvedPair(i);
      if (!pair) continue;
      prevContext.push([
        book.entries[i].entry_id,
        rows[i][JP_NAME] ?? '',
        stripDialogueMarker(rows[i][JP_DIALOG] ?? ''),
        pair.name,
        pair.dialog,
      ]);
    }

    const sheetSlice = sheetSliceForBatch(sheet, {
      speakers,
      text: textParts.join('\n'),
      scriptId: script,
      locale,
    });
    const packetNum = packets.length + 1;
    const fileName = 'review-' + String(packetNum).padStart(3, '0') + '.json';
    const filePath = join(reviewDir, fileName);
    const body = {
      chapter_id: book.paths.id,
      locale,
      packet: packetNum,
      scripts: [script],
      ...(parts > 1 ? { script_part: [part, parts] } : {}),
      format: 'review-v1',
      fields: ['entry_id', 'type', 'jp_name', 'jp_dialog', 'draft_name', 'draft_dialog', 'flags?'],
      instructions: 'Surgical Pass-2 scene editor: read the full scene against JP and chapter_sheet. Fix ONLY concrete defects (omitted-subject/referent/direction error, terminology/voice/register drift, unnatural translationese, locale leak, broken markup). Never rewrite already accurate, natural lines. Emit ONLY changed rows to qa-patch.json as {"locale":"' + locale + '","fixes":[{"entry_id":"...","name":"...","dialog":"...","reason":"..."}]}.',
      ...(sheetSlice ? { chapter_sheet: sheetSlice } : {}),
      ...(prevContext.length ? { previous_context: prevContext } : {}),
      entries: packetRows,
    };
    await writeFileAtomic(filePath, formatReadableBatch(body));
    packets.push({
      review_file: filePath,
      script,
      script_part: [part, parts],
      rows: packetRows.length,
      flagged_rows: flaggedInPacket,
    });
    totalExportedRows += packetRows.length;
    totalFlaggedRows += flaggedInPacket;
  }

  const reviewMetaPath = join(reviewDir, 'review-meta.json');
  const reviewMeta = {
    schema_version: 1,
    chapter_id: book.paths.id,
    locale,
    exported_at_utc: new Date().toISOString(),
    sheet_sha256: sheetSha256,
    packet_count: packets.length,
    new_only: newOnly,
  };
  const metaTmp = reviewMetaPath + '.tmp-' + process.pid;
  await writeFile(metaTmp, json(reviewMeta), 'utf8');
  await rename(metaTmp, reviewMetaPath);

  return {
    chapter_id: book.paths.id,
    locale,
    new_only: newOnly,
    review_dir: reviewDir,
    review_meta_path: reviewMetaPath,
    sheet_sha256: sheetSha256,
    packet_count: packets.length,
    skipped_already_applied_packets: skippedPackets,
    total_rows: totalExportedRows,
    flagged_rows: totalFlaggedRows,
    packets,
  };
}

async function qaMerge(eventId, locale, work, flags = {}) {
  const book = await readChapter(work, eventId);
  const reviewDir = join(book.paths.translation, locale, 'review');
  const entries = (await readdir(reviewDir))
    .filter((name) => /^qa-patch-.+\.json$/i.test(name) && name !== 'qa-patch-merged.json')
    .sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));

  const mergedById = new Map();
  const corruptFiles = [];
  let rawCount = 0;
  let duplicateCount = 0;
  for (const name of entries) {
    const filePath = join(reviewDir, name);
    let doc;
    try {
      doc = JSON.parse(await readFile(filePath, 'utf8'));
    } catch (error) {
      corruptFiles.push({ file: name, error: error.message });
      continue;
    }
    if (doc.locale && doc.locale !== locale) {
      throw new Error(`QA patch ${name} locale ${doc.locale} != ${locale}`);
    }
    const fixes = doc.fixes ?? doc.translations ?? [];
    if (!Array.isArray(fixes)) {
      corruptFiles.push({ file: name, error: 'missing "fixes" or "translations" array' });
      continue;
    }
    for (const fix of fixes) {
      if (!fix?.entry_id || typeof fix.dialog !== 'string') {
        corruptFiles.push({ file: name, error: 'fix missing "entry_id" or "dialog"' });
        break;
      }
      rawCount++;
      if (mergedById.has(fix.entry_id)) duplicateCount++;
      mergedById.set(fix.entry_id, fix);
    }
  }
  if (corruptFiles.length) {
    return {
      ok: false,
      chapter_id: book.paths.id,
      locale,
      corrupt_files: corruptFiles,
      message: 'One or more QA patch files are corrupt or incomplete; re-run those review waves before qa-merge.',
    };
  }

  const outPath = flags.out ? resolve(flags.out) : join(reviewDir, 'qa-patch-merged.json');
  const payload = {
    schema_version: 1,
    chapter_id: book.paths.id,
    locale,
    merged_at_utc: new Date().toISOString(),
    wave_files: entries,
    fixes: [...mergedById.values()],
  };
  await mkdir(dirname(outPath), { recursive: true });
  const tmp = outPath + '.tmp-' + process.pid;
  await writeFile(tmp, json(payload), 'utf8');
  await rename(tmp, outPath);

  return {
    ok: true,
    chapter_id: book.paths.id,
    locale,
    wave_files: entries.length,
    raw_fixes: rawCount,
    total_fixes: mergedById.size,
    deduplicated_count: duplicateCount,
    merged_path: outPath,
  };
}

async function waveStatus(eventId, localeArg, work) {
  const book = await readChapter(work, eventId);
  const targets = localeArg === 'all' ? ['cn', 'tw', 'en'] : [localeArg];
  const locales = {};

  for (const loc of targets) {
    const dir = join(book.paths.translation, loc);
    const respDir = join(dir, 'responses');
    const reviewDir = join(dir, 'review');

    let exportedBatches = [];
    try {
      exportedBatches = (await readdir(dir))
        .filter((n) => /^batch-\d+\.json$/i.test(n))
        .sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
    }

    let completedBatches = [];
    try {
      completedBatches = (await readdir(respDir))
        .filter((n) => /^batch-\d+\.json$/i.test(n))
        .sort((a, b) => a.localeCompare(b, undefined, { numeric: true }));
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
    }
    const completedSet = new Set(completedBatches);
    const missingBatches = exportedBatches.filter((n) => !completedSet.has(n));

    let reviewPackets = 0;
    let qaPatchWaves = 0;
    try {
      const rFiles = await readdir(reviewDir);
      reviewPackets = rFiles.filter((n) => /^review-\d+\.json$/i.test(n)).length;
      qaPatchWaves = rFiles.filter((n) => /^qa-patch-.+\.json$/i.test(n) && n !== 'qa-patch-merged.json').length;
    } catch (e) {
      if (e.code !== 'ENOENT') throw e;
    }

    let checkSummary = { ok: null, error_count: 0, warning_count: 0, missing_from_required: book.chapter.rows.length, error_batches: [] };
    if (completedBatches.length > 0) {
      try {
        const chk = await checkResponses(eventId, loc, respDir, work);
        const byBatch = new Map();
        for (const err of chk.errors ?? []) {
          const b = err.batch ?? '(unknown)';
          const bucket = byBatch.get(b) ?? { batch: b, error_count: 0, samples: [] };
          bucket.error_count++;
          if (bucket.samples.length < 5) {
            bucket.samples.push({ entry_id: err.entry_id, problems: err.problems });
          }
          byBatch.set(b, bucket);
        }
        checkSummary = {
          ok: chk.ok,
          error_count: chk.error_count,
          warning_count: chk.warning_count,
          missing_from_required: chk.missing_from_required,
          ...(chk.corrupt_files?.length ? { corrupt_files: chk.corrupt_files } : {}),
          error_batches: [...byBatch.values()].slice(0, 15),
        };
      } catch (e) {
        if (e.code !== 'ENOENT') throw e;
      }
    }

    const qaReview = await readQaReview(dir);
    locales[loc] = {
      exported_batches: exportedBatches.length,
      completed_batches: completedBatches.length,
      missing_batches_count: missingBatches.length,
      missing_batches_sample: missingBatches.slice(0, 16),
      ...checkSummary,
      review_packets: reviewPackets,
      qa_patch_waves: qaPatchWaves,
      qa_review_ok: qaReview ? Boolean(qaReview.check_ok) : null,
    };
  }

  return {
    chapter_id: book.paths.id,
    total_rows: book.chapter.rows.length,
    locales,
  };
}

async function qaApply(eventId, locale, patchPath, work, flags = {}) {
  const book = await readChapter(work, eventId);
  const config = LOCALES[locale];
  const dir = join(book.paths.translation, locale);
  const responsesDir = join(dir, 'responses');
  const patch = JSON.parse(await readFile(patchPath, 'utf8'));
  if (patch.locale && patch.locale !== locale) {
    throw new Error(`QA patch locale ${patch.locale} != ${locale}`);
  }
  const fixes = patch.fixes ?? patch.translations ?? [];
  if (!Array.isArray(fixes)) throw new Error('QA patch needs a "fixes" or "translations" array');

  const fixById = new Map();
  for (const fix of fixes) {
    if (!fix?.entry_id || typeof fix.dialog !== 'string') {
      throw new Error('QA fix entry requires "entry_id" and "dialog"');
    }
    fixById.set(fix.entry_id, fix);
  }

  const sheet = await loadChapterSheet(book.paths.sheet);
  const glossary = await loadGlossary(join(dir, 'terms.json'), sheet);
  const rowIndexById = new Map(book.entries.map((e, i) => [e.entry_id, i]));

  const files = (await readdir(responsesDir))
    .filter((name) => name.endsWith('.json'))
    .sort()
    .map((name) => join(responsesDir, name));

  // Pre-validate every candidate fix in memory before modifying any response
  // file on disk so a broken Pass-2 edit never corrupts staged responses or
  // leaves qa-review.json stuck at check_ok: false.
  const plannedWrites = [];
  const rejectedFixes = [];
  let patched = 0;
  const touchedFiles = [];
  for (const file of files) {
    const payload = JSON.parse(await readFile(file, 'utf8'));
    const items = Array.isArray(payload) ? payload : payload.translations ?? payload.entries;
    if (!Array.isArray(items)) continue;
    let changed = false;
    for (const item of items) {
      const fix = fixById.get(item.entry_id);
      if (!fix) continue;
      const candidate = {
        ...item,
        name: fix.name !== undefined ? fix.name : item.name,
        dialog: fix.dialog,
      };
      const rowIdx = rowIndexById.get(item.entry_id);
      if (rowIdx !== undefined && !flags.force) {
        const res = validateTranslation(book.chapter.rows[rowIdx], config, candidate, glossary.index, sheet);
        if (res.errors.length) {
          rejectedFixes.push({
            entry_id: item.entry_id,
            batch: batchLabel(file),
            errors: res.errors,
          });
        }
      }
      if (fix.name !== undefined) item.name = fix.name;
      item.dialog = fix.dialog;
      changed = true;
      patched++;
      fixById.delete(item.entry_id);
    }
    if (changed) {
      plannedWrites.push({ file, payload });
      touchedFiles.push(batchLabel(file));
    }
  }

  if (rejectedFixes.length > 0 && !flags.force) {
    return {
      applied: false,
      check_ok: false,
      chapter_id: book.paths.id,
      locale,
      rejected_fix_count: rejectedFixes.length,
      rejected_fixes: rejectedFixes.slice(0, 30),
      error_count: rejectedFixes.length,
      warning_count: 0,
      message: 'QA patch rejected before writing: fix the validation errors in the patch and re-run qa-apply (or pass --force to write anyway).',
    };
  }

  for (const { file, payload } of plannedWrites) {
    const tmp = file + '.tmp-' + process.pid;
    await writeFile(tmp, json(payload), 'utf8');
    await rename(tmp, file);
  }
  const checkReport = await checkResponses(eventId, locale, responsesDir, work);

  let candidateCount = null;
  try {
    const candidatesDoc = JSON.parse(await readFile(join(dir, 'qa-candidates.json'), 'utf8'));
    if (Number.isInteger(candidatesDoc.candidate_count)) candidateCount = candidatesDoc.candidate_count;
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const qaModel = flags.qaModel || patch.qa_model || '';
  const qaHarness = flags.qaHarness || patch.qa_harness || '';
  let reviewMeta = null;
  try {
    reviewMeta = JSON.parse(await readFile(join(dir, 'review', 'review-meta.json'), 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const currentSheetSha256 = await fileSha256OrNull(book.paths.sheet);
  const sheetChangedSinceReview = Boolean(
    reviewMeta && (reviewMeta.sheet_sha256 ?? null) !== currentSheetSha256
  );
  const sheetChangeWarning = sheetChangedSinceReview
    ? `chapter-sheet.json changed after review-export for ${book.paths.id}/${locale}; re-run review-export so Pass-2 covers the latest sheet rules.`
    : '';
  if (sheetChangeWarning) {
    console.error(`[story-translation] Warning: ${sheetChangeWarning}`);
  }
  const qaModelVersionWarning = isUnversionedModelLabel(qaModel)
    ? `QA model label "${qaModel}" has no version number; prefer a versioned label (e.g. DeepSeek-V4.1-Flash).`
    : '';
  if (qaModelVersionWarning) {
    console.error(`[story-translation] Advisory: ${qaModelVersionWarning}`);
  }
  const qaReviewPath = join(dir, 'qa-review.json');
  const qaReview = {
    schema_version: 1,
    chapter_id: book.paths.id,
    locale,
    qa_applied_at_utc: new Date().toISOString(),
    qa_model: qaModel,
    qa_harness: qaHarness,
    candidate_count: candidateCount,
    patched_rows: patched,
    touched_files: touchedFiles,
    sheet_sha256: currentSheetSha256,
    sheet_changed_since_review: sheetChangedSinceReview,
    check_ok: checkReport.ok,
    error_count: checkReport.error_count,
    warning_count: checkReport.warning_count,
  };
  const qaTmp = qaReviewPath + '.tmp-' + process.pid;
  await writeFile(qaTmp, json(qaReview), 'utf8');
  await rename(qaTmp, qaReviewPath);

  return {
    applied: true,
    chapter_id: book.paths.id,
    locale,
    patched_rows: patched,
    unmatched_fix_ids: [...fixById.keys()],
    touched_files: touchedFiles,
    qa_model: qaModel,
    qa_harness: qaHarness,
    qa_review_path: qaReviewPath,
    sheet_changed_since_review: sheetChangedSinceReview,
    ...(sheetChangeWarning ? { sheet_change_warning: sheetChangeWarning } : {}),
    ...(qaModelVersionWarning ? { qa_model_version_warning: qaModelVersionWarning } : {}),
    check_ok: checkReport.ok,
    error_count: checkReport.error_count,
    warning_count: checkReport.warning_count,
    ...(checkReport.error_count ? { errors: checkReport.errors.slice(0, 20) } : {}),
  };
}

// ─── Apply & Ledger ──────────────────────────────────────────────────────────

async function refreshManifests(work, eventId, tsvText, rows) {
  const refreshed = [];
  const tsvHash = sha256(tsvText);
  for (const [locale, config] of Object.entries(LOCALES)) {
    const manifestPath = join(work, chapterKey(eventId), 'translation', locale, 'manifest.json');
    let manifest;
    try {
      manifest = JSON.parse(await readFile(manifestPath, 'utf8'));
    } catch (error) {
      if (error.code === 'ENOENT') continue;
      throw error;
    }
    manifest.source_tsv_sha256 = tsvHash;
    manifest.pending_rows = rows.filter((row) => !row[config.dialog].trim() ||
      (!!row[JP_NAME].trim() && !row[config.name].trim())).length;
    const temporary = manifestPath + '.tmp-' + process.pid;
    await writeFile(temporary, json(manifest));
    await rename(temporary, manifestPath);
    refreshed.push(locale);
  }
  return refreshed;
}

// Record accepted proposals into the chapter ledger so later exports carry them.
// First decision per source wins; a conflicting later target is reported, not applied.
async function updateLedger(dir, proposals) {
  if (!proposals.length) return { added: 0, known: 0, conflicts: [] };
  const ledgerPath = join(dir, 'terms.json');
  let ledger = [];
  try {
    ledger = JSON.parse(await readFile(ledgerPath, 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  if (!Array.isArray(ledger)) throw new Error('Chapter term ledger must be a JSON array: ' + ledgerPath);
  const bySource = new Map(ledger
    .filter((entry) => entry && typeof entry.source === 'string')
    .map((entry) => [entry.source, entry]));
  const conflicts = [];
  let added = 0;
  let known = 0;
  let skippedRuby = 0;
  let skippedShort = 0;
  for (const proposal of proposals) {
    const source = proposal.source.trim();
    const target = proposal.target.trim();
    const category = proposal.category?.trim() ?? '';
    const cleanliness = isCleanLedgerProposal(source, target, category);
    if (!cleanliness.ok) {
      if (cleanliness.reason === 'ruby') skippedRuby++;
      else if (cleanliness.reason === 'short') skippedShort++;
      continue;
    }
    const existing = bySource.get(source);
    if (existing) {
      if (existing.target === target) known++;
      else conflicts.push({ source, kept: existing.target, proposed: target });
      continue;
    }
    const entry = {
      source,
      target,
      category,
      note: proposal.note?.trim() ?? '',
    };
    ledger.push(entry);
    bySource.set(source, entry);
    added++;
  }
  await mkdir(dir, { recursive: true });
  const temporary = ledgerPath + '.tmp-' + process.pid;
  await writeFile(temporary, json(ledger));
  await rename(temporary, ledgerPath);
  return {
    added,
    known,
    skipped_ruby: skippedRuby,
    skipped_short: skippedShort,
    conflicts: conflicts.slice(0, 20),
  };
}

async function applyResponses(eventId, locale, input, work, flags) {
  const config = LOCALES[locale];
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const dir = join(book.paths.translation, locale);
  // Manifest is optional when applying an official-prefill directly before export.
  let manifest = null;
  try {
    manifest = JSON.parse(await readFile(join(dir, 'manifest.json'), 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const currentHash = sha256(book.chapter.text);
  if (manifest && manifest.source_tsv_sha256 !== currentHash && !flags.replace) {
    throw new Error('TSV changed since export; re-run export before apply');
  }
  const collected = await collectResponses(book, config, input, locale);
  const { chosen, warnings, missing, proposals } = collected;
  const errors = [...collected.errors];
  if (missing.length && !flags.allowPartial) {
    errors.push({ entry_id: null, problems: ['missing-translations: ' + missing.length] });
  }
  if (errors.length) {
    const report = {
      applied: false,
      locale,
      event_id: numericEventId(eventId),
      chapter_id: book.paths.id,
      error_count: errors.length,
      errors: errors.slice(0, 20),
      warning_count: warnings.length,
      pending: missing.length,
    };
    console.log(JSON.stringify(report, null, 2));
    throw new Error('Response validation failed; TSV was not modified');
  }

  const applied = [];
  let sizeMarkersStripped = 0;
  for (const [entryId, { translation, index }] of chosen) {
    const row = rows[index];
    if (row[config.dialog].trim() && !flags.replace) {
      warnings.push({ entry_id: entryId, problems: ['already-translated-row-kept'] });
      continue;
    }
    const name = (translation.name ?? '').trim();
    const dialog = (translation.dialog ?? '').trim();
    if (name !== stripDialogueMarker(name) || dialog !== stripDialogueMarker(dialog)) {
      sizeMarkersStripped++;
    }
    row[config.name] = stripDialogueMarker(name);
    row[config.dialog] = stripDialogueMarker(dialog);
    applied.push(entryId);
  }
  const nextTsv = formatTsv([COLUMNS, ...rows]);
  const temporary = join(book.paths.work, '.' + book.paths.id + '.tsv.tmp-' + process.pid);
  await writeFile(temporary, nextTsv);
  await rename(temporary, book.paths.tsv);

  // Refresh every locale manifest so sequential cross-locale applies stay valid.
  const pending = rows.filter((row) => !row[config.dialog].trim() ||
    (!!row[JP_NAME].trim() && !row[config.name].trim())).length;
  const refreshedManifests = await refreshManifests(work, eventId, nextTsv, rows);

  await mkdir(dir, { recursive: true });
  const appliedPath = join(dir, 'applied.json');
  let state = { locale, status: 'ai_draft', entries: {} };
  try {
    state = JSON.parse(await readFile(appliedPath, 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  state.status = 'ai_draft';
  state.applied_at_utc = new Date().toISOString();
  state.model = flags.model || state.model || '';
  state.harness = flags.harness || state.harness || '';
  const missingProvenance = [];
  if (!state.model) missingProvenance.push('model');
  if (!state.harness) missingProvenance.push('harness');
  if (missingProvenance.length && flags.strictProvenance) {
    throw new Error(`Missing required provenance flag(s): ${missingProvenance.map((k) => '--' + k).join(', ')}`);
  }
  if (missingProvenance.length) {
    console.error(`[story-translation] Warning: applying ${book.paths.id}/${locale} without ${missingProvenance.map((k) => '--' + k).join(' and ')}; pass --model and --harness for provenance tracking.`);
  }
  const modelVersionWarning = isUnversionedModelLabel(state.model)
    ? `Model label "${state.model}" has no version number; prefer a versioned label (e.g. DeepSeek-V4.1-Flash) for clean provenance.`
    : '';
  if (modelVersionWarning) {
    console.error(`[story-translation] Advisory: ${modelVersionWarning}`);
  }
  state.source_tsv_sha256 = sha256(nextTsv);
  for (const [entryId, { translation }] of chosen) {
    state.entries[entryId] = {
      status: 'ai_draft',
      name: (translation.name ?? '').trim(),
      dialog: (translation.dialog ?? '').trim(),
      response_sha256: sha256(JSON.stringify([translation.name ?? '', translation.dialog ?? ''])),
    };
  }
  const stateTemp = appliedPath + '.tmp-' + process.pid;
  await writeFile(stateTemp, json(state));
  await rename(stateTemp, appliedPath);

  let recorded = 0;
  let proposalsPath = null;
  if (proposals.length) {
    proposalsPath = join(dir, 'term-proposals.json');
    let ledger = { schema_version: 1, locale, status: 'proposed', proposals: [] };
    try {
      ledger = JSON.parse(await readFile(proposalsPath, 'utf8'));
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    const known = new Set((ledger.proposals ?? []).map((p) => p.source + '\u0000' + p.target));
    for (const proposal of proposals) {
      const entry = {
        source: proposal.source.trim(),
        target: proposal.target.trim(),
        category: proposal.category?.trim() ?? '',
        note: proposal.note?.trim() ?? '',
        response_file: proposal.response_file,
        proposed_at_utc: new Date().toISOString(),
      };
      const key = entry.source + '\u0000' + entry.target;
      if (known.has(key)) continue;
      known.add(key);
      ledger.proposals.push(entry);
      recorded++;
    }
    const proposalsTemp = proposalsPath + '.tmp-' + process.pid;
    await writeFile(proposalsTemp, json(ledger));
    await rename(proposalsTemp, proposalsPath);
  }
  const ledger = await updateLedger(dir, proposals);
  return {
    applied: true,
    locale,
    event_id: numericEventId(eventId),
    chapter_id: book.paths.id,
    applied_rows: applied.length,
    size_markers_stripped: sizeMarkersStripped,
    provenance: {
      model: state.model,
      harness: state.harness,
      missing: missingProvenance,
    },
    ...(missingProvenance.length
      ? { provenance_warning: `Missing ${missingProvenance.join(', ')}; pass --model and --harness.` }
      : {}),
    ...(modelVersionWarning ? { model_version_warning: modelVersionWarning } : {}),
    warnings: warnings.slice(0, 20),
    warning_count: warnings.length,
    pending,
    term_proposals_recorded: recorded,
    term_proposals_path: proposalsPath,
    chapter_ledger: ledger,
    refreshed_manifests: refreshedManifests,
    tsv_path: book.paths.tsv,
    state_path: appliedPath,
  };
}

// ─── Status & Standard Report ────────────────────────────────────────────────

async function readQaReview(dir) {
  try {
    return JSON.parse(await readFile(join(dir, 'qa-review.json'), 'utf8'));
  } catch (error) {
    if (error.code === 'ENOENT') return null;
    throw error;
  }
}

async function reportStatus(eventId, work) {
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const sheet = await loadChapterSheet(book.paths.sheet);
  const locales = {};
  for (const [locale, config] of Object.entries(LOCALES)) {
    const locDir = join(book.paths.translation, locale);
    const verified = rows.filter((row) => row[config.dialog].trim()).length;
    const named = rows.filter((row) => row[JP_NAME].trim());
    const namedDone = named.filter((row) => row[config.name].trim()).length;
    const resp = await loadExistingResponses(join(locDir, 'responses'));
    const qaReview = await readQaReview(locDir);
    let applied = null;
    try {
      const state = JSON.parse(await readFile(join(locDir, 'applied.json'), 'utf8'));
      applied = {
        status: state.status ?? '',
        applied_at_utc: state.applied_at_utc ?? '',
        model: state.model ?? '',
        harness: state.harness ?? '',
        entries: Object.keys(state.entries ?? {}).length,
      };
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    locales[locale] = {
      label: config.label,
      rows: rows.length,
      dialogue_rows: rows.filter((row) => row[TYPE] === 'dialogue').length,
      choice_rows: rows.filter((row) => row[TYPE] === 'choice').length,
      translated_dialogs: verified,
      pending_dialogs: rows.length - verified,
      staged_response_rows: resp.byEntry.size,
      named_rows: named.length,
      translated_names: namedDone,
      pending_names: named.length - namedDone,
      applied,
      ...(qaReview ? {
        qa: {
          qa_applied_at_utc: qaReview.qa_applied_at_utc ?? '',
          qa_model: qaReview.qa_model ?? '',
          qa_harness: qaReview.qa_harness ?? '',
          candidate_count: qaReview.candidate_count ?? null,
          patched_rows: qaReview.patched_rows ?? 0,
          sheet_changed_since_review: Boolean(qaReview.sheet_changed_since_review),
        },
      } : {}),
    };
  }
  return {
    story_library_id: book.paths.id,
    tsv_path: book.paths.tsv,
    chapter_sheet: sheet ? { present: true, status: sheet.status ?? 'draft' } : { present: false },
    locales,
  };
}

async function buildStandardReport(eventId, work, flags = {}) {
  const status = await reportStatus(eventId, work);
  const book = await readChapter(work, eventId);
  const rows = book.chapter.rows;
  const distinctScripts = new Set(rows.map((row) => row[SCRIPT]).filter(Boolean)).size;
  const provenanceWarnings = [];
  let allOk = true;
  let totalErrors = 0;
  let totalWarnings = 0;
  let totalMissing = 0;
  const locales = {};

  for (const loc of ['cn', 'tw', 'en']) {
    const locStatus = status.locales[loc];
    const respDir = join(book.paths.translation, loc, 'responses');
    let checkSummary = { ok: false, complete: false, error_count: 0, warning_count: 0, missing_from_required: locStatus.rows };
    try {
      const chk = await checkResponses(eventId, loc, respDir, work);
      checkSummary = {
        ok: chk.ok,
        complete: chk.ok && chk.missing_from_required === 0,
        error_count: chk.error_count,
        warning_count: chk.warning_count,
        missing_from_required: chk.missing_from_required,
      };
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    if (!checkSummary.ok) allOk = false;
    totalErrors += checkSummary.error_count;
    totalWarnings += checkSummary.warning_count;
    totalMissing += checkSummary.missing_from_required;

    if (locStatus.applied) {
      const missing = [];
      if (!locStatus.applied.model) missing.push('model');
      if (!locStatus.applied.harness) missing.push('harness');
      if (missing.length) {
        provenanceWarnings.push(`${loc}: missing applied ${missing.join(', ')}`);
      }
      if (isUnversionedModelLabel(locStatus.applied.model)) {
        provenanceWarnings.push(`${loc}: applied model "${locStatus.applied.model}" lacks a version number; prefer a versioned label (e.g. DeepSeek-V4.1-Flash)`);
      }
      if (!locStatus.qa) {
        provenanceWarnings.push(`${loc}: no qa-review.json recorded (run Pass-2 review / qa-apply)`);
      } else {
        if (isUnversionedModelLabel(locStatus.qa.qa_model)) {
          provenanceWarnings.push(`${loc}: qa_model "${locStatus.qa.qa_model}" lacks a version number; prefer a versioned label (e.g. DeepSeek-V4.1-Flash)`);
        }
        if (locStatus.qa.sheet_changed_since_review) {
          provenanceWarnings.push(`${loc}: chapter-sheet.json changed after review-export; re-run review-export so Pass-2 covers the latest sheet rules`);
        }
        if (locStatus.qa.qa_model && locStatus.applied.model &&
          locStatus.qa.qa_model.toLowerCase() === locStatus.applied.model.toLowerCase()) {
          provenanceWarnings.push(`${loc}: qa_model matches applied model (${locStatus.applied.model}); ensure Pass-2 ran in a clean independent window`);
        }
      }
    }
    locales[loc] = { ...locStatus, check: checkSummary };
  }

  const report = {
    schema_version: 1,
    generated_at_utc: new Date().toISOString(),
    chapter_id: book.paths.id,
    tsv_sha256: sha256(book.chapter.text),
    chapter_sheet: status.chapter_sheet,
    counts: {
      scripts: distinctScripts,
      rows: rows.length,
      dialogue_rows: rows.filter((row) => row[TYPE] === 'dialogue').length,
      choice_rows: rows.filter((row) => row[TYPE] === 'choice').length,
    },
    locales,
    final_check: {
      ok: allOk,
      complete: allOk && totalMissing === 0,
      error_count: totalErrors,
      warning_count: totalWarnings,
      missing_from_required: totalMissing,
    },
    provenance_warnings: provenanceWarnings,
  };
  if (flags.out) {
    const outPath = resolve(flags.out);
    await mkdir(dirname(outPath), { recursive: true });
    const tmp = outPath + '.tmp-' + process.pid;
    await writeFile(tmp, json(report), 'utf8');
    await rename(tmp, outPath);
    report.report_path = outPath;
  }
  return report;
}

// ─── CLI ─────────────────────────────────────────────────────────────────────

function parseArgs(argv) {
  const positional = [];
  const flags = {
    allowPartial: false,
    replace: false,
    pretty: false,
    compact: false,
    force: false,
    refresh: false,
    dryRun: false,
    hybrid: false,
    strictProvenance: false,
    newOnly: false,
    model: '',
    harness: '',
    qaModel: '',
    qaHarness: '',
    out: '',
    maxRows: 0,
    size: 0,
    spotRate: 0,
  };
  for (let index = 0; index < argv.length; index++) {
    const value = argv[index];
    if (value === '--allow-partial') flags.allowPartial = true;
    else if (value === '--replace') flags.replace = true;
    else if (value === '--pretty') flags.pretty = true;
    else if (value === '--compact') flags.compact = true;
    else if (value === '--force') flags.force = true;
    else if (value === '--refresh') flags.refresh = true;
    else if (value === '--dry-run') flags.dryRun = true;
    else if (value === '--hybrid') flags.hybrid = true;
    else if (value === '--strict-provenance') flags.strictProvenance = true;
    else if (value === '--new-only') flags.newOnly = true;
    else if (value === '--model') flags.model = argv[++index] ?? '';
    else if (value === '--harness') flags.harness = argv[++index] ?? '';
    else if (value === '--qa-model') flags.qaModel = argv[++index] ?? '';
    else if (value === '--qa-harness') flags.qaHarness = argv[++index] ?? '';
    else if (value === '--out') flags.out = argv[++index] ?? '';
    else if (value === '--max-rows') flags.maxRows = Number(argv[++index] ?? 0);
    else if (value === '--size') flags.size = Number(argv[++index] ?? 0);
    else if (value === '--spot-rate') flags.spotRate = Number(argv[++index] ?? 0);
    else positional.push(value);
  }
  return { positional, flags };
}

async function main(argv) {
  const [action] = argv;
  const { positional, flags } = parseArgs(argv.slice(1));
  if (!/^(?:\d+|[a-z0-9][a-z0-9-]*)$/.test(positional[0] ?? '')) throw new Error(usage);

  if (action === 'status') {
    if (positional.length < 1 || positional.length > 2) throw new Error(usage);
    const work = resolve(positional[1] ?? defaultWork);
    console.log(JSON.stringify(await reportStatus(positional[0], work), null, 2));
    return;
  }
  if (action === 'wave-status') {
    if (positional.length < 1 || positional.length > 3) throw new Error(usage);
    const maybeLocale = positional[1];
    const isLocaleArg = maybeLocale === 'all' || Boolean(LOCALES[maybeLocale]);
    const localeArg = isLocaleArg ? maybeLocale : 'all';
    const work = resolve((isLocaleArg ? positional[2] : positional[1]) ?? defaultWork);
    console.log(JSON.stringify(await waveStatus(positional[0], localeArg, work), null, 2));
    return;
  }
  if (action === 'report') {
    if (positional.length < 1 || positional.length > 2) throw new Error(usage);
    const work = resolve(positional[1] ?? defaultWork);
    console.log(JSON.stringify(await buildStandardReport(positional[0], work, flags), null, 2));
    return;
  }
  if (action === 'sheet-init') {
    if (positional.length < 1 || positional.length > 2) throw new Error(usage);
    const work = resolve(positional[1] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs sheet-init');
    console.log(JSON.stringify(await initChapterSheet(positional[0], work, flags), null, 2));
    return;
  }
  if (action === 'official-prefill') {
    if (positional.length < 1 || positional.length > 3) throw new Error(usage);
    const maybeLocale = positional[1];
    const isLocaleArg = maybeLocale === 'all' || Boolean(LOCALES[maybeLocale]);
    const localeArg = isLocaleArg ? maybeLocale : 'all';
    const work = resolve((isLocaleArg ? positional[2] : positional[1]) ?? defaultWork);
    if (!flags.dryRun) {
      requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs official-prefill');
    }
    console.log(JSON.stringify(await runOfficialPrefill(positional[0], localeArg, work, flags), null, 2));
    return;
  }
  if (action === 'check') {
    if (positional.length < 2 || positional.length > 4) throw new Error(usage);
    const checkLocale = positional[1];
    if (checkLocale === 'all') {
      if (positional.length > 3) throw new Error(usage);
      const checkWork = resolve(positional[2] ?? defaultWork);
      const locales = {};
      let allOk = true;
      let totalErrors = 0;
      let totalWarnings = 0;
      let totalMissing = 0;
      for (const loc of ['cn', 'tw', 'en']) {
        const respDir = join(checkWork, chapterKey(positional[0]), 'translation', loc, 'responses');
        const report = await checkResponses(positional[0], loc, respDir, checkWork);
        locales[loc] = report;
        if (!report.ok) allOk = false;
        totalErrors += report.error_count;
        totalWarnings += report.warning_count;
        totalMissing += report.missing_from_required;
      }
      console.log(JSON.stringify({
        check: true,
        ok: allOk,
        complete: allOk && totalMissing === 0,
        chapter_id: chapterKey(positional[0]),
        error_count: totalErrors,
        warning_count: totalWarnings,
        missing_from_required: totalMissing,
        locales,
      }, null, 2));
      if (!allOk) process.exitCode = 1;
      return;
    }
    if (!LOCALES[checkLocale]) throw new Error(usage);
    const checkWork = resolve(positional[3] ?? defaultWork);
    const defaultInput = join(checkWork, chapterKey(positional[0]), 'translation',
      checkLocale, 'responses');
    const report = await checkResponses(
      positional[0], checkLocale, resolve(positional[2] ?? defaultInput), checkWork);
    console.log(JSON.stringify(report, null, 2));
    if (!report.ok) process.exitCode = 1;
    return;
  }

  const locale = positional[1];
  if (!LOCALES[locale]) throw new Error(usage);

  if (action === 'export') {
    if (positional.length > 3) throw new Error(usage);
    const work = resolve(positional[2] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs export');
    console.log(JSON.stringify(await exportBatches(positional[0], locale, work, flags), null, 2));
    return;
  }
  if (action === 'next-wave') {
    if (positional.length > 3) throw new Error(usage);
    const work = resolve(positional[2] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs next-wave');
    console.log(JSON.stringify(await nextWave(positional[0], locale, work, flags), null, 2));
    return;
  }
  if (action === 'propagate-repeats') {
    if (positional.length > 3) throw new Error(usage);
    const work = resolve(positional[2] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs propagate-repeats');
    console.log(JSON.stringify(await propagateRepeats(positional[0], locale, work), null, 2));
    return;
  }
  if (action === 'qa-extract') {
    if (positional.length > 3) throw new Error(usage);
    const work = resolve(positional[2] ?? defaultWork);
    console.log(JSON.stringify(await qaExtract(positional[0], locale, work, flags), null, 2));
    return;
  }
  if (action === 'review-export') {
    if (positional.length > 3) throw new Error(usage);
    const work = resolve(positional[2] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs review-export');
    console.log(JSON.stringify(await reviewExport(positional[0], locale, work, flags), null, 2));
    return;
  }
  if (action === 'qa-merge') {
    if (positional.length > 3) throw new Error(usage);
    const work = resolve(positional[2] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs qa-merge');
    const report = await qaMerge(positional[0], locale, work, flags);
    console.log(JSON.stringify(report, null, 2));
    if (!report.ok) process.exitCode = 1;
    return;
  }
  if (action === 'qa-apply') {
    if (positional.length < 3 || positional.length > 4) throw new Error(usage);
    const work = resolve(positional[3] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs qa-apply');
    const report = await qaApply(positional[0], locale, resolve(positional[2]), work, flags);
    console.log(JSON.stringify(report, null, 2));
    if (!report.check_ok) process.exitCode = 1;
    return;
  }
  if (action === 'apply') {
    if (positional.length < 3 || positional.length > 4) throw new Error(usage);
    const work = resolve(positional[3] ?? defaultWork);
    requireGate(work, chapterKey(positional[0]), 'translation', 'story-translation.mjs apply');
    const report = await applyResponses(positional[0], locale, resolve(positional[2]), work, flags);
    console.log(JSON.stringify(report, null, 2));
    return;
  }
  throw new Error(usage);
}

const isEntryPoint = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntryPoint) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
