import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, rename, rm, rmdir, stat, writeFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { japaneseTsv, parseJapaneseScript } from './japanese-script.mjs';
import { parseTsv } from './lib/story-catalog.mjs';
import { dialogueSizeOf, stripDialogueMarker } from './lib/dialogue-size.mjs';
import { extractRawScriptMeta } from './lib/fgo-script-meta.mjs';
import { approxS2T } from './lib/glossary-matcher.mjs';
import { loadGapFillSources } from './lib/gap-fill.mjs';
import { requireGate } from './lib/workflow-gates.mjs';

const atlas = 'https://api.atlasacademy.io';
const atlasEventIndex = atlas + '/export/JP/nice_event.json';
const atlasWarIndex = atlas + '/export/JP/nice_war.json';
const atlasServantIndex = atlas + '/export/JP/basic_servant.json';
const atlasInterludeWarId = 1003;
const atlasScriptHost = 'static.atlasacademy.io';
const defaultWork = fileURLToPath(new URL('./work/', import.meta.url));
const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');
const json = (value) => JSON.stringify(value, null, 2) + '\n';
const positiveInteger = (value) => Number.isSafeInteger(value) && value > 0;
const validScriptId = (id) => typeof id === 'string' && /^\d{1,32}$/.test(id);
const utf8 = new TextDecoder('utf-8', { fatal: true });
const usage = 'Usage: node story-library.mjs lookup "<JP chapter name>"\n' +
  '       node story-library.mjs lookup --war "<JP chapter name>"\n' +
  '       node story-library.mjs lookup --interlude "<JP interlude or servant name>"\n' +
  '       node story-library.mjs lookup --chocolate "<servant or CE name>"\n' +
  '       node story-library.mjs verify-atlas <chapter-id> [work-dir]\n' +
  '       node story-library.mjs prepare <event-id> [work-dir]\n' +
  '       node story-library.mjs prepare --war <war-id> [work-dir]\n' +
  '       node story-library.mjs prepare --interlude <quest-id> [work-dir]\n' +
  '       node story-library.mjs prepare --chocolate <servant-id> [work-dir]\n' +
  '       node story-library.mjs refresh <chapter-id> [work-dir]\n' +
  '       node story-library.mjs stage <chapter-id> [work-dir]\n' +
  '       node story-library.mjs inventory <chapter-id> [work-dir]\n' +
  '       node story-library.mjs build <chapter-id> <local-source-dir> [work-dir]\n' +
  '       node story-library.mjs size-tokens <chapter-id> [work-dir]';

function scriptUrl(scriptId, value) {
  if (typeof value !== 'string' || !value) {
    throw new Error('Atlas script ' + scriptId + ' has no source URL');
  }
  const url = new URL(value);
  if (url.protocol !== 'https:' || url.host !== atlasScriptHost ||
    !url.pathname.endsWith('/' + scriptId + '.txt')) {
    throw new Error('Atlas script ' + scriptId + ' does not resolve to its ' + atlasScriptHost + ' URL');
  }
  return url.href;
}

/**
 * Some event wars expose the same story twice under a second "alternate" quest
 * id. Keep the canonical quest (the one referenced by progression when
 * possible; otherwise the lower id) and record the excluded duplicate.
 */
export function canonicalQuestsForWar(war, { questTypes = null } = {}) {
  const quests = (war.spots ?? []).flatMap((spot) => spot.quests ?? [])
    .filter((quest) => !questTypes || questTypes.has(quest.type));
  const referenced = new Set();
  for (const quest of quests) {
    for (const condition of quest.releaseConditions ?? []) {
      if (condition?.type === 'questClear') referenced.add(condition.targetId);
    }
  }
  const groups = new Map();
  for (const quest of quests) {
    const hasScripts = (quest.phaseScripts ?? []).some((phase) =>
      (phase.scripts ?? []).some((script) => script.scriptId && script.scriptId !== 'NONE'));
    if (!hasScripts) continue;
    const signature = JSON.stringify([
      String(quest.name ?? ''),
      (quest.phaseScripts ?? []).map((phase) => [
        phase.phase,
        (phase.scripts ?? []).map((script) => script.scriptId),
      ]),
    ]);
    const group = groups.get(signature) ?? [];
    group.push(quest);
    groups.set(signature, group);
  }
  const excluded = [];
  const excludedIds = new Set();
  for (const group of groups.values()) {
    if (group.length < 2) continue;
    const ordered = [...group].sort((a, b) =>
      Number(referenced.has(b.id)) - Number(referenced.has(a.id)) || a.id - b.id);
    const kept = ordered[0];
    for (const quest of ordered.slice(1)) {
      excludedIds.add(quest.id);
      excluded.push({
        quest_id: quest.id,
        kept_quest_id: kept.id,
        script_ids: [...new Set((quest.phaseScripts ?? []).flatMap((phase) =>
          (phase.scripts ?? []).map((script) => script.scriptId)))].sort(),
      });
    }
  }
  return { quests: quests.filter((quest) => !excludedIds.has(quest.id)), excluded };
}

function warOccurrences(war, { questTypes = null, questSelection = null } = {}) {
  const occurrences = [];
  if (war.scriptId && war.scriptId !== 'NONE') {
    occurrences.push({
      war_id: war.id, quest_id: null, phase: null, script_slot: 1,
      script_id: war.scriptId, script_url: scriptUrl(war.scriptId, war.script),
    });
  }
  const selection = questSelection ?? canonicalQuestsForWar(war, { questTypes });
  const quests = selection.quests;
  for (const quest of quests) {
    for (const phase of quest.phaseScripts) {
      for (const [index, script] of phase.scripts.entries()) {
        if (script.scriptId === 'NONE') continue;
        occurrences.push({
          war_id: war.id,
          quest_id: quest.id,
          phase: phase.phase,
          script_slot: index + 1,
          script_id: script.scriptId,
          script_url: scriptUrl(script.scriptId, script.script),
        });
      }
    }
  }
  return occurrences;
}

const interludeServantConditions = new Set(['svtGet', 'svtFriendship']);

function interludeServantId(quest) {
  const ids = [...new Set((quest.releaseConditions ?? [])
    .filter((condition) => interludeServantConditions.has(condition.type) &&
      positiveInteger(condition.targetId))
    .map((condition) => condition.targetId))];
  return ids.length === 1 ? ids[0] : null;
}

let localServantMapsPromise = null;

async function loadLocalServantNameMaps() {
  if (!localServantMapsPromise) {
    localServantMapsPromise = (async () => {
      const byJp = new Map();
      const byNorm = new Map();
      const twOverrides = new Map();
      try {
        const namesPath = fileURLToPath(new URL('../term_builder/character_names.tsv', import.meta.url));
        for (const row of parseTsv(await readFile(namesPath, 'utf8')).slice(1)) {
          if (row.length < 3) continue;
          const jp = String(row[0] ?? '').trim();
          const cn = String(row[1] ?? '').trim();
          const en = String(row[2] ?? '').trim();
          if (!jp) continue;
          const entry = { cn, en };
          if (!byJp.has(jp)) byJp.set(jp, entry);
          const norm = titleKey(jp);
          if (norm && !byNorm.has(norm)) byNorm.set(norm, entry);
          for (const alias of String(row[5] ?? '').split(',').map((s) => s.trim()).filter(Boolean)) {
            if (!byJp.has(alias)) byJp.set(alias, entry);
            const anorm = titleKey(alias);
            if (anorm && !byNorm.has(anorm)) byNorm.set(anorm, entry);
          }
        }
      } catch {
        // Optional local glossary table; ignore if absent.
      }
      try {
        const ovPath = fileURLToPath(new URL('../term_builder/traditional_glossary_overrides.tsv', import.meta.url));
        for (const row of parseTsv(await readFile(ovPath, 'utf8')).slice(1)) {
          if (row.length < 3) continue;
          const jp = String(row[0] ?? '').trim();
          const tw = String(row[2] ?? '').trim();
          if (jp && tw && !twOverrides.has(jp)) twOverrides.set(jp, tw);
        }
      } catch {
        // Optional traditional override table; ignore if absent.
      }
      return { byJp, byNorm, twOverrides };
    })();
  }
  return localServantMapsPromise;
}

