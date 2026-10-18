import assert from 'node:assert/strict';
import test from 'node:test';

import { FileBrowserController } from './file-browser-controller';
import { fileDirectoryChildren } from './file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  FileBrowserDirectory,
  FileBrowserDirectoryChildren,
  FileBrowserPage,
  FileBrowserReadPort
} from '@/types/file-manager';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PARTICIPANT',
  roleName: '项目员工',
  targetPath: '/p/503/files',
  expiresAt: '2099-07-20T00:00:00Z'
};

test('server page changes supersede older responses instead of slicing an all-files array', async () => {
  const first = deferred<FileBrowserPage>();
  const second = deferred<FileBrowserPage>();
  const queries: number[] = [];
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      queries.push(query.page);
      return query.page === 1 ? first.promise : second.promise;
    },
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject('503', 'directory-root'),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);

  const loadingPageOne = controller.loadPage();
  const loadingPageTwo = controller.setPage(2);
  second.resolve(page(2, '第二页文件.pdf'));
  await loadingPageTwo;
  first.resolve(page(1, '过期第一页.pdf'));
  await loadingPageOne;

  assert.deepEqual(queries, [1, 2]);
  assert.equal(controller.page.page, 2);
  assert.equal(controller.page.files[0]?.name, '第二页文件.pdf');
  assert.equal(controller.loading, false);
});

test('submitting a server search trims the keyword and resets paging', async () => {
  const queries: Array<{
    page: number;
    keyword: string;
    searchScope: string;
    fileKind: string;
  }> = [];
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      queries.push({
        page: query.page,
        keyword: query.keyword,
        searchScope: query.searchScope,
        fileKind: query.fileKind
      });
      return page(query.page, '服务端结果.pdf');
    },
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject('503', 'directory-root'),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.setPage(3);

  await controller.search('  幕墙 图纸  ', 'PROJECT', ' drawing ');

  assert.deepEqual(queries.at(-1), {
    page: 1,
    keyword: '幕墙 图纸',
    searchScope: 'PROJECT',
    fileKind: 'DRAWING'
  });
});

test('restores a saved search and walks cursor pages instead of guessing page three', async () => {
  const pages: number[] = [];
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      pages.push(query.page);
      return page(query.page, `第 ${query.page} 页.ifc`);
    },
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject('503', 'directory-root'),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);

  await controller.restore({
    query: {
      projectId: 503,
      directoryId: null,
      page: 3,
      pageSize: 50,
      keyword: '机电',
      searchScope: 'PROJECT',
      fileKind: 'MODEL'
    },
    location: {
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    }
  });

  assert.deepEqual(pages, [1, 2, 3]);
  assert.equal(controller.query.page, 3);
  assert.equal(controller.query.keyword, '机电');
  assert.equal(controller.page.files[0]?.name, '第 3 页.ifc');
});

test('directory navigation uses opaque identities and browser back reloads the prior location', async () => {
  const directoryIds: Array<string | null> = [];
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      directoryIds.push(query.directoryId);
      const result: FileBrowserPage = {
        ...page(1, '服务端文件.pdf'),
        currentDirectoryAccess: directoryAccessForProject(
          '503',
          query.directoryId ?? 'directory-root',
          4
        ),
        location: query.directoryId
          ? {
              directoryId: query.directoryId,
              breadcrumbs: [
                { directoryId: null, name: '项目文件' },
                { directoryId: query.directoryId, name: '施工资料' }
              ]
            }
          : {
              directoryId: null,
              breadcrumbs: [{ directoryId: null, name: '项目文件' }]
            }
      };
      result.files = result.files.map((file) => ({
        ...file,
        access: {
          ...file.access,
          identity: {
            ...file.access.identity,
            directoryId: query.directoryId
          }
        }
      }));
      return result;
    },
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject('503', 'directory-root'),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);
  const directory = fileDirectory('directory-opaque-81', '施工资料');

  await controller.loadPage();
  await controller.openDirectory(directory);
  await controller.back();

  assert.deepEqual(directoryIds, [null, 'directory-opaque-81', null]);
  assert.equal(controller.query.directoryId, null);
  assert.equal(controller.canBack, false);
  assert.equal(controller.canForward, true);
});

