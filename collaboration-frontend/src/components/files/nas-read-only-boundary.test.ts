import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import {
  currentNasFileDownloadPath,
  currentNasFilePreviewPath,
  isNasReadOnlyStorageState
} from '@/api/unified-file-browser-read-port';
import type { FileBrowserFile } from '@/types/file-manager';
import {
  fileBrowserActions,
  fileBrowserAvailability,
  fileBrowserCanPreview,
  fileBrowserContextActions,
  fileBrowserReadOnlyNasActions
} from './file-browser-resource';
import { FileSelectionController, selectableActions } from './file-selection-state';

function nasReadOnlyFile(allowedActions: FileBrowserFile['access']['allowedActions']): FileBrowserFile {
  return {
    name: '归档合同.pdf',
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 2048,
    updatedAt: '2026-12-08T00:00:00Z',
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'NAS_READ_ONLY',
      availabilityReason: 'NOT_OBJECTIFIED',
      allowedActions,
      rowVersion: 4,
      identity: {
        directoryId: 'ldh_root',
        parentId: null,
        fileId: 'lfh_nas_ro_1',
        revisionId: 'lrh_nas_ro_1',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    }
  };
}

test('NAS_READ_ONLY never unlocks object-stored actions, batch selection, or management mutations', () => {
  const file = nasReadOnlyFile([
    'VIEW',
    'PREVIEW',
    'DOWNLOAD',
    'RENAME',
    'MOVE',
    'COPY',
    'TRASH',
    'SHARE',
    'ZIP',
    'UPLOAD_VERSION',
    'SWITCH_CURRENT'
  ]);

  assert.equal(isNasReadOnlyStorageState(file.access.storageState), true);
  assert.equal(fileBrowserAvailability(file), 'NAS_READ_ONLY');
  assert.deepEqual(fileBrowserActions(file), []);
  assert.equal(fileBrowserCanPreview(file), false);
  assert.deepEqual(fileBrowserReadOnlyNasActions(file), ['PREVIEW', 'DOWNLOAD']);
  assert.deepEqual(fileBrowserContextActions(file), ['PREVIEW', 'DOWNLOAD']);
  assert.deepEqual(selectableActions(file), []);

  const selection = new FileSelectionController(503);
  assert.equal(selection.toggle(file, [file]), false);
  assert.equal(selection.selectPage([file]), 0);
});

test('NAS_READ_ONLY UI components wire dedicated /nas-preview & /nas-download routes and lock versions', () => {
  const detailComposable = readFileSync(new URL('./composables/useFileDetailAndPreview.ts', import.meta.url), 'utf8');
  const list = readFileSync(new URL('./FileBrowserList.vue', import.meta.url), 'utf8');
  const detail = readFileSync(new URL('./FileDetailPanel.vue', import.meta.url), 'utf8');

  // Preview & download for NAS_READ_ONLY must branch to currentNasFilePreviewPath / currentNasFileDownloadPath
  // instead of objectified preview-tickets / download-decisions.
  assert.match(detailComposable, /fileBrowserAvailability\(file\)\s*===\s*'NAS_READ_ONLY'[\s\S]*?currentNasFilePreviewPath/);
  assert.match(detailComposable, /fileBrowserAvailability\(file\)\s*===\s*'NAS_READ_ONLY'[\s\S]*?currentNasFileDownloadPath/);

  // Status copy and read-only action buttons in list and detail panel.
  assert.match(list, /NAS 只读/);
  assert.match(list, /fileBrowserReadOnlyNasActions\(file\)\.includes\('PREVIEW'\)/);
  assert.match(list, /fileBrowserReadOnlyNasActions\(file\)\.includes\('DOWNLOAD'\)/);
  assert.match(detail, /NAS 只读（未对象化）/);
  assert.match(detail, /fileBrowserReadOnlyNasActions\(file\)\.includes\('PREVIEW'\)/);
  assert.match(detail, /fileBrowserReadOnlyNasActions\(file\)\.includes\('DOWNLOAD'\)/);

  // Version timeline upload/switch/preview/download remain locked to OBJECT_STORED ('AVAILABLE').
  assert.match(detail, /:can-download="fileBrowserActions\(file\)\.includes\('DOWNLOAD'\)"/);
  assert.match(detail, /:can-preview="fileBrowserActions\(file\)\.includes\('PREVIEW'\)"/);
  assert.match(detail, /:can-upload="fileBrowserAvailability\(file\)\s*===\s*'AVAILABLE'/);
  assert.match(detail, /:can-switch="fileBrowserAvailability\(file\)\s*===\s*'AVAILABLE'/);

  const workspace = {
    projectId: 503,
    projectName: '测试项目',
    roleCode: 'PROJECT_MEMBER',
    roleName: '成员',
    targetPath: '/projects/503/files',
    expiresAt: '2099-01-01T00:00:00Z'
  };
  assert.equal(
    currentNasFilePreviewPath(workspace, 'lfh_nas_ro_1'),
    '/api/collaboration/projects/503/files-v2/files/lfh_nas_ro_1/nas-preview'
  );
  assert.equal(
    currentNasFileDownloadPath(workspace, 'lfh_nas_ro_1'),
    '/api/collaboration/projects/503/files-v2/files/lfh_nas_ro_1/nas-download'
  );
});
