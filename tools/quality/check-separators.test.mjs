import assert from 'node:assert/strict';
import { test } from 'node:test';
import { violates } from './check-separators.mjs';

const dot = String.fromCodePoint(0xb7);
test('reject literal, encoded and lookalike separators even without spaces', () => {
  for (const mark of [
    dot,
    '\\u' + '00b7',
    '\\x' + 'B7',
    '&' + 'middot;',
    '&#' + '183;',
    '&#x' + 'B7;',
    String.fromCodePoint(0x2022),
  ]) {
    assert.ok(violates('page.vue', '司机' + mark + '在线'), mark);
  }
});
test('allow layout spacing, prices and masked balances', () => {
  assert.equal(violates('page.vue', '车费　12.50 元　••••'), false);
});
test('legacy parser exception does not allow output on the same line', () => {
  const path = 'backend/src/main/resources/static/ui.js';
  const pattern = '/ \\u' + '00b7 /g';
  assert.equal(violates(path, pattern), false);
  assert.ok(violates(path, pattern + dot));
  assert.ok(violates('page.vue', pattern));
});
