import assert from 'node:assert/strict';
import test from 'node:test';

import type { FileBrowserFile } from '@/types/file-manager';
import {
  INTERNAL_FILE_MOVE_MIME,
  canDragFileForMove,
  canDropFilesIntoDirectory,
  isInternalFileMoveDrag,
  resolveDraggedFiles
} from './file-drag-move';

function makeFile(id: string, allowedActions: string[] = ['VIEW', 'MOVE']): FileBrowserFile {
  return {
    name: `${id}.ifc`,
    mimeType: 'application/ifc',
    fileKind: 'MODEL',
    sizeBytes: 1024,
    currentRevisionNumber: 1,
    versionLabel: 'V1',
    updatedAt: null,
    locationLabel: null,
    searchMatch: null,
    access: {
      projectId: '844',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      availabilityReason: 'AVAILABLE',
      allowedActions: allowedActions as FileBrowserFile['access']['allowedActions'],
      rowVersion: 1,
      identity: {
        directoryId: null,
        parentId: null,
        fileId: id,
        revisionId: 'crh_1',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    }
  };
}

test('canDragFileForMove allows only available files with MOVE permission', () => {
  assert.equal(canDragFileForMove(makeFile('cfh_1', ['VIEW', 'MOVE'])), true);
  assert.equal(canDragFileForMove(makeFile('cfh_2', ['VIEW', 'DOWNLOAD'])), false);
});

test('resolveDraggedFiles drags selected batch when primary file is part of active selection', () => {
  const f1 = makeFile('cfh_1');
  const f2 = makeFile('cfh_2');
  const f3 = makeFile('cfh_3', ['VIEW']);
  const single = resolveDraggedFiles(f1, [f1, f2, f3], false, []);
  assert.deepEqual(single.map((f) => f.access.identity.fileId), ['cfh_1']);

  const batch = resolveDraggedFiles(f1, [f1, f2, f3], true, ['file:cfh_1', 'file:cfh_2', 'file:cfh_3']);
  assert.deepEqual(batch.map((f) => f.access.identity.fileId), ['cfh_1', 'cfh_2']);

  const nonSelected = resolveDraggedFiles(f2, [f1, f2], true, ['file:cfh_1']);
  assert.deepEqual(nonSelected.map((f) => f.access.identity.fileId), ['cfh_2']);
});

test('isInternalFileMoveDrag distinguishes internal moves from OS file uploads', () => {
  assert.equal(isInternalFileMoveDrag({ types: [INTERNAL_FILE_MOVE_MIME] } as unknown as DataTransfer, 0), true);
  assert.equal(isInternalFileMoveDrag({ types: ['Files'] } as unknown as DataTransfer, 1), false);
  assert.equal(isInternalFileMoveDrag({ types: ['text/plain'] } as unknown as DataTransfer, 1), true);
  assert.equal(isInternalFileMoveDrag({ types: ['text/plain'] } as unknown as DataTransfer, 0), false);
});

test('canDropFilesIntoDirectory prevents dropping onto active directory unless searching', () => {
  assert.equal(canDropFilesIntoDirectory(1, 'dir_b', 'dir_a', false), true);
  assert.equal(canDropFilesIntoDirectory(1, 'dir_a', 'dir_a', false), false);
  assert.equal(canDropFilesIntoDirectory(1, 'dir_a', 'dir_a', true), true);
  assert.equal(canDropFilesIntoDirectory(1, null, 'dir_a', false), true);
  assert.equal(canDropFilesIntoDirectory(1, null, null, false), false);
  assert.equal(canDropFilesIntoDirectory(0, 'dir_b', 'dir_a', false), false);
});
