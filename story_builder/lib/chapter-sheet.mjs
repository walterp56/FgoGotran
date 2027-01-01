// Chapter sheet scaffolding, batch slicing, and validation for Story Library.
//
// `chapter-sheet.json` is the chapter-local source of truth for:
// - character names + explicit gender (`男性` / `女性` / `性別不明` / `unknown`)
// - speaker -> addressee honorific/address choices
// - locked `[&male:female]` player-gender control renderings
// - chapter-specific terms, semantic ruby/wordplay, and punctuation exceptions
// - optional non-spoiler `[charaSet]` cast hints for `？？？` voice inference

import { readFile } from 'node:fs/promises';
import { stripDialogueMarker } from './dialogue-size.mjs';
import { classifyRubySpans, genderControlTokens } from './fgo-script-meta.mjs';
import { approxS2T } from './glossary-matcher.mjs';

const KATAKANA_PROPER = /[ァ-ヴー]{3,}(?:[・＝=][ァ-ヴーA-Za-z0-9]{2,})*/g;
const QUOTED_CHAPTER_TERM = /『([^『』「」。！？\r\n]{2,12})』/g;
const HONORIFIC_AFTER_NAME = /([^\s「」『』（）()、。！？…―\n]{2,12})(さん|くん|クン|ちゃん|チャン|殿|様|さま)/g;
const COMPOUND_TERM_SUFFIXES = {
  '魔術': /^[師協礼回刻戦]/,
};
const WORDPLAY_POLICY_SUMMARY =
  'For spaced_hiragana: if reading is only phonetic emphasis of the kanji, set decision: "drop" (NEVER write romaji inside 〈〉); for true double-meaning or foreign_or_mixed, lock target wording in cn/tw/en.';
const COMMON_KATAKANA_STOP = new Set([
  'マスター', 'サーヴァント', 'カルデア', 'シミュレーター', 'クラス', 'スキル',
  'バトル', 'ダメージ', 'エネルギー', 'システム', 'データ', 'ポイント',
  'タイミング', 'バランス', 'パターン', 'チャンス', 'メッセージ', 'イメージ',
  'レベル', 'タイプ', 'モード', 'ケース', 'ルート', 'ベース', 'エリア',
  'チェック', 'テスト', 'クリア', 'スタート', 'ストップ', 'リセット',
  'バレンタイン', 'チョコレート', 'チョコ', 'プレゼント',
]);

export async function loadChapterSheet(sheetPath) {
  try {
    const raw = JSON.parse(await readFile(sheetPath, 'utf8'));
    if (!raw || typeof raw !== 'object') return null;
    return raw;
  } catch (error) {
    if (error.code === 'ENOENT') return null;
    throw error;
  }
}

function defaultGenderControlLock(token) {
  if (token === '[&彼:彼女]') {
    return { cn: '[&他:她]', tw: '[&他:她]', en: '[&he:she] (or [&He:She])' };
  }
  if (token === '[&貴方:貴女]') {
    return { cn: '[&你:你]', tw: '[&你:妳]', en: '[&you:you]' };
  }
  return { cn: '', tw: '', en: '' };
}

/**
 * Deterministically scaffold `chapter-sheet.json` from a prepared chapter TSV,
 * `source-inventory.json`, glossary index, and optional raw script metadata.
 */
