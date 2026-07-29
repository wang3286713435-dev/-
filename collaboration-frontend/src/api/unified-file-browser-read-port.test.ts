import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createUnifiedFileBrowserReadPort,
  issueUnifiedFileAccessTicket,
  readUnifiedFileDetail
} from './unified-file-browser-read-port';
import type { FileBrowserQuery } from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = new Proxy({
  projectId: 503,
  projectName: '启航华居项目',
  roleCode: 'PROJECT_MEMBER',
  roleName: '项目成员',
  targetPath: '/projects/503/files',
  expiresAt: '2026-07-24T12:00:00Z'
}, {
  get(target, property, receiver) {
    assert.notEqual(property, 'token');
    assert.notEqual(property, 'sessionToken');
    return Reflect.get(target, property, receiver);
  }
});

const query: FileBrowserQuery = {
  projectId: 503,
  directoryId: null,
  page: 1,
  pageSize: 25,
  keyword: '',
  searchScope: 'CURRENT',
  fileKind: ''
};

test('reads the root through files-v2 with Cookie and keeps opaque identities server-paged', async () => {
  let requestedUrl = '';
  let requestedSession: string | null = null;
  let requestedCredentials: RequestCredentials | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    requestedUrl = String(input);
    requestedSession = new Headers(init?.headers).get('X-Collaboration-Session');
    requestedCredentials = init?.credentials;
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-1',
      timestamp: '2026-07-24T00:00:00Z',
      data: {
        projectId: '503',
        directoryId: 'ldh_root',
        identityMode: 'LEGACY_HYBRID',
        breadcrumbs: [{ directoryId: 'ldh_root', name: '项目文件' }],
        items: [{
          access: {
            projectId: '503',
            identity: {
              directoryId: 'ldh_child',
              parentId: 'ldh_root',
              fileId: null,
              revisionId: null,
              trashEntryId: null,
              copyTaskId: null,
              zipTaskId: null,
              uploadSessionId: null
            },
            resourceType: 'DIRECTORY',
            lifecycleState: 'ACTIVE',
            storageState: 'OBJECT_STORED',
            allowedActions: ['VIEW']
          },
          name: '模型',
          extension: null,
          mimeType: null,
          sizeBytes: null,
          revisionNumber: null,
          modifiedAt: null,
          hasChildren: true,
          locationLabel: '模型'
        }, {
          access: {
            projectId: '503',
            identity: {
              directoryId: 'ldh_root',
              parentId: null,
              fileId: 'lfh_file',
              revisionId: 'lrh_revision',
              trashEntryId: null,
              copyTaskId: null,
              zipTaskId: null,
              uploadSessionId: null
            },
            resourceType: 'FILE',
            lifecycleState: 'ACTIVE',
            storageState: 'OBJECT_STORED',
            allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD']
          },
          name: '结构模型.ifc',
          extension: 'ifc',
          mimeType: 'application/octet-stream',
          sizeBytes: 1024,
          revisionNumber: 2,
          modifiedAt: '2026-07-24T00:00:00Z',
          hasChildren: false,
          locationLabel: '项目文件'
        }],
        nextCursor: 'ufc_next',
        hasMore: true,
        total: 40
      }
    });
  };

  const page = await createUnifiedFileBrowserReadPort(fetcher)
    .readPage(workspace, query);

  assert.equal(
    requestedUrl,
    '/api/collaboration/projects/503/files-v2/root?limit=25'
  );
  assert.equal(requestedCredentials, 'include');
  assert.equal(requestedSession, null);
  assert.equal(page.location.directoryId, null);
  assert.deepEqual(page.location.breadcrumbs, [{
    directoryId: null,
    name: '项目文件'
  }]);
  assert.equal(page.directories[0]?.access.identity.directoryId, 'ldh_child');
  assert.equal(page.directories[0]?.access.identity.parentId, null);
  assert.equal(page.files[0]?.access.identity.fileId, 'lfh_file');
  assert.equal(page.total, 40);
  assert.equal(page.page, 1);
  assert.equal(page.pageSize, 25);
});

