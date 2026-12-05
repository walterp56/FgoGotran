#!/usr/bin/env node
/**
 * Chocolate servant catalog workflow.
 *
 * This step is metadata-only: it maps Valentine event-shop chocolate CEs to
 * their owning servant and selects one canonical latest script per servant.
 * It deliberately does not create TSV files, chapter databases, or releases;
 * those remain a later, separately approved build step.
 *
 * Usage:
 *   node story_builder/chocolate-library.mjs discover --event 80603 [--event 80043 ...]
 *   node story_builder/chocolate-library.mjs audit [manifest.json]
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const atlas = 'https://api.atlasacademy.io';
const scriptDir = dirname(fileURLToPath(import.meta.url));
const defaultManifest = join(scriptDir, 'work', 'chocolate-manifest.json');
const prefix = 'chocolate-';

export function chapterIdForServant(servantId) {
  if (!Number.isSafeInteger(servantId) || servantId <= 0) {
    throw new Error('servantId must be a positive safe integer');
  }
  return prefix + servantId;
}

export function parseChapterId(chapterId) {
  const match = /^chocolate-(\d+)$/.exec(chapterId);
  if (!match) throw new Error('invalid chocolate chapter id: ' + chapterId);
  return Number(match[1]);
}

function assertId(value, label) {
  if (!Number.isSafeInteger(value) || value <= 0) throw new Error(label + ' must be a positive integer');
}

function clean(value) {
  return String(value ?? '').replace(/\s+/g, ' ').trim();
}

function scriptIdOf(shop) {
  return typeof shop?.scriptId === 'string' && /^\d+$/.test(shop.scriptId) ? shop.scriptId : null;
}

/**
 * Build the servant grouping from event metadata and CE-owner metadata.
 *
 * `events` is [{id, name, startedAt, shop}].
 * `ownerByCe` maps a chocolate CE id to {ce_id, servant_id, servant_name}.
 * The shop's targetIds are chocolate CE ids, not servant ids.
 */
export function buildManifest(events, ownerByCe, generatedAt = new Date().toISOString()) {
  const byServant = new Map();
  for (const event of events) {
    const eventId = Number(event.id);
    assertId(eventId, 'event.id');
    const startedAt = Number(event.startedAt ?? event.started_at ?? 0);
    for (const shop of event.shop ?? []) {
      const scriptId = scriptIdOf(shop);
      if (!scriptId) continue;
      const ceIds = Array.isArray(shop.targetIds) ? shop.targetIds : [];
      for (const rawCe of ceIds) {
        const ceId = Number(rawCe);
        if (!Number.isSafeInteger(ceId) || ceId <= 0) continue;
        const owner = ownerByCe.get(ceId) ?? ownerByCe.get(String(ceId));
        if (!owner?.servant_id) continue;
        const servantId = Number(owner.servant_id);
        if (!Number.isSafeInteger(servantId) || servantId <= 0) continue;
        if (!byServant.has(servantId)) {
          byServant.set(servantId, {
            servant_id: servantId,
            servant_name: clean(owner.servant_name),
            variants: [],
          });
        }
        const chapter = byServant.get(servantId);
        if (!chapter.servant_name && owner.servant_name) chapter.servant_name = clean(owner.servant_name);
        if (chapter.variants.some((variant) => variant.event_id === eventId && variant.script_id === scriptId)) continue;
        chapter.variants.push({
          event_id: eventId,
          event_name: clean(event.name),
          started_at: startedAt,
          ce_id: ceId,
          ce_name: clean(owner.ce_name),
          script_id: scriptId,
          script_name: clean(shop.scriptName || owner.ce_name),
          slot: Number(shop.slot ?? 0),
          priority: Number(shop.priority ?? 0),
          shop_id: Number(shop.id ?? 0),
        });
      }
    }
  }

  const chapters = [...byServant.values()].map((chapter) => {
    chapter.variants.sort((left, right) =>
      right.started_at - left.started_at || right.event_id - left.event_id || left.script_id.localeCompare(right.script_id));
    const canonical = chapter.variants[0];
    return {
      chapter_id: chapterIdForServant(chapter.servant_id),
      servant_id: chapter.servant_id,
      servant_name: chapter.servant_name,
      canonical,
      variants: chapter.variants,
    };
  }).sort((left, right) => left.servant_id - right.servant_id);

  return {
    version: 1,
    generated_at: generatedAt,
    chapters,
    summary: {
      chapters: chapters.length,
      multi_variant: chapters.filter((chapter) => chapter.variants.length > 1).length,
      canonical_events: [...new Set(chapters.map((chapter) => chapter.canonical.event_id))].sort((a, b) => a - b),
    },
  };
}

