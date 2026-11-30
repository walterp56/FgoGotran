import test from 'node:test';
import assert from 'node:assert/strict';
import { parseJapaneseScript } from '../japanese-script.mjs';

function script(lines) {
  return ['＄01', ...lines].join('\n') + '\n';
}

test('ignores voice, color, and presentation commands inside a dialogue box', () => {
  const entries = parseJapaneseScript('s', script([
    '＠A',
    '[tVoice ChrVoice_1 0_T010]',
    '[FF4040]',
    '[effectmessage bit_talk_change_text01 440,177 4.7 19]',
    '[wt 2.0]',
    'visible[r]line',
    '[wait tVoice]',
    '[k]',
  ]));
  assert.deepEqual(entries.map((row) => [row.name, row.dialog]), [['A', 'visible\nline']]);
});

test('accepts choices with a cost field and an empty gender variant', () => {
  const entries = parseJapaneseScript('s', script([
    '？1,1000：one',
    '？2,2000：two',
    '？！',
    '＠A',
    '？1：……[&だ:]',
    '？！',
  ]));
  assert.deepEqual(entries.map((row) => [row.type, row.dialog]), [
    ['choice', 'one'],
    ['choice', 'two'],
    ['choice', '……[&だ:]'],
  ]);
});

test('ignores a branch terminator without an open choice group', () => {
  const entries = parseJapaneseScript('s', script([
    '＠A',
    'before',
    '[k]',
    '[label select_end]',
    '？！',
    '＠B',
    'after',
    '[k]',
  ]));
  assert.deepEqual(entries.map((row) => [row.name, row.dialog]), [['A', 'before'], ['B', 'after']]);
});

test('expands nested ruby and line rules inside a gender control', () => {
  const entries = parseJapaneseScript('s', script([
    '＠A',
    '[&[#所謂:いわゆる]、男:女[line 3]]',
    '[k]',
  ]));
  assert.deepEqual(entries.map((row) => row.dialog), ['[&所謂〈いわゆる〉、男:女―――]']);
});