test('directory children load lazily once and remain available after collapse', async () => {
  const parent = fileDirectory('directory-parent', '施工资料');
  const child = fileDirectory('directory-child', '施工图');
  child.access.identity.parentId = 'directory-parent';
  let childReads = 0;
  const port: FileBrowserReadPort = {
    readPage: async () => ({
      ...page(1, '服务端文件.pdf'),
      directories: [parent]
    }),
    readDirectoryChildren: async (_workspace, parentDirectoryId) => {
      childReads += 1;
      return {
        projectId: '503',
        parentDirectoryId,
        parentDirectoryAccess: directoryAccessForProject(
          '503',
          parentDirectoryId ?? 'directory-root'
        ),
        directories: [child]
      };
    }
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.loadPage();

  await controller.toggleDirectory('directory-parent');
  await controller.toggleDirectory('directory-parent');
  await controller.toggleDirectory('directory-parent');

  assert.equal(childReads, 1);
  assert.deepEqual(
    fileDirectoryChildren(controller.tree, 'directory-parent')
      .map((directory) => directory.directoryId),
    ['directory-child']
  );
  assert.deepEqual(controller.expandedDirectoryIds, ['directory-parent']);
});

test('initialization loads the complete root tree through the directory endpoint', async () => {
  const pageOnlyDirectory = fileDirectory('directory-page-only', '分页结果目录');
  const rootDirectory = fileDirectory('directory-root-real', '完整根目录');
  let rootReads = 0;
  const port: FileBrowserReadPort = {
    readPage: async () => ({
      ...page(1, '服务端文件.pdf'),
      directories: [pageOnlyDirectory]
    }),
    readDirectoryChildren: async (_workspace, parentDirectoryId) => {
      rootReads += 1;
      return {
        projectId: '503',
        parentDirectoryId,
        parentDirectoryAccess: directoryAccessForProject(
          '503',
          parentDirectoryId ?? 'directory-root'
        ),
        directories: [rootDirectory]
      };
    }
  };
  const controller = new FileBrowserController(workspace, port);

  await controller.initialize();

  assert.equal(rootReads, 1);
  assert.deepEqual(
    fileDirectoryChildren(controller.tree, null)
      .map((directory) => directory.directoryId),
    ['directory-root-real']
  );
  assert.equal(
    controller.accessForDirectory(null)?.rowVersion,
    page(1, '服务端文件.pdf').currentDirectoryAccess.rowVersion
  );
  assert.equal(
    controller.accessForDirectory('directory-root-real')?.rowVersion,
    rootDirectory.access.rowVersion
  );
});

test('refreshAll discards stale directory versions before rebuilding the page and tree', async () => {
  let rowVersion = 1;
  const port: FileBrowserReadPort = {
    readPage: async () => ({
      ...page(1, '服务端文件.pdf'),
      currentDirectoryAccess: directoryAccessForProject(
        '503',
        'directory-root',
        rowVersion
      )
    }),
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject(
        '503',
        'directory-root',
        rowVersion
      ),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.initialize();
  assert.equal(controller.accessForDirectory(null)?.rowVersion, 1);

  rowVersion = 2;
  await controller.refreshAll();

  assert.equal(controller.accessForDirectory(null)?.rowVersion, 2);
  assert.deepEqual(controller.expandedDirectoryIds, []);
});

test('public navigation methods close every workspace event without private access', async () => {
  const parent = fileDirectory('directory-parent', '施工资料');
  const child = fileDirectory('directory-child', '施工图');
  child.access.identity.parentId = 'directory-parent';
  const queries: Array<{
    directoryId: string | null;
    pageSize: number;
  }> = [];
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      queries.push({
        directoryId: query.directoryId,
        pageSize: query.pageSize
      });
      const result = page(query.page, '服务端文件.pdf');
      result.pageSize = query.pageSize;
      result.currentDirectoryAccess = directoryAccessForProject(
        '503',
        query.directoryId ?? 'directory-root',
        4
      );
      result.location = query.directoryId === 'directory-child'
        ? {
            directoryId: 'directory-child',
            breadcrumbs: [
              { directoryId: null, name: '项目文件' },
              { directoryId: 'directory-parent', name: '施工资料' },
              { directoryId: 'directory-child', name: '施工图' }
            ]
          }
        : {
            directoryId: null,
            breadcrumbs: [{ directoryId: null, name: '项目文件' }]
          };
      result.files = result.files.map((file) => ({
        ...file,
        access: {
          ...file.access,
          identity: {
            ...file.access.identity,
            directoryId: query.directoryId
          }
        }
      }));
      return result;
    },
    readDirectoryChildren: async (_workspace, parentDirectoryId) => ({
      projectId: '503',
      parentDirectoryId,
      parentDirectoryAccess: directoryAccessForProject(
        '503',
        parentDirectoryId ?? 'directory-root'
      ),
      directories: parentDirectoryId === null ? [parent] : [child]
    })
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.initialize();
  await controller.toggleDirectory('directory-parent');

  await controller.openTreeDirectory({
    access: child.access,
    directoryId: 'directory-child',
    parentId: 'directory-parent',
    name: '施工图',
    hasChildren: false,
    fileCount: 1,
    totalSizeBytes: 1024
  });
  await controller.navigateBreadcrumb({
    directoryId: null,
    name: '项目文件'
  });
  await controller.setPageSize(25);
  await controller.openRoot();

  assert.deepEqual(queries.slice(-4), [
    { directoryId: 'directory-child', pageSize: 50 },
    { directoryId: null, pageSize: 50 },
    { directoryId: null, pageSize: 25 },
    { directoryId: null, pageSize: 25 }
  ]);
});

test('replacing the project session invalidates in-flight data and resets browser state', async () => {
  const oldPage = deferred<FileBrowserPage>();
  const port: FileBrowserReadPort = {
    readPage: async (currentWorkspace) => {
      if (currentWorkspace.projectId === 503) return oldPage.promise;
      return {
        ...page(1, '项目 504 文件.pdf'),
        projectId: '504',
        currentDirectoryAccess: {
          ...page(1, '项目 504 文件.pdf').currentDirectoryAccess,
          projectId: '504'
        },
        files: [{
          ...page(1, '项目 504 文件.pdf').files[0]!,
          access: {
            ...page(1, '项目 504 文件.pdf').files[0]!.access,
            projectId: '504'
          }
        }]
      };
    },
    readDirectoryChildren: async (currentWorkspace) => ({
      projectId: String(currentWorkspace.projectId),
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject(
        String(currentWorkspace.projectId),
        'directory-root'
      ),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);
  const staleLoad = controller.loadPage();

  await controller.replaceWorkspace({
    ...workspace,
    projectId: 504,
    projectName: '项目 504'
  });
  oldPage.resolve(page(1, '过期项目 503 文件.pdf'));
  await staleLoad;

  assert.equal(controller.query.projectId, 504);
  assert.equal(controller.page.projectId, '504');
  assert.equal(controller.page.files[0]?.name, '项目 504 文件.pdf');
  assert.equal(controller.history.entries.length, 1);
  assert.deepEqual(controller.expandedDirectoryIds, []);
});

test('failed directory navigation restores the previous query and history atomically', async () => {
  const directory = fileDirectory('directory-failing', '不可达目录');
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      if (query.directoryId) throw new Error('目录读取失败');
      return {
        ...page(1, '根目录文件.pdf'),
        directories: [directory]
      };
    },
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject('503', 'directory-root'),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.loadPage();

  await assert.rejects(
    controller.openDirectory(directory),
    /目录读取失败/
  );

  assert.equal(controller.query.directoryId, null);
  assert.equal(controller.page.location.directoryId, null);
  assert.equal(controller.history.entries.length, 1);
  assert.equal(controller.canBack, false);
});

test('project-wide search results do not corrupt the lazy navigation tree', async () => {
  const searchDirectory = fileDirectory('directory-result', '跨层命中目录');
  searchDirectory.access.identity.parentId = 'directory-real-parent';
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => ({
      ...page(query.page, '搜索结果.pdf'),
      directories: query.searchScope === 'PROJECT' ? [searchDirectory] : []
    }),
    readDirectoryChildren: async () => ({
      projectId: '503',
      parentDirectoryId: null,
      parentDirectoryAccess: directoryAccessForProject('503', 'directory-root'),
      directories: []
    })
  };
  const controller = new FileBrowserController(workspace, port);

  await controller.search('构件', 'PROJECT', '');

  assert.deepEqual(fileDirectoryChildren(controller.tree, null), []);
});

test('reveals one project search result by lazily expanding its authoritative breadcrumbs', async () => {
  const parent = fileDirectory('directory-parent', '图纸');
  const child = fileDirectory('directory-child', '总图');
  child.access.identity.parentId = 'directory-parent';
  const childReads: Array<string | null> = [];
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      const result = page(query.page, query.keyword ? '命中文件.ifc' : '当前文件.ifc');
      result.currentDirectoryAccess = directoryAccessForProject(
        '503',
        query.directoryId ?? 'directory-root'
      );
      result.location = query.directoryId === 'directory-child'
        ? {
            directoryId: 'directory-child',
            breadcrumbs: [
              { directoryId: null, name: '项目文件' },
              { directoryId: 'directory-parent', name: '图纸' },
              { directoryId: 'directory-child', name: '总图' }
            ]
          }
        : {
            directoryId: null,
            breadcrumbs: [{ directoryId: null, name: '项目文件' }]
          };
      result.files = result.files.map((file) => ({
        ...file,
        access: {
          ...file.access,
          identity: {
            ...file.access.identity,
            directoryId: query.keyword ? 'directory-child' : query.directoryId
          }
        },
        searchMatch: query.keyword
          ? { type: 'PLATFORM_ASSET_CODE', value: 'CT-FILE-18497' }
          : null,
        searchBreadcrumbs: query.keyword
          ? [
              { directoryId: null, name: '项目文件' },
              { directoryId: 'directory-parent', name: '图纸' },
              { directoryId: 'directory-child', name: '总图' }
            ]
          : null
      }));
      return result;
    },
    readDirectoryChildren: async (_workspace, parentDirectoryId) => {
      childReads.push(parentDirectoryId);
      return {
        projectId: '503',
        parentDirectoryId,
        parentDirectoryAccess: directoryAccessForProject(
          '503',
          parentDirectoryId ?? 'directory-root'
        ),
        directories: parentDirectoryId === null ? [parent] : [child]
      };
    }
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.initialize();
  await controller.search('CT-FILE-18497', 'PROJECT', '');
  const result = controller.page.files[0]!;

  await controller.revealSearchResult(result);

  assert.deepEqual(childReads, [null, 'directory-parent']);
  assert.deepEqual(controller.expandedDirectoryIds, ['directory-parent']);
  assert.equal(controller.query.keyword, '');
  assert.equal(controller.query.searchScope, 'CURRENT');
  assert.equal(controller.query.directoryId, 'directory-child');
  assert.deepEqual(controller.page.location.breadcrumbs, [
    { directoryId: null, name: '项目文件' },
    { directoryId: 'directory-parent', name: '图纸' },
    { directoryId: 'directory-child', name: '总图' }
  ]);
});