export function scaffoldChapterSheet({
  chapterId,
  rows,
  entries,
  inventory,
  rawMetaByScript = new Map(),
  glossaryIndex,
}) {
  const speakerCounts = new Map();
  const genderControlCounts = new Map();
  const semanticRubyCounts = new Map();
  const semanticRubyKinds = new Map();
  const katakanaCounts = new Map();
  const quotedTermCounts = new Map();
  const honorificRefs = new Map();
  const speakerAddressesMaster = new Map();
  const MASTER_ADDRESS_RE = /(?:あなた|アナタ|貴方|貴女|マスター|\[%1\]|先輩|キミ|君|お前|おまえ|お主|汝)/;
  const MASTER_ADDRESSEE_LABELS = new Set(['マスター', '[%1]', 'Master']);

  // Track exact repeated scripts and repeated long lines (>= 8 chars).
  const scriptRunCounts = new Map();
  let lastScript = null;
  for (const entry of entries) {
    if (entry.script_id !== lastScript) {
      scriptRunCounts.set(entry.script_id, (scriptRunCounts.get(entry.script_id) ?? 0) + 1);
      lastScript = entry.script_id;
    }
  }
  const repeatedScripts = [...scriptRunCounts.entries()]
    .filter(([, count]) => count > 1)
    .map(([script_id, occurrences]) => ({ script_id, occurrences }));

  const seenExactLines = new Set();
  let repeatedLongLines = 0;

  for (let i = 0; i < rows.length; i++) {
    const row = rows[i];
    const jpName = (row[0] ?? '').trim();
    const jpDialog = stripDialogueMarker(row[1] ?? '');
    const type = row[8] ?? 'dialogue';

    if (jpName) {
      speakerCounts.set(jpName, (speakerCounts.get(jpName) ?? 0) + 1);
      if (!/[？?]/.test(jpName) && MASTER_ADDRESS_RE.test(jpDialog)) {
        speakerAddressesMaster.set(jpName, (speakerAddressesMaster.get(jpName) ?? 0) + 1);
      }
    }

    if (jpDialog.length >= 8) {
      const key = `${type}\u0000${jpName}\u0000${jpDialog}`;
      if (seenExactLines.has(key)) repeatedLongLines++;
      else seenExactLines.add(key);
    }

    const fullText = jpName + '\n' + jpDialog;
    for (const token of genderControlTokens(fullText)) {
      const key = `${jpName}\u0000${token}`;
      genderControlCounts.set(key, (genderControlCounts.get(key) ?? 0) + 1);
    }

    const { semantic } = classifyRubySpans(fullText);
    for (const item of semantic) {
      semanticRubyCounts.set(item.full, (semanticRubyCounts.get(item.full) ?? 0) + 1);
      if (!semanticRubyKinds.has(item.full)) semanticRubyKinds.set(item.full, item.kind);
    }

    for (const match of jpDialog.matchAll(KATAKANA_PROPER)) {
      const word = match[0];
      if (COMMON_KATAKANA_STOP.has(word)) continue;
      if (glossaryIndex.namesByExact.has(word)) continue;
      if (glossaryIndex.overrideBySource.has(word)) continue;
      if (glossaryIndex.termCandidates.some((t) => t.needles.includes(word))) continue;
      katakanaCounts.set(word, (katakanaCounts.get(word) ?? 0) + 1);
    }

    for (const match of jpDialog.matchAll(QUOTED_CHAPTER_TERM)) {
      const term = match[1].trim();
      if (!term || /[〈〉、，…―\[\]]/.test(term)) continue;
      if (glossaryIndex.namesByExact.has(term)) continue;
      if (glossaryIndex.overrideBySource.has(term)) continue;
      if (glossaryIndex.termCandidates.some((t) => t.needles.includes(term))) continue;
      quotedTermCounts.set(term, (quotedTermCounts.get(term) ?? 0) + 1);
    }

    for (const match of jpDialog.matchAll(HONORIFIC_AFTER_NAME)) {
      const target = match[1];
      const suffix = match[2];
      const rec = glossaryIndex.namesByExact.get(target);
      if (rec) {
        const key = `${rec.jp}\u0000${suffix}`;
        honorificRefs.set(key, (honorificRefs.get(key) ?? 0) + 1);
      }
    }
  }

  // Characters table: every speaker in the chapter + explicit gender.
  const characters = [...speakerCounts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .map(([jp, count]) => {
      const rec = glossaryIndex.namesByExact.get(jp);
      const ov = glossaryIndex.overrideBySource.get(jp);
      const isMystery = /[？?]/.test(jp);
      const rawGender = rec?.gender ?? '';
      const gender = rawGender || 'unknown';
      const noGenderedHonorific = gender === 'unknown' || gender === '性別不明' || gender === '性别不明';
      let cn = rec?.cn ?? '';
      let tw = ov ? ov.traditional : (rec ? approxS2T(rec.cn) : '');
      let en = rec?.en ?? '';
      if (isMystery && !rec) {
        cn = jp;
        tw = jp;
        en = jp.replace(/？/g, '?');
      }
      return {
        jp,
        cn,
        tw,
        en,
        gender,
        count,
        ...(noGenderedHonorific ? { no_gendered_honorific: true } : {}),
        ...(isMystery ? { mystery: true } : {}),
        ...(!isMystery && (count >= 5 || speakerCounts.size <= 5) ? { voice: '' } : {}),
        source: ov ? 'official_override' : rec ? 'glossary' : isMystery ? 'mystery_label' : 'TODO_DECIDE',
      };
    });

  // Auto-populate addresses for ungendered names referenced with honorifics
  // (e.g. フォウさん -> bare 芙芙 / Fou) and top speakers addressing Master [%1].
  const addresses = [];
  const seenAddress = new Set();
  for (const [key, count] of [...honorificRefs.entries()].sort((a, b) => b[1] - a[1])) {
    const [targetJp, suffix] = key.split('\u0000');
    const rec = glossaryIndex.namesByExact.get(targetJp);
    if (!rec) continue;
    const gender = rec.gender || 'unknown';
    const isUngendered = gender === 'unknown' || gender === '性別不明' || gender === '性别不明';
    const ov = glossaryIndex.overrideBySource.get(targetJp);
    const twTarget = ov ? ov.traditional : approxS2T(rec.cn);
    const addrKey = `*->${targetJp}`;
    if (seenAddress.has(addrKey)) continue;
    seenAddress.add(addrKey);
    addresses.push({
      speaker: '*',
      addressee: targetJp,
      source_pattern: targetJp + suffix,
      count,
      gender,
      style: isUngendered
        ? 'bare name (no gendered honorific: never 先生/小姐/Mr./Ms.)'
        : 'review relationship tone (keep consistent across chapter)',
      cn: isUngendered ? rec.cn : '',
      tw: isUngendered ? twTarget : '',
      en: isUngendered ? rec.en : '',
    });
  }

  // Auto-scaffold Master second-person register locks for all speakers addressing
  // Master so CN/TW never drift between 你 and 您 mid-chapter. If a short chapter
  // (e.g. chocolate / solo interlude) has no explicit keyword hit, still scaffold
  // the top non-mystery speaker(s) so single-character chapters never lack a lock.
  const masterSpeakers = [...speakerAddressesMaster.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]));
  if (!masterSpeakers.length) {
    for (const ch of characters) {
      if (ch.mystery) continue;
      masterSpeakers.push([ch.jp, ch.count]);
      if (masterSpeakers.length >= 3) break;
    }
  }
  for (const [speaker, count] of masterSpeakers) {
    const addrKey = `${speaker}->マスター`;
    if (seenAddress.has(addrKey)) continue;
    seenAddress.add(addrKey);
    addresses.push({
      speaker,
      addressee: 'マスター',
      count,
      style: 'TODO_LOCK second-person register (CN/TW: 你 vs 您; EN: tone/title) — keep 100% consistent',
      cn: '',
      tw: '',
      en: '',
    });
  }

  // Unique [&male:female] locks per speaker.
  const gender_controls = [...genderControlCounts.entries()]
    .sort((a, b) => b[1] - a[1])
    .map(([key, count]) => {
      const [speaker, token] = key.split('\u0000');
      const defaults = defaultGenderControlLock(token);
      return {
        speaker: speaker || '(narration/choice)',
        token,
        count,
        ...defaults,
        note: defaults.cn ? 'standard lock' : 'TODO_LOCK before wave 1',
      };
    });

  // Non-trivial semantic/foreign/spaced ruby candidates (compact schema without
  // repeating verbose boilerplate notes on every row).
  const wordplay = [...semanticRubyCounts.entries()]
    .sort((a, b) => b[1] - a[1])
    .map(([jp, count]) => ({
      jp,
      count,
      kind: semanticRubyKinds.get(jp) ?? 'foreign_or_mixed',
      cn: '',
      tw: '',
      en: '',
    }));

  // Recurring unmatched katakana and bracketed (`『…』`) chapter term candidates
  // to lock into `terms` before Wave 1 so long chapters never drift mid-run.
  const candidateMap = new Map();
  for (const [jp, count] of katakanaCounts.entries()) {
    if (count >= 2) candidateMap.set(jp, { jp, count, kind: 'katakana' });
  }
  for (const [jp, count] of quotedTermCounts.entries()) {
    if (count >= 3 && !candidateMap.has(jp)) {
      candidateMap.set(jp, { jp, count, kind: 'quoted' });
    }
  }
  const unmatched_candidates = [...candidateMap.values()]
    .sort((a, b) => b.count - a.count || a.jp.localeCompare(b.jp))
    .slice(0, 40);

  // Non-spoiler cast hints from [charaSet] headers (or inventory.script_cast).
  const cast_hints = {};
  const castSource = rawMetaByScript.size
    ? [...rawMetaByScript.entries()].map(([id, meta]) => [id, meta.cast])
    : Object.entries(inventory?.script_cast ?? {});
  for (const [scriptId, list] of castSource) {
    if (Array.isArray(list) && list.length) {
      cast_hints[scriptId] = list.map((c) => typeof c === 'string' ? c : c.label);
    }
  }

  const today = new Date().toISOString().slice(0, 10).replace(/-/g, '.');
  return {
    schema_version: 2,
    chapterId,
    contentVersion: today + '.1',
    status: 'draft',
    summary: {
      rows: rows.length,
      speakers: characters.length,
      unmatched_speakers: characters.filter((c) => c.source === 'TODO_DECIDE').length,
      ungendered_speakers: characters.filter((c) => c.no_gendered_honorific).length,
      gender_control_patterns: gender_controls.length,
      semantic_ruby_patterns: wordplay.length,
      repeated_scripts: repeatedScripts,
      repeated_long_lines: repeatedLongLines,
    },
    characters,
    addresses,
    gender_controls,
    terms: [],
    wordplay_policy: WORDPLAY_POLICY_SUMMARY,
    wordplay,
    punctuation: [],
    ...(unmatched_candidates.length ? { unmatched_candidates } : {}),
    ...(Object.keys(cast_hints).length ? { cast_hints } : {}),
  };
}

