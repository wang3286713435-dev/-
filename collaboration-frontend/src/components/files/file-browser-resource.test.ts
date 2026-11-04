import assert from 'node:assert/strict';
import test from 'node:test';

import {
  fileBrowserActions,
  fileBrowserAvailability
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

import { fileBrowserCanPreview } from './file-browser-resource';
test('Office preview entry requires active stored file and server PREVIEW permission', () => {
  const file: FileBrowserFile = {
    name: 'fixture.docx', fileKind: 'DOCUMENT', mimeType: 'application/octet-stream', sizeBytes: 100, updatedAt: null,
    access: { projectId: '503', resourceType: 'FILE', lifecycleState: 'ACTIVE', storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE', allowedActions: ['VIEW', 'PREVIEW'], rowVersion: 1,
      identity: { fileId: 'lfh_test', revisionId: 'lrh_fixed', directoryId: 'ldh_root', parentId: null, trashEntryId: null, copyTaskId: null, zipTaskId: null, uploadSessionId: null } }
  };
  assert.equal(fileBrowserCanPreview(file), true);
  assert.equal(fileBrowserCanPreview({ ...file, name: 'fixture.exe' }), false);
  assert.equal(fileBrowserCanPreview({ ...file, access: { ...file.access, allowedActions: ['VIEW'] } }), false);
  assert.equal(fileBrowserCanPreview({ ...file, access: { ...file.access, storageState: 'NAS_ONLY' } }), false);
  assert.equal(fileBrowserCanPreview({ ...file, access: { ...file.access, lifecycleState: 'TRASHED' } }), false);
});
