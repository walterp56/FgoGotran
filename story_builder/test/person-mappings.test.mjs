import test from 'node:test';
import assert from 'node:assert/strict';
import { personMappingsFor } from '../lib/person-mappings.mjs';

test('returns request-local first-person mappings for CN and TW', () => {
  const cn = personMappingsFor('アテシ、これはアテシのチョコ', 'cn');
  const tw = personMappingsFor('アテシ、これはアテシのチョコ', 'tw');
  assert.equal(cn.length, 1);
  assert.deepEqual([cn[0].source, cn[0].target, cn[0].category], ['アテシ', '本姑娘', 'first_person']);
  assert.equal(tw[0].target, '本姑娘');
});

test('does not inject a literal mapping for English', () => {
  assert.deepEqual(personMappingsFor('アテシ', 'en'), []);
});

test('matches standalone first-person forms without matching ordinary 私', () => {
  assert.equal(personMappingsFor('朕は許さぬ', 'cn')[0]?.target, '朕');
  assert.deepEqual(personMappingsFor('私はチョコを作った', 'cn'), []);
});

test('matches second-person forms with the table target', () => {
  const found = personMappingsFor('貴様、よくも', 'tw');
  assert.deepEqual([found[0].source, found[0].target, found[0].category], ['貴様', '你這傢伙', 'second_person']);
});

test('does not false-match なんじ in なんじゃないか or うぬ in うぬぼれ', () => {
  assert.deepEqual(personMappingsFor('殺すつもりなんじゃないか？', 'cn'), []);
  assert.deepEqual(personMappingsFor('なんじゃ、この曲……', 'tw'), []);
  assert.deepEqual(personMappingsFor('うぬぼれるな', 'cn'), []);
  assert.equal(personMappingsFor('なんじらに告ぐ', 'cn')[0]?.target, '汝');
  assert.equal(personMappingsFor('汝らに未来はない', 'tw')[0]?.target, '汝');
  assert.equal(personMappingsFor('馴れ馴れしいぞてめぇ！', 'cn')[0]?.target, '你这混蛋');
  assert.equal(personMappingsFor('見てめえの顔', 'cn')[0]?.target, '你这混蛋');
  assert.deepEqual(personMappingsFor('あてめ', 'cn'), []);
});