const MASTER_ADDRESSEES = new Set(['マスター', '[%1]', 'Master']);

function resolveVoiceForLocale(voice, locale) {
  if (!voice) return '';
  if (typeof voice === 'string') return voice.trim();
  if (typeof voice === 'object') {
    const val = voice[locale] ?? voice.all ?? '';
    return typeof val === 'string' ? val.trim() : '';
  }
  return '';
}

/**
 * Produce a compact, token-efficient slice of `chapter-sheet.json` containing
 * ONLY the locked rules relevant to one batch (character voices, addresses,
 * gender controls, wordplay, punctuation exceptions, and non-spoiler cast hints).
 */
export function sheetSliceForBatch(sheet, { speakers, text, scriptId, locale }) {
  if (!sheet || typeof sheet !== 'object') return null;
  const speakerSet = new Set(speakers);
  const hasMystery = [...speakerSet].some((s) => /[？?]/.test(s));

  const voices = (sheet.characters ?? [])
    .filter((ch) => ch?.jp && speakerSet.has(ch.jp))
    .map((ch) => {
      const v = resolveVoiceForLocale(ch.voice, locale);
      if (!v) return null;
      return {
        speaker: ch.jp,
        ...(ch[locale] ? { target: ch[locale] } : {}),
        voice: v,
      };
    })
    .filter(Boolean);

  const addresses = (sheet.addresses ?? [])
    .filter((a) => {
      if (!a) return false;
      const spMatch = a.speaker === '*' || !a.speaker || speakerSet.has(a.speaker);
      if (!spMatch) return false;
      // Master address locks must ALWAYS accompany a speaking character (even
      // when the batch addresses Master via あなた/先輩/[%1]/omitted pronoun
      // without the literal word マスター).
      if (MASTER_ADDRESSEES.has(a.addressee)) {
        return a.speaker !== '*' || text.includes(a.addressee) || text.includes('[%1]');
      }
      return !a.addressee || speakerSet.has(a.addressee) || text.includes(a.addressee);
    })
    .map((a) => ({
      speaker: a.speaker,
      addressee: a.addressee,
      ...(a.style ? { style: a.style } : {}),
      ...(a[locale] ? { target: a[locale] } : {}),
      ...(a.note ? { note: a.note } : {}),
    }));

  const gender_controls = (sheet.gender_controls ?? [])
    .filter((g) => g?.token && g?.[locale] && text.includes(g.token))
    .map((g) => ({
      speaker: g.speaker,
      token: g.token,
      target: g[locale],
    }));

  const wordplay = (sheet.wordplay ?? [])
    .filter((w) => {
      if (!w?.jp || !text.includes(w.jp)) return false;
      if (w[locale] && String(w[locale]).trim()) return true;
      const dec = String(w.decision ?? '').trim();
      // Skip verbose generic boilerplate decisions that do not lock a concrete target.
      if (!dec) return false;
      if (dec.length > 80 && !w.cn && !w.tw && !w.en) return false;
      return true;
    })
    .map((w) => {
      const target = (w[locale] && String(w[locale]).trim()) || String(w.decision ?? '').trim();
      return {
        jp: w.jp,
        target,
        ...(!w[locale] && w.note ? { note: w.note } : {}),
      };
    });

  const punctuation = (sheet.punctuation ?? []).filter(Boolean);
  const cast_hint = hasMystery && scriptId && sheet.cast_hints?.[scriptId]
    ? sheet.cast_hints[scriptId]
    : null;

  const slice = {
    ...(voices.length ? { voices } : {}),
    ...(addresses.length ? { addresses } : {}),
    ...(gender_controls.length ? { gender_controls } : {}),
    ...(wordplay.length ? { wordplay } : {}),
    ...(punctuation.length ? { punctuation } : {}),
    ...(cast_hint ? { cast_hint_do_not_reveal_name: cast_hint } : {}),
  };
  return Object.keys(slice).length ? slice : null;
}

