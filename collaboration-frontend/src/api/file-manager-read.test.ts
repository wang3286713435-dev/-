import assert from 'node:assert/strict';
import test from 'node:test';

import {
  validateFileBrowserDirectoryChildren,
  validateFileBrowserPage
} from './file-manager-read';
import { normalizeFileBrowserQuery } from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserPage } from '@/types/file-manager';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PARTICIPANT',
  roleName: '项目员工',
  targetPath: '/p/503/files',
  expiresAt: '2099-07-20T00:00:00Z'
};

test('file browser pages fail closed when any resource belongs to another project', () => {
  const page: FileBrowserPage = {
    projectId: '503',
    currentDirectoryAccess: directoryAccess('directory-root'),
    location: {
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    },
    directories: [],
    files: [{
      access: {
        projectId: '504',
        resourceType: 'FILE',
        lifecycleState: 'ACTIVE',
        storageState: 'OBJECT_STORED',
        availabilityReason: 'AVAILABLE',
        allowedActions: ['VIEW'],
        rowVersion: 0,
        identity: {
          directoryId: null,
          parentId: null,
          fileId: 'file-81',
          revisionId: null,
          trashEntryId: null,
          copyTaskId: null,
          zipTaskId: null,
          uploadSessionId: null
        }
      },
      name: '越权文件.pdf',
      fileKind: 'DOCUMENT',
      mimeType: 'application/pdf',
      sizeBytes: 1024,
      updatedAt: null
    }],
    page: 1,
    pageSize: 50,
    total: 1,
    fileKinds: ['DOCUMENT']
  };

  assert.throws(
    () => validateFileBrowserPage(
      workspace,
      normalizeFileBrowserQuery({ projectId: 503 }),
      page
    ),
    /目标资源不存在或已无权访问/
  );
});

test('directory children fail closed when the server response changes project or parent scope', () => {
  assert.throws(
    () => validateFileBrowserDirectoryChildren(
      workspace,
      {
        projectId: '503',
        parentDirectoryId: 'directory-parent',
        parentDirectoryAccess: directoryAccess('directory-parent'),
        directories: [{
          access: {
            projectId: '503',
            resourceType: 'DIRECTORY',
            lifecycleState: 'ACTIVE',
            storageState: 'NOT_APPLICABLE' as const,
            availabilityReason: 'AVAILABLE',
            allowedActions: ['VIEW'],
            rowVersion: 0,
            identity: {
              directoryId: 'directory-child',
              parentId: 'directory-other-parent',
              fileId: null,
              revisionId: null,
              trashEntryId: null,
              copyTaskId: null,
              zipTaskId: null,
              uploadSessionId: null
            }
          },
          name: '越权目录',
          hasChildren: false,
          fileCount: 0,
          totalSizeBytes: 0
        }]
      },
      'directory-parent'
    ),
    /目标资源不存在或已无权访问/
  );
});

test('directory children require one opaque directory identity', () => {
  assert.throws(
    () => validateFileBrowserDirectoryChildren(
      workspace,
      {
        projectId: '503',
        parentDirectoryId: null,
        parentDirectoryAccess: directoryAccess('directory-root'),
        directories: [{
          access: {
            projectId: '503',
            resourceType: 'DIRECTORY',
            lifecycleState: 'ACTIVE',
            storageState: 'NOT_APPLICABLE' as const,
            availabilityReason: 'AVAILABLE',
            allowedActions: ['VIEW'],
            rowVersion: 0,
            identity: {
              directoryId: null,
              parentId: null,
              fileId: null,
              revisionId: null,
              trashEntryId: null,
              copyTaskId: null,
              zipTaskId: null,
              uploadSessionId: null
            }
          },
          name: '缺少身份的目录',
          hasChildren: false,
          fileCount: 0,
          totalSizeBytes: 0
        }]
      },
      null
    ),
    /目标资源不存在或已无权访问/
  );
});

test('file pages are bound to the requested directory and paging snapshot', () => {
  const query = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: null,
    page: 1,
    pageSize: 50
  });
  const wrongPage: FileBrowserPage = {
    projectId: '503',
    currentDirectoryAccess: directoryAccess('directory-other'),
    location: {
      directoryId: 'directory-other',
      breadcrumbs: [
        { directoryId: null, name: '项目文件' },
        { directoryId: 'directory-other', name: '其他目录' }
      ]
    },
    directories: [],
    files: [],
    page: 2,
    pageSize: 50,
    total: 0,
    fileKinds: []
  };

  assert.throws(
    () => validateFileBrowserPage(workspace, query, wrongPage),
    /目标资源不存在或已无权访问/
  );
});