test('uses the server cursor for the next page instead of slicing client data', async () => {
  const requestedUrls: string[] = [];
  const fetcher: typeof fetch = async (input) => {
    requestedUrls.push(String(input));
    const secondPage = String(input).includes('cursor=ufc_next');
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-page',
      timestamp: '2026-07-24T00:00:00Z',
      data: browserPage({
        items: secondPage ? [fileEntry('lfh_second', '第二页.ifc')] : [],
        nextCursor: secondPage ? null : 'ufc_next',
        hasMore: !secondPage,
        total: 26
      })
    });
  };
  const port = createUnifiedFileBrowserReadPort(fetcher);

  await port.readPage(workspace, query);
  const second = await port.readPage(workspace, { ...query, page: 2 });

  assert.deepEqual(requestedUrls, [
    '/api/collaboration/projects/503/files-v2/root?limit=25',
    '/api/collaboration/projects/503/files-v2/root?limit=25&cursor=ufc_next'
  ]);
  assert.equal(second.page, 2);
  assert.equal(second.files[0]?.access.identity.fileId, 'lfh_second');
});

test('maps project search to the root while preserving server search scope', async () => {
  let requestedUrl = '';
  const fetcher: typeof fetch = async (input) => {
    requestedUrl = String(input);
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-search',
      timestamp: '2026-07-24T00:00:00Z',
      data: browserPage({
        items: [fileEntry('lfh_search', '总图.pdf')],
        total: 1
      })
    });
  };

  const page = await createUnifiedFileBrowserReadPort(fetcher).readPage(
    workspace,
    {
      ...query,
      directoryId: 'ldh_child',
      keyword: '总图',
      searchScope: 'PROJECT'
    }
  );

  assert.equal(
    requestedUrl,
    '/api/collaboration/projects/503/files-v2/search?limit=25&q=%E6%80%BB%E5%9B%BE&scope=PROJECT'
  );
  assert.equal(page.location.directoryId, null);
  assert.equal(page.files[0]?.access.identity.fileId, 'lfh_search');
});

test('resolves a current-directory search root through Cookie without reading a workspace secret', async () => {
  const requestedUrls: string[] = [];
  const fetcher: typeof fetch = async (input) => {
    requestedUrls.push(String(input));
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-current-search',
      timestamp: '2026-07-24T00:00:00Z',
      data: browserPage({ items: [], total: 0 })
    });
  };

  await createUnifiedFileBrowserReadPort(fetcher).readPage(workspace, {
    ...query,
    keyword: '结构',
    searchScope: 'CURRENT'
  });

  assert.deepEqual(requestedUrls, [
    '/api/collaboration/projects/503/files-v2/root?limit=1',
    '/api/collaboration/projects/503/files-v2/search?limit=25&q=%E7%BB%93%E6%9E%84&scope=CURRENT_DIRECTORY&directoryId=ldh_root'
  ]);
});

test('walks server pages only until every directory child has been read', async () => {
  const requestedUrls: string[] = [];
  const fetcher: typeof fetch = async (input) => {
    requestedUrls.push(String(input));
    const secondPage = String(input).includes('cursor=ufc_dirs');
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-tree',
      timestamp: '2026-07-24T00:00:00Z',
      data: browserPage({
        items: secondPage
          ? [
              directoryEntry('ldh_second', '二层'),
              fileEntry('lfh_after_dirs', '说明.pdf')
            ]
          : [directoryEntry('ldh_first', '一层')],
        nextCursor: secondPage ? 'ufc_files' : 'ufc_dirs',
        hasMore: true,
        total: 3
      })
    });
  };

  const children = await createUnifiedFileBrowserReadPort(fetcher)
    .readDirectoryChildren(workspace, null);

  assert.deepEqual(requestedUrls, [
    '/api/collaboration/projects/503/files-v2/root?limit=100',
    '/api/collaboration/projects/503/files-v2/root?limit=100&cursor=ufc_dirs'
  ]);
  assert.deepEqual(
    children.directories.map((directory) =>
      directory.access.identity.directoryId
    ),
    ['ldh_first', 'ldh_second']
  );
  assert.equal(children.parentDirectoryId, null);
});

test('reads file detail with the same workspace and opaque file identity', async () => {
  let requestedUrl = '';
  const fetcher: typeof fetch = async (input) => {
    requestedUrl = String(input);
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-detail',
      timestamp: '2026-07-24T00:00:00Z',
      data: {
        access: {
          ...fileEntry('lfh_detail', '模型.ifc').access,
          allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD']
        },
        name: '模型.ifc',
        extension: 'ifc',
        mimeType: 'application/octet-stream',
        fileKind: 'MODEL',
        sizeBytes: 1024,
        revisionNumber: 2,
        versionLabel: 'V2',
        disciplineCode: 'STRUCTURE',
        businessCategory: null,
        createdAt: '2026-07-23T00:00:00Z',
        modifiedAt: '2026-07-24T00:00:00Z',
        createdByName: '张工',
        modifiedByName: '李工',
        locationLabel: '模型',
        previewState: 'AVAILABLE',
        modelState: 'READY'
      }
    });
  };

  const detail = await readUnifiedFileDetail(
    workspace,
    'lfh_detail',
    fetcher
  );

  assert.equal(
    requestedUrl,
    '/api/collaboration/projects/503/files-v2/files/lfh_detail'
  );
  assert.equal(detail.access.identity.fileId, 'lfh_detail');
  assert.equal(detail.versionLabel, 'V2');
  assert.equal(detail.locationLabel, '模型');
  assert.deepEqual(detail.access.allowedActions, ['VIEW', 'PREVIEW', 'DOWNLOAD']);
});

