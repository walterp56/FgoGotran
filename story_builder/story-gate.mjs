#!/usr/bin/env node
// Record or inspect explicit user approval for the three Story Library gates:
//   approve tsv -> approve translation -> approve db
// There is NO publish gate (CDN/S3 publication is handled manually by the owner).

import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  DEFAULT_STORY_WORK,
  approveGate,
  gateStatus,
  resetGates,
} from './lib/workflow-gates.mjs';

const usage = [
  'Usage:',
  '  node story_builder/story-gate.mjs status <chapter-id> [work-dir]',
  '  node story_builder/story-gate.mjs approve <chapter-id> <tsv|translation|db> [work-dir]',
  '  node story_builder/story-gate.mjs reset <chapter-id> [work-dir]',
].join('\n');

function validChapterId(value) {
  return /^[a-z0-9][a-z0-9-]*$/i.test(String(value ?? ''));
}

function main(argv) {
  const [action, chapterId, third, fourth] = argv;
  if (!action || !validChapterId(chapterId)) throw new Error(usage);
  if (action === 'status') {
    const work = resolve(third ?? DEFAULT_STORY_WORK);
    console.log(JSON.stringify(gateStatus(work, chapterId), null, 2));
    return;
  }
  if (action === 'reset') {
    const work = resolve(third ?? DEFAULT_STORY_WORK);
    console.log(JSON.stringify(resetGates(work, chapterId), null, 2));
    return;
  }
  if (action === 'approve') {
    if (!third) throw new Error(usage);
    const work = resolve(fourth ?? DEFAULT_STORY_WORK);
    console.log(JSON.stringify(approveGate(work, chapterId, third), null, 2));
    return;
  }
  throw new Error(usage);
}

const isEntryPoint = process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntryPoint) {
  try {
    main(process.argv.slice(2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
