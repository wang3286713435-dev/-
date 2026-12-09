import assert from 'node:assert/strict';
import test from 'node:test';

import {
  canInlinePreview,
  fileBrowserCanPreview,
  fileBrowserActions,
  fileBrowserAvailability,
  fileBrowserContextActions,
  fileBrowserReadOnlyNasActions
} from './file-browser-resource';
import type { FileBrowserFile } from '@/types/file-manager';

test('NAS-only files stay visible but fail closed even if a stale response lists actions', () => {
  const file: FileBrowserFile = {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'NAS_ONLY',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD'],
      rowVersion: 0,
      identity: {
        directoryId: 'directory-12',
        parentId: null,
        fileId: 'file-81',
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
    name: '历史图纸.dwg',
    fileKind: 'DRAWING',
    mimeType: 'application/acad',
    sizeBytes: 4096,
    updatedAt: null
  };

  assert.equal(fileBrowserAvailability(file), 'UNAVAILABLE');
  assert.deepEqual(fileBrowserActions(file), []);
});

test('Office controlled-preview eligibility still requires stored active content and server PREVIEW permission', () => {
  const file: FileBrowserFile = {
    access: {
      projectId: '503', resourceType: 'FILE', lifecycleState: 'ACTIVE', storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE', allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD'], rowVersion: 0,
      identity: { directoryId: 'directory-12', parentId: null, fileId: 'office-file', revisionId: 'revision-office',
        trashEntryId: null, copyTaskId: null, zipTaskId: null, uploadSessionId: null }
    },
    name: '施工说明.docx', fileKind: 'DOCUMENT', mimeType: 'application/octet-stream', sizeBytes: 8192, updatedAt: null
  };
  assert.equal(canInlinePreview(file), false);
  assert.equal(fileBrowserCanPreview(file), true);
  assert.deepEqual(fileBrowserContextActions(file), ['PREVIEW', 'DOWNLOAD']);
  assert.equal(fileBrowserCanPreview({ ...file, access: { ...file.access, allowedActions: ['VIEW', 'DOWNLOAD'] } }), false);
  assert.equal(fileBrowserCanPreview({ ...file, access: { ...file.access, storageState: 'NAS_ONLY' } }), false);
  assert.equal(fileBrowserCanPreview({ ...file, name: '施工说明.docx.exe' }), false);
});

test('M1 exposes server-authorized read and management actions for a stored active file', () => {
  const file: FileBrowserFile = {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD', 'MOVE', 'TRASH'],
      rowVersion: 0,
      identity: {
        directoryId: 'directory-12',
        parentId: null,
        fileId: 'file-82',
        revisionId: 'revision-7',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
    name: '施工说明.pdf',
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 8192,
    updatedAt: '2026-07-23T12:00:00Z'
  };

  assert.equal(fileBrowserAvailability(file), 'AVAILABLE');
  assert.deepEqual(fileBrowserActions(file), [
    'PREVIEW',
    'DOWNLOAD',
    'MOVE',
    'TRASH'
  ]);
});

test('right-click hides preview when the stored file MIME cannot be rendered inline', () => {
  const file: FileBrowserFile = {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD'],
      rowVersion: 0,
      identity: {
        directoryId: 'directory-12',
        parentId: null,
        fileId: 'file-83',
        revisionId: 'revision-8',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
    name: '未识别格式文件.bin',
    fileKind: 'DOCUMENT',
    mimeType: 'application/octet-stream',
    sizeBytes: 8192,
    updatedAt: '2026-08-27T10:00:00Z'
  };

  assert.deepEqual(fileBrowserContextActions(file), ['DOWNLOAD']);
});

test('inline preview eligibility requires both server permission and a safe MIME', () => {
  const file: FileBrowserFile = {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD'],
      rowVersion: 0,
      identity: {
        directoryId: 'directory-12',
        parentId: null,
        fileId: 'file-84',
        revisionId: 'revision-9',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
    name: '安全预览.pdf',
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 8192,
    updatedAt: '2026-08-27T10:00:00Z'
  };

  assert.equal(canInlinePreview(file), true);
  assert.equal(canInlinePreview({ ...file, mimeType: 'application/octet-stream' }), false);
  assert.equal(canInlinePreview({
    ...file,
    access: { ...file.access, allowedActions: ['VIEW', 'DOWNLOAD'] }
  }), false);
});

test('NAS_READ_ONLY exposes only current-file PREVIEW/DOWNLOAD and never masquerades as OBJECT_STORED', () => {
  const file: FileBrowserFile = {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'NAS_READ_ONLY',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD', 'RENAME', 'MOVE', 'COPY', 'TRASH', 'SHARE'],
      rowVersion: 0,
      identity: {
        directoryId: 'directory-12',
        parentId: null,
        fileId: 'file-nas-ro',
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
    name: '归档图纸.pdf',
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 4096,
    updatedAt: null
  };

  assert.equal(fileBrowserAvailability(file), 'NAS_READ_ONLY');
  assert.notEqual(fileBrowserAvailability(file), 'AVAILABLE');
  assert.deepEqual(fileBrowserActions(file), []);
  assert.equal(fileBrowserCanPreview(file), false);
  assert.equal(canInlinePreview(file), false);
  assert.deepEqual(fileBrowserReadOnlyNasActions(file), ['PREVIEW', 'DOWNLOAD']);
  assert.deepEqual(fileBrowserContextActions(file), ['PREVIEW', 'DOWNLOAD']);

  const downloadOnly = { ...file, access: { ...file.access, allowedActions: ['VIEW' as const, 'DOWNLOAD' as const] } };
  assert.deepEqual(fileBrowserReadOnlyNasActions(downloadOnly), ['DOWNLOAD']);
  assert.deepEqual(fileBrowserContextActions(downloadOnly), ['DOWNLOAD']);

  const trashed = { ...file, access: { ...file.access, lifecycleState: 'TRASHED' } };
  assert.equal(fileBrowserAvailability(trashed), 'UNAVAILABLE');
  assert.deepEqual(fileBrowserReadOnlyNasActions(trashed), []);
});