test('issues an opaque current preview ticket through Cookie and client-managed CSRF', async () => {
  let requestedUrl = '';
  let requestedMethod = '';
  let requestedSession: string | null = null;
  let requestedCredentials: RequestCredentials | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    requestedUrl = String(input);
    requestedMethod = init?.method ?? '';
    requestedSession = new Headers(init?.headers)
      .get('X-Collaboration-Session');
    requestedCredentials = init?.credentials;
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-ticket',
      timestamp: '2026-07-24T00:00:00Z',
      data: {
        projectId: '503',
        fileId: 'lfh_detail',
        revisionId: 'lrh_revision',
        action: 'PREVIEW',
        contentPath: '/api/collaboration/asset-content/opaque-ticket',
        expiresAt: '2026-07-24T00:05:00Z',
        rangeSupported: true
      }
    });
  };

  const ticket = await issueUnifiedFileAccessTicket(
    workspace,
    'lfh_detail',
    'PREVIEW',
    fetcher
  );

  assert.equal(
    requestedUrl,
    '/api/collaboration/projects/503/files-v2/files/lfh_detail/preview-tickets'
  );
  assert.equal(requestedMethod, 'POST');
  assert.equal(requestedCredentials, 'include');
  assert.equal(requestedSession, null);
  assert.equal(ticket.contentPath, '/api/collaboration/asset-content/opaque-ticket');
  assert.equal(ticket.revisionId, 'lrh_revision');
});

test('rejects a ticket whose opaque target does not match the requested file', async () => {
  const fetcher: typeof fetch = async () => Response.json({
    code: 'OK',
    message: 'ok',
    traceId: 'trace-ticket-mismatch',
    timestamp: '2026-07-24T00:00:00Z',
    data: {
      projectId: '503',
      fileId: 'lfh_other',
      revisionId: 'lrh_revision',
      action: 'DOWNLOAD',
      contentPath: '/api/collaboration/asset-content/opaque-ticket',
      expiresAt: '2026-07-24T00:05:00Z',
      rangeSupported: true
    }
  });

  await assert.rejects(
    issueUnifiedFileAccessTicket(
      workspace,
      'lfh_detail',
      'DOWNLOAD',
      fetcher
    ),
    (error: unknown) => (
      error instanceof Error
      && 'code' in error
      && error.code === 'COLLAB_RESOURCE_NOT_FOUND'
    )
  );
});

function browserPage(overrides: {
  items?: unknown[];
  nextCursor?: string | null;
  hasMore?: boolean;
  total?: number;
} = {}) {
  return {
    projectId: '503',
    directoryId: 'ldh_root',
    identityMode: 'LEGACY_HYBRID',
    breadcrumbs: [{ directoryId: 'ldh_root', name: '项目文件' }],
    items: overrides.items ?? [],
    nextCursor: overrides.nextCursor ?? null,
    hasMore: overrides.hasMore ?? false,
    total: overrides.total ?? 0
  };
}

function directoryEntry(directoryId: string, name: string) {
  return {
    access: {
      projectId: '503',
      identity: {
        directoryId,
        parentId: 'ldh_root',
        fileId: null,
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      },
      resourceType: 'DIRECTORY',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      allowedActions: ['VIEW']
    },
    name,
    extension: null,
    mimeType: null,
    sizeBytes: null,
    revisionNumber: null,
    modifiedAt: null,
    hasChildren: false,
    locationLabel: name
  };
}

function fileEntry(fileId: string, name: string) {
  return {
    access: {
      projectId: '503',
      identity: {
        directoryId: 'ldh_root',
        parentId: null,
        fileId,
        revisionId: 'lrh_revision',
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      },
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'OBJECT_STORED',
      allowedActions: ['VIEW']
    },
    name,
    extension: name.split('.').at(-1)?.toLowerCase() ?? null,
    mimeType: 'application/octet-stream',
    sizeBytes: 1024,
    revisionNumber: 1,
    modifiedAt: '2026-07-24T00:00:00Z',
    hasChildren: false,
    locationLabel: '项目文件'
  };
}
