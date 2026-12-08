import assert from 'node:assert/strict';
import test from 'node:test';

import {
  enterCollaborationProject,
  fetchCollaborationProjectContext,
  listMyCollaborationProjects
} from './projects';
import { clearCollaborationCsrf, setCollaborationCsrf } from '@/lib/session';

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

  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-must-not-leak', expiresAt: '2099-07-28T00:10:00Z' });
  const projects = await listMyCollaborationProjects(fetcher);

  assert.equal(capturedInput, '/api/collaboration/me/projects');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), null);
  assert.equal(projects[0]?.projectId, 503);
  clearCollaborationCsrf();
});

test('enter project returns the backend public workspace without any browser-held secret', async () => {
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
        roleCode: 'PROJECT_LEADER',
        roleName: '项目负责人',
        targetPath: '/p/503/overview',
        expiresAt: '2026-07-13T00:30:00Z',
        sessionToken: 'legacy-workspace-secret',
        lobbyToken: 'legacy-lobby-secret'
      },
      traceId: 'trace-enter',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-enter-a', expiresAt: '2099-07-28T00:10:00Z' });
  const workspace = await enterCollaborationProject(503, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503:enter');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), 'csrf-enter-a');
  assert.deepEqual(workspace, {
    projectId: 503,
    projectName: 'C 塔项目',
    roleCode: 'PROJECT_LEADER',
    roleName: '项目负责人',
    targetPath: '/p/503/overview',
    expiresAt: '2026-07-13T00:30:00Z'
  });
  clearCollaborationCsrf();
});

test('project context uses only the route project id and the HttpOnly Cookie', async () => {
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
        permissions: ['PROJECT_CONTEXT_READ'],
        expiresAt: '2099-07-28T00:30:00Z'
      },
      traceId: 'trace-context',
      timestamp: '2026-07-13T00:00:00Z'
    }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  };

  clearCollaborationCsrf();
  setCollaborationCsrf({ csrfToken: 'csrf-must-not-leak', expiresAt: '2099-07-28T00:10:00Z' });
  const context = await fetchCollaborationProjectContext(503, fetcher);

  assert.equal(capturedInput, '/api/collaboration/projects/503/context');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
  assert.equal(new Headers(capturedInit?.headers).get('X-CSRF-Token'), null);
  assert.equal(new Headers(capturedInit?.headers).get('Authorization'), null);
  assert.equal(context.projectId, 503);
  assert.equal(context.expiresAt, '2099-07-28T00:30:00Z');
  clearCollaborationCsrf();
});

test('project entry cancellation also fences CSRF bootstrap and prevents replay', async () => {
  const abort = new AbortController();
  const calls: string[] = [];
  const fetcher: typeof fetch = async (input, init) => {
    calls.push(String(input));
    assert.strictEqual(init?.signal, abort.signal);
    if (calls.length === 1) {
      return new Response(JSON.stringify({ code: 'COLLABORATION_CSRF_INVALID', message: 'expired' }),
        { status: 403 });
    }
    assert.equal(String(input), '/api/collaboration/auth/csrf:bootstrap');
    abort.abort();
    return new Response(JSON.stringify({ code: 'OK', data: {
      csrfToken: 'fixture-csrf', expiresAt: '2099-01-01T00:00:00Z'
    } }), { status: 200 });
  };
  await assert.rejects(enterCollaborationProject(503, { fetcher, signal: abort.signal }),
    { name: 'AbortError' });
  assert.equal(calls.length, 2);
  clearCollaborationCsrf();
});

test('lobby projects preserve the authoritative temporary type while projecting public fields only', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({ code: 'OK', data: [{
    projectId: 700, projectName: '临时演示', projectCode: 'TMP-700', roleNames: ['管理员'],
    projectType: 'TEMPORARY', sessionToken: 'must-not-copy', canManageEverything: true
  }] }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  assert.deepEqual(await listMyCollaborationProjects(fetcher), [{
    projectId: 700, projectName: '临时演示', projectCode: 'TMP-700',
    roleNames: ['管理员'], projectType: 'TEMPORARY'
  }]);
});

test('lobby project decoding rejects a malformed type instead of trusting the typed request', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({ code: 'OK', data: [{
    projectId: 700, projectName: '临时演示', roleNames: [], projectType: 42
  }] }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  await assert.rejects(listMyCollaborationProjects(fetcher), { code: 'COLLAB_RESPONSE_INVALID' });
});

test('lobby project decoding rejects an invalid route identity before rendering entry controls', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({ code: 'OK', data: [{
    projectId: -1, projectName: '无效项目', roleNames: []
  }] }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  await assert.rejects(listMyCollaborationProjects(fetcher), { code: 'COLLAB_RESPONSE_INVALID' });
});

test('lobby keeps legacy absent types and future unknown string types without guessing from names', async () => {
  const fetcher: typeof fetch = async () => new Response(JSON.stringify({ code: 'OK', data: [
    { projectId: 701, projectName: 'TMP-不是临时项目', roleNames: [] },
    { projectId: 702, projectName: '临时名称', roleNames: [], projectCode: null, projectType: 'FUTURE_KIND' }
  ] }), { status: 200, headers: { 'Content-Type': 'application/json' } });
  assert.deepEqual(await listMyCollaborationProjects(fetcher), [
    { projectId: 701, projectName: 'TMP-不是临时项目', roleNames: [] },
    { projectId: 702, projectName: '临时名称', roleNames: [], projectType: 'FUTURE_KIND' }
  ]);
});
