import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { parseTsv } from './story-catalog.mjs';

const scriptDir = dirname(fileURLToPath(import.meta.url));
const policyPath = join(scriptDir, '..', '..', 'term_builder', 'first_second_person.tsv');

function boundaryAfter(text, index) {
  const next = text[index];
  if (next === undefined) return true;
  if (/\s/.test(next)) return true;
  if ('、。，,！!？?；;：:…‥—―─━「」『』（）()【】[]'.includes(next)) return true;
  return /^(ながら|ならば|である|だった|自身|自ら|には|にも|では|から|まで|より|こそ|しか|だけ|さえ|って|とて|なら|です|じゃ|たち|達|めら|など|なんて|ら|等|は|が|の|を|に|へ|で|と|も|だ|め)/.test(text.slice(index));
}

const YO_VERB_AFTER = /^(?:っ[てた]|り|る|れ|ら|す|計|分|裕|暇|韻|波|命|生|熱|力|地|白|剰|談)/;

function isStandalone(text, start, end, kind, source = '') {
  const previous = text[start - 1];
  if (previous !== undefined && /[\u3400-\u9fff\uf900-\ufaff\u3040-\u30ff\uff66-\uff9dA-Za-z0-9]/.test(previous)) return false;
  // `余っていた` / `余った` / `余り` / `余る` is the verb 余る (be left over),
  // NOT the archaic first-person pronoun `余`.
  if (source === '余' && YO_VERB_AFTER.test(text.slice(end))) return false;
  if (!boundaryAfter(text, end)) return false;
  // `卿` is also a historical title in names. The shared app detector applies
  // the same standalone rule there; keep the data policy aligned.
  if (kind === 'standalone_second_person' && text.slice(start, end) === '卿') return true;
  return true;
}

function loadRules() {
  const rows = parseTsv(readFileSync(policyPath, 'utf8'));
  const header = rows[0];
  const at = (name) => header.indexOf(name);
  return rows.slice(1).filter((row) => row[at('policy_id')]).map((row) => ({
    policyId: row[at('policy_id')].trim(),
    kind: row[at('kind')].trim(),
    sourceForms: row[at('source_forms')].split('|').map((value) => value.trim()).filter(Boolean),
    cnTarget: row[at('cn_target')].trim(),
    twTarget: row[at('tw_target')].trim(),
    enMode: row[at('en_mode')].trim(),
    detection: row[at('detection')].trim(),
    note: row[at('note')]?.trim() ?? '',
  }));
}

const rules = loadRules();

/**
 * Return the policy mappings hit by one row. The dialogue agent only sees
 * request-local mappings, never the whole table.
 */
export function personMappingsFor(text, locale) {
  if (!text || locale === 'en') return [];
  const found = [];
  const seen = new Set();
  for (const rule of rules) {
    for (const source of rule.sourceForms) {
      let start = text.indexOf(source);
      while (start >= 0) {
        const end = start + source.length;
        // Skip `手前〈てめえ〉` (humble/rough self-reference "my own", NOT hostile
        // second-person `てめえ -> 你这混蛋`).
        const isSelfTemeeRuby =
          rule.policyId === 'second_person.temee' &&
          start >= 3 &&
          text.slice(start - 3, start) === '手前〈';
        const accepted = !isSelfTemeeRuby && (
          rule.detection === 'substring' ||
          isStandalone(text, start, end, rule.detection, source)
        );
        if (accepted && !seen.has(source)) {
          seen.add(source);
          found.push({
            source,
            target: locale === 'tw' ? rule.twTarget : rule.cnTarget,
            category: rule.kind,
            policy_id: rule.policyId,
            note: rule.note,
          });
        }
        start = text.indexOf(source, start + 1);
      }
    }
  }
  return found;
}

export const personPolicyVersion = '2026.12.05.1';
