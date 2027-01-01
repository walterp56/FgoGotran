// FGO-specific script metadata, ruby classification, gender-control helpers,
// and official-script quote normalization for Story Library translation.

const RUBY_TOKEN = /([^〈〉\r\n]*?)〈([^〉]+)〉/g;
const TRAILING_KANJI_BASE = /([\u3400-\u9FFF\uF900-\uFAFF々〆ヶ]+(?:[ノヶ～〜・＝=\-][\u3400-\u9FFF\uF900-\uFAFF々〆ヶ]+)*[～〜]?)$/;
const TRAILING_WORD_BASE = /([^\s「」『』（）()、。！？…―\n〈〉]+)$/;
const PURE_HIRAGANA_NO_SPACE = /^[\u3040-\u309Fー・]+$/;
const PURE_HIRAGANA_SPACED = /^[\u3040-\u309Fー・\s\u3000]+$/;
const PURE_LATIN_ROMAJI_READING = /^[A-Za-z\s\u3000\-'.āīūēōĀĪŪĒŌ]+$/;
const HAS_MACRON = /[āīūēōĀĪŪĒŌ]/;
const HAS_SPACE = /[\s\u3000]/;
const KATAKANA_OR_LATIN = /[\u30A0-\u30FFA-Za-z]/;
const SPACED_ROMAJI_SYLLABLE = /^(?:a|i|u|e|o|n|k[aiueo]|s[aiueo]|shi|t[aiueo]|chi|tsu|n[aiueo]|h[aiueo]|fu|m[aiueo]|y[auo]|r[aiueo]|w[ao]|g[aiueo]|z[aiueo]|ji|d[aiueo]|b[aiueo]|p[aiueo]|ky[auo]|sh[auo]|ch[auo]|ny[auo]|hy[auo]|my[auo]|ry[auo]|gy[auo]|j[auo]|by[auo]|py[auo]|[kstnhmyrwgzdbp]?[aiueo]n|[kstnhmyrwgzdbp]?[āīūēō]|son|zen|mon|don|ton|kan|san|ran|ban|dan|gan|han|man|nan|pan|tan|wan|yan|zan|ki|ku|ke|ko|su|se|so|te|to|ni|nu|ne|no|hi|he|ho|mi|mu|me|mo|ri|ru|re|ro|gi|gu|ge|go|zu|ze|zo|de|do|bi|bu|be|bo|pi|pu|pe|po)$/i;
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
    const kind = isOrdinary
      ? 'ordinary_furigana'
      : (HAS_SPACE.test(reading) && PURE_HIRAGANA_SPACED.test(reading))
        ? 'spaced_hiragana'
        : 'foreign_or_mixed';
    const item = { full, base, reading, kind };
    if (isOrdinary) ordinary.push(item);
    else semantic.push(item);
  }
  return { ordinary, semantic };
}

function isSpacedRomajiSyllables(reading) {
  const trimmed = String(reading ?? '').trim();
  if (!/[\s\u3000\-]/.test(trimmed)) return false;
  // Ignore spaced ALL-CAPS single-letter English acronyms/emphasis like `U P D A T E` or `L A G`.
  const parts = trimmed.split(/[\s\u3000\-]+/).filter(Boolean);
  if (parts.length < 2) return false;
  if (parts.every((p) => p.length === 1 && /^[A-Z]$/.test(p))) return false;
  // Require at least 2 parts matching Japanese kana-romaji syllable shapes, and
  // at least one non-English-word syllable or >= 3 syllables so valid English
  // phrases like `no questions asked` or `Shiny Star` never false-trigger.
  if (!parts.every((p) => SPACED_ROMAJI_SYLLABLE.test(p))) return false;
  const englishStopWords = new Set(['a', 'i', 'in', 'on', 'no', 'so', 'to', 'do', 'go', 'be', 'me', 'he', 'we', 'my', 'by', 'or', 'an', 'as', 'at', 'of', 'up', 'us', 'man', 'son', 'can', 'ran', 'ban', 'fan', 'pan', 'tan', 'van', 'men', 'ten', 'zen']);
  if (parts.length === 2 && parts.every((p) => englishStopWords.has(p.toLowerCase()))) {
    // Allow 2-part pure English phrases like `no man` / `so be` in EN, while
    // still flagging `ba-ra` / `ha ya` / `so re` (handled below for CN/TW).
    return false;
  }
  return true;
}

