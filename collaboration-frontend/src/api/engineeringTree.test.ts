import assert from 'node:assert/strict';
import test from 'node:test';

import { listProjectEngineeringTree } from './engineeringTree';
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

test('engineering tree derives project scope from public workspace state and uses the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{
        id: 51,
        parentId: null,
        code: 'B2',
        name: 'B2',
        pathLabel: 'B2',
        children: [{
          id: 52,
          parentId: 51,
          code: 'STRUCTURE',
          name: '结构',
          pathLabel: 'B2 / 结构',
          children: []
        }]
      }],
      traceId: 'trace-engineering-tree',
      timestamp: '2026-07-21T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const tree = await listProjectEngineeringTree(workspace, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/engineering-tree'
  );
  assert.equal(capturedInit?.method ?? 'GET', 'GET');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.equal(tree[0]?.children[0]?.pathLabel, 'B2 / 结构');
});

test('engineering tree preserves the empty-array signal used to hide the node selector', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data: [],
    traceId: 'trace-empty-engineering-tree',
    timestamp: '2026-07-21T00:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } });

  assert.deepEqual(await listProjectEngineeringTree(workspace, fetcher), []);
});
