// FGO-specific script metadata, ruby classification, gender-control helpers,
// and official-script quote normalization for Story Library translation.

const RUBY_TOKEN = /([^〈〉\r\n]*?)〈([^〉]+)〉/g;
const TRAILING_KANJI_BASE = /([\u3400-\u9FFF\uF900-\uFAFF々〆ヶ]+(?:[ノヶ～〜・＝=\-][\u3400-\u9FFF\uF900-\uFAFF々〆ヶ]+)*[～〜]?)$/;
const TRAILING_WORD_BASE = /([^\s「」『』（）()、。！？…―\n〈〉]+)$/;
const PURE_HIRAGANA_NO_SPACE = /^[\u3040-\u309Fー・]+$/;
const HAS_SPACE = /[\s\u3000]/;
const COMMON_LOANWORD_RUBY = new Set([
  '珈琲〈コーヒー〉',
  '硝子〈ガラス〉',
  '頁〈ページ〉',
  '煙草〈タバコ〉',
  '麦酒〈ビール〉',
  '葡萄〈ブドウ〉',
]);

// Matches both normal `[&male:female]` and valid Atlas empty-side controls
// such as `[&:よ]`, `[&:さん]`, `[&だ:]`. Rejects `[&:]` separately.
export const GENDER_CONTROL_RE = /\[&([^:\]]*):([^\]]*)\]/g;
export const GENDER_CONTROL_SHAPE = /^\[&([^:\]]*):([^:\]]*)\]$/;

export function genderControlTokens(value) {
  return String(value ?? '').match(GENDER_CONTROL_RE) ?? [];
}

export function isValidGenderControl(token) {
  const match = GENDER_CONTROL_SHAPE.exec(token);
  if (!match) return false;
  return Boolean(match[1].trim() || match[2].trim());
}

/**
 * Classify every `base〈reading〉` span in a Japanese row.
 *
 * - `ordinary_furigana`: unspaced pure-hiragana reading (e.g. `佇〈たたず〉む`,
 *   `諫〈いさ〉`), or a tiny set of standard kanji-to-katakana loanword readings.
 *   Translators are expected to translate normally and drop the `〈〉` pair.
 * - `semantic_or_foreign`: spaced-out reading (`未来〈さ　き〉`, `再起動〈い　け　る〉`),
 *   katakana double-meaning / Noble Phantasm (`剣士〈セイバー〉`,
 *   `量子千鳥脚〈ヴァール・ターン〉`), or kanji/Latin/mixed reading.
 *   These carry FGO double meaning, wordplay, or foreign titles and must be
 *   carefully kept or explicitly verified rather than silently dropped.
 */
export function classifyRubySpans(text) {
  const ordinary = [];
  const semantic = [];
  for (const match of String(text ?? '').matchAll(RUBY_TOKEN)) {
    const before = match[1];
    const reading = match[2];
    const kanjiMatch = TRAILING_KANJI_BASE.exec(before);
    const wordMatch = TRAILING_WORD_BASE.exec(before);
    const base = kanjiMatch ? kanjiMatch[1] : (wordMatch ? wordMatch[1] : before.trim());
    const full = `${base}〈${reading}〉`;
    const isOrdinary =
      COMMON_LOANWORD_RUBY.has(full) ||
      (PURE_HIRAGANA_NO_SPACE.test(reading) && !HAS_SPACE.test(reading));
    const item = { full, base, reading };
    if (isOrdinary) ordinary.push(item);
    else semantic.push(item);
  }
  return { ordinary, semantic };
}

/**
 * Extract non-breaking FGO stage cues directly from a raw Atlas JP script:
 * - `cast`: unique `[charaSet ...]` character declarations (helps infer voice/gender
 *   for `？？？` speakers in chapter-sheet planning without leaking hidden names)
 * - `sceneCutLines`: line numbers of `[scene N]` / `[fadeout ...]` transitions
 *
 * The output is purely advisory metadata and never alters TSV rows or DB schema.
 */
export function extractRawScriptMeta(source) {
  const cast = [];
  const seenCast = new Set();
  const sceneCutLines = [];
  const lines = String(source ?? '').split(/\r\n?|\n/);
  let lineNumber = 0;
  for (const rawLine of lines) {
    lineNumber++;
    const line = rawLine.trim();
    if (!line || line.startsWith('//')) continue;
    const chara = /^\[charaSet\s+([A-Za-z0-9]+)\s+(\d+)\s+\d+\s+([^\]]+)\]$/.exec(line);
    if (chara) {
      const slot = chara[1];
      const assetId = chara[2];
      const label = chara[3].trim();
      if (label && !/エフェクト|演出用|ダミー|黒|白|背景/.test(label)) {
        const key = assetId + ':' + label;
        if (!seenCast.has(key)) {
          seenCast.add(key);
          cast.push({ slot, asset_id: assetId, label });
        }
      }
      continue;
    }
    if (/^\[scene\s+\d+/.test(line) || /^\[fadeout\b/i.test(line)) {
      sceneCutLines.push(lineNumber);
    }
  }
  return { cast, sceneCutLines };
}

/**
 * Map extracted `[scene]` / `[fadeout]` cut line numbers to entry indices
 * (0-based within a single script's parsed entries). An entry is marked as
 * opening a new visual scene if a scene cut appeared between the previous
 * entry's source line and this entry's source line.
 */
export function sceneCutEntryOffsets(entryLines, sceneCutLines) {
  if (!entryLines.length || !sceneCutLines.length) return new Set();
  const cuts = new Set();
  let cutIndex = 0;
  for (let i = 0; i < entryLines.length; i++) {
    const prevLine = i === 0 ? 0 : entryLines[i - 1];
    const currLine = entryLines[i];
    let sawCut = false;
    while (cutIndex < sceneCutLines.length && sceneCutLines[cutIndex] < currLine) {
      if (sceneCutLines[cutIndex] > prevLine) sawCut = true;
      cutIndex++;
    }
    if (sawCut && i > 0) cuts.add(i);
  }
  return cuts;
}

/**
 * Normalize quotation marks in official Atlas regional scripts so they satisfy
 * the Story Library locale punctuation policy (User Option A):
 * - CN / TW never use `「」`:
 *   - If `「...」` wraps an inner `『...』`, convert outer `「」` → `“”` and keep inner `『』`.
 *   - Otherwise convert `「」` → `『』`.
 * - EN converts any stray `「」`/`『』` → `"..."`.
 * Preserves `[%N]`, `[&...:...]`, `〈〉`, `⟦⟧`, and `―――` (U+2015) untouched.
 */
export function normalizeOfficialQuotes(locale, text) {
  const raw = String(text ?? '');
  if (!raw) return raw;
  if (locale === 'en') {
    return raw.replace(/[「『]/g, '"').replace(/[」』]/g, '"');
  }
  if (locale === 'cn' || locale === 'tw') {
    if (!/[「」]/.test(raw)) return raw;
    // If both 「」 and 『』 exist, treat 「」 as outer quotes (“”) so nested
    // quotes follow `“...『...』...”` without colliding with inner `『』`.
    if (/[『』]/.test(raw)) {
      return raw.replace(/「/g, '“').replace(/」/g, '”');
    }
    return raw.replace(/「/g, '『').replace(/」/g, '』');
  }
  return raw;
}
