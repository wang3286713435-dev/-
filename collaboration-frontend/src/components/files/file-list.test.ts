import assert from 'node:assert/strict';
import test from 'node:test';

import {
  collaborationAssetContentUrl,
  filterProjectFiles,
  formatFileSize,
  isInlinePreviewSupported
} from './file-list';
import type { CollaborationFileSummary } from '@/types/assets';

const files: CollaborationFileSummary[] = [
  {
    fileId: 81,
    originalName: '结构模型.rvt',
    fileKind: 'MODEL',
    mimeType: 'application/octet-stream',
    sizeBytes: 1024,
    currentRevisionId: 1001
  },
  {
    fileId: 82,
    originalName: '施工说明.PDF',
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 2048,
    currentRevisionId: null
  }
];

test('file filtering matches a trimmed file-name keyword without case sensitivity', () => {
  const result = filterProjectFiles(files, { keyword: '  pdf  ', fileKind: '' });

  assert.deepEqual(result.map((file) => file.originalName), ['施工说明.PDF']);
});

test('file filtering can narrow the current project list to one real file kind', () => {
  const result = filterProjectFiles(files, { keyword: '', fileKind: 'MODEL' });

  assert.deepEqual(result.map((file) => file.originalName), ['结构模型.rvt']);
});

test('file sizes are formatted for users without exposing storage details', () => {
  assert.equal(formatFileSize(0), '0 B');
  assert.equal(formatFileSize(1536), '1.5 KB');
  assert.equal(formatFileSize(2_621_440), '2.5 MB');
});

test('inline preview is offered only for media types the controlled gateway serves safely', () => {
  assert.equal(isInlinePreviewSupported('application/pdf'), true);
  assert.equal(isInlinePreviewSupported('image/jpeg'), true);
  assert.equal(isInlinePreviewSupported('video/mp4'), true);
  assert.equal(isInlinePreviewSupported('application/vnd.ms-excel'), false);
  assert.equal(isInlinePreviewSupported(null), false);
});

test('asset access handles stay opaque and are encoded into the controlled same-origin path', () => {
  assert.equal(
    collaborationAssetContentUrl('ticket/with unsafe?characters'),
    '/api/collaboration/asset-content/ticket%2Fwith%20unsafe%3Fcharacters'
  );
});

import { isControlledPreviewSupported } from './file-list';
test('controlled preview accepts six Office source types and NAS extension fallback without declaring inline support', () => {
  const types = ['application/msword', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    'application/vnd.ms-excel', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    'application/vnd.ms-powerpoint', 'application/vnd.openxmlformats-officedocument.presentationml.presentation'];
  ['doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx'].forEach((extension, i) => {
    assert.equal(isControlledPreviewSupported(types[i], `fixture.${extension}`), true);
    assert.equal(isControlledPreviewSupported('application/octet-stream', `fixture.${extension.toUpperCase()}`), true);
    assert.equal(isInlinePreviewSupported(types[i]), false);
  });
  for (const name of ['unknown.bin', 'macro.docm', 'fixture.docx.exe', 'drawing.dwg']) {
    assert.equal(isControlledPreviewSupported('application/octet-stream', name), false);
  }
  assert.equal(isControlledPreviewSupported(null, 'fixture.docx'), true);
  assert.equal(isControlledPreviewSupported('text/html', 'unknown.html'), false);
});
