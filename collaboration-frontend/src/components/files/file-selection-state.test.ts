import assert from 'node:assert/strict';
import test from 'node:test';

import type { UnifiedFileStorageState } from '@zhuoyu/platform-contracts';

import { FileSelectionController, selectableActions } from './file-selection-state';
import type { FileBrowserDirectory, FileBrowserFile } from '@/types/file-manager';

function file(
  fileId: string,
  actions: FileBrowserFile['access']['allowedActions'],
  rowVersion = 1,
  storageState: UnifiedFileStorageState = 'OBJECT_STORED'
): FileBrowserFile {
  return {
    name: `${fileId}.pdf`,
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 100,
    updatedAt: null,
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState,
      availabilityReason: storageState === 'OBJECT_STORED' ? 'AVAILABLE' : 'NOT_OBJECTIFIED',
      allowedActions: actions,
      rowVersion,
      identity: {
        directoryId: 'ldh_root',
        parentId: null,
        fileId,
        revisionId: `lrh_${fileId}`,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    }
  };
}

function directory(
  directoryId: string,
  actions: FileBrowserDirectory['access']['allowedActions']
): FileBrowserDirectory {
  return {
    name: directoryId,
    hasChildren: false,
    fileCount: 0,
    totalSizeBytes: 0,
    access: {
      projectId: '503',
      resourceType: 'DIRECTORY',
      lifecycleState: 'ACTIVE',
      storageState: 'NOT_APPLICABLE',
      availabilityReason: 'AVAILABLE',
      allowedActions: actions,
      rowVersion: 2,
      identity: {
        directoryId,
        parentId: 'ldh_root',
        fileId: null,
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    }
  };
}

test('selection is project-scoped and computes only the common server-authorized actions', () => {
  const controller = new FileSelectionController(503);
  const first = file('lfh_a', ['VIEW', 'MOVE', 'COPY', 'TRASH', 'ZIP']);
  const second = directory('ldh_b', ['VIEW', 'COPY', 'TRASH', 'ZIP']);

  assert.equal(controller.toggle(first, [first, second]), true);
  assert.equal(controller.toggle(second, [first, second]), true);
  assert.deepEqual(controller.actionIntersection, ['COPY', 'TRASH', 'ZIP']);
  assert.deepEqual(controller.selectedKeys, ['file:lfh_a', 'directory:ldh_b']);

  controller.replaceProject(504);
  assert.deepEqual(controller.selectedKeys, []);
  assert.equal(controller.toggle(first, [first]), false);
});

test('page and shift-range selection exclude unavailable, NAS_READ_ONLY, or versionless resources', () => {
  const controller = new FileSelectionController(503);
  const nasReadOnly = file('lfh_nas_ro', ['VIEW', 'PREVIEW', 'DOWNLOAD', 'MOVE', 'COPY', 'TRASH', 'ZIP'], 1, 'NAS_READ_ONLY');
  assert.deepEqual(selectableActions(nasReadOnly), []);
  const resources = [
    file('lfh_a', ['MOVE', 'COPY', 'TRASH', 'ZIP']),
    file('lfh_nas', ['MOVE', 'COPY', 'TRASH', 'ZIP'], 1, 'NAS_ONLY'),
    nasReadOnly,
    file('lfh_b', ['MOVE', 'COPY', 'TRASH', 'ZIP']),
    file('lfh_stale', ['MOVE', 'COPY', 'TRASH', 'ZIP'], Number.NaN)
  ];

  controller.toggle(resources[0]!, resources);
  controller.toggle(resources[3]!, resources, true);
  assert.deepEqual(controller.selectedKeys, ['file:lfh_a', 'file:lfh_b']);
  assert.equal(controller.toggle(nasReadOnly, resources), false);

  controller.clear();
  assert.equal(controller.selectPage(resources), 2);
  assert.deepEqual(controller.selectedKeys, ['file:lfh_a', 'file:lfh_b']);
});

test('selection replaces a stale snapshot instead of retaining changed row versions', () => {
  const controller = new FileSelectionController(503);
  const current = file('lfh_a', ['MOVE', 'ZIP'], 1);
  controller.toggle(current, [current]);

  const changed = file('lfh_a', ['ZIP'], 2);
  controller.toggle(changed, [changed]);
  controller.toggle(changed, [changed]);

  assert.equal(controller.selected[0]?.access.rowVersion, 2);
  assert.deepEqual(controller.actionIntersection, ['ZIP']);
});
