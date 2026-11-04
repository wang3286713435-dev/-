import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createUnifiedFileBrowserReadPort,
  issueCollaborationFileDeliveryDownloadSession,
  issueUnifiedFileAccessTicket,
  issueUnifiedFileRevisionAccessTicket,
  retryUnifiedFileOfficePreview,
  issueUnifiedFileThumbnailTicket,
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
        currentDirectoryAccess: directoryAccess('ldh_root', null, 7, ['VIEW', 'CREATE_DIR', 'UPLOAD']),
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
  assert.equal(page.currentDirectoryAccess.identity.directoryId, 'ldh_root');
  assert.equal(page.currentDirectoryAccess.rowVersion, 7);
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
        items: [{
          ...fileEntry('lfh_search', '总图.pdf'),
          locationLabel: '项目文件 / 01_图纸 / 总图',
          platformAssetCode: 'CT-FILE-00018497',
          matchType: 'PLATFORM_ASSET_CODE',
          matchedValue: 'CT-FILE-00018497',
          breadcrumbs: [
            { directoryId: 'ldh_root', name: '项目文件' },
            { directoryId: 'ldh_drawings', name: '01_图纸' },
            { directoryId: 'ldh_total', name: '总图' }
          ]
        }],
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
  assert.equal(page.files[0]?.locationLabel, '项目文件 / 01_图纸 / 总图');
  assert.equal(page.files[0]?.platformAssetCode, 'CT-FILE-00018497');
  assert.equal(page.files[0]?.searchMatch?.type, 'PLATFORM_ASSET_CODE');
  assert.equal(page.files[0]?.searchMatch?.value, 'CT-FILE-00018497');
  assert.deepEqual(page.files[0]?.searchBreadcrumbs, [
    { directoryId: null, name: '项目文件' },
    { directoryId: 'ldh_drawings', name: '01_图纸' },
    { directoryId: 'ldh_total', name: '总图' }
  ]);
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
          allowedActions: [
            'VIEW',
            'PREVIEW',
            'DOWNLOAD',
            'RENAME',
            'MOVE',
            'TRASH'
          ]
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
        modelState: 'READY',
        thumbnail: {
          source: 'BIM_LIGHTWEIGHT',
          revisionId: 'lrh_revision',
          contentType: 'image/png',
          width: 640,
          height: 360,
          updatedAt: '2026-07-24T00:00:00Z'
        }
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
  assert.deepEqual(detail.thumbnail, {
    source: 'BIM_LIGHTWEIGHT',
    revisionId: 'lrh_revision',
    contentType: 'image/png',
    width: 640,
    height: 360,
    updatedAt: '2026-07-24T00:00:00Z'
  });
  assert.deepEqual(detail.access.allowedActions, [
    'VIEW',
    'PREVIEW',
    'DOWNLOAD',
    'RENAME',
    'MOVE',
    'TRASH'
  ]);
});

test('issues a current-revision thumbnail ticket without exposing storage coordinates', async () => {
  let requestedUrl = '';
  let requestedMethod = '';
  let requestedCredentials: RequestCredentials | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    requestedUrl = String(input);
    requestedMethod = init?.method ?? '';
    requestedCredentials = init?.credentials;
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-thumbnail-ticket',
      timestamp: '2026-08-17T00:00:00Z',
      data: {
        projectId: '503',
        fileId: 'lfh_detail',
        revisionId: 'lrh_revision',
        contentType: 'image/png',
        contentPath: '/api/collaboration/projects/503/files-v2/files/lfh_detail/thumbnail-content/fth_ticket',
        expiresAt: '2026-08-17T00:05:00Z'
      }
    });
  };

  const ticket = await issueUnifiedFileThumbnailTicket(
    workspace,
    'lfh_detail',
    'lrh_revision',
    'image/png',
    fetcher
  );

  assert.equal(
    requestedUrl,
    '/api/collaboration/projects/503/files-v2/files/lfh_detail/thumbnail-tickets'
  );
  assert.equal(requestedMethod, 'POST');
  assert.equal(requestedCredentials, 'include');
  assert.equal(
    ticket.contentPath,
    '/api/collaboration/projects/503/files-v2/files/lfh_detail/thumbnail-content/fth_ticket'
  );
});