/**
 * Validate a translated row against locked speaker names in `chapter-sheet.json`.
 */
export function validateRowAgainstSheet(sheet, jpName, targetName, locale) {
  const errors = [];
  if (!sheet || !jpName) return errors;
  const cleanJp = jpName.trim();
  const cleanTarget = String(targetName ?? '').trim();
  for (const ch of sheet.characters ?? []) {
    if (ch?.jp?.trim() === cleanJp && ch[locale] && ch[locale].trim()) {
      if (cleanTarget !== ch[locale].trim()) {
        errors.push(`sheet-speaker-mismatch: expected ${ch[locale].trim()}`);
      }
      break;
    }
  }
  return errors;
}

function sourceContainsStandaloneSheetTerm(sourceText, jp, allSheetTerms) {
  const suffixBlock = COMPOUND_TERM_SUFFIXES[jp];
  const longerTerms = allSheetTerms.filter((t) => t.length > jp.length && t.includes(jp));
  let pos = sourceText.indexOf(jp);
  while (pos >= 0) {
    const after = sourceText.slice(pos + jp.length);
    const blockedBySuffix = Boolean(suffixBlock && suffixBlock.test(after));
    const insideLonger = longerTerms.some((longer) => {
      const offset = longer.indexOf(jp);
      const start = pos - offset;
      return start >= 0 && sourceText.slice(start, start + longer.length) === longer;
    });
    if (!blockedBySuffix && !insideLonger) return true;
    pos = sourceText.indexOf(jp, pos + 1);
  }
  return false;
}

