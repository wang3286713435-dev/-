import assert from 'node:assert/strict';
import test from 'node:test';

import {
  bimLwV2ArtifactContentPath,
  createBimLwV2ViewerLaunch,
  exchangeBimLwV2ViewerLaunch,
  getBimLwV2ViewerCatalog
} from './models';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = new Proxy({
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PARTICIPANT',
  roleName: '项目员工',
  targetPath: '/p/503/models',
  expiresAt: '2099-07-20T00:00:00Z'
}, {
  get(target, property, receiver) {
    assert.notEqual(property, 'token');
    assert.notEqual(property, 'sessionToken');
    return Reflect.get(target, property, receiver);
  }
});

test('V2 Viewer uses one exact revision launch and opaque artifact routes', async () => {
  const calls: string[] = [];
  const inits: Array<RequestInit | undefined> = [];
  const fetcher: typeof fetch = async (input, init) => {
    calls.push(String(input));
    inits.push(init);
    if (calls.length === 1) {
      return apiResponse({
        launchCode: 'bimlaunch_opaque',
        projectId: '503',
        modelId: '301',
        revisionId: '1002',
        artifactSetDigest: 'a'.repeat(64),
        expiresAt: '2099-07-20T00:00:00Z',
        allowedActions: ['VIEW_MODEL']
      });
    }
    if (calls.length === 2) {
      return apiResponse({
        sessionHandle: 'bimsession_opaque',
        projectId: '503',
        modelId: '301',
        revisionId: '1002',
        artifactSetDigest: 'a'.repeat(64),
        expiresAt: '2099-07-20T00:15:00Z',
        allowedActions: ['VIEW_MODEL']
      });
    }
    return apiResponse({
      projectId: '503',
      modelId: '301',
      revisionId: '1002',
      artifactSetDigest: 'a'.repeat(64),
      artifacts: []
    });
  };

  const launch = await createBimLwV2ViewerLaunch(workspace, 301, 1002, fetcher);
  const session = await exchangeBimLwV2ViewerLaunch(workspace, launch.launchCode, fetcher);
  await getBimLwV2ViewerCatalog(workspace, session.sessionHandle, fetcher);

  assert.deepEqual(calls, [
    '/api/collaboration/projects/503/bim-lw/models/301/revisions/1002/viewer-launches',
    '/api/collaboration/projects/503/bim-lw/viewer-launches:exchange',
    '/api/collaboration/projects/503/bim-lw/viewer-session/artifacts'
  ]);
  assert.deepEqual(JSON.parse(String(inits[1]?.body)), {
    launchCode: 'bimlaunch_opaque'
  });
  assert.equal(calls[1]?.includes('bimlaunch_opaque'), false);
  assert.equal(
    new Headers(inits[2]?.headers).get('X-Zhuoyu-BIM-Viewer-Session'),
    'bimsession_opaque'
  );
  assert.equal(calls[2]?.includes('bimsession_opaque'), false);
  assert.equal(
    bimLwV2ArtifactContentPath(workspace, 'bimart_opaque'),
    '/api/collaboration/projects/503/bim-lw/viewer-session/artifacts/bimart_opaque/content'
  );
});

function apiResponse(data: unknown): Promise<Response> {
  return Promise.resolve(new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data,
    traceId: 'trace-models',
    timestamp: '2026-07-20T00:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } }));
}
