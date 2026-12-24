// Glossary, chapter-sheet, gender metadata, and cross-server official-name
// matching for Story Library translation export and validation.

import { personMappingsFor } from './person-mappings.mjs';

export const MAX_SHIPPED_GLOSSARY_PER_ROW = 10;

export function splitAliases(value) {
  return String(value ?? '')
    .split(/[,，\n]/)
    .map((alias) => alias.trim().replace(/^[\[\]"'\s]+|[\[\]"'\s]+$/g, ''))
    .filter((alias) => alias.length >= 2);
}

// Focused Simplified -> Traditional character map covering official FGO name
// characters so we can accurately detect Traditional-rendered mainland names
// (e.g. `阿尔托莉雅` -> `阿爾托莉雅`, `达·芬奇` -> `達·芬奇`, `玛修·基列莱特` -> `瑪修·基列萊特`)
// in TW output without needing an external OpenCC dependency.
const S2T_PAIRS = [
  ['玛', '瑪'], ['尔', '爾'], ['亚', '亞'], ['贡', '貢'], ['达', '達'],
  ['莱', '萊'], ['奥', '奧'], ['龙', '龍'], ['萨', '薩'], ['库', '庫'],
  ['盖', '蓋'], ['丽', '麗'], ['丝', '絲'], ['冲', '沖'], ['总', '總'],
  ['灵', '靈'], ['装', '裝'], ['剑', '劍'], ['制', '製'], ['应', '應'],
  ['鲁', '魯'], ['卢', '盧'], ['齐', '齊'], ['骑', '騎'], ['维', '維'],
  ['泽', '澤'], ['罗', '羅'], ['无', '無'], ['万', '萬'], ['贝', '貝'],
  ['兰', '蘭'], ['苏', '蘇'], ['马', '馬'], ['克', '克'], ['温', '溫'],
  ['蒂', '蒂'], ['爱', '愛'], ['华', '華'], ['东', '東'], ['圣', '聖'],
  ['宝', '寶'], ['术', '術'], ['从', '從'], ['战', '戰'], ['卫', '衛'],
  ['宫', '宮'], ['樱', '櫻'], ['凛', '凜'], ['贞', '貞'], ['织', '織'],
  ['丰', '豐'], ['长', '長'], ['义', '義'], ['经', '經'], ['赖', '賴'],
  ['胜', '勝'], ['弹', '彈'], ['银', '銀'], ['铁', '鐵'], ['黑', '黑'],
  ['红', '紅'], ['蓝', '藍'], ['绿', '綠'], ['黄', '黃'], ['风', '風'],
  ['云', '雲'], ['雾', '霧'], ['电', '電'], ['雷', '雷'], ['飞', '飛'],
  ['鸣', '鳴'], ['鸟', '鳥'], ['鱼', '魚'], ['兽', '獸'], ['狮', '獅'],
  ['猫', '貓'], ['枪', '槍'], ['弓', '弓'], ['骑', '騎'], ['杀', '殺'],
  ['狂', '狂'], ['隐', '隱'], ['异', '異'], ['闻', '聞'], ['带', '帶'],
  ['特', '特'], ['点', '點'], ['转', '轉'], ['礼', '禮'], ['观', '觀'],
  ['测', '測'], ['算', '算'], ['器', '器'], ['学', '學'], ['国', '國'],
  ['汉', '漢'], ['满', '滿'], ['清', '清'], ['晋', '晉'], ['汉', '漢'],
  ['刘', '劉'], ['关', '關'], ['张', '張'], ['赵', '趙'], ['孙', '孫'],
  ['杨', '楊'], ['陈', '陳'], ['郑', '鄭'], ['谢', '謝'], ['韩', '韓'],
  ['冯', '馮'], ['萧', '蕭'], ['叶', '葉'], ['阎', '閻'], ['钟', '鍾'],
  ['吕', '呂'], ['卢', '盧'], ['陆', '陸'], ['贾', '賈'], ['韦', '韋'],
  ['齐', '齊'], ['严', '嚴'], ['华', '華'], ['钱', '錢'], ['许', '許'],
  ['邓', '鄧'], ['蓝', '藍'], ['乔', '喬'], ['庞', '龐'], ['赖', '賴'],
  ['龚', '龔'], ['贺', '賀'], ['万', '萬'], ['罗', '羅'], ['麦', '麥'],
  ['庄', '莊'], ['欧', '歐'], ['阳', '陽'], ['诸', '諸'], ['葛', '葛'],
  ['司', '司'], ['马', '馬'], ['夏', '夏'], ['侯', '侯'], ['东', '東'],
  ['方', '方'], ['西', '西'], ['门', '門'], ['独', '獨'], ['孤', '孤'],
  ['皇', '皇'], ['甫', '甫'], ['长', '長'], ['孙', '孫'], ['轩', '軒'],
  ['辕', '轅'], ['令', '令'], ['狐', '狐'], ['钟', '鍾'], ['离', '離'],
  ['宇', '宇'], ['文', '文'], ['慕', '慕'], ['容', '容'], ['尉', '尉'],
  ['迟', '遲'], ['申', '申'], ['屠', '屠'], ['公', '公'], ['冶', '冶'],
  ['澹', '澹'], ['台', '臺'], ['皇', '皇'], ['单', '單'], ['于', '于'],
  ['太', '太'], ['叔', '叔'], ['仲', '仲'], ['孙', '孫'], ['漆', '漆'],
  ['雕', '雕'], ['乐', '樂'], ['正', '正'], ['壤', '壤'], ['驷', '駟'],
  ['公', '公'], ['良', '良'], ['拓', '拓'], ['跋', '跋'], ['夹', '夾'],
  ['谷', '谷'], ['宰', '宰'], ['父', '父'], ['谷', '谷'], ['梁', '梁'],
  ['晋', '晉'], ['楚', '楚'], ['闫', '閆'], ['法', '法'], ['汝', '汝'],
  ['鄢', '鄢'], ['涂', '塗'], ['钦', '欽'], ['段', '段'], ['干', '干'],
  ['百', '百'], ['里', '里'], ['东', '東'], ['郭', '郭'], ['南', '南'],
  ['门', '門'], ['呼', '呼'], ['延', '延'], ['归', '歸'], ['海', '海'],
  ['羊', '羊'], ['舌', '舌'], ['微', '微'], ['生', '生'], ['岳', '岳'],
  ['帅', '帥'], ['缑', '緱'], ['亢', '亢'], ['况', '況'], ['后', '後'],
  ['有', '有'], ['琴', '琴'], ['商', '商'], ['牟', '牟'], ['佘', '佘'],
  ['佴', '佴'], ['伯', '伯'], ['赏', '賞'], ['南', '南'], ['宫', '宮'],
  ['墨', '墨'], ['哈', '哈'], ['谯', '譙'], ['笪', '笪'], ['年', '年'],
  ['爱', '愛'], ['阳', '陽'], ['佟', '佟'], ['第', '第'], ['五', '五'],
  ['言', '言'], ['福', '福'], ['艺', '藝'], ['节', '節'], ['简', '簡'],
  ['续', '續'], ['绘', '繪'], ['终', '終'], ['组', '組'], ['细', '細'],
  ['纷', '紛'], ['纪', '紀'], ['级', '級'], ['粮', '糧'], ['脑', '腦'],
  ['脸', '臉'], ['临', '臨'], ['举', '舉'], ['旧', '舊'], ['范', '範'],
  ['筑', '築'], ['签', '簽'], ['筹', '籌'], ['帮', '幫'], ['币', '幣'],
  ['广', '廣'], ['厂', '廠'], ['废', '廢'], ['库', '庫'], ['忆', '憶'],
  ['态', '態'], ['惯', '慣'], ['虑', '慮'], ['庆', '慶'], ['忧', '憂'],
  ['怜', '憐'], ['凭', '憑'], ['戏', '戲'], ['担', '擔'], ['据', '據'],
  ['挤', '擠'], ['摆', '擺'], ['拟', '擬'], ['扩', '擴'], ['携', '攜'],
  ['败', '敗'], ['敌', '敵'], ['断', '斷'], ['晓', '曉'], ['暂', '暫'],
  ['书', '書'], ['极', '極'], ['标', '標'], ['树', '樹'], ['桥', '橋'],
  ['权', '權'], ['欢', '歡'], ['气', '氣'], ['决', '決'], ['没', '沒'],
  ['泪', '淚'], ['浅', '淺'], ['汤', '湯'], ['准', '準'], ['灭', '滅'],
  ['洁', '潔'], ['浓', '濃'], ['济', '濟'], ['墙', '牆'], ['获', '獲'],
  ['环', '環'], ['产', '產'], ['画', '畫'], ['当', '當'], ['疗', '療'],
  ['发', '發'], ['盘', '盤'], ['众', '眾'], ['礼', '禮'], ['祸', '禍'],
  ['种', '種'], ['称', '稱'], ['稳', '穩'], ['穷', '窮'], ['竞', '競'],
  ['笔', '筆'], ['类', '類'], ['纸', '紙'], ['结', '結'], ['绝', '絕'],
  ['纲', '綱'], ['网', '網'], ['紧', '緊'], ['线', '線'], ['练', '練'],
  ['缩', '縮'], ['绩', '績'], ['罢', '罷'], ['声', '聲'], ['职', '職'],
  ['联', '聯'], ['聪', '聰'], ['胁', '脅'], ['脱', '脫'], ['舱', '艙'],
  // Additional unambiguous FGO servant/character name characters
  ['诺', '諾'], ['纳', '納'], ['乌', '烏'], ['伦', '倫'], ['娅', '婭'],
  ['杰', '傑'], ['内', '內'], ['费', '費'], ['机', '機'], ['凯', '凱'],
  ['远', '遠'], ['间', '間'], ['历', '歷'], ['时', '時'], ['静', '靜'],
  ['军', '軍'], ['边', '邊'], ['与', '與'], ['苍', '蒼'], ['热', '熱'],
  ['约', '約'], ['赛', '賽'], ['雏', '雛'], ['宾', '賓'], ['开', '開'],
  ['饰', '飾'], ['贵', '貴'], ['莲', '蓮'], ['为', '為'], ['难', '難'],
  ['响', '響'], ['键', '鍵'], ['领', '領'], ['萝', '蘿'], ['护', '護'],
  ['们', '們'], ['贤', '賢'], ['药', '藥'], ['鹤', '鶴'], ['岛', '島'],
  ['梦', '夢'], ['渊', '淵'], ['凤', '鳳'], ['鸦', '鴉'], ['鹰', '鷹'],
  ['双', '雙'], ['辉', '輝'], ['阴', '陰'], ['颜', '顏'], ['鲜', '鮮'],
  ['龟', '龜'], ['飘', '飄'], ['韵', '韻'], ['隐', '隱'], ['轻', '輕'],
];
const S2T_MAP = new Map(S2T_PAIRS);
const T2S_MAP = new Map(S2T_PAIRS.map(([s, t]) => [t, s]));

export function approxS2T(text) {
  return [...String(text ?? '')].map((ch) => S2T_MAP.get(ch) ?? ch).join('');
}

export function approxT2S(text) {
  return [...String(text ?? '')].map((ch) => T2S_MAP.get(ch) ?? ch).join('');
}

/**
 * Build true cross-server name leak sets strictly from reviewed TW overrides
 * where CN and TW spellings genuinely differ (lexical/phonetic difference, not
 * just Simplified vs Traditional glyph shape).
 *
 * - `cnOnlyFormsInTw`: CN-specific spellings (both raw CN and S2T-converted CN)
 *   that differ from the official TW form -> flag in TW (catches `阿爾托莉雅`,
 *   `達·芬奇`, `瑪修·基列萊特`, `希翁`, `奧伯龍`, `庫·丘林`, `梵高`, etc.)
 *   WITHOUT false-positiving on identical names like `杉谷善住坊` or `御主`.
 * - `twOnlyFormsInCn`: TW-specific spellings (both raw TW and T2S-converted TW)
 *   that differ from the official CN form -> flag in CN.
 */
export function buildCrossServerNameChecks(overrideRows) {
  const cnOnlyFormsInTw = new Map(); // badForm -> { jp, expectedTw }
  const twOnlyFormsInCn = new Map(); // badForm -> { jp, expectedCn }
  // Skip short 2-char common words that can appear as ordinary substrings in prose
  // (e.g. `雷`, `冲田`, `芬奇` is safe, `雷` is length 1 so skipped anyway).
  const safeCheckForm = (form) => form.length >= 2 && !/^[A-Za-z0-9·・\- ]+$/.test(form);

  for (const row of overrideRows ?? []) {
    if (row.length < 3) continue;
    const jp = (row[0] ?? '').trim();
    const cnRef = (row[1] ?? '').trim();
    const tw = (row[2] ?? '').trim();
    if (!jp || !cnRef || !tw) continue;
    const cnAsTrad = approxS2T(cnRef);
    const twAsSimp = approxT2S(tw);
    // If converting script produces the exact same string (e.g. `冲田总司` <-> `沖田總司`),
    // it is a pure script difference (already caught by simplified/traditional char checks),
    // NOT a divergent server-specific name.
    if (cnAsTrad === tw || twAsSimp === cnRef) continue;
    // Also skip forms where the CN form is a substring of the TW form (or vice versa)
    // to prevent self-matching on valid targets (e.g. `灵子演算器` vs `灵子演算装置`).
    if (safeCheckForm(cnRef) && !tw.includes(cnRef)) {
      cnOnlyFormsInTw.set(cnRef, { jp, expected: tw });
    }
    if (safeCheckForm(cnAsTrad) && cnAsTrad !== tw && !tw.includes(cnAsTrad)) {
      cnOnlyFormsInTw.set(cnAsTrad, { jp, expected: tw });
    }
    if (safeCheckForm(tw) && !cnRef.includes(tw)) {
      twOnlyFormsInCn.set(tw, { jp, expected: cnRef });
    }
    if (safeCheckForm(twAsSimp) && twAsSimp !== cnRef && !cnRef.includes(twAsSimp)) {
      twOnlyFormsInCn.set(twAsSimp, { jp, expected: cnRef });
    }
  }
  return { cnOnlyFormsInTw, twOnlyFormsInCn };
}

/**
 * Format gender note explicitly so agents never guess male on ungendered names.
 * Empty gender in `character_names.tsv` means unknown/non-gendered (mascots,
 * creatures, objects, staff roles) — never omit it.
 */
export function formatGenderNote(rawGender) {
  const value = String(rawGender ?? '').trim();
  if (!value) return 'gender: unknown (no gendered honorific)';
  if (value === '性別不明' || value === '性别不明') {
    return 'gender: 性別不明 (no gendered honorific)';
  }
  return 'gender: ' + value;
}

/**
 * Build a searchable, longest-match-first glossary index from loaded TSVs and
 * optional chapter ledger/sheet.
 */
export function buildGlossaryIndex({
  termsRows = [],
  namesRows = [],
  overrideRows = [],
  overlayEntries = [],
  sheet = null,
}) {
  const overrideBySource = new Map();
  const overridesList = [];
  for (const row of overrideRows) {
    if (row.length < 3 || !row[0]?.trim() || !row[2]?.trim()) continue;
    const source = row[0].trim();
    const item = { source, reference: (row[1] ?? '').trim(), traditional: row[2].trim() };
    overrideBySource.set(source, item);
    overridesList.push(item);
  }
  overridesList.sort((a, b) => b.source.length - a.source.length);

  const overlayBySource = new Map();
  for (const entry of overlayEntries) {
    if (!entry?.source?.trim() || !entry?.target?.trim()) continue;
    overlayBySource.set(entry.source.trim(), entry);
  }
  const sortedOverlay = [...overlayBySource.values()].sort(
    (a, b) => b.source.length - a.source.length);

  const namesByExact = new Map();
  const nameCandidates = [];
  for (const row of namesRows) {
    if (row.length < 6) continue;
    const [jpName, cnName, enName, , gender, aliases] = row;
    const jp = (jpName ?? '').trim();
    const cn = (cnName ?? '').trim();
    const en = (enName ?? '').trim();
    if (!jp || !cn || !en) continue;
    const needles = [jp, ...splitAliases(aliases)].filter((n) => n.length >= 2);
    const maxLen = Math.max(jp.length, ...needles.map((n) => n.length), 0);
    const rec = { jp, cn, en, gender: (gender ?? '').trim(), needles, maxLen };
    namesByExact.set(jp, rec);
    nameCandidates.push(rec);
  }
  nameCandidates.sort((a, b) => b.maxLen - a.maxLen);

  const termCandidates = [];
  for (const row of termsRows) {
    if (row.length < 6) continue;
    const [jpTerm, cnTerm, enTerm, , category, aliases] = row;
    const jp = (jpTerm ?? '').trim();
    const cn = (cnTerm ?? '').trim();
    const en = (enTerm ?? '').trim();
    if (!jp || !cn || !en) continue;
    const needles = [jp, ...splitAliases(aliases)].filter((n) => n.length >= 2);
    const maxLen = Math.max(jp.length, ...needles.map((n) => n.length), 0);
    termCandidates.push({
      jp, cn, en,
      category: (category ?? '').trim(),
      needles,
      maxLen,
    });
  }
  termCandidates.sort((a, b) => b.maxLen - a.maxLen);

  // Ungendered character target lookup (for validator honorific check).
  const ungenderedTargets = { cn: new Set(), tw: new Set(), en: new Set() };
  for (const rec of nameCandidates) {
    if (rec.gender === '' || rec.gender === '性別不明' || rec.gender === '性别不明') {
      if (rec.cn.length >= 2) ungenderedTargets.cn.add(rec.cn);
      const ov = overrideBySource.get(rec.jp);
      const twName = ov ? ov.traditional : approxS2T(rec.cn);
      if (twName.length >= 2) ungenderedTargets.tw.add(twName);
      if (rec.en.length >= 2) ungenderedTargets.en.add(rec.en);
    }
  }

  return {
    overrideBySource,
    overridesList,
    overlayBySource,
    sortedOverlay,
    namesByExact,
    nameCandidates,
    termCandidates,
    sheet,
    crossServer: buildCrossServerNameChecks(overrideRows),
    ungenderedTargets,
  };
}

const KATAKANA_LETTER = /[\u30A1-\u30FA\u30FC]/;

function hasKatakanaBoundary(text, start, end, needle) {
  if (KATAKANA_LETTER.test(needle[0])) {
    const prev = text[start - 1];
    if (prev && KATAKANA_LETTER.test(prev)) return false;
  }
  if (KATAKANA_LETTER.test(needle[needle.length - 1])) {
    const next = text[end];
    if (next && KATAKANA_LETTER.test(next)) return false;
  }
  return true;
}

function isSpanCovered(start, end, maskedSpans) {
  for (const [mStart, mEnd] of maskedSpans) {
    if (start >= mStart && end <= mEnd) return true;
  }
  return false;
}

/**
 * Find all non-covered, boundary-safe occurrences of `needle` in `text`.
 * Prevents garbage katakana substring leaks (e.g. `チン -> 陈` inside
 * `ナイチンゲール・サンタ`, or `マリー`/`オルガ` inside `オルガマリー`) while still
 * allowing separated components (e.g. `アルトリア` inside `アルトリア・キャスター`
 * when the full compound is not already matched).
 */
function findValidSpans(text, needle, maskedSpans, { checkBoundary = true } = {}) {
  const spans = [];
  if (!needle) return spans;
  let pos = text.indexOf(needle);
  while (pos >= 0) {
    const end = pos + needle.length;
    if ((!checkBoundary || hasKatakanaBoundary(text, pos, end, needle)) &&
        !isSpanCovered(pos, end, maskedSpans)) {
      spans.push([pos, end]);
    }
    pos = text.indexOf(needle, pos + 1);
  }
  return spans;
}

function recordSpans(maskedSpans, spans) {
  for (const span of spans) maskedSpans.push(span);
}

function addUnique(list, seen, entry) {
  if (!entry?.source || !entry?.target) return false;
  if (seen.has(entry.source)) return false;
  seen.add(entry.source);
  list.push(entry);
  return true;
}

/**
 * Resolve request-local glossary entries for a single row using longest-match
 * span masking and katakana boundary protection.
 *
 * Guaranteed (never evicted by the shipped-glossary cap):
 * 1. `first_person` / `second_person` mappings from `first_second_person.tsv`
 * 2. Matching `chapter-sheet.json` locked character & term entries
 * 3. Active speaker's own `character_names.tsv` / TW override entry
 * 4. Matching chapter ledger (`terms.json`) entries
 * 5. Direct `traditional_glossary_overrides.tsv` matches for `tw`
 *
 * Then longest-match-first shipped `character_names.tsv` and `term.tsv` matches
 * up to `MAX_SHIPPED_GLOSSARY_PER_ROW`.
 */
export function matchGlossaryForRow(text, speaker, locale, index) {
  const list = [];
  const seen = new Set();
  const maskedSpans = [];
  const cleanSpeaker = String(speaker ?? '').trim();

  const twTarget = (source, cn) => {
    const override = index.overrideBySource.get(source);
    if (override && (!override.reference || override.reference === cn)) {
      return { target: override.traditional, note: 'reviewed zh-Hant override' };
    }
    // Pre-convert to Traditional Chinese with a compact tag so TW batches are
    // not flooded with Simplified characters or 74-char boilerplate notes.
    return { target: approxS2T(cn), note: 's2t ref' };
  };

  const formatShipped = (source, cn, en, category, gender, includeGender) => {
    const overlay = index.overlayBySource.get(source);
    if (overlay) {
      const parts = ['chapter glossary', overlay.note];
      if (includeGender) parts.push(formatGenderNote(gender));
      return {
        source,
        target: overlay.target,
        category: overlay.category || category,
        note: parts.filter(Boolean).join('; '),
      };
    }
    const picked = locale === 'tw'
      ? twTarget(source, cn)
      : { target: locale === 'en' ? en : cn, note: '' };
    const notes = [picked.note];
    if (includeGender) notes.push(formatGenderNote(gender));
    return {
      source,
      target: picked.target,
      category,
      note: notes.filter(Boolean).join('; '),
    };
  };

  // 1. Guaranteed: first/second-person policy mappings.
  for (const entry of personMappingsFor(text, locale)) {
    addUnique(list, seen, {
      source: entry.source,
      target: entry.target,
      category: entry.category,
      note: entry.note,
      policy_id: entry.policy_id,
    });
  }

  // 2. Guaranteed: chapter-sheet.json locked character & term decisions (longest first).
  if (index.sheet) {
    const sheetChars = [...(index.sheet.characters ?? [])]
      .filter((c) => c?.jp && c?.[locale])
      .sort((a, b) => b.jp.length - a.jp.length);
    for (const ch of sheetChars) {
      const isSpeaker = ch.jp === cleanSpeaker;
      const spans = ch.jp.length >= 2 ? findValidSpans(text, ch.jp, maskedSpans) : [];
      if (isSpeaker || spans.length) {
        const shippedRec = index.namesByExact.get(ch.jp);
        const genderVal = ch.gender !== undefined ? ch.gender : (shippedRec?.gender ?? '');
        const notes = ['chapter sheet', formatGenderNote(genderVal), ch.note].filter(Boolean);
        if (addUnique(list, seen, {
          source: ch.jp,
          target: ch[locale],
          category: 'character',
          note: notes.join('; '),
        })) {
          recordSpans(maskedSpans, spans);
        }
      }
    }
    const sheetTerms = [...(index.sheet.terms ?? [])]
      .filter((t) => t?.jp && t?.[locale])
      .sort((a, b) => b.jp.length - a.jp.length);
    for (const term of sheetTerms) {
      if (term.jp.length < 2) continue;
      const spans = findValidSpans(text, term.jp, maskedSpans);
      if (spans.length) {
        if (addUnique(list, seen, {
          source: term.jp,
          target: term[locale],
          category: term.category ?? 'game_term',
          note: ['chapter sheet', term.note].filter(Boolean).join('; '),
        })) {
          recordSpans(maskedSpans, spans);
        }
      }
    }
  }

  // 3. Guaranteed: active speaker's exact entry in character_names.tsv.
  if (cleanSpeaker) {
    const speakerRec = index.namesByExact.get(cleanSpeaker);
    if (speakerRec) {
      const spans = findValidSpans(text, speakerRec.jp, maskedSpans, { checkBoundary: false });
      if (addUnique(list, seen, formatShipped(
        speakerRec.jp, speakerRec.cn, speakerRec.en, 'character', speakerRec.gender, true))) {
        recordSpans(maskedSpans, spans);
      }
    }
  }

  // 4. Guaranteed: chapter ledger (terms.json) entries (longest first).
  for (const entry of index.sortedOverlay) {
    if (entry.source.length < 2) continue;
    const spans = findValidSpans(text, entry.source, maskedSpans);
    if (spans.length) {
      const shippedRec = index.namesByExact.get(entry.source);
      const notes = ['chapter glossary', entry.note];
      if (shippedRec) notes.push(formatGenderNote(shippedRec.gender));
      if (addUnique(list, seen, {
        source: entry.source,
        target: entry.target,
        category: entry.category ?? '',
        note: notes.filter(Boolean).join('; '),
      })) {
        recordSpans(maskedSpans, spans);
      }
    }
  }

  // 5. Guaranteed for TW: direct matches from traditional_glossary_overrides.tsv
  // (longest first, span-masked & katakana-boundary safe), so names like
  // `アルトリア` match `アルトリア・キャスター` when the full compound isn't listed.
  if (locale === 'tw') {
    for (const ov of index.overridesList) {
      if (ov.source.length < 2) continue;
      const spans = findValidSpans(text, ov.source, maskedSpans);
      if (spans.length) {
        const shippedRec = index.namesByExact.get(ov.source);
        const notes = ['reviewed zh-Hant override'];
        if (shippedRec) notes.push(formatGenderNote(shippedRec.gender));
        if (addUnique(list, seen, {
          source: ov.source,
          target: ov.traditional,
          category: shippedRec ? 'character' : 'game_term',
          note: notes.join('; '),
        })) {
          recordSpans(maskedSpans, spans);
        }
      }
    }
  }

  // 6. Shipped character names & terms (longest-match-first, span-masked &
  // katakana-boundary safe, capped independently so they never evict guaranteed entries).
  let shippedAdded = 0;
  const candidates = [];
  for (const rec of index.nameCandidates) {
    if (seen.has(rec.jp)) continue;
    for (const needle of rec.needles) {
      if (text.includes(needle)) {
        candidates.push({ len: needle.length, needle, kind: 'name', rec });
        break;
      }
    }
  }
  for (const rec of index.termCandidates) {
    if (seen.has(rec.jp)) continue;
    for (const needle of rec.needles) {
      if (text.includes(needle)) {
        candidates.push({ len: needle.length, needle, kind: 'term', rec });
        break;
      }
    }
  }
  // Prefer longer exact matches; on tie, prefer character names over general terms.
  candidates.sort((a, b) => b.len - a.len || (a.kind === 'name' ? -1 : 1));
  for (const item of candidates) {
    if (shippedAdded >= MAX_SHIPPED_GLOSSARY_PER_ROW) break;
    if (seen.has(item.rec.jp)) continue;
    const spans = findValidSpans(text, item.needle, maskedSpans);
    if (!spans.length) continue;
    const entry = item.kind === 'name'
      ? formatShipped(item.rec.jp, item.rec.cn, item.rec.en, 'character', item.rec.gender, true)
      : formatShipped(item.rec.jp, item.rec.cn, item.rec.en, item.rec.category, '', false);
    if (addUnique(list, seen, entry)) {
      recordSpans(maskedSpans, spans);
      shippedAdded++;
    }
  }

  return list;
}