function englishTermMatchesTarget(targetLower, alt) {
  const low = alt.toLowerCase();
  if (targetLower.includes(low)) return true;
  // Accept standard English plural inflections (e.g. Singularity -> Singularities,
  // Servant -> Servants, Command Spell -> Command Spells, Box -> Boxes).
  if (/[bcdfghjklmnpqrstvwxz]y$/i.test(low)) {
    if (targetLower.includes(low.slice(0, -1) + 'ies')) return true;
  } else if (/(?:s|x|z|ch|sh)$/i.test(low)) {
    if (targetLower.includes(low + 'es')) return true;
  } else if (/[a-z]$/i.test(low)) {
    if (targetLower.includes(low + 's')) return true;
  }
  return false;
}

function normalizeGenderControlToken(token, locale) {
  const m = /^\[&([^:\]]*):([^\]]*)\]$/.exec(String(token ?? ''));
  if (!m) return String(token ?? '').toLowerCase();
  const normSide = (side) => {
    const s = side.trim().toLowerCase();
    return locale === 'en' ? s.replace(/^-+/, '') : s;
  };
  return `[&${normSide(m[1])}:${normSide(m[2])}]`;
}

/**
 * Advisory compliance check against locked `chapter-sheet.json` terms and
 * gender controls (emits warnings for QA review without false-blocking edge phrasing).
 */
