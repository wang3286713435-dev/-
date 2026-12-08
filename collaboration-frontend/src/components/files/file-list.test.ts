import assert from 'node:assert/strict';
import test from 'node:test';

import {
  collaborationAssetContentUrl,
  filterProjectFiles,
  formatFileSize,
  isControlledPreviewSupported,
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

test('Office formats may request controlled converted previews without making their source inline-safe', () => {
  assert.equal(isControlledPreviewSupported('application/msword', '说明.doc'), true);
  assert.equal(isControlledPreviewSupported('application/octet-stream', '说明.DOCX'), true);
  assert.equal(isControlledPreviewSupported(null, '统计.xlsx'), true);
  assert.equal(isControlledPreviewSupported('application/vnd.ms-powerpoint', '演示.ppt'), true);
  assert.equal(isControlledPreviewSupported('application/pdf', '预览.pdf'), true);
  assert.equal(isControlledPreviewSupported(null, 'source.ifc'), false);
  assert.equal(isControlledPreviewSupported(null, '说明.docx.exe'), false);
  assert.equal(isInlinePreviewSupported('application/msword'), false);
});

test('asset access handles stay opaque and are encoded into the controlled same-origin path', () => {
  assert.equal(
    collaborationAssetContentUrl('ticket/with unsafe?characters'),
    '/api/collaboration/asset-content/ticket%2Fwith%20unsafe%3Fcharacters'
  );
});
