// Official Atlas regional script pre-fill (User Option A).
//
// Before spending AI tokens on a locale, checks whether Atlas Academy already
// ships complete official scripts for that region (CN / TW / NA). If complete
// and structurally aligned 1-to-1 with the canonical JP TSV, normalizes
// quotation marks to the Story Library locale policy (e.g. CN/TW 「」 -> 『』)
// and writes a validated response JSON ready for `check` and `apply`.
//
// Each locale is evaluated independently: e.g. if an interlude has official
// TW and NA scripts on Atlas while CN is 404, TW and EN are prefilled at zero
// AI cost and only CN is sent to the translation agent.

import { createHash } from 'node:crypto';
import { mkdir, readFile, rename, writeFile } from 'node:fs/promises';
import { dirname, join } from 'node:path';
import { parseLocalizedScript } from './localized-script.mjs';
import { stripDialogueMarker } from './dialogue-size.mjs';
import { normalizeOfficialQuotes } from './fgo-script-meta.mjs';

const LOCALE_TO_REGION = { cn: 'CN', tw: 'TW', en: 'NA' };
const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

async function writeFileAtomic(filePath, content) {
  await mkdir(dirname(filePath), { recursive: true });
  const tmp = `${filePath}.tmp-${process.pid}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
  await writeFile(tmp, content, 'utf8');
  await rename(tmp, filePath);
}

export function regionScriptUrl(jpUrl, region, scriptId) {
  const url = new URL(jpUrl);
  url.pathname = url.pathname.replace(/^\/JP\//, '/' + region + '/');
  if (!url.pathname.endsWith('/' + scriptId + '.txt')) {
    throw new Error('Unexpected Atlas script URL for ' + scriptId + ': ' + jpUrl);
  }
  return url.href;
}

async function fetchOrReadCachedScript(url, cachePath, { refresh = false, dryRun = false } = {}) {
  if (!refresh) {
    try {
      const text = await readFile(cachePath, 'utf8');
      return { url, text, sha256: sha256(Buffer.from(text)), cached: true };
    } catch {
      // fetch below
    }
  }
  let response;
  let lastError;
  for (let attempt = 0; attempt < 2; attempt++) {
    try {
      response = await fetch(url, {
        redirect: 'error',
        signal: AbortSignal.timeout(30_000),
      });
      if (response.ok || (response.status >= 400 && response.status < 500 && response.status !== 429)) {
        break;
      }
      lastError = new Error('HTTP ' + response.status + ' for ' + url);
    } catch (error) {
      lastError = error;
    }
    if (attempt === 0) await new Promise((r) => setTimeout(r, 1500));
  }
  if (!response?.ok) throw lastError ?? new Error('Fetch failed for ' + url);
  const bytes = Buffer.from(await response.arrayBuffer());
  const text = bytes.toString('utf8');
  if (!dryRun) {
    await writeFileAtomic(cachePath, text);
  }
  return { url, text, sha256: sha256(bytes), cached: false };
}

/**
 * Align one locale's official Atlas scripts against canonical JP rows & entries,
 * normalizing quotes to Story Library locale policy (Option A).
 *
 * Pure function (accepts pre-parsed `scriptsById` Map<scriptId, { entries, error? }>)
 * so it can be unit-tested offline without network access.
 */
export function alignOfficialLocale({
  locale,
  rows,
  entries,
  scriptsById,
  validateRow,
  hybrid = false,
}) {
  const region = LOCALE_TO_REGION[locale];
  const translations = [];
  const failures = [];
  const validationErrors = [];
  const scriptStats = new Map();
  const ensureScriptStat = (scriptId) => {
    let stat = scriptStats.get(scriptId);
    if (!stat) {
      stat = { total: 0, valid: 0, failures: 0, validationErrors: 0, identical: 0, items: [] };
      scriptStats.set(scriptId, stat);
    }
    return stat;
  };
  let identicalCount = 0;
  let quotesNormalized = 0;

  for (let index = 0; index < rows.length; index++) {
    const row = rows[index];
    const entry = entries[index];
    const sStat = ensureScriptStat(entry.script_id);
    sStat.total++;
    const script = scriptsById.get(entry.script_id);
    if (!script || script.error) {
      sStat.failures++;
      failures.push({
        entry_id: entry.entry_id,
        script_id: entry.script_id,
        reason: script?.error ?? 'missing_region_script',
      });
      continue;
    }
    const target = script.entries[entry.position - 1];
    if (!target) {
      sStat.failures++;
      failures.push({
        entry_id: entry.entry_id,
        script_id: entry.script_id,
        reason: 'missing_entry_at_position_' + entry.position,
      });
      continue;
    }
    const jpName = (row[0] ?? '').trim();
    const jpDialog = stripDialogueMarker(row[1] ?? '');
    const jpType = row[8] ?? '';
    if (target.type !== jpType) {
      sStat.failures++;
      failures.push({
        entry_id: entry.entry_id,
        script_id: entry.script_id,
        reason: `type_mismatch (${target.type} != ${jpType})`,
      });
      continue;
    }
    const rawName = (target.name ?? '').trim();
    const rawDialog = stripDialogueMarker(target.dialog ?? '').trim();
    if (!rawDialog) {
      sStat.failures++;
      failures.push({ entry_id: entry.entry_id, script_id: entry.script_id, reason: 'empty_dialog' });
      continue;
    }
    if (!!jpName !== !!rawName) {
      sStat.failures++;
      failures.push({ entry_id: entry.entry_id, script_id: entry.script_id, reason: 'name_presence_mismatch' });
      continue;
    }
    const normName = normalizeOfficialQuotes(locale, rawName).trim();
    const normDialog = normalizeOfficialQuotes(locale, rawDialog).trim();
    if (normName !== rawName || normDialog !== rawDialog) quotesNormalized++;
    if (rawName === jpName && rawDialog === jpDialog) {
      identicalCount++;
      sStat.identical++;
    }

    const item = { entry_id: entry.entry_id, name: normName, dialog: normDialog };
    if (validateRow) {
      const check = validateRow(row, item);
      if (check.errors.length) {
        sStat.validationErrors++;
        validationErrors.push({
          entry_id: entry.entry_id,
          jp_name: jpName,
          jp_dialog: jpDialog,
          official_name: normName,
          official_dialog: normDialog,
          problems: check.errors,
        });
        continue;
      }
    }
    sStat.valid++;
    sStat.items.push(item);
    translations.push(item);
  }

  const identicalRatio = rows.length ? identicalCount / rows.length : 0;
  const suspiciousJpFallback = rows.length > 5 && identicalRatio >= 0.98;
  const totalAligned = translations.length + validationErrors.length;
  const aligned =
    failures.length === 0 &&
    !suspiciousJpFallback &&
    totalAligned === rows.length;
  const ok = aligned && validationErrors.length === 0;

  // Script-level hybrid eligibility: only scripts where 100% of rows aligned
  // cleanly with zero failures, zero validation errors, and no JP fallback are
  // eligible for hybrid prefill (preserving whole-script dialogue integrity).
  const cleanOfficialScripts = [];
  const aiNeededScripts = [];
  const hybridTranslations = [];
  let cleanOfficialRows = 0;
  let aiNeededRows = 0;
  for (const [scriptId, stat] of scriptStats.entries()) {
    const scriptJpFallback = stat.total > 5 && (stat.identical / stat.total) >= 0.98;
    const isScriptClean =
      stat.failures === 0 &&
      stat.validationErrors === 0 &&
      stat.valid === stat.total &&
      !scriptJpFallback;
    if (isScriptClean) {
      cleanOfficialScripts.push(scriptId);
      cleanOfficialRows += stat.valid;
      hybridTranslations.push(...stat.items);
    } else {
      aiNeededScripts.push(scriptId);
      aiNeededRows += stat.total;
    }
  }

  // Collapse repeated per-row script failures (e.g. 325 rows hitting HTTP 404 on
  // the same script) into one summary record per (script_id, reason) so the
  // coordinator's context is never flooded by hundreds of identical 404 lines.
  const groupedFailures = new Map();
  for (const item of failures) {
    const key = `${item.script_id}\u0000${item.reason}`;
    const existing = groupedFailures.get(key);
    if (existing) {
      existing.affected_rows++;
    } else {
      groupedFailures.set(key, {
        script_id: item.script_id,
        reason: item.reason,
        affected_rows: 1,
        first_entry_id: item.entry_id,
      });
    }
  }
  const compactFailures = [...groupedFailures.values()];

  // When every row aligns 1-to-1 with Atlas and only a small fraction (<10%)
  // fails a structural check (commonly `[&male:female]` dropped by official
  // CN/TW/NA scripts), keep all clean official rows and emit a tiny fixup list
  // instead of discarding 99% of an official chapter.
  const usableWithFixups =
    aligned &&
    !ok &&
    translations.length > 0 &&
    validationErrors.length <= Math.max(10, Math.floor(rows.length * 0.1));

  const hybridEligible =
    !ok &&
    !usableWithFixups &&
    !suspiciousJpFallback &&
    cleanOfficialScripts.length > 0;
  const hybridActive = Boolean(hybrid && hybridEligible);

  return {
    locale,
    region,
    status: ok
      ? 'official_complete'
      : usableWithFixups
        ? 'official_with_fixups'
        : hybridActive
          ? 'official_hybrid'
          : 'needs_ai',
    ok,
    usable_with_fixups: usableWithFixups,
    hybrid_eligible: hybridEligible,
    hybrid_applied: hybridActive,
    aligned,
    rows: rows.length,
    matched_rows: totalAligned,
    valid_official_rows: translations.length,
    clean_official_scripts: cleanOfficialScripts,
    clean_official_rows: cleanOfficialRows,
    ai_needed_scripts: aiNeededScripts,
    ai_needed_rows: aiNeededRows,
    quotes_normalized: quotesNormalized,
    identical_to_jp_ratio: +identicalRatio.toFixed(4),
    suspicious_jp_fallback: suspiciousJpFallback,
    failure_count: failures.length,
    failed_scripts: compactFailures.length,
    failures: compactFailures.slice(0, 20),
    validation_error_count: validationErrors.length,
    validation_errors: validationErrors.slice(0, 20),
    translations: hybridActive ? hybridTranslations : translations,
    fixups: hybridActive ? [] : validationErrors,
  };
}

/**
 * Fetch Atlas scripts for one locale, align against the prepared JP chapter,
 * validate, and (unless `dryRun`) write `responses/official-<locale>.json`.
 */
export async function prefillOfficialLocale({
  chapterId,
  eventId,
  locale,
  rows,
  entries,
  inventory,
  workDir,
  validateRow,
  refresh = false,
  dryRun = false,
  hybrid = false,
}) {
  const region = LOCALE_TO_REGION[locale];
  const byScript = new Map();
  for (const occurrence of inventory.script_occurrences ?? []) {
    if (!byScript.has(occurrence.script_id)) {
      byScript.set(occurrence.script_id, occurrence.script_url);
    }
  }
  const scriptsById = new Map();
  const sourceHashes = {};
  for (const [scriptId, jpUrl] of [...byScript.entries()].sort()) {
    if (!jpUrl) {
      scriptsById.set(scriptId, { error: 'no_jp_script_url', entries: [] });
      continue;
    }
    const url = regionScriptUrl(jpUrl, region, scriptId);
    const cachePath = join(workDir, 'sources', chapterId, region, scriptId + '.txt');
    try {
      const fetched = await fetchOrReadCachedScript(url, cachePath, { refresh, dryRun });
      sourceHashes[scriptId] = fetched.sha256;
      scriptsById.set(scriptId, {
        url,
        entries: parseLocalizedScript(scriptId, fetched.text),
      });
    } catch (error) {
      scriptsById.set(scriptId, { url, error: error.message, entries: [] });
    }
  }

  const result = alignOfficialLocale({
    locale,
    rows,
    entries,
    scriptsById,
    validateRow,
    hybrid,
  });

  let responsePath = null;
  let fixupsPath = null;
  if ((result.ok || result.usable_with_fixups || result.hybrid_applied) && !dryRun) {
    const locDir = join(workDir, chapterId, 'translation', locale);
    const respDir = join(locDir, 'responses');
    responsePath = join(respDir, `official-${locale}.json`);
    const usedHashes = result.hybrid_applied
      ? Object.fromEntries(result.clean_official_scripts.map((id) => [id, sourceHashes[id]]).filter(([, h]) => Boolean(h)))
      : sourceHashes;
    const payload = {
      event_id: eventId,
      chapter_id: chapterId,
      locale,
      provenance: {
        source: result.hybrid_applied ? 'atlas_official_hybrid' : 'atlas_official',
        region,
        quotes_normalized: result.quotes_normalized,
        retrieved_at_utc: new Date().toISOString(),
        ...(result.hybrid_applied
          ? {
              clean_official_scripts: result.clean_official_scripts,
              ai_needed_scripts: result.ai_needed_scripts,
            }
          : {}),
        script_sha256: usedHashes,
      },
      translations: result.translations,
      term_proposals: [],
    };
    await writeFileAtomic(responsePath, JSON.stringify(payload, null, 2) + '\n');
    if (result.fixups.length) {
      fixupsPath = join(locDir, 'official-fixups.json');
      await writeFileAtomic(fixupsPath, JSON.stringify({
        chapter_id: chapterId,
        locale,
        region,
        instructions: 'Patch ONLY these structural mismatches (keeping official wording intact) into responses/official-fixups-' + locale + '.json so check/apply pass.',
        fixups: result.fixups,
      }, null, 2) + '\n');
    }
  }

  const { translations: _omitted, fixups: _omittedFixups, ...summary } = result;
  return { ...summary, response_path: responsePath, fixups_path: fixupsPath };
}
