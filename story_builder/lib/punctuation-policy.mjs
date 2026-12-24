// Locale punctuation and quote policy shared by the story validator.
// Keep this deterministic: it reports problems, it never rewrites the target.

const ASCII_SENTENCE_PUNCTUATION_NEAR_HAN =
  /(?:\p{Script=Han}[,.!?;:]|[,\.!?;:]\p{Script=Han})/u;
// Standard Latin honorific/title abbreviations immediately before Han names
// (e.g. `Ms.克蘭`, `Dr.羅曼`, `Mr.福爾摩斯`) use an ASCII period by official FGO convention.
const LATIN_TITLE_ABBREV_BEFORE_HAN =
  /\b(?:Mr|Ms|Mrs|Miss|Dr|St|Prof|Jr|Sr)\.(?=\s*\p{Script=Han})/gu;
const ASCII_ELLIPSIS_NEAR_HAN =
  /(?:\p{Script=Han}\.\.\.|\.\.\.\p{Script=Han})/u;
const FULLWIDTH_CHINESE_PUNCTUATION = /[，。！？：；、]|……/u;
const LINE_RULE_BAR = '\u2015';

function count(value, character) {
  return [...value].filter((item) => item === character).length;
}

/**
 * @param {'cn'|'tw'|'en'} locale
 * @param {string} sourceText visible source text for one row
 * @param {string} targetText visible target text for one row
 */
export function punctuationProblems(locale, sourceText, targetText) {
  const errors = [];
  const warnings = [];

  if (locale === 'cn' || locale === 'tw') {
    if (/[「」]/u.test(targetText)) {
      errors.push(`japanese-corner-quote-in-${locale}`);
    }
    if (count(targetText, '『') !== count(targetText, '』')) {
      warnings.push('unbalanced-corner-quote');
    }
    if (ASCII_ELLIPSIS_NEAR_HAN.test(targetText)) {
      warnings.push('ascii-ellipsis-in-chinese');
    }
    const asciiCheckText = targetText.replace(LATIN_TITLE_ABBREV_BEFORE_HAN, (m) => m.slice(0, -1));
    if (ASCII_SENTENCE_PUNCTUATION_NEAR_HAN.test(asciiCheckText)) {
      warnings.push('ascii-punctuation-in-chinese');
    }
  } else if (locale === 'en') {
    if (/[「」『』]/u.test(targetText)) {
      errors.push('japanese-corner-quote-in-en');
    }
    if (FULLWIDTH_CHINESE_PUNCTUATION.test(targetText)) {
      warnings.push('fullwidth-punctuation-in-english');
    }
    if (/\.{4,}/.test(targetText)) {
      warnings.push('multi-dot-ellipsis-in-english');
    }
  }

  if (count(sourceText, LINE_RULE_BAR) !== count(targetText, LINE_RULE_BAR)) {
    warnings.push('line-rule-bars-changed');
  }

  return { errors, warnings };
}