/**
 * Detect Japanese Romaji leaked into target `〈…〉` ruby spans (e.g.
 * `〈ka na i a n ze n〉`, `〈ku o n ji〉`, `〈Mondō Muyō〉`, `〈So Re〉`,
 * `〈ba ra〉`) and self-redundant rubies (`Kuonji〈Kuonji〉`).
 *
 * Legitimate foreign/katakana rubies (where JP has katakana/Latin such as
 * `星箱〈シャイニースター〉` -> `星箱〈Shiny Star〉` or `無垢〈ピュア〉` ->
 * `无垢〈Pure〉`) are preserved without false positives.
 */
export function findRomajiRubyProblems(sourceText, targetText, locale) {
  const romaji = [];
  const redundant = [];
  const targetStr = String(targetText ?? '');
  if (!targetStr.includes('〈')) return { romaji, redundant };

  const sourceSpans = [];
  for (const m of String(sourceText ?? '').matchAll(RUBY_TOKEN)) {
    sourceSpans.push(m[2]);
  }
  const sourceHasKatakanaOrLatinRuby = sourceSpans.some((r) => KATAKANA_OR_LATIN.test(r));

  for (const match of targetStr.matchAll(RUBY_TOKEN)) {
    const before = match[1];
    const reading = match[2].trim();
    if (!reading) continue;
    const wordMatch = TRAILING_WORD_BASE.exec(before);
    const base = (wordMatch ? wordMatch[1] : before.trim()).trim();
    const spanLabel = `${base}〈${reading}〉`;

    // 1. Spaced Japanese romaji syllables (e.g. `ka na i a n ze n`, `ku o n ji`, `ba-ra`, `Ku Ma Ri`)
    if (isSpacedRomajiSyllables(reading)) {
      romaji.push(spanLabel);
      continue;
    }

    // 2. Macron romaji (e.g. `Mondō Muyō`, `ta shu ta yō`) when source has no katakana/Latin ruby
    if (HAS_MACRON.test(reading) && (!sourceHasKatakanaOrLatinRuby || locale === 'cn' || locale === 'tw')) {
      romaji.push(spanLabel);
      continue;
    }

    // 3. In CN/TW, if EVERY Japanese ruby in this row is pure hiragana (no katakana/Latin
    //    foreign loanword ruby), a pure Latin/romaji reading inside `〈…〉` (such as
    //    `久遠寺〈Kuonji〉`, `特異點〈So Re〉`, `自業自得〈jigoujitoku〉`, `不〈bu〉`) is
    //    always romanized Japanese rather than a foreign loanword.
    if (
      (locale === 'cn' || locale === 'tw') &&
      sourceSpans.length > 0 &&
      !sourceHasKatakanaOrLatinRuby &&
      PURE_LATIN_ROMAJI_READING.test(reading)
    ) {
      romaji.push(spanLabel);
      continue;
    }

    // 4. Self-redundant ruby where base and reading collapse to the exact same token
    //    (e.g. `Kuonji〈Kuonji〉` or `久远寺〈久远寺〉`).
    const normBase = base.replace(/[\s\u3000\-・·]/g, '').toLowerCase();
    const normReading = reading.replace(/[\s\u3000\-・·]/g, '').toLowerCase();
    if (normBase && normBase === normReading && (locale === 'en' || !HAS_SPACE.test(reading))) {
      redundant.push(spanLabel);
    }
  }
  return { romaji, redundant };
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