test('current-directory access rejects an opaque identity from another directory', () => {
  const query = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: 'directory-current',
    page: 1,
    pageSize: 50
  });
  const response: FileBrowserPage = {
    projectId: '503',
    currentDirectoryAccess: directoryAccess('directory-other'),
    location: {
      directoryId: 'directory-current',
      breadcrumbs: [
        { directoryId: null, name: '项目文件' },
        { directoryId: 'directory-current', name: '当前目录' }
      ]
    },
    directories: [],
    files: [],
    page: 1,
    pageSize: 50,
    total: 0,
    fileKinds: []
  };

  assert.throws(
    () => validateFileBrowserPage(workspace, query, response),
    /目标资源不存在或已无权访问/
  );
});

test('directory children reject parent access for another opaque directory', () => {
  assert.throws(
    () => validateFileBrowserDirectoryChildren(
      workspace,
      {
        projectId: '503',
        parentDirectoryId: 'directory-parent',
        parentDirectoryAccess: directoryAccess('directory-other'),
        directories: []
      },
      'directory-parent'
    ),
    /目标资源不存在或已无权访问/
  );
});

test('current-directory pages reject a file bound to another directory', () => {
  const query = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: 'directory-current',
    page: 1,
    pageSize: 50
  });
  const wrongParent: FileBrowserPage = {
    projectId: '503',
    currentDirectoryAccess: directoryAccess('directory-current'),
    location: {
      directoryId: 'directory-current',
      breadcrumbs: [
        { directoryId: null, name: '项目文件' },
        { directoryId: 'directory-current', name: '当前目录' }
      ]
    },
    directories: [],
    files: [{
      access: {
        projectId: '503',
        resourceType: 'FILE',
        lifecycleState: 'ACTIVE',
        storageState: 'OBJECT_STORED',
        availabilityReason: 'AVAILABLE',
        allowedActions: ['VIEW'],
        rowVersion: 0,
        identity: {
          directoryId: 'directory-other',
          parentId: null,
          fileId: 'file-81',
          revisionId: null,
          trashEntryId: null,
          copyTaskId: null,
          zipTaskId: null,
          uploadSessionId: null
        }
      },
      name: '错误目录文件.pdf',
      fileKind: 'DOCUMENT',
      mimeType: 'application/pdf',
      sizeBytes: 1024,
      updatedAt: null
    }],
    page: 1,
    pageSize: 50,
    total: 1,
    fileKinds: ['DOCUMENT']
  };

  assert.throws(
    () => validateFileBrowserPage(workspace, query, wrongParent),
    /目标资源不存在或已无权访问/
  );
});

test('project-wide search may return a root-scoped result from a nested directory', () => {
  const query = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: 'directory-current',
    keyword: '总图',
    searchScope: 'PROJECT',
    page: 1,
    pageSize: 50
  });
  const projectSearch: FileBrowserPage = {
    projectId: '503',
    currentDirectoryAccess: directoryAccess('directory-root'),
    location: {
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    },
    directories: [],
    files: [{
      access: {
        projectId: '503',
        resourceType: 'FILE',
        lifecycleState: 'ACTIVE',
        storageState: 'OBJECT_STORED',
        availabilityReason: 'AVAILABLE',
        allowedActions: ['VIEW'],
        rowVersion: 0,
        identity: {
          directoryId: null,
          parentId: null,
          fileId: 'file-project-result',
          revisionId: null,
          trashEntryId: null,
          copyTaskId: null,
          zipTaskId: null,
          uploadSessionId: null
        }
      },
      name: '总图.pdf',
      fileKind: 'DOCUMENT',
      mimeType: 'application/pdf',
      sizeBytes: 1024,
      updatedAt: null
    }],
    page: 1,
    pageSize: 50,
    total: 1,
    fileKinds: []
  };

  assert.doesNotThrow(() =>
    validateFileBrowserPage(workspace, query, projectSearch)
  );
});

function directoryAccess(directoryId: string) {
  return {
    projectId: '503',
    resourceType: 'DIRECTORY' as const,
    lifecycleState: 'ACTIVE',
    storageState: 'NOT_APPLICABLE' as const,
    availabilityReason: 'AVAILABLE' as const,
    allowedActions: ['VIEW' as const, 'CREATE_DIR' as const, 'UPLOAD' as const],
    rowVersion: 4,
    identity: {
      directoryId,
      parentId: null,
      fileId: null,
      revisionId: null,
      trashEntryId: null,
      copyTaskId: null,
      zipTaskId: null,
      uploadSessionId: null
    }
  };
}
