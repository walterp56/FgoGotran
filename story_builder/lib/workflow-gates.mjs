// Three-gate approval guard for Story Library chapter runs.
//
// Only three approval gates exist in this workflow:
//   1. `tsv`         — prepare / refresh JP TSV and inventory
//   2. `translation` — sheet-init, export, next-wave, review-export, qa-apply, apply
//   3. `db`          — title-proposal, build-story-db, local package-story-release
//
// There is NO `publish` gate: CDN/S3 publication is handled manually by the owner.

import { existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const libDir = dirname(fileURLToPath(import.meta.url));
export const DEFAULT_STORY_WORK = resolve(libDir, '..', 'work');
export const VALID_GATES = ['tsv', 'translation', 'db'];

export function assertValidGate(gate) {
  if (gate === 'publish') {
    throw new Error(
      'There is no "publish" gate. CDN/S3 publication is handled manually by the owner; stop after local DB verification.'
    );
  }
  if (!VALID_GATES.includes(gate)) {
    throw new Error(`Unknown gate "${gate}". Valid gates: ${VALID_GATES.join(', ')}.`);
  }
}

export function gatesFilePath(work, chapterId) {
  return join(resolve(work), chapterId, 'gates.json');
}

export function shouldEnforceGates(work) {
  if (process.env.FGO_ENFORCE_GATES === '1') return true;
  if (process.env.FGO_ENFORCE_GATES === '0') return false;
  return resolve(work) === DEFAULT_STORY_WORK;
}

export function readGateState(work, chapterId) {
  const filePath = gatesFilePath(work, chapterId);
  const empty = {
    schema_version: 1,
    chapter_id: chapterId,
    gates: { tsv: null, translation: null, db: null },
  };
  if (!existsSync(filePath)) return empty;
  try {
    const parsed = JSON.parse(readFileSync(filePath, 'utf8'));
    return {
      schema_version: 1,
      chapter_id: chapterId,
      gates: {
        tsv: parsed?.gates?.tsv ?? null,
        translation: parsed?.gates?.translation ?? null,
        db: parsed?.gates?.db ?? null,
      },
    };
  } catch {
    return empty;
  }
}

function writeGateState(work, chapterId, state) {
  const filePath = gatesFilePath(work, chapterId);
  mkdirSync(dirname(filePath), { recursive: true });
  const tmp = filePath + '.tmp-' + process.pid + '-' + Date.now();
  writeFileSync(tmp, JSON.stringify(state, null, 2) + '\n', 'utf8');
  renameSync(tmp, filePath);
  return filePath;
}

/**
 * Record explicit user approval for one gate (`tsv`, `translation`, or `db`).
 * Approving an earlier gate resets downstream gates so day-by-day runs still
 * require fresh approval at each subsequent gate.
 */
export function approveGate(work, chapterId, gate, { note = '' } = {}) {
  assertValidGate(gate);
  const state = readGateState(work, chapterId);
  const now = new Date().toISOString();
  state.gates[gate] = {
    approved: true,
    approved_at_utc: now,
    ...(note ? { note } : {}),
  };
  if (gate === 'tsv') {
    state.gates.translation = null;
    state.gates.db = null;
  } else if (gate === 'translation') {
    state.gates.db = null;
  }
  const path = writeGateState(work, chapterId, state);
  return {
    ok: true,
    chapter_id: chapterId,
    approved_gate: gate,
    gates: state.gates,
    next_gate: nextPendingGate(state),
    gates_path: path,
  };
}

export function resetGates(work, chapterId) {
  const state = {
    schema_version: 1,
    chapter_id: chapterId,
    gates: { tsv: null, translation: null, db: null },
  };
  const path = writeGateState(work, chapterId, state);
  return {
    ok: true,
    chapter_id: chapterId,
    reset: true,
    gates: state.gates,
    next_gate: 'approve tsv',
    gates_path: path,
  };
}

export function nextPendingGate(state) {
  if (!state?.gates?.tsv?.approved) return 'approve tsv';
  if (!state?.gates?.translation?.approved) return 'approve translation';
  if (!state?.gates?.db?.approved) return 'approve db';
  return 'done (owner handles publication manually)';
}

export function gateStatus(work, chapterId) {
  const state = readGateState(work, chapterId);
  return {
    chapter_id: chapterId,
    enforced: shouldEnforceGates(work),
    gates: state.gates,
    next_gate: nextPendingGate(state),
    gates_path: gatesFilePath(work, chapterId),
  };
}

/**
 * Enforce that `gate` (`tsv`, `translation`, or `db`) has been explicitly
 * approved before running a write/advance action in the default work tree
 * (or whenever `FGO_ENFORCE_GATES=1`).
 */
export function requireGate(work, chapterId, gate, actionLabel = '') {
  assertValidGate(gate);
  if (!shouldEnforceGates(work)) return;
  const state = readGateState(work, chapterId);
  if (state.gates[gate]?.approved) return;
  const label = actionLabel || gate;
  throw new Error(
    `GATE BLOCKED: "${label}" for ${chapterId} requires explicit user approval for gate "${gate}".\n` +
    `Stop immediately and ask the user to reply \`approve ${gate}\`.\n` +
    `Only after the user replies \`approve ${gate}\`, record it with:\n` +
    `  node story_builder/story-gate.mjs approve ${chapterId} ${gate}`
  );
}