test('waits for an already loading directory before revealing a search result', async () => {
  const parent = fileDirectory('directory-parent', '图纸');
  const child = fileDirectory('directory-child', '总图');
  child.access.identity.parentId = 'directory-parent';
  const parentChildren = deferred<FileBrowserDirectoryChildren>();
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => {
      const result = page(query.page, query.keyword ? '命中文件.ifc' : '当前文件.ifc');
      result.currentDirectoryAccess = directoryAccessForProject(
        '503',
        query.directoryId ?? 'directory-root'
      );
      result.location = query.directoryId === 'directory-child'
        ? {
            directoryId: 'directory-child',
            breadcrumbs: [
              { directoryId: null, name: '项目文件' },
              { directoryId: 'directory-parent', name: '图纸' },
              { directoryId: 'directory-child', name: '总图' }
            ]
          }
        : {
            directoryId: null,
            breadcrumbs: [{ directoryId: null, name: '项目文件' }]
          };
      result.files = result.files.map((file) => ({
        ...file,
        access: {
          ...file.access,
          identity: {
            ...file.access.identity,
            directoryId: query.keyword ? 'directory-child' : query.directoryId
          }
        },
        searchMatch: query.keyword
          ? { type: 'FILE_ID', value: '18497' }
          : null,
        searchBreadcrumbs: query.keyword
          ? [
              { directoryId: null, name: '项目文件' },
              { directoryId: 'directory-parent', name: '图纸' },
              { directoryId: 'directory-child', name: '总图' }
            ]
          : null
      }));
      return result;
    },
    readDirectoryChildren: async (_workspace, parentDirectoryId) => {
      if (parentDirectoryId === null) {
        return {
          projectId: '503',
          parentDirectoryId: null,
          parentDirectoryAccess: directoryAccessForProject(
            '503',
            'directory-root'
          ),
          directories: [parent]
        };
      }
      return parentChildren.promise;
    }
  };
  const controller = new FileBrowserController(workspace, port);
  await controller.initialize();
  await controller.search('18497', 'PROJECT', '');
  const result = controller.page.files[0]!;

  const manualExpansion = controller.toggleDirectory('directory-parent');
  const reveal = controller.revealSearchResult(result);
  parentChildren.resolve({
    projectId: '503',
    parentDirectoryId: 'directory-parent',
    parentDirectoryAccess: directoryAccessForProject(
      '503',
      'directory-parent'
    ),
    directories: [child]
  });

  await Promise.all([manualExpansion, reveal]);
  assert.equal(controller.query.directoryId, 'directory-child');
  assert.deepEqual(controller.expandedDirectoryIds, ['directory-parent']);
});

