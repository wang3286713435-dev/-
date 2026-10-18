import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('file filters expose labelled name and real-kind controls with a clear action', () => {
  const source = readFileSync(new URL('./FileFilters.vue', import.meta.url), 'utf8');

  assert.match(source, /<label[^>]*for="project-file-keyword"/);
  assert.match(source, /id="project-file-keyword"/);
  assert.match(source, /<label[^>]*for="project-file-kind"/);
  assert.match(source, /id="project-file-kind"/);
  assert.match(source, /清除筛选/);
  assert.match(source, /min-height:\s*44px/);
});

test('file list renders only real summary fields with accessible preview and download actions', () => {
  const source = readFileSync(new URL('./FileList.vue', import.meta.url), 'utf8');

  assert.match(source, /file\.originalName/);
  assert.match(source, /file\.fileKind/);
  assert.match(source, /file\.mimeType/);
  assert.match(source, /formatFileSize\(file\.sizeBytes\)/);
  assert.match(source, /isInlinePreviewSupported\(file\.mimeType\)/);
  assert.match(source, /emit\(['"]preview['"],\s*file\)/);
  assert.match(source, /emit\(['"]download['"],\s*file\)/);
  assert.match(source, /aria-label=/);
  assert.match(source, /@media\s*\(max-width:\s*640px\)/);
  assert.match(source, /min-height:\s*44px/);
  assert.doesNotMatch(source, /\{\{\s*file\.fileId\s*\}\}/);
  assert.doesNotMatch(source, /storageUri|objectKey|bucket|checksum|NAS/i);
});