export function fillServantNamesFromGlossary(atlasNames, maps) {
  const out = {
    jp: String(atlasNames?.jp ?? '').trim(),
    cn: String(atlasNames?.cn ?? '').trim(),
    tw: String(atlasNames?.tw ?? '').trim(),
    en: String(atlasNames?.en ?? '').trim(),
  };
  if (out.jp && maps) {
    const rec = maps.byJp?.get(out.jp) ?? maps.byNorm?.get(titleKey(out.jp));
    const twOv = maps.twOverrides?.get(out.jp);
    // Prefer our curated local CN name over Atlas CN so Bilibili CN censored
    // names (e.g. 呼延灼 -> 吾绰, 武则天 -> 周照, 始皇帝 -> 祖政, 暗匿者042)
    // never overwrite uncensored historical names in source-inventory.json.
    if (rec?.cn) out.cn = rec.cn;
    if (!out.en && rec?.en) out.en = rec.en;
    if (!out.tw) {
      if (twOv) out.tw = twOv;
      else if (out.cn) out.tw = approxS2T(out.cn);
    }
  }
  for (const key of ['cn', 'tw', 'en']) {
    if (!out[key]) out[key] = out.jp || '';
  }
  return out;
}

async function servantNames(servantId) {
  const names = {};
  const regions = [['JP', 'jp'], ['CN', 'cn'], ['TW', 'tw'], ['NA', 'en']];
  await Promise.all(regions.map(async ([region, key]) => {
    try {
      const { data } = await metadata('/nice/' + region + '/svt/' + servantId);
      names[key] = String(data.name ?? '').replace(/\s+/g, ' ').trim();
    } catch {
      names[key] = '';
    }
  }));
  return fillServantNamesFromGlossary(names, await loadLocalServantNameMaps());
}

async function metadata(path) {
  const url = atlas + path;
  const response = await fetch(url, {
    redirect: 'error',
    signal: AbortSignal.timeout(20_000),
  });
  if (!response.ok) throw new Error('Atlas metadata HTTP ' + response.status + ' for ' + path);
  const bytes = Buffer.from(await response.arrayBuffer());
  return { url, metadata_sha256: sha256(bytes), data: JSON.parse(utf8.decode(bytes)) };
}

function occurrenceSlot(occurrence) {
  if (occurrence.source_kind === 'event_shop') {
    return ['shop', occurrence.event_id, occurrence.shop_id, occurrence.script_slot].join(':');
  }
  return [
    occurrence.war_id, occurrence.quest_id ?? 'opening',
    occurrence.phase ?? 0, occurrence.script_slot,
  ].join(':');
}

function validScriptSource(scriptId, value) {
  try {
    return scriptUrl(scriptId, value) === value;
  } catch {
    return false;
  }
}

function validOccurrence(row) {
  if (row?.source_kind === 'event_shop') {
    return positiveInteger(row.event_id) && positiveInteger(row.shop_id) &&
      positiveInteger(row.script_slot) && validScriptId(row.script_id) &&
      validScriptSource(row.script_id, row.script_url);
  }
  return positiveInteger(row?.war_id) && positiveInteger(row.script_slot) &&
    validScriptId(row.script_id) && validScriptSource(row.script_id, row.script_url) &&
    ((row.quest_id === null && row.phase === null) ||
      (positiveInteger(row.quest_id) && positiveInteger(row.phase)));
}

function inventoryIdentity(inventory) {
  const kind = inventory.atlas_source_kind ??
    (inventory.atlas_event_id ? 'event' : inventory.atlas_quest_id ? 'quest' : 'war');
  const sourceId = kind === 'event' || kind === 'event-shop'
    ? inventory.atlas_event_id
    : kind === 'quest'
      ? inventory.atlas_quest_id
      : inventory.atlas_war_id;
  return {
    kind,
    sourceId,
    chapterId: inventory.story_library_id,
  };
}

function checkInventory(inventory, expected) {
  const rows = inventory.script_occurrences;
  const identity = inventoryIdentity(inventory);
  const expectedChapter = expected.chapterId ?? (expected.kind === 'event'
    ? 'event-' + expected.id
    : expected.kind === 'quest'
      ? 'interlude-' + expected.id
      : 'main-' + expected.id);
  if (inventory.schema_version !== 2 || identity.kind !== expected.kind ||
    identity.sourceId !== expected.id || inventory.story_library_id !== expectedChapter ||
    inventory.region !== 'JP' ||
    !Array.isArray(rows) || !rows.length ||
    rows.some((row) => !validOccurrence(row)) ||
    new Set(rows.map(occurrenceSlot)).size !== rows.length) {
    throw new Error('Inventory has an invalid ' + expected.kind + ' identity or script reference');
  }
}

async function inventoryEvent(eventId) {
  const before = (await metadata('/info')).data.JP;
  const { data: event, ...eventSource } = await metadata('/nice/JP/event/' + eventId);
  if (event.id !== eventId || !event.warIds?.length ||
    !event.warIds.every(positiveInteger)) {
    throw new Error('Atlas event has an invalid identity or no linked wars');
  }
  const sources = [eventSource];
  const occurrences = [];
  const excludedDuplicates = [];
  for (const id of event.warIds) {
    const { data: war, ...warSource } = await metadata('/nice/JP/war/' + id);
    if (war.id !== id || war.eventId !== eventId) {
      throw new Error('Atlas war ' + id + ' does not match the event');
    }
    sources.push(warSource);
    const selection = canonicalQuestsForWar(war);
    occurrences.push(...warOccurrences(war, { questSelection: selection }));
    excludedDuplicates.push(...selection.excluded.map((item) => ({ ...item, war_id: id })));
  }
  const after = (await metadata('/info')).data.JP;
  if (!before?.hash || before.hash !== after?.hash || before.timestamp !== after?.timestamp) {
    throw new Error('Atlas JP data changed during inventory lookup. Retry the inventory.');
  }
  const inventory = {
    schema_version: 2,
    story_library_id: 'event-' + eventId,
    story_kind: 'event',
    atlas_source_kind: 'event',
    atlas_source_id: eventId,
    region: 'JP',
    atlas_event_id: eventId,
    atlas_revision: before,
    retrieved_at_utc: new Date().toISOString(),
    sources,
    script_occurrences: occurrences,
    ...(excludedDuplicates.length ? { excluded_duplicate_quests: excludedDuplicates } : {}),
  };
  checkInventory(inventory, { kind: 'event', id: eventId, chapterId: 'event-' + eventId });
  return inventory;
}

async function inventoryWar(warId) {
  const before = (await metadata('/info')).data.JP;
  const { data: war, ...warSource } = await metadata('/nice/JP/war/' + warId);
  if (war.id !== warId || !Array.isArray(war.spots) || !war.spots.length) {
    throw new Error('Atlas war has an invalid identity or no spots');
  }
  const selection = canonicalQuestsForWar(war, { questTypes: new Set(['main']) });
  const occurrences = warOccurrences(war, { questTypes: new Set(['main']), questSelection: selection });
  if (!occurrences.length) {
    throw new Error('Atlas war ' + warId + ' has no main-story scripts');
  }
  const after = (await metadata('/info')).data.JP;
  if (!before?.hash || before.hash !== after?.hash || before.timestamp !== after?.timestamp) {
    throw new Error('Atlas JP data changed during inventory lookup. Retry the inventory.');
  }
  const chapterId = 'main-' + warId;
  const inventory = {
    schema_version: 2,
    story_library_id: chapterId,
    story_kind: 'main',
    atlas_source_kind: 'war',
    atlas_source_id: warId,
    region: 'JP',
    atlas_war_id: warId,
    atlas_revision: before,
    retrieved_at_utc: new Date().toISOString(),
    sources: [warSource],
    script_occurrences: occurrences,
    ...(selection.excluded.length ? {
      excluded_duplicate_quests: selection.excluded.map((item) => ({ ...item, war_id: warId })),
    } : {}),
  };
  checkInventory(inventory, { kind: 'war', id: warId, chapterId });
  return inventory;
}

