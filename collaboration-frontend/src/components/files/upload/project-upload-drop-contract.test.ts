import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const files = readFileSync(new URL('../UnifiedProjectFilesCandidate.vue', import.meta.url), 'utf8');

test('both toolbar file picking and desktop drag-drop feed directly into the single transfer queue', () => {
  assert.match(files, /@upload-files="enqueuePickedFiles"/);
  assert.match(files, /@drop-files="enqueueDroppedFiles"/);
  assert.match(files, /scopedTransfers\.value\?\.uploads\.enqueue/);
  assert.match(files, /function enqueuePickedFiles[\s\S]*enqueueFiles\(files, false\)/);
  assert.match(files, /function enqueueDroppedFiles[\s\S]*enqueueFiles\(files, true\)/);
  assert.doesNotMatch(files, /FileUploadDialog|FileUploadRecoveryPanel|uploadOpen/);
});