test('rejects a thumbnail that belongs to an older file revision', async () => {
  const entry = fileEntry('lfh_detail', '模型.ifc');
  const fetcher: typeof fetch = async () => Response.json({
    code: 'OK',
    message: 'ok',
    traceId: 'trace-stale-thumbnail',
    timestamp: '2026-08-17T00:00:00Z',
    data: {
      ...entry,
      fileKind: 'MODEL',
      versionLabel: 'V2',
      disciplineCode: null,
      businessCategory: null,
      createdAt: null,
      modifiedAt: entry.modifiedAt,
      createdByName: null,
      modifiedByName: null,
      previewState: 'AVAILABLE',
      modelState: 'READY',
      thumbnail: {
        source: 'BIM_LIGHTWEIGHT',
        revisionId: 'lrh_old_revision',
        contentType: 'image/png',
        width: 640,
        height: 360,
        updatedAt: '2026-08-17T00:00:00Z'
      }
    }
  });

  await assert.rejects(
    () => readUnifiedFileDetail(workspace, 'lfh_detail', fetcher),
    { code: 'COLLAB_RESOURCE_NOT_FOUND' }
  );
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

test('issues a fixed historical revision ticket without falling back to current content', async () => {
  let requestedUrl = '';
  const fetcher: typeof fetch = async (input) => {
    requestedUrl = String(input);
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-revision-ticket',
      timestamp: '2026-08-16T00:00:00Z',
      data: {
        projectId: '503',
        fileId: 'lfh_detail',
        revisionId: 'lrh_v1',
        action: 'PREVIEW',
        contentPath: '/api/collaboration/asset-content/opaque-revision-ticket',
        expiresAt: '2026-08-16T00:05:00Z',
        rangeSupported: true
      }
    });
  };

  const ticket = await issueUnifiedFileRevisionAccessTicket(
    workspace,
    'lfh_detail',
    'lrh_v1',
    'PREVIEW',
    fetcher
  );

  assert.equal(
    requestedUrl,
    '/api/collaboration/projects/503/files-v2/files/lfh_detail/revisions/lrh_v1/preview-tickets'
  );
  assert.equal(ticket.revisionId, 'lrh_v1');
});

test('issues a trusted COS download session for the current collaboration project', async () => {
  let requestedUrl = '';
  let requestedKey: string | null = null;
  const fetcher: typeof fetch = async (input, init) => {
    requestedUrl = String(input);
    requestedKey = new Headers(init?.headers).get('Idempotency-Key');
    return Response.json({
      code: 'OK',
      message: 'ok',
      traceId: 'trace-delivery-download',
      timestamp: '2026-08-12T00:00:00Z',
      data: {
        downloadSessionId: 'download-session-a',
        projectId: '503',
        fileId: 'lfh_detail',
        revisionId: 'lrh_revision',
        checksum: 'sha256:a',
        downloadUrl: 'https://download.zhuoyusmart.top/cos/signed-a',
        expiresAt: '2026-08-12T00:05:00Z',
        rangeSupported: true,
        cacheHit: true,
        sourceClient: 'COLLAB',
        newlyIssued: true
      }
    });
  };

  const session = await issueCollaborationFileDeliveryDownloadSession(
    workspace,
    'lfh_detail',
    'download-request-a',
    fetcher
  );

  assert.equal(requestedUrl, '/api/collaboration/projects/503/files-v2/files/lfh_detail/delivery-download-sessions');
  assert.equal(requestedKey, 'download-request-a');
  assert.equal(session.downloadUrl, 'https://download.zhuoyusmart.top/cos/signed-a');
  assert.equal(session.sourceClient, 'COLLAB');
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
    currentDirectoryAccess: directoryAccess(
      'ldh_root',
      null,
      7,
      ['VIEW', 'CREATE_DIR', 'UPLOAD']
    ),
    identityMode: 'LEGACY_HYBRID',
    breadcrumbs: [{ directoryId: 'ldh_root', name: '项目文件' }],
    items: overrides.items ?? [],
    nextCursor: overrides.nextCursor ?? null,
    hasMore: overrides.hasMore ?? false,
    total: overrides.total ?? 0
  };
}

function directoryAccess(
  directoryId: string,
  parentId: string | null,
  rowVersion: number,
  allowedActions: string[] = ['VIEW']
) {
  return {
    projectId: '503',
    identity: {
      directoryId,
      parentId,
      fileId: null,
      revisionId: null,
      trashEntryId: null,
      copyTaskId: null,
      zipTaskId: null,
      uploadSessionId: null
    },
    resourceType: 'DIRECTORY',
    lifecycleState: 'ACTIVE',
    storageState: 'DIRECTORY',
    availabilityReason: 'AVAILABLE',
    allowedActions,
    rowVersion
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


test('Office retry targets only the captured revision with Cookie and accepts a pending empty acknowledgement', async () => {
  let calls = 0;
  await retryUnifiedFileOfficePreview(workspace, 'lfh_file', 'lrh_prior', async (input, init) => {
    calls += 1;
    assert.equal(String(input), '/api/collaboration/projects/503/files-v2/files/lfh_file/revisions/lrh_prior/preview-tasks:retry');
    assert.equal(init?.method, 'POST'); assert.equal(init?.credentials, 'include');
    return Response.json({ code: 'OK', message: 'accepted', data: null }, { status: 202 });
  });
  assert.equal(calls, 1);
});

test('Office retry does not retry revoked access or issue a request with an absent revision', async () => {
  let calls = 0;
  const denied: typeof fetch = async () => {
    calls += 1;
    return Response.json({ code: 'FORBIDDEN', message: '项目权限已撤销', data: null }, { status: 403 });
  };
  await assert.rejects(retryUnifiedFileOfficePreview(workspace, 'lfh_file', 'lrh_prior', denied), { code: 'FORBIDDEN' });
  assert.equal(calls, 1);
  await assert.rejects(retryUnifiedFileOfficePreview(workspace, 'lfh_file', ' ', denied), { code: 'FILE_ACCESS_CONTEXT_INVALID' });
  assert.equal(calls, 1);
});