test('a directory response from the replaced project is discarded without rejection', async () => {
  const oldChildren = deferred<FileBrowserDirectoryChildren>();
  const port: FileBrowserReadPort = {
    readPage: async (currentWorkspace, query) => ({
      ...page(query.page, '当前项目文件.pdf'),
      projectId: String(currentWorkspace.projectId),
      currentDirectoryAccess: {
        ...page(query.page, '当前项目文件.pdf').currentDirectoryAccess,
        projectId: String(currentWorkspace.projectId)
      },
      files: []
    }),
    readDirectoryChildren: async (currentWorkspace) => (
      currentWorkspace.projectId === 503
        ? oldChildren.promise
        : {
            projectId: '504',
            parentDirectoryId: null,
            parentDirectoryAccess: directoryAccessForProject(
              '504',
              'directory-root'
            ),
            directories: []
          }
    )
  };
  const controller = new FileBrowserController(workspace, port);
  const staleDirectoryLoad = controller.toggleDirectory('directory-old');

  await controller.replaceWorkspace({
    ...workspace,
    projectId: 504,
    projectName: '项目 504'
  });
  oldChildren.resolve({
    projectId: '503',
    parentDirectoryId: 'directory-old',
    parentDirectoryAccess: directoryAccessForProject(
      '503',
      'directory-old'
    ),
    directories: []
  });

  await assert.doesNotReject(staleDirectoryLoad);
  assert.equal(controller.page.projectId, '504');
  assert.deepEqual(controller.loadingDirectoryIds, []);
});

