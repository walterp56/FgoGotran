import test from 'node:test';
import assert from 'node:assert/strict';
import {
  buildCharacterContextIndex,
  characterContextsForSpeakers,
  normalizeCharacterName,
} from '../lib/character-context.mjs';

const HEADER = [
  'speaker_id', 'aliases', 'base_general', 'base_english', 'source_pattern',
  'conditional_general', 'conditional_english', 'prompt_sakura',
];

function row(speaker, aliases, sourcePattern = 'でち') {
  return [
    speaker, aliases, 'polite and earnest', 'polite and earnest', sourcePattern,
    'add a chirp only with the tic', 'add a chirp only with the tic', 'zh guidance',
  ];
}

test('builds a speaker/alias index and selects only present speakers', () => {
  const index = buildCharacterContextIndex([
    HEADER,
    row('ベニ', 'ベニ,ちびベニ'),
    row('別キャラ', '別名'),
  ]);

  assert.equal(index.profiles.length, 2);
  const exact = characterContextsForSpeakers(index, ['ベニ']);
  assert.equal(exact.length, 1);
  assert.equal(exact[0].speaker, 'ベニ');
  assert.equal(exact[0].source_pattern, 'でち');
  assert.equal(exact[0].conditional_general, 'add a chirp only with the tic');

  const alias = characterContextsForSpeakers(index, ['ちびベニ']);
  assert.equal(alias.length, 1);
  assert.equal(alias[0].speaker, 'ベニ');

  const absent = characterContextsForSpeakers(index, ['知らない人']);
  assert.deepEqual(absent, []);
});

test('deduplicates a speaker selected by both exact name and alias', () => {
  const index = buildCharacterContextIndex([HEADER, row('ベニ', 'ベニ,ちびベニ')]);
  const selected = characterContextsForSpeakers(index, ['ベニ', 'ちびベニ']);
  assert.equal(selected.length, 1);
});

test('normalizes whitespace and full-width forms in speaker names', () => {
  assert.equal(normalizeCharacterName('  ＢＥＮＩ  '), 'BENI');
  const index = buildCharacterContextIndex([HEADER, row('ＢＥＮＩ', '')]);
  assert.equal(characterContextsForSpeakers(index, ['BENI']).length, 1);
});

test('empty context table is valid', () => {
  const index = buildCharacterContextIndex([HEADER]);
  assert.deepEqual(index.profiles, []);
  assert.deepEqual(characterContextsForSpeakers(index, ['ベニ']), []);
});

test('a malformed header fails loudly', () => {
  assert.throws(
    () => buildCharacterContextIndex([['wrong', 'header'], row('ベニ', '')]),
    /character_context_prompts/,
  );
});
