import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createFileBrowserHistory,
  createFileDirectoryTree,
  FileBrowserRequestGate,
  fileBrowserQueryKey,
  fileDirectoryChildren,
  isDirectoryMoveTargetAllowed,
  mergeFileDirectoryChildren,
  moveFileBrowserHistory,
  normalizeFileBrowserQuery,
  updateFileBrowserQuery,
  visitFileBrowserLocation,
  visibleFileDirectories
} from './file-browser-state';

test('file browser queries stay project-scoped and use controlled paging defaults', () => {
  const query = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: '  directory-12  ',
    page: 0,
    pageSize: 37,
    keyword: '  结构 模型  ',
    searchScope: 'PROJECT',
    fileKind: ' model '
  });

  assert.deepEqual(query, {
    projectId: 503,
    directoryId: 'directory-12',
    page: 1,
    pageSize: 50,
    keyword: '结构 模型',
    searchScope: 'PROJECT',
    fileKind: 'MODEL'
  });
  assert.notEqual(
    fileBrowserQueryKey(query),
    fileBrowserQueryKey({ ...query, projectId: 504 })
  );
});

test('only the newest file browser request may commit a response', () => {
  const gate = new FileBrowserRequestGate();
  const first = gate.begin('project-503:root:page-1');
  const second = gate.begin('project-503:design:page-1');

  assert.equal(gate.isCurrent(first), false);
  assert.equal(gate.isCurrent(second), true);
  gate.invalidate();
  assert.equal(gate.isCurrent(second), false);
});

test('directory tree merges one loaded level without duplicating opaque directory identities', () => {
  const empty = createFileDirectoryTree();
  const loaded = mergeFileDirectoryChildren(empty, null, [
    {
      access: directoryAccess('directory-design', null),
      directoryId: 'directory-design',
      parentId: null,
      name: '设计资料',
      hasChildren: true,
      fileCount: 12,
      totalSizeBytes: 2048
    },
    {
      access: directoryAccess('directory-design', null),
      directoryId: 'directory-design',
      parentId: null,
      name: '不会覆盖',
      hasChildren: false,
      fileCount: 0,
      totalSizeBytes: 0
    }
  ]);

  assert.deepEqual(
    fileDirectoryChildren(loaded, null).map((directory) => directory.name),
    ['设计资料']
  );
  assert.deepEqual(fileDirectoryChildren(loaded, 'directory-design'), []);
});

test('visible directory rows include only the expanded levels', () => {
  let tree = mergeFileDirectoryChildren(createFileDirectoryTree(), null, [{
    access: directoryAccess('directory-design', null),
    directoryId: 'directory-design',
    parentId: null,
    name: '设计资料',
    hasChildren: true,
    fileCount: 12,
    totalSizeBytes: 2048
  }]);
  tree = mergeFileDirectoryChildren(tree, 'directory-design', [{
    access: directoryAccess('directory-drawings', 'directory-design'),
    directoryId: 'directory-drawings',
    parentId: 'directory-design',
    name: '施工图',
    hasChildren: false,
    fileCount: 8,
    totalSizeBytes: 1024
  }]);

  assert.deepEqual(
    visibleFileDirectories(tree, new Set()).map((row) => row.directoryId),
    ['directory-design']
  );
  assert.deepEqual(
    visibleFileDirectories(tree, new Set(['directory-design'])).map((row) => [
      row.directoryId,
      row.depth
    ]),
    [['directory-design', 0], ['directory-drawings', 1]]
  );
});

test('directory move targets reject self and loaded descendants while allowing siblings and root', () => {
  let tree = mergeFileDirectoryChildren(createFileDirectoryTree(), null, [
    {
      access: directoryAccess('directory-a', null),
      directoryId: 'directory-a',
      parentId: null,
      name: 'A',
      hasChildren: true,
      fileCount: 0,
      totalSizeBytes: 0
    },
    {
      access: directoryAccess('directory-b', null),
      directoryId: 'directory-b',
      parentId: null,
      name: 'B',
      hasChildren: false,
      fileCount: 0,
      totalSizeBytes: 0
    }
  ]);
  tree = mergeFileDirectoryChildren(tree, 'directory-a', [{
    access: directoryAccess('directory-a-child', 'directory-a'),
    directoryId: 'directory-a-child',
    parentId: 'directory-a',
    name: 'A 子目录',
    hasChildren: false,
    fileCount: 0,
    totalSizeBytes: 0
  }]);

  assert.equal(isDirectoryMoveTargetAllowed(tree, 'directory-a', 'directory-a'), false);
  assert.equal(isDirectoryMoveTargetAllowed(tree, 'directory-a', 'directory-a-child'), false);
  assert.equal(isDirectoryMoveTargetAllowed(tree, 'directory-a', 'directory-b'), true);
  assert.equal(isDirectoryMoveTargetAllowed(tree, 'directory-a', null), true);
});

function directoryAccess(directoryId: string, parentId: string | null) {
  return {
    projectId: '503',
    resourceType: 'DIRECTORY' as const,
    lifecycleState: 'ACTIVE',
    storageState: 'NOT_APPLICABLE' as const,
    availabilityReason: 'AVAILABLE' as const,
    allowedActions: ['VIEW' as const],
    rowVersion: 1,
    identity: {
      directoryId,
      parentId,
      fileId: null,
      revisionId: null,
      trashEntryId: null,
      copyTaskId: null,
      zipTaskId: null,
      uploadSessionId: null
    }
  };
}

test('file browser history supports back and forward without duplicating the current directory', () => {
  const root = {
    directoryId: null,
    breadcrumbs: [{ directoryId: null, name: '项目文件' }]
  };
  const design = {
    directoryId: 'directory-design',
    breadcrumbs: [
      { directoryId: null, name: '项目文件' },
      { directoryId: 'directory-design', name: '设计资料' }
    ]
  };

  const opened = visitFileBrowserLocation(
    visitFileBrowserLocation(createFileBrowserHistory(root), design),
    design
  );
  assert.equal(opened.entries.length, 2);
  assert.equal(moveFileBrowserHistory(opened, -1).current.directoryId, null);
  assert.equal(
    moveFileBrowserHistory(moveFileBrowserHistory(opened, -1), 1)
      .current.directoryId,
    'directory-design'
  );
});

test('directory and filter changes reset paging while a page-only change does not', () => {
  const current = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: 'directory-12',
    page: 4,
    pageSize: 50,
    keyword: '',
    searchScope: 'CURRENT',
    fileKind: ''
  });

  assert.equal(updateFileBrowserQuery(current, { page: 5 }).page, 5);
  assert.equal(updateFileBrowserQuery(current, { keyword: '图纸' }).page, 1);
  assert.equal(
    updateFileBrowserQuery(current, { directoryId: 'directory-19' }).page,
    1
  );
});

test('query patches cannot replace the workspace-authoritative project id', () => {
  const current = normalizeFileBrowserQuery({
    projectId: 503,
    directoryId: null
  });

  assert.equal(
    updateFileBrowserQuery(current, { projectId: 504 }).projectId,
    503
  );
});
