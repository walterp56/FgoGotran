import test from 'node:test';
import assert from 'node:assert/strict';
import { punctuationProblems } from '../lib/punctuation-policy.mjs';

test('CN rejects Japanese corner quotes but allows 『』', () => {
  const rejected = punctuationProblems('cn', 'テスト', '這是「引用」');
  assert.deepEqual(rejected.errors, ['japanese-corner-quote-in-cn']);

  const allowed = punctuationProblems('cn', 'テスト', '這是『引用』');
  assert.deepEqual(allowed.errors, []);
});

test('CN warns on unbalanced 『』 without rewriting it', () => {
  const result = punctuationProblems('cn', 'テスト', '這是『未關閉');
  assert.ok(result.warnings.includes('unbalanced-corner-quote'));
});

test('CN flags ASCII punctuation next to Han but leaves foreign spans alone', () => {
  const chinese = punctuationProblems('cn', 'テスト', '這是中文,不是英文.');
  assert.ok(chinese.warnings.includes('ascii-punctuation-in-chinese'));

  const foreign = punctuationProblems('cn', 'テスト', 'READY, DAN, JOE');
  assert.ok(!foreign.warnings.includes('ascii-punctuation-in-chinese'));
});

test('CN flags ASCII ellipsis next to Han', () => {
  const result = punctuationProblems('cn', 'テスト', '等等...');
  assert.ok(result.warnings.includes('ascii-ellipsis-in-chinese'));
});

test('EN rejects corner quotes and fullwidth Chinese punctuation', () => {
  const quotes = punctuationProblems('en', 'テスト', 'He said 「hello」.');
  assert.deepEqual(quotes.errors, ['japanese-corner-quote-in-en']);

  const punctuation = punctuationProblems('en', 'テスト', 'Wait，what？');
  assert.ok(punctuation.warnings.includes('fullwidth-punctuation-in-english'));
});

test('line-rule bars must keep the source count', () => {
  const source = '―――待て';
  const unchanged = punctuationProblems('cn', source, '―――等等');
  assert.ok(!unchanged.warnings.includes('line-rule-bars-changed'));

  const changed = punctuationProblems('cn', source, '——等等');
  assert.ok(changed.warnings.includes('line-rule-bars-changed'));
});

test('ordinary Chinese and English rows produce no punctuation problems', () => {
  assert.deepEqual(punctuationProblems('cn', 'テスト', '這是正常的句子。'), { errors: [], warnings: [] });
  assert.deepEqual(punctuationProblems('en', 'テスト', 'This is a normal sentence.'), { errors: [], warnings: [] });
});

test('CN/TW allow standard Latin title abbreviations before Han names without hiding real ASCII punctuation', () => {
  assert.deepEqual(punctuationProblems('tw', 'テスト', 'Ms.克蘭\n歡迎來到這裡。'), { errors: [], warnings: [] });
  assert.deepEqual(punctuationProblems('cn', 'テスト', 'Dr.罗曼和Mr.福尔摩斯都来了。'), { errors: [], warnings: [] });

  const commaLeak = punctuationProblems('tw', 'テスト', 'Ms.克蘭,你好。');
  assert.ok(commaLeak.warnings.includes('ascii-punctuation-in-chinese'));

  const ellipsisLeak = punctuationProblems('tw', 'テスト', 'Ms...克蘭');
  assert.ok(ellipsisLeak.warnings.includes('ascii-ellipsis-in-chinese'));
});