async function inventoryInterlude(questId) {
  const before = (await metadata('/info')).data.JP;
  const { data: quest, ...questSource } = await metadata('/nice/JP/quest/' + questId);
  if (quest.id !== questId || quest.type !== 'friendship' ||
    !positiveInteger(quest.warId) || !Array.isArray(quest.phaseScripts)) {
    throw new Error('Atlas quest is not a valid interlude');
  }
  const war = {
    id: quest.warId,
    scriptId: 'NONE',
    script: '',
    spots: [{ quests: [quest] }],
  };
  const occurrences = warOccurrences(war);
  if (!occurrences.length) {
    throw new Error('Atlas interlude quest ' + questId + ' has no scripts');
  }
  const servantId = interludeServantId(quest);
  const servant = servantId
    ? { id: servantId, names: await servantNames(servantId) }
    : null;
  const after = (await metadata('/info')).data.JP;
  if (!before?.hash || before.hash !== after?.hash || before.timestamp !== after?.timestamp) {
    throw new Error('Atlas JP data changed during inventory lookup. Retry the inventory.');
  }
  const chapterId = 'interlude-' + questId;
  const inventory = {
    schema_version: 2,
    story_library_id: chapterId,
    story_kind: 'interlude',
    atlas_source_kind: 'quest',
    atlas_source_id: questId,
    region: 'JP',
    atlas_war_id: quest.warId,
    atlas_quest_id: questId,
    ...(servant ? { servant } : {}),
    atlas_revision: before,
    retrieved_at_utc: new Date().toISOString(),
    sources: [questSource],
    script_occurrences: occurrences,
  };
  checkInventory(inventory, { kind: 'quest', id: questId, chapterId });
  return inventory;
}

function scriptIds(inventory) {
  return new Set(inventory.script_occurrences.map((row) => row.script_id));
}

const titleKey = (value) => String(value ?? '').normalize('NFKC').replace(/\s+/g, '');

// Phase 1: resolve a JP chapter name to Atlas candidates without writing anything.
async function lookupChapter(query) {
  const needle = titleKey(query);
  if (!needle) throw new Error('A JP chapter name is required for lookup');
  const response = await fetch(atlasEventIndex, {
    redirect: 'error',
    signal: AbortSignal.timeout(60_000),
  });
  if (!response.ok) throw new Error('Atlas event index HTTP ' + response.status);
  const events = JSON.parse(utf8.decode(Buffer.from(await response.arrayBuffer())));
  if (!Array.isArray(events)) throw new Error('Atlas event index has an unexpected shape');
  const candidates = events
    .filter((event) => {
      const title = titleKey(event.name);
      return !!title && (title.includes(needle) || needle.includes(title));
    })
    .map((event) => ({
      atlas_event_id: event.id,
      type: event.type,
      name: event.name.replace(/\s+/g, ' ').trim(),
      war_ids: event.warIds ?? [],
      started_at: event.startedAt,
    }))
    .sort((a, b) => (b.type === 'eventQuest') - (a.type === 'eventQuest') ||
      a.atlas_event_id - b.atlas_event_id);
  return { query, read_only: true, candidates };
}

async function matchingServantIds(needle) {
  const matchedIds = new Set();
  // Also expand CN/EN/alias queries via local term_builder/character_names.tsv so
  // e.g. "渡边纲" or "Sugitani" resolves to JP servant names in Atlas basic_servant.
  const expandedNeedles = new Set([needle]);
  try {
    const namesPath = fileURLToPath(new URL('../term_builder/character_names.tsv', import.meta.url));
    const parsed = parseTsv(await readFile(namesPath, 'utf8')).slice(1);
    for (const row of parsed) {
      if (row.length < 3) continue;
      const fields = [row[0], row[1], row[2], row[5] ?? ''].map(titleKey).filter(Boolean);
      if (fields.some((f) => f.includes(needle) || needle.includes(f))) {
        const jpKey = titleKey(row[0]);
        if (jpKey) expandedNeedles.add(jpKey);
      }
    }
  } catch {
    // Optional local lookup table; ignore if absent.
  }
  try {
    const response = await fetch(atlasServantIndex, {
      redirect: 'error',
      signal: AbortSignal.timeout(30_000),
    });
    if (response.ok) {
      const servants = JSON.parse(utf8.decode(Buffer.from(await response.arrayBuffer())));
      if (Array.isArray(servants)) {
        for (const svt of servants) {
          if (!positiveInteger(svt?.id)) continue;
          const keys = [svt.name, svt.originalName].map(titleKey).filter(Boolean);
          for (const candidateKey of keys) {
            if ([...expandedNeedles].some((n) => candidateKey.includes(n) || n.includes(candidateKey))) {
              matchedIds.add(svt.id);
              break;
            }
          }
        }
      }
    }
  } catch {
    // Non-fatal: fall back to quest-title-only matching.
  }
  return matchedIds;
}

async function lookupInterlude(query) {
  const needle = titleKey(query);
  if (!needle) throw new Error('A JP interlude or servant name is required for lookup --interlude');
  const [{ data: war }, servantMatches] = await Promise.all([
    metadata('/nice/JP/war/' + atlasInterludeWarId),
    matchingServantIds(needle),
  ]);
  const quests = war.spots.flatMap((spot) => spot.quests);
  const candidates = quests
    .filter((quest) => quest.type === 'friendship')
    .filter((quest) => {
      const title = titleKey(quest.name || quest.originalName);
      const titleHit = !!title && (title.includes(needle) || needle.includes(title));
      const svtId = interludeServantId(quest);
      const servantHit = Boolean(svtId && servantMatches.has(svtId));
      return titleHit || servantHit;
    })
    .map((quest) => ({
      atlas_source_kind: 'quest',
      atlas_quest_id: quest.id,
      chapter_id: 'interlude-' + quest.id,
      name: String(quest.name ?? '').replace(/\s+/g, ' ').trim(),
      war_id: quest.warId,
      phases: quest.phases?.length ?? quest.phaseScripts?.length ?? 0,
      script_count: (quest.phaseScripts ?? []).reduce((sum, phase) => sum + phase.scripts.length, 0),
      servant_id: interludeServantId(quest),
    }))
    .sort((a, b) => a.atlas_quest_id - b.atlas_quest_id);
  const servantIds = [...new Set(candidates.map((candidate) => candidate.servant_id).filter(Boolean))];
  const namesById = new Map();
  await Promise.all(servantIds.map(async (servantId) => {
    namesById.set(servantId, await servantNames(servantId));
  }));
  for (const candidate of candidates) {
    candidate.servant_names = candidate.servant_id ? namesById.get(candidate.servant_id) : null;
    candidate.servant_name = candidate.servant_names?.jp ?? null;
  }
  return { query, read_only: true, candidates };
}

async function readChocolateManifest(work = defaultWork) {
  try {
    const raw = JSON.parse(await readFile(join(work, 'chocolate-manifest.json'), 'utf8'));
    return raw?.chapters ?? raw?.servants ?? [];
  } catch (error) {
    if (error.code === 'ENOENT') return [];
    throw error;
  }
}