export function validateSheetAdvisory(sheet, sourceText, targetText, locale) {
  const warnings = [];
  if (!sheet || typeof sheet !== 'object') return warnings;
  const targetLower = String(targetText ?? '').toLowerCase();
  const allSheetTerms = (sheet.terms ?? [])
    .map((t) => String(t?.jp ?? '').trim())
    .filter((jp) => jp.length >= 2);

  for (const term of sheet.terms ?? []) {
    const jp = String(term?.jp ?? '').trim();
    const rawTarget = String(term?.[locale] ?? '').trim();
    if (jp.length < 2 || !rawTarget) continue;
    if (!sourceText.includes(jp)) continue;
    if (!sourceContainsStandaloneSheetTerm(sourceText, jp, allSheetTerms)) continue;
    // Allow slash-separated alternatives (e.g. `御主酱／你` or `A / B`) and strip parenthetical notes.
    const alts = rawTarget
      .replace(/[（(][^）)]*[）)]/g, '')
      .split(/[/／|]/)
      .map((s) => s.trim())
      .filter(Boolean);
    const matched = alts.some((alt) =>
      locale === 'en' ? englishTermMatchesTarget(targetLower, alt) : targetLower.includes(alt.toLowerCase())
    );
    if (alts.length && !matched) {
      warnings.push(`sheet-term-missed: ${jp} -> ${rawTarget}`);
    }
  }

  const targetGenderControls = (String(targetText ?? '').match(/\[&[^:\]]*:[^\]]*\]/g) ?? [])
    .map((tok) => normalizeGenderControlToken(tok, locale));

  for (const gc of sheet.gender_controls ?? []) {
    const token = String(gc?.token ?? '').trim();
    const rawTarget = String(gc?.[locale] ?? '').trim();
    if (!token || !rawTarget || !sourceText.includes(token)) continue;
    // Extract exact `[&...]` lock token(s) from the sheet value (supports e.g. `[&he:she] (or [&He:She])`).
    const lockedTokens = rawTarget.match(/\[&[^:\]]*:[^\]]*\]/g);
    if (!lockedTokens?.length) continue;
    const matched = lockedTokens.some((tok) => {
      if (targetLower.includes(tok.toLowerCase())) return true;
      const normLocked = normalizeGenderControlToken(tok, locale);
      return targetGenderControls.includes(normLocked);
    });
    if (!matched) {
      warnings.push(`sheet-gender-control-drift: ${token} -> ${lockedTokens.join(' / ')}`);
    }
  }

  return warnings;
}
