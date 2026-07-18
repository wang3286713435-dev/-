import assert from 'node:assert/strict';
import test from 'node:test';

import {
  enterCollaborationProject,
  fetchCollaborationProjectContext,
  listMyCollaborationProjects
} from './projects';

test('project lobby lists only through the cookie-authenticated me endpoint', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: [{
        projectId: 503,
        projectCode: 'CTOWER',
        projectName: 'C 塔项目',
        roleNames: ['项目负责人']
      }],
      traceId: 'trace-projects',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const projects = await listMyCollaborationProjects(fetcher);

  assert.equal(capturedInput, '/api/collaboration/me/projects');
  assert.equal(capturedInit?.credentials, 'same-origin');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(projects[0]?.projectId, 503);
});

test('enter project derives one canonical workspace token from the selected lobby project', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        sessionToken: 'workspace-503',
        projectId: 503,
        projectName: 'C 塔项目',
        roleCode: 'PROJECT_LEADER',
        roleName: '项目负责人',
        targetPath: '/p/503/overview',
        expiresAt: '2026-07-13T00:30:00Z'
      },
      traceId: 'trace-enter',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const workspace = await enterCollaborationProject(503, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503:enter');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(workspace.token, 'workspace-503');
  assert.equal(workspace.sessionToken, 'workspace-503');
});

test('project context derives both the project path and credential from the active workspace', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return new Response(JSON.stringify({
      code: 'OK',
      message: 'success',
      data: {
        projectId: 503,
        projectName: 'C 塔项目',
        permissions: ['PROJECT_CONTEXT_READ']
      },
      traceId: 'trace-context',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  const context = await fetchCollaborationProjectContext({
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_LEADER',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2026-07-13T00:30:00Z',
    token: 'workspace-503',
    sessionToken: 'legacy-alias-must-not-win'
  }, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/context');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), 'workspace-503');
  assert.equal(new Headers(capturedInit?.headers).get('Authorization'), null);
  assert.equal(context.projectId, 503);
});