async function inventoryChocolate(servantId, work = defaultWork) {
  const before = (await metadata('/info')).data.JP;
  const { data: svt, ...svtSource } = await metadata('/nice/JP/svt/' + servantId);
  if (svt.id !== servantId) throw new Error('Atlas servant ' + servantId + ' has an unexpected id');
  const scripts = Array.isArray(svt.valentineScript) ? svt.valentineScript : [];
  if (!scripts.length) {
    throw new Error('Atlas servant ' + servantId + ' has no valentineScript');
  }
  const manifestChapters = await readChocolateManifest(work);
  const manifestEntry = manifestChapters.find((c) => c.servant_id === servantId);
  const canonical = manifestEntry?.canonical ?? null;
  const eventId = canonical?.event_id ?? 80603;
  const shopId = canonical?.shop_id ?? servantId;
  const ceId = canonical?.ce_id ?? (Array.isArray(svt.valentineEquip) ? svt.valentineEquip[0] : null);
  const occurrences = scripts.map((item, idx) => ({
    source_kind: 'event_shop',
    event_id: eventId,
    shop_id: shopId,
    ...(ceId ? { target_servant_ids: [ceId] } : {}),
    slot: idx + 1,
    ...(canonical?.priority != null ? { priority: canonical.priority } : {}),
    script_name: String(item.scriptName ?? canonical?.script_name ?? '').trim(),
    script_slot: idx + 1,
    script_id: String(item.scriptId),
    script_url: scriptUrl(String(item.scriptId), item.script),
  }));
  const after = (await metadata('/info')).data.JP;
  if (!before?.hash || before.hash !== after?.hash || before.timestamp !== after?.timestamp) {
    throw new Error('Atlas JP data changed during chocolate inventory lookup. Retry.');
  }
  const chapterId = 'chocolate-' + servantId;
  const inventory = {
    schema_version: 2,
    story_library_id: chapterId,
    story_kind: 'chocolate',
    atlas_source_kind: 'event-shop',
    atlas_source_id: eventId,
    region: 'JP',
    atlas_event_id: eventId,
    atlas_servant_id: servantId,
    ...(ceId ? { atlas_equip_id: ceId } : {}),
    servant: {
      id: servantId,
      class_name: String(svt.className ?? ''),
      names: await servantNames(servantId),
    },
    atlas_revision: before,
    retrieved_at_utc: new Date().toISOString(),
    sources: [svtSource],
    script_occurrences: occurrences,
  };
  checkInventory(inventory, { kind: 'event-shop', id: eventId, chapterId });
  return inventory;
}

async function lookupChocolate(query, work = defaultWork) {
  const needle = titleKey(query);
  if (!needle) throw new Error('A servant or CE name is required for lookup --chocolate');
  const [manifestChapters, matchedIds] = await Promise.all([
    readChocolateManifest(work),
    matchingServantIds(needle),
  ]);
  const byServantId = new Map();
  for (const ch of manifestChapters) {
    const keys = [
      ch.servant_name,
      ch.canonical?.ce_name,
      ch.canonical?.script_name,
      ch.chapter_id,
    ].map(titleKey).filter(Boolean);
    const hit = matchedIds.has(ch.servant_id) ||
      keys.some((k) => k.includes(needle) || needle.includes(k));
    if (hit) byServantId.set(ch.servant_id, ch);
  }
  for (const id of matchedIds) {
    if (!byServantId.has(id)) byServantId.set(id, null);
  }
  const candidates = [];
  for (const [servantId, manifestItem] of [...byServantId.entries()].sort((a, b) => a[0] - b[0])) {
    try {
      const { data: svt } = await metadata('/nice/JP/svt/' + servantId);
      const vs = Array.isArray(svt.valentineScript) ? svt.valentineScript : [];
      if (!vs.length) continue;
      const names = await servantNames(servantId);
      candidates.push({
        chapter_id: 'chocolate-' + servantId,
        servant_id: servantId,
        collection_no: svt.collectionNo ?? null,
        class_name: String(svt.className ?? ''),
        servant_name: names.jp || String(svt.name ?? ''),
        servant_names: names,
        ce_id: manifestItem?.canonical?.ce_id ?? (svt.valentineEquip?.[0] ?? null),
        ce_name: manifestItem?.canonical?.ce_name ?? String(vs[0]?.scriptName ?? ''),
        script_ids: vs.map((x) => String(x.scriptId)),
        script_count: vs.length,
        event_id: manifestItem?.canonical?.event_id ?? null,
      });
    } catch {
      // Ignore servants without readable Atlas metadata.
    }
  }
  const tokens = String(query ?? '').trim().split(/\s+/).map(titleKey).filter(Boolean);
  const narrowed = tokens.length > 1
    ? candidates.filter((c) => {
      const haystack = [
        c.servant_name,
        ...Object.values(c.servant_names ?? {}),
        c.class_name,
        c.ce_name,
        c.chapter_id,
      ].map(titleKey).filter(Boolean).join(' ');
      return tokens.every((t) => haystack.includes(t));
    })
    : candidates;
  return { query, read_only: true, candidates: narrowed.length ? narrowed : candidates };
}

async function lookupWar(query) {
  const needle = titleKey(query);
  if (!needle) throw new Error('A JP chapter name is required for lookup --war');
  const response = await fetch(atlasWarIndex, {
    redirect: 'error',
    signal: AbortSignal.timeout(60_000),
  });
  if (!response.ok) throw new Error('Atlas war index HTTP ' + response.status);
  const wars = JSON.parse(utf8.decode(Buffer.from(await response.arrayBuffer())));
  if (!Array.isArray(wars)) throw new Error('Atlas war index has an unexpected shape');
  const candidates = wars
    .filter((war) => {
      const title = titleKey(war.longName || war.name);
      return !!title && (title.includes(needle) || needle.includes(title));
    })
    .map((war) => ({
      atlas_source_kind: 'war',
      atlas_war_id: war.id,
      chapter_id: 'main-' + war.id,
      name: String(war.name ?? '').replace(/\s+/g, ' ').trim(),
      long_name: String(war.longName ?? '').replace(/\s+/g, ' ').trim(),
      event_id: war.eventId ?? 0,
    }))
    .sort((a, b) => a.atlas_war_id - b.atlas_war_id);
  return { query, read_only: true, candidates };
}

function checkedSource(scriptId, file, bytes, url, provenance = null) {
  let text;
  try {
    text = utf8.decode(bytes);
  } catch {
    throw new Error(scriptId + ': source is not valid UTF-8');
  }
  if (!text.trim()) throw new Error(scriptId + ': source is empty');
  const metadata = { script_id: scriptId, file, sha256: sha256(bytes), source_url: url };
  if (provenance && typeof provenance === 'object') Object.assign(metadata, provenance);
  return {
    bytes,
    text,
    metadata,
  };
}

async function readSources(inventory, sourceDir) {
  const inputs = new Map();
  const missing = [];
  const sourceUrls = atlasSources(inventory);
  for (const scriptId of scriptIds(inventory)) {
    const file = scriptId + '.txt';
    let bytes;
    try {
      bytes = await readFile(join(sourceDir, file));
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
      missing.push(scriptId);
      continue;
    }
    inputs.set(scriptId, { file, bytes });
  }
  if (missing.length) throw new Error('Missing Japanese source files for script IDs: ' + missing.join(', '));
  return new Map([...inputs].map(([id, { file, bytes }]) =>
    [id, checkedSource(id, file, bytes, sourceUrls.get(id))]));
}

function sourceFolder(work, id) {
  return join(work, 'sources', id);
}

function atlasSources(inventory) {
  const urls = new Map();
  for (const occurrence of inventory.script_occurrences) {
    const known = urls.get(occurrence.script_id);
    if (known && known !== occurrence.script_url) {
      throw new Error('Atlas script ' + occurrence.script_id + ' has conflicting source URLs');
    }
    urls.set(occurrence.script_id, occurrence.script_url);
  }
  return urls;
}

function gapProvenance(gap) {
  return {
    acquisition_provider: 'mumu_local_bundle',
    gap_fill_snapshot: gap.snapshot.snapshotId,
    gap_fill_script_sha256: gap.sha256,
    gap_fill_bundle_device_file: gap.bundle.device_file,
    gap_fill_bundle_asset_name: gap.bundle.asset_name,
    gap_fill_bundle_sha256: gap.bundle.sha256,
  };
}

function gapFillInventoryRecord(gapUsed) {
  if (!gapUsed.size) return null;
  const snapshots = new Map();
  const scripts = {};
  for (const [scriptId, item] of gapUsed) {
    const { snapshotId, gap } = item;
    if (!snapshots.has(snapshotId)) {
      snapshots.set(snapshotId, {
        snapshot_id: snapshotId,
        bundle_asset_name: gap.bundle.asset_name,
        bundle_device_file: gap.bundle.device_file,
        bundle_sha256: gap.bundle.sha256,
      });
    }
    scripts[scriptId] = {
      provider: 'mumu_local_bundle',
      snapshot_id: snapshotId,
      script_sha256: gap.sha256,
      bundle_asset_name: gap.bundle.asset_name,
      bundle_device_file: gap.bundle.device_file,
      bundle_sha256: gap.bundle.sha256,
    };
  }
  return { provider: 'mumu_local_bundle', snapshots: [...snapshots.values()], scripts };
}