test('failed lazy directory reads collapse cleanly and can retry on the next action', async () => {
  let attempts = 0;
  const port: FileBrowserReadPort = {
    readPage: async (_workspace, query) => page(query.page, '文件.pdf'),
    readDirectoryChildren: async () => {
      attempts += 1;
      throw new Error('目录暂不可用');
    }
  };
  const controller = new FileBrowserController(workspace, port);

  await assert.rejects(
    controller.toggleDirectory('directory-retry'),
    /目录暂不可用/
  );
  await assert.rejects(
    controller.toggleDirectory('directory-retry'),
    /目录暂不可用/
  );

  assert.equal(attempts, 2);
  assert.deepEqual(controller.expandedDirectoryIds, []);
  assert.deepEqual(controller.loadingDirectoryIds, []);
});

function page(pageNumber: number, name: string): FileBrowserPage {
  return {
    projectId: '503',
    currentDirectoryAccess: {
      projectId: '503',
      resourceType: 'DIRECTORY',
      lifecycleState: 'ACTIVE',
      storageState: 'DIRECTORY',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'CREATE_DIR', 'UPLOAD'],
      rowVersion: 4,
      identity: {
        directoryId: 'directory-root',
        parentId: null,
        fileId: null,
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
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
          fileId: `file-page-${pageNumber}`,
          revisionId: null,
          trashEntryId: null,
          copyTaskId: null,
          zipTaskId: null,
          uploadSessionId: null
        }
      },
      name,
      fileKind: 'DOCUMENT',
      mimeType: 'application/pdf',
      sizeBytes: 1024,
      updatedAt: null
    }],
    page: pageNumber,
    pageSize: 50,
    total: 100,
    fileKinds: ['DOCUMENT']
  };
}

function fileDirectory(
  directoryId: string,
  name: string
): FileBrowserDirectory {
  return {
    access: {
      projectId: '503',
      resourceType: 'DIRECTORY',
      lifecycleState: 'ACTIVE',
      storageState: 'DIRECTORY',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW'],
      rowVersion: 0,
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
    },
    name,
    hasChildren: true,
    fileCount: 12,
    totalSizeBytes: 2048
  };
}

function directoryAccessForProject(
  projectId: string,
  directoryId: string,
  rowVersion = 1
) {
  return {
    projectId,
    resourceType: 'DIRECTORY' as const,
    lifecycleState: 'ACTIVE',
    storageState: 'DIRECTORY',
    availabilityReason: 'AVAILABLE' as const,
    allowedActions: ['VIEW' as const, 'CREATE_DIR' as const, 'UPLOAD' as const],
    rowVersion,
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

function deferred<T>(): {
  promise: Promise<T>;
  resolve: (value: T) => void;
} {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}
