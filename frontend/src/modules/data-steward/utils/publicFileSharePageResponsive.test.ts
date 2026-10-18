import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const pageSource = readFileSync(
  new URL('../pages/PublicFileSharePage.vue', import.meta.url),
  'utf8'
);

test('keeps the public share surface inside narrow mobile viewports', () => {
  assert.match(pageSource, /\.public-file-share,\s*\.public-file-share \*/);
  assert.match(pageSource, /box-sizing:\s*border-box/);
  assert.match(pageSource, /\.public-file-share\s*\{[\s\S]*?min-width:\s*0/);
  assert.match(pageSource, /\.public-file-share\s*\{[\s\S]*?overflow-x:\s*hidden/);
  assert.match(pageSource, /\.public-file-share__panel\s*\{[\s\S]*?width:\s*min\(100%,\s*560px\)/);
  assert.match(pageSource, /padding-bottom:[^;]*env\(safe-area-inset-bottom\)/);
});

test('wraps long file, error and action text without shrinking tap targets', () => {
  assert.match(pageSource, /\.public-file-share__file h1[\s\S]*?overflow-wrap:\s*anywhere/);
  assert.match(pageSource, /\.public-file-share__error[\s\S]*?overflow-wrap:\s*anywhere/);
  assert.match(pageSource, /\.public-file-share__primary,[\s\S]*?min-height:\s*(?:4[4-9]|[5-9]\d)px/);
  assert.match(pageSource, /\.public-file-share__primary,[\s\S]*?white-space:\s*normal/);
});

test('polls database progress only while the page is visible', () => {
  assert.match(pageSource, /document\.visibilityState/);
  assert.match(pageSource, /visibilitychange/);
  assert.match(pageSource, /3_000/);
  assert.match(pageSource, /10_000/);
  assert.match(pageSource, /120_000/);
  assert.match(pageSource, /summary\.cacheState === 'UPLOADING'/);
  assert.match(pageSource, /summary\.cacheState === 'VERIFYING'/);
  assert.match(pageSource, /summary\.uploadedBytes/);
});