export async function downloadSources(inventory, gapSources = new Map()) {
  const sources = new Map();
  const gapUsed = new Map();
  const conflicts = [];
  const failures = [];
  for (const [scriptId, url] of atlasSources(inventory)) {
    const file = scriptId + '.txt';
    let bytes = null;
    let atlasError = null;
    try {
      const response = await fetch(url, {
        redirect: 'error',
        signal: AbortSignal.timeout(20_000),
      });
      if (!response.ok) throw new Error('Atlas script ' + scriptId + ' returned HTTP ' + response.status);
      bytes = Buffer.from(await response.arrayBuffer());
    } catch (error) {
      atlasError = error;
    }
    const gap = gapSources.get(scriptId);
    if (bytes) {
      const source = checkedSource(scriptId, file, bytes, url);
      if (gap) {
        let same = false;
        try {
          same = JSON.stringify(parseJapaneseScript(scriptId, source.text)) ===
            JSON.stringify(parseJapaneseScript(scriptId, gap.text));
        } catch {
          same = false;
        }
        if (!same) conflicts.push(scriptId);
      }
      sources.set(scriptId, source);
      continue;
    }
    if (gap) {
      const source = checkedSource(scriptId, file, gap.bytes, url, gapProvenance(gap));
      sources.set(scriptId, source);
      gapUsed.set(scriptId, { snapshotId: gap.snapshot.snapshotId, gap });
      continue;
    }
    failures.push(scriptId + ': ' + (atlasError?.message ?? 'Atlas body unavailable'));
  }
  if (conflicts.length) {
    throw new Error('Atlas and verified gap-fill bodies disagree for script IDs: ' + conflicts.join(', '));
  }
  if (failures.length) {
    throw new Error('Missing Atlas bodies and no verified gap-fill source for: ' + failures.join('; '));
  }
  return { sources, gapUsed };
}

