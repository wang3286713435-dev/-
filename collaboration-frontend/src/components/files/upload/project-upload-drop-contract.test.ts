import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const files = readFileSync(new URL('../UnifiedProjectFilesCandidate.vue', import.meta.url), 'utf8');

test('desktop files dropped on the workspace reach the existing transfer queue without the picker', () => {
  const handler = /function openDroppedFiles[\s\S]+?\n}/.exec(files)?.[0] ?? '';
  assert.match(handler, /scopedTransfers\.value\?\.uploads\.enqueue/);
  assert.match(handler, /automaticDrop: true/);
  assert.doesNotMatch(handler, /stageUpload|uploadOpen\.value\s*=\s*true/);
  assert.match(files, /@upload="openUpload"/);
});