export function validateManifest(manifest) {
  const problems = [];
  if (manifest?.version !== 1) problems.push('manifest version must be 1');
  if (!Array.isArray(manifest?.chapters)) return problems.concat('chapters must be an array');
  const seen = new Set();
  for (const chapter of manifest.chapters) {
    try {
      const servantId = parseChapterId(chapter.chapter_id);
      if (servantId !== chapter.servant_id) problems.push(chapter.chapter_id + ': servant id mismatch');
    } catch (error) {
      problems.push(error.message);
    }
    if (seen.has(chapter.chapter_id)) problems.push(chapter.chapter_id + ': duplicate chapter');
    seen.add(chapter.chapter_id);
    if (!chapter.canonical?.script_id) problems.push(chapter.chapter_id + ': canonical script missing');
    if (!chapter.canonical?.event_id) problems.push(chapter.chapter_id + ': canonical event missing');
    if (!Array.isArray(chapter.variants) || chapter.variants.length === 0) {
      problems.push(chapter.chapter_id + ': variants missing');
    }
  }
  return problems;
}

async function fetchJson(url, { attempts = 3 } = {}) {
  let lastError;
  for (let attempt = 0; attempt < attempts; attempt++) {
    try {
      const response = await fetch(url, { signal: AbortSignal.timeout(30_000) });
      if (!response.ok) throw new Error('HTTP ' + response.status + ' for ' + url);
      return await response.json();
    } catch (error) {
      lastError = error;
      if (attempt + 1 < attempts) await new Promise((resolveDelay) => setTimeout(resolveDelay, 500 * (attempt + 1)));
    }
  }
  throw lastError;
}

async function discover(events, out) {
  const ownerByCe = new Map();
  const ceIds = new Set();
  for (const event of events) {
    for (const shop of event.shop ?? []) {
      if (!scriptIdOf(shop)) continue;
      for (const ceId of shop.targetIds ?? []) if (Number.isSafeInteger(Number(ceId)) && Number(ceId) > 0) ceIds.add(Number(ceId));
    }
  }
  const ids = [...ceIds];
  let cursor = 0;
  async function worker() {
    while (true) {
      const index = cursor++;
      if (index >= ids.length) return;
      const ceId = ids[index];
      const ce = await fetchJson(atlas + '/nice/JP/svt/' + ceId);
      const servantId = Number(ce.valentineEquipOwner ?? 0);
      if (!servantId) continue;
      const servant = await fetchJson(atlas + '/nice/JP/svt/' + servantId);
      ownerByCe.set(ceId, {
        ce_id: ceId,
        ce_name: clean(ce.name),
        servant_id: servantId,
        servant_name: clean(servant.name),
      });
    }
  }
  await Promise.all(Array.from({ length: 8 }, worker));
  const manifest = buildManifest(events, ownerByCe);
  writeFileSync(out, JSON.stringify(manifest, null, 2) + '\n', 'utf8');
  return { out, ...manifest.summary };
}

async function main(argv) {
  const [command, ...rest] = argv;
  if (command === 'audit') {
    const path = rest[0] ? resolve(rest[0]) : defaultManifest;
    const manifest = JSON.parse(readFileSync(path, 'utf8'));
    const problems = validateManifest(manifest);
    console.log(JSON.stringify({ ok: problems.length === 0, manifest: path, problems, summary: manifest.summary }, null, 2));
    if (problems.length) process.exitCode = 1;
    return;
  }
  if (command !== 'discover') throw new Error('Usage: discover --event <id> [--event <id> ...] [--out <manifest>] | audit [manifest]');
  const eventIds = [];
  let out = defaultManifest;
  for (let index = 0; index < rest.length; index++) {
    if (rest[index] === '--event') {
      const id = Number(rest[++index]);
      assertId(id, '--event');
      eventIds.push(id);
    } else if (rest[index] === '--out') {
      out = resolve(rest[++index]);
    } else {
      throw new Error('unexpected argument: ' + rest[index]);
    }
  }
  if (!eventIds.length) throw new Error('at least one --event is required');
  const events = [];
  for (const id of [...new Set(eventIds)]) events.push(await fetchJson(atlas + '/nice/JP/event/' + id));
  const result = await discover(events, out);
  console.log(JSON.stringify({ ok: true, ...result }, null, 2));
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