async function stageSources(work, inventory) {
  const id = inventory.story_library_id;
  const parent = join(work, 'sources');
  const local = sourceFolder(work, id);
  try {
    if (!(await stat(local)).isDirectory()) throw new Error('Expected a source directory at ' + local);
    return { sources: await readSources(inventory, local), gapFill: null };
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const gap = await loadGapFillSources(work, id);
  const { sources, gapUsed } = await downloadSources(inventory, gap.sources);
  const gapFill = gapFillInventoryRecord(gapUsed);
  await mkdir(parent, { recursive: true });
  const files = new Map([...sources.values()].map(({ metadata, bytes }) => [metadata.file, bytes]));
  await publish(parent, id, files);
  return { sources, gapFill };
}

function chapterFiles(inventory, sources, gapFill = null) {
  const scripts = new Map([...sources].map(([id, source]) => [id, parseJapaneseScript(id, source.text)]));
  const script_cast = {};
  const scene_cut_lines = {};
  for (const [id, source] of sources) {
    const meta = extractRawScriptMeta(source.text);
    if (meta.cast.length) script_cast[id] = meta.cast;
    if (meta.sceneCutLines.length) scene_cut_lines[id] = meta.sceneCutLines;
  }
  const rows = [];
  const entries = [];
  for (const occurrence of inventory.script_occurrences) {
    const scene = occurrenceSlot(occurrence) + ':' + occurrence.script_id;
    const parsed = scripts.get(occurrence.script_id);
    for (const [index, row] of parsed.entries()) {
      // The subchapter id travels with the row so the TSV can show which scene a
      // line belongs to; the inventory stays the authority and is cross-checked.
      rows.push({ ...row, script: occurrence.script_id });
      entries.push({
        ...occurrence,
        tsv_row: rows.length,
        entry_id: scene + ':' + row.line,
        scene_id: scene,
        position: index + 1,
        branch_id: row.branch ? scene + ':' + row.branch : null,
        choice_group: row.choiceGroup ? scene + ':' + row.choiceGroup : null,
        choice_slot: row.choiceSlot ?? null,
        jp_fingerprint: sha256(JSON.stringify([row.name, row.dialog, row.type])),
      });
    }
  }
  if (!rows.length) throw new Error('No dialogue or choices found in the supplied scripts');
  const validation = {
    story_library_id: inventory.story_library_id,
    script_occurrences: inventory.script_occurrences.length,
    distinct_script_ids: sources.size,
    dialogue_rows: rows.filter((row) => row.type === 'dialogue').length,
    choice_rows: rows.filter((row) => row.type === 'choice').length,
  };
  const files = new Map([
    [inventory.story_library_id + '.tsv', japaneseTsv(rows)],
    ['source-inventory.json', json({
      ...inventory,
      local_sources: [...sources.values()].map((value) => value.metadata),
      ...(Object.keys(script_cast).length ? { script_cast } : {}),
      ...(Object.keys(scene_cut_lines).length ? { scene_cut_lines } : {}),
      ...(gapFill ? { gap_fill: gapFill } : {}),
      entries,
    })],
    ['validation.json', json(validation)],
  ]);
  return { files, validation };
}

const TSV_COLUMNS = [
  'jp_name', 'jp_dialog', 'cn_name', 'cn_dialog',
  'tw_name', 'tw_dialog', 'en_name', 'en_dialog', 'type', 'script',
];

const tsvField = (value) => /["\t\r\n]/.test(value ?? '')
  ? '"' + value.replaceAll('"', '""') + '"'
  : value;

const tsvText = (rows) => rows
  .map((row) => row.map((value) => tsvField(value ?? '')).join('\t'))
  .join('\n') + '\n';

/**
 * Rewrites the leading size marker of an existing chapter TSV from the staged
 * scripts.
 *
 * Translations are expensive and hand-reviewed, so only the marker may change:
 * every other column, and the text after the marker, is compared with a fresh
 * conversion of the same scripts, and any difference aborts before a write.
 */
async function patchSizeTokens(work, id) {
  const folder = join(work, id);
  const tsvPath = join(folder, id + '.tsv');
  const inventory = JSON.parse(await readFile(join(folder, 'source-inventory.json'), 'utf8'));
  const { sources } = await stageSources(work, inventory);
  const { files } = chapterFiles(inventory, sources);
  const rebuilt = parseTsv(files.get(id + '.tsv')).slice(1);
  const current = parseTsv(await readFile(tsvPath, 'utf8'));
  if (JSON.stringify(current[0]) !== JSON.stringify(TSV_COLUMNS)) {
    throw new Error('Unexpected TSV header in ' + tsvPath);
  }
  const rows = current.slice(1);
  if (rows.length !== rebuilt.length) {
    throw new Error('TSV rows ' + rows.length + ' != converted rows ' + rebuilt.length);
  }
  const sizes = { large: 0, small: 0, xlarge: 0 };
  let changed = 0;
  for (let index = 0; index < rows.length; index++) {
    const have = rows[index];
    const want = rebuilt[index];
    for (const column of [0, 8, 9]) {
      if ((have[column] ?? '') !== (want[column] ?? '')) {
        throw new Error('row ' + (index + 1) + ': ' + TSV_COLUMNS[column] +
          ' differs from the source scripts');
      }
    }
    const dialog = want[1] ?? '';
    // A previous run may already have written a marker into this cell, so compare
    // the text with both markers removed; only a real text change aborts.
    if (stripDialogueMarker(dialog) !== stripDialogueMarker(have[1] ?? '')) {
      throw new Error('row ' + (index + 1) + ': jp_dialog differs beyond the size marker (' +
        JSON.stringify(stripDialogueMarker(have[1] ?? '')) + ' != ' +
        JSON.stringify(stripDialogueMarker(dialog)) + ')');
    }
    const size = dialogueSizeOf(dialog);
    if (size === 'normal') continue;
    sizes[size]++;
    if ((have[1] ?? '') === dialog) continue;
    rows[index] = [...have];
    rows[index][1] = dialog;
    changed++;
  }
  if (changed) {
    const temporary = tsvPath + '.tmp-' + process.pid;
    await writeFile(temporary, tsvText([TSV_COLUMNS, ...rows]));
    await rename(temporary, tsvPath);
  }
  const validationPath = join(folder, 'validation.json');
  let validation = {};
  try {
    validation = JSON.parse(await readFile(validationPath, 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const report = { ...validation, dialogue_size: sizes, size_tokens_updated: changed };
  const temporaryValidation = validationPath + '.tmp-' + process.pid;
  await writeFile(temporaryValidation, json(report));
  await rename(temporaryValidation, validationPath);
  return { ...report, tsv_path: tsvPath };
}

async function publish(work, name, files) {
  // Build a complete set alongside the destination, then swap it in so a
  // failed run never leaves a partial chapter folder behind. An existing
  // output folder is moved aside first because directory rename over an
  // existing directory is not portable.
  const staging = await mkdtemp(join(work, '.story-'));
  const destination = join(work, name);
  let previous = null;
  try {
    for (const [file, body] of files) await writeFile(join(staging, file), body, { flag: 'wx' });
    try {
      await stat(destination);
      previous = destination + '.previous-' + process.pid + '-' + Date.now();
      await rename(destination, previous);
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
    }
    await rename(staging, destination);
  } catch (error) {
    if (previous) {
      try { await rename(previous, destination); } catch { /* keep the replacement attempt as the reported failure */ }
    }
    for (const file of files.keys()) await rm(join(staging, file), { force: true });
    await rmdir(staging);
    throw error;
  }
  if (previous) await rm(previous, { recursive: true, force: true }).catch(() => {});
}

async function writeInventory(work, file, values) {
  const staging = await mkdtemp(join(work, '.atlas-'));
  const temporary = join(staging, file);
  try {
    await writeFile(temporary, json(values), { flag: 'wx' });
    await rename(temporary, join(work, file));
  } finally {
    await rm(temporary, { force: true });
    await rmdir(staging);
  }
}

async function completedPreparation(work, id) {
  const folder = join(work, id);
  const tsv = join(folder, id + '.tsv');
  try {
    const report = JSON.parse(await readFile(join(folder, 'validation.json'), 'utf8'));
    const files = await Promise.all([stat(tsv), stat(join(folder, 'source-inventory.json'))]);
    if (report.story_library_id !== id || !positiveInteger(report.dialogue_rows + report.choice_rows) ||
      !files.every((file) => file.isFile() && file.size > 0)) {
      throw new Error('Existing chapter output is incomplete at ' + folder);
    }
    return { ...report, status: 'already_prepared', tsv_path: tsv };
  } catch (error) {
    if (error.code === 'ENOENT') return null;
    throw error;
  }
}

function parseChapterArg(raw) {
  if (/^\d+$/.test(raw ?? '')) {
    const id = Number(raw);
    if (!positiveInteger(id)) throw new Error(usage);
    return { chapterId: 'event-' + id, source: { kind: 'event', id, chapterId: 'event-' + id } };
  }
  if (!/^[a-z0-9][a-z0-9-]*$/.test(raw ?? '')) throw new Error(usage);
  const main = /^main-(\d+)$/.exec(raw);
  if (main) return { chapterId: raw, source: { kind: 'war', id: Number(main[1]), chapterId: raw } };
  const interlude = /^interlude-(\d+)$/.exec(raw);
  if (interlude) {
    return { chapterId: raw, source: { kind: 'quest', id: Number(interlude[1]), chapterId: raw } };
  }
  const chocolate = /^chocolate-(\d+)$/.exec(raw);
  if (chocolate) {
    return { chapterId: raw, source: { kind: 'chocolate', id: Number(chocolate[1]), chapterId: raw } };
  }
  const event = /^event-(\d+)$/.exec(raw);
  if (event) {
    return { chapterId: raw, source: { kind: 'event', id: Number(event[1]), chapterId: raw } };
  }
  if (/^valentine-\d+$/.test(raw)) throw new Error(usage);
  return { chapterId: raw, source: { kind: null, id: null, chapterId: raw } };
}

async function readInventoryFile(work, chapterId) {
  return JSON.parse(await readFile(join(work, 'atlas-' + chapterId + '.json'), 'utf8'));
}

async function inventoryFor(work, chapterId, source, { create = false } = {}) {
  try {
    const inventory = await readInventoryFile(work, chapterId);
    const identity = inventoryIdentity(inventory);
    checkInventory(inventory, {
      kind: identity.kind,
      id: identity.sourceId,
      chapterId,
    });
    return inventory;
  } catch (error) {
    if (error.code !== 'ENOENT' || !create || !source?.kind) throw error;
  }
  const inventory = source.kind === 'war'
    ? await inventoryWar(source.id)
    : source.kind === 'quest'
      ? await inventoryInterlude(source.id)
      : source.kind === 'chocolate'
        ? await inventoryChocolate(source.id, work)
        : await inventoryEvent(source.id);
  await mkdir(work, { recursive: true });
  await writeInventory(work, 'atlas-' + chapterId + '.json', inventory);
  return inventory;
}

/**
 * Fetch the Atlas manifest for an already-identified chapter id. Used by the
 * gap-fill planner; it never downloads script bodies or writes work files.
 */
export async function loadAtlasInventory(chapterId, { work = defaultWork } = {}) {
  const chapter = parseChapterArg(chapterId);
  if (!chapter.source.kind) throw new Error('Unsupported chapter id: ' + chapterId);
  if (chapter.source.kind === 'event') return inventoryEvent(chapter.source.id);
  if (chapter.source.kind === 'war') return inventoryWar(chapter.source.id);
  if (chapter.source.kind === 'quest') return inventoryInterlude(chapter.source.id);
  if (chapter.source.kind === 'chocolate') return inventoryChocolate(chapter.source.id, work);
  throw new Error('Unsupported chapter id: ' + chapterId);
}

async function fetchJsonNoCache(url, fetchImpl = fetch) {
  const response = await fetchImpl(url, {
    cache: 'no-store',
    headers: { 'Cache-Control': 'no-cache' },
    signal: AbortSignal.timeout(30_000),
  });
  if (!response.ok) throw new Error(`HTTP ${response.status} for ${url}`);
  return response.json();
}

/**
 * Read-only Atlas script-completeness verification for a chapter.
 * Checks /info before and after, verifies metadata + non-empty raw text for
 * every distinct script ID, and compares the JP hash against the latest
 * fgo-game-data commit. Never mutates work files.
 */
export async function verifyAtlas(chapterId, {
  work = defaultWork,
  fetchImpl = fetch,
  inventory: providedInventory = null,
} = {}) {
  const parsed = parseChapterArg(chapterId);
  const id = parsed.chapterId;
  const infoBefore = (await fetchJsonNoCache(`${atlas}/info`, fetchImpl)).JP ?? null;
  const inventory = providedInventory ?? await loadAtlasInventory(id, { work });
  const urls = atlasSources(inventory);
  const ids = [...urls.keys()].sort();
  const checks = await Promise.all(ids.map(async (scriptId) => {
    let metaHttp = 0;
    let sizeBytes = 0;
    let rawHttp = 0;
    let textLength = 0;
    let error = null;
    try {
      const metaRes = await fetchImpl(`${atlas}/nice/JP/script/${scriptId}`, {
        cache: 'no-store',
        headers: { 'Cache-Control': 'no-cache' },
        signal: AbortSignal.timeout(30_000),
      });
      metaHttp = metaRes.status;
      if (metaRes.ok) {
        const meta = await metaRes.json();
        sizeBytes = Number(meta.scriptSizeBytes ?? 0);
        const rawUrl = typeof meta.script === 'string' && meta.script ? meta.script : urls.get(scriptId);
        if (sizeBytes > 0 && rawUrl) {
          const rawRes = await fetchImpl(rawUrl, {
            cache: 'no-store',
            redirect: 'error',
            headers: { 'Cache-Control': 'no-cache' },
            signal: AbortSignal.timeout(30_000),
          });
          rawHttp = rawRes.status;
          if (rawRes.ok) textLength = (await rawRes.text()).trim().length;
        }
      }
    } catch (err) {
      error = err?.message ?? String(err);
    }
    return {
      script_id: scriptId,
      meta_http: metaHttp,
      size_bytes: sizeBytes,
      raw_http: rawHttp,
      text_non_empty: textLength > 0,
      ok: sizeBytes > 0 && textLength > 0,
      ...(error ? { error } : {}),
    };
  }));
  const infoAfter = (await fetchJsonNoCache(`${atlas}/info`, fetchImpl)).JP ?? null;
  let latestCommit = null;
  try {
    const commits = await fetchJsonNoCache(
      'https://git.atlasacademy.io/api/v1/repos/atlasacademy/fgo-game-data/commits?limit=1',
      fetchImpl,
    );
    if (Array.isArray(commits) && commits[0]) {
      latestCommit = {
        sha: commits[0].sha ?? null,
        created: commits[0].created ?? null,
        message: commits[0].commit?.message?.trim() ?? null,
      };
    }
  } catch {
    latestCommit = null;
  }
  const missing = checks.filter((item) => !item.ok);
  const stable = Boolean(infoBefore?.hash) &&
    infoBefore.hash === infoAfter?.hash &&
    infoBefore.timestamp === infoAfter?.timestamp;
  const hashMatches = latestCommit?.sha && infoAfter?.hash
    ? latestCommit.sha.startsWith(infoAfter.hash)
    : null;
  const ok = missing.length === 0 && stable && hashMatches !== false;
  return {
    ok,
    read_only: true,
    checked_at_utc: new Date().toISOString(),
    story_library_id: id,
    story_kind: inventory.story_kind ?? inventoryIdentity(inventory).kind,
    jp_info_before: infoBefore,
    jp_info_after: infoAfter,
    atlas_stable: stable,
    latest_commit: latestCommit,
    hash_matches_latest_commit: hashMatches,
    script_occurrences: inventory.script_occurrences.length,
    unique_scripts: ids.length,
    ready_scripts: checks.length - missing.length,
    missing_script_ids: missing.map((item) => item.script_id),
    missing_details: missing,
  };
}

async function atomicWriteFile(filePath, content) {
  const temporary = filePath + '.tmp-' + process.pid + '-' + Date.now();
  await writeFile(temporary, content, 'utf8');
  await rename(temporary, filePath);
}

async function refreshLocaleManifestsAfterRefresh(work, chapterId, mergedTsvText, mergedRows) {
  const refreshed = [];
  const tsvHash = sha256(mergedTsvText);
  const localeColumns = { cn: [2, 3], tw: [4, 5], en: [6, 7] };
  for (const [locale, [nameCol, dialogCol]] of Object.entries(localeColumns)) {
    const manifestPath = join(work, chapterId, 'translation', locale, 'manifest.json');
    let manifest;
    try {
      manifest = JSON.parse(await readFile(manifestPath, 'utf8'));
    } catch (error) {
      if (error.code === 'ENOENT') continue;
      throw error;
    }
    manifest.source_tsv_sha256 = tsvHash;
    manifest.pending_rows = mergedRows.filter((row) => !(row[dialogCol] ?? '').trim() ||
      (Boolean((row[0] ?? '').trim()) && !(row[nameCol] ?? '').trim())).length;
    await atomicWriteFile(manifestPath, json(manifest));
    refreshed.push(locale);
  }
  return refreshed;
}

/**
 * Day-by-day delta refresh for an already prepared chapter.
 * Automatically backs up prior TSV/inventory, fetches updated Atlas + verified
 * gap-fill sources, reconciles entries by entry_id + jp_fingerprint, preserves
 * existing translations on unchanged JP rows, and updates locale manifests.
 */
export async function refreshChapter(chapterId, {
  work = defaultWork,
  inventory: providedInventory = null,
  sources: providedSources = null,
  gapFill: providedGapFill = null,
} = {}) {
  const parsed = parseChapterArg(chapterId);
  const id = parsed.chapterId;
  const folder = join(work, id);
  const tsvPath = join(folder, id + '.tsv');
  const inventoryPath = join(folder, 'source-inventory.json');
  const validationPath = join(folder, 'validation.json');

  let prevTsvRaw;
  let prevInventoryRaw;
  try {
    [prevTsvRaw, prevInventoryRaw] = await Promise.all([
      readFile(tsvPath, 'utf8'),
      readFile(inventoryPath, 'utf8'),
    ]);
  } catch (error) {
    if (error.code === 'ENOENT') {
      throw new Error(`Chapter ${id} is not prepared at ${folder}; run prepare first.`);
    }
    throw error;
  }
  const prevInventory = JSON.parse(prevInventoryRaw);
  const prevParsedTsv = parseTsv(prevTsvRaw);
  if (JSON.stringify(prevParsedTsv[0]) !== JSON.stringify(TSV_COLUMNS)) {
    throw new Error('Unexpected TSV header in ' + tsvPath);
  }
  const prevRows = prevParsedTsv.slice(1);
  const prevEntries = prevInventory.entries ?? [];
  if (prevRows.length !== prevEntries.length) {
    throw new Error(`Existing TSV row count (${prevRows.length}) != source-inventory entries (${prevEntries.length})`);
  }
  const prevByEntryId = new Map();
  for (let i = 0; i < prevEntries.length; i++) {
    prevByEntryId.set(prevEntries[i].entry_id, { entry: prevEntries[i], row: prevRows[i] });
  }

  const nextInventory = providedInventory ?? await loadAtlasInventory(id, { work });
  let nextSources = providedSources;
  let nextGapFill = providedGapFill;
  if (!nextSources) {
    const gap = await loadGapFillSources(work, id);
    const downloaded = await downloadSources(nextInventory, gap.sources);
    nextSources = downloaded.sources;
    nextGapFill = gapFillInventoryRecord(downloaded.gapUsed);
  }

  const { files, validation } = chapterFiles(nextInventory, nextSources, nextGapFill);
  const freshInventoryObj = JSON.parse(files.get('source-inventory.json'));
  const freshRows = parseTsv(files.get(id + '.tsv')).slice(1);
  const nextEntries = freshInventoryObj.entries ?? [];
  if (freshRows.length !== nextEntries.length) {
    throw new Error('Fresh TSV row count does not match fresh source-inventory entries');
  }

  const mergedRows = [];
  const addedEntryIds = [];
  const changedEntries = [];
  let preservedEntries = 0;
  let preservedTranslatedEntries = 0;
  const nextEntryIdSet = new Set();

  for (let i = 0; i < nextEntries.length; i++) {
    const entry = nextEntries[i];
    nextEntryIdSet.add(entry.entry_id);
    const row = [...freshRows[i]];
    const prev = prevByEntryId.get(entry.entry_id);
    if (!prev) {
      addedEntryIds.push(entry.entry_id);
    } else if (prev.entry.jp_fingerprint === entry.jp_fingerprint) {
      let hasTranslation = false;
      for (const col of [2, 3, 4, 5, 6, 7]) {
        const value = prev.row[col] ?? '';
        row[col] = value;
        if (value.trim()) hasTranslation = true;
      }
      preservedEntries++;
      if (hasTranslation) preservedTranslatedEntries++;
    } else {
      changedEntries.push({
        entry_id: entry.entry_id,
        script_id: entry.script_id,
        prev_jp_fingerprint: prev.entry.jp_fingerprint,
        next_jp_fingerprint: entry.jp_fingerprint,
      });
    }
    mergedRows.push(row);
  }

  const removedEntryIds = [...prevByEntryId.keys()].filter((entryId) => !nextEntryIdSet.has(entryId));
  const prevScriptSet = new Set((prevInventory.script_occurrences ?? []).map((o) => o.script_id));
  const nextScriptSet = new Set((nextInventory.script_occurrences ?? []).map((o) => o.script_id));
  const addedScripts = [...nextScriptSet].filter((s) => !prevScriptSet.has(s)).sort();
  const removedScripts = [...prevScriptSet].filter((s) => !nextScriptSet.has(s)).sort();

  // Automatic backup snapshot before mutating the chapter directory.
  const stamp = new Date().toISOString().replace(/[-:]/g, '').replace(/\.\d{3}Z$/, 'Z');
  const backupDir = join(folder, 'backups', stamp);
  await mkdir(backupDir, { recursive: true });
  await writeFile(join(backupDir, id + '.tsv'), prevTsvRaw, 'utf8');
  await writeFile(join(backupDir, 'source-inventory.json'), prevInventoryRaw, 'utf8');
  try {
    const prevVal = await readFile(validationPath, 'utf8');
    await writeFile(join(backupDir, 'validation.json'), prevVal, 'utf8');
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }

  // Update top-level atlas manifest & sources directory.
  await writeInventory(work, 'atlas-' + id + '.json', nextInventory);
  const sourcesParent = join(work, 'sources');
  await mkdir(sourcesParent, { recursive: true });
  const sourceFiles = new Map([...nextSources.values()].map(({ metadata, bytes }) => [metadata.file, bytes]));
  await publish(sourcesParent, id, sourceFiles);

  // Atomically update chapter files in place (preserving translation/ and backups/).
  const mergedTsv = tsvText([TSV_COLUMNS, ...mergedRows]);
  await atomicWriteFile(tsvPath, mergedTsv);
  await atomicWriteFile(inventoryPath, files.get('source-inventory.json'));
  await atomicWriteFile(validationPath, files.get('validation.json'));
  const refreshedManifests = await refreshLocaleManifestsAfterRefresh(work, id, mergedTsv, mergedRows);

  const reportPath = join(folder, 'refresh-report.json');
  const report = {
    schema_version: 1,
    refreshed_at_utc: new Date().toISOString(),
    story_library_id: id,
    backup_dir: backupDir,
    previous_script_count: prevScriptSet.size,
    new_script_count: nextScriptSet.size,
    added_scripts: addedScripts,
    removed_scripts: removedScripts,
    previous_entry_count: prevEntries.length,
    new_entry_count: nextEntries.length,
    preserved_entries: preservedEntries,
    preserved_translated_entries: preservedTranslatedEntries,
    added_entries_count: addedEntryIds.length,
    added_entry_ids: addedEntryIds.slice(0, 50),
    changed_entries_count: changedEntries.length,
    changed_entries: changedEntries.slice(0, 50),
    removed_entries_count: removedEntryIds.length,
    removed_entry_ids: removedEntryIds.slice(0, 50),
    dialogue_rows: validation.dialogue_rows,
    choice_rows: validation.choice_rows,
    gap_fill_used: Boolean(nextGapFill),
    refreshed_manifests: refreshedManifests,
    tsv_sha256: sha256(mergedTsv),
    tsv_path: tsvPath,
    report_path: reportPath,
  };
  await atomicWriteFile(reportPath, json(report));
  return report;
}

async function main(argv) {
  const [action, ...rest] = argv;
  if (action === 'lookup') {
    if (rest.length === 2 && rest[0] === '--war') {
      console.log(JSON.stringify(await lookupWar(rest[1]), null, 2));
      return;
    }
    if (rest.length === 2 && rest[0] === '--interlude') {
      console.log(JSON.stringify(await lookupInterlude(rest[1]), null, 2));
      return;
    }
    if ((rest.length === 2 || rest.length === 3) && rest[0] === '--chocolate') {
      const work = resolve(rest[2] ?? defaultWork);
      console.log(JSON.stringify(await lookupChocolate(rest[1], work), null, 2));
      return;
    }
    if (rest.length !== 1) throw new Error(usage);
    console.log(JSON.stringify(await lookupChapter(rest[0]), null, 2));
    return;
  }

  if (action === 'verify-atlas') {
    if (rest.length < 1 || rest.length > 2) throw new Error(usage);
    const work = resolve(rest[1] ?? defaultWork);
    const report = await verifyAtlas(rest[0], { work });
    console.log(JSON.stringify(report, null, 2));
    if (!report.ok) process.exitCode = 1;
    return;
  }
  if (action === 'refresh') {
    if (rest.length < 1 || rest.length > 2) throw new Error(usage);
    const work = resolve(rest[1] ?? defaultWork);
    const parsedRefresh = parseChapterArg(rest[0]);
    requireGate(work, parsedRefresh.chapterId, 'tsv', 'story-library.mjs refresh');
    const report = await refreshChapter(rest[0], { work });
    console.log(JSON.stringify(report, null, 2));
    return;
  }

  const isBuild = action === 'build';
  const warPrepare = action === 'prepare' && rest[0] === '--war';
  const interludePrepare = action === 'prepare' && rest[0] === '--interlude';
  const chocolatePrepare = action === 'prepare' && rest[0] === '--chocolate';
  const specialPrepare = warPrepare || interludePrepare || chocolatePrepare;
  if (!['inventory', 'stage', 'build', 'prepare', 'size-tokens'].includes(action) ||
    (specialPrepare ? rest.length < 2 || rest.length > 3 : rest.length < 1 ||
      rest.length > (isBuild ? 3 : 2))) {
    throw new Error(usage);
  }

  let chapter;
  let work;
  let localSource = null;
  if (specialPrepare) {
    const sourceId = Number(rest[1]);
    if (!positiveInteger(sourceId)) throw new Error(usage);
    const chapterId = warPrepare
      ? 'main-' + sourceId
      : interludePrepare
        ? 'interlude-' + sourceId
        : 'chocolate-' + sourceId;
    chapter = {
      chapterId,
      source: {
        kind: warPrepare ? 'war' : interludePrepare ? 'quest' : 'chocolate',
        id: sourceId,
        chapterId
      },
    };
    work = resolve(rest[2] ?? defaultWork);
  } else {
    chapter = parseChapterArg(rest[0]);
    const args = rest.slice(1);
    if (isBuild) {
      localSource = resolve(args[0]);
      work = resolve(args[1] ?? defaultWork);
    } else {
      work = resolve(args[0] ?? defaultWork);
    }
  }
  const { chapterId, source } = chapter;
  const paths = () => ({
    story_library_id: chapterId,
    metadata_path: join(work, 'atlas-' + chapterId + '.json'),
    jp_source_directory: sourceFolder(work, chapterId),
  });

  if (action === 'prepare') {
    requireGate(work, chapterId, 'tsv', 'story-library.mjs prepare');
    const completed = await completedPreparation(work, chapterId);
    if (completed) {
      console.log(JSON.stringify({ ...paths(), ...completed }));
      return;
    }
  }

  let inventory;
  if (action === 'prepare') {
    inventory = source.kind === 'war'
      ? await inventoryWar(source.id)
      : source.kind === 'quest'
        ? await inventoryInterlude(source.id)
        : source.kind === 'chocolate'
          ? await inventoryChocolate(source.id, work)
          : source.kind === 'event'
            ? await inventoryEvent(source.id)
            : null;
    if (!inventory) throw new Error('prepare needs an event ID, --war <war-id>, --interlude <quest-id>, or --chocolate <servant-id>');
    await mkdir(work, { recursive: true });
    await writeInventory(work, 'atlas-' + chapterId + '.json', inventory);
  } else {
    inventory = await inventoryFor(work, chapterId, source, { create: action !== 'build' });
  }

  if (action === 'inventory') {
    console.log(JSON.stringify({
      story_library_id: chapterId,
      story_kind: inventory.story_kind ?? inventoryIdentity(inventory).kind,
      script_occurrences: inventory.script_occurrences.length,
      distinct_script_ids: scriptIds(inventory).size,
      inventory_path: join(work, 'atlas-' + chapterId + '.json'),
    }));
    return;
  }
  if (action === 'size-tokens') {
    console.log(JSON.stringify({ ...(await patchSizeTokens(work, chapterId)), ...paths() }));
    return;
  }
  const staged = isBuild
    ? { sources: await readSources(inventory, localSource), gapFill: null }
    : await stageSources(work, inventory);
  const { sources, gapFill } = staged;
  if (action === 'stage') {
    console.log(JSON.stringify({ ...paths(), jp_files: sources.size, gap_fill: Boolean(gapFill) }));
    return;
  }
  const { files, validation } = chapterFiles(inventory, sources, gapFill);
  await publish(work, chapterId, files);
  console.log(JSON.stringify({
    ...validation,
    ...paths(),
    jp_files: sources.size,
    tsv_path: join(work, chapterId, chapterId + '.tsv'),
  }));
}

const isEntryPoint = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntryPoint) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
