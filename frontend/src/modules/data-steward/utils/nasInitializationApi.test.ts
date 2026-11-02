import assert from 'node:assert/strict';
import test, { beforeEach, afterEach } from 'node:test';
import type { AxiosAdapter } from 'axios';
import { http } from '@/app/http';
import { fetchAssetProjects, invalidateAssetProjectsCache } from '../api/dataSteward';
import {
  discoverNasProjects, preflightNasProject, initializeNasProject, getNasInitializationRun,
  cancelNasInitializationRun, resumeNasInitializationRun, rebindNasProject, getNasInitializationHistory,
  getCurrentNasInitializationRuns
} from '../api/nasInitialization';

const candidate = 'nsc_11111111-1111-4111-8111-111111111111';
const project = 'nsp_22222222-2222-4222-8222-222222222222';
const run = 'nsr_33333333-3333-4333-8333-333333333333';
const base = '/api/data-steward/nas-initialization';
const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
test('confirmed project initialization refreshes the cached project catalog', async () => {
  const original = http.defaults.adapter;
  let created = false;
  let catalogReads = 0;
  invalidateAssetProjectsCache();
  http.defaults.adapter = async config => {
    let data: unknown;
    if (config.url?.endsWith(':initialize')) { created = true; data = { projectHandle: project, runHandle: run }; }
    else { catalogReads++; data = created ? [{ projectId: 9001 }] : []; }
    return { data: { code: 'OK', data }, status: 200, statusText: 'OK', headers: {}, config };
  };
  try {
    assert.deepEqual(await fetchAssetProjects(), []);
    await initializeNasProject(candidate, { expectedCandidateRowVersion: 1, expectedRootRowVersion: 0,
      mode: 'INITIALIZE', createProject: true, projectManagerUserId: 2 }, 'catalog-refresh-1');
    assert.deepEqual(await fetchAssetProjects(), [{ projectId: 9001 }]);
    assert.equal(catalogReads, 2);
  } finally { http.defaults.adapter = original; invalidateAssetProjectsCache(); }
});
beforeEach(() => {
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    localStorage: { getItem: () => null, setItem: () => undefined, removeItem: () => undefined }
  } });
});
afterEach(() => {
  if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow);
  else Reflect.deleteProperty(globalThis, 'window');
});

test('current project progress uses one bounded batch and rejects duplicate or invalid project identities', async () => {
  const original = http.defaults.adapter;
  const signal = new AbortController().signal;
  const calls: { url: unknown; method: unknown; body: unknown; signal: unknown }[] = [];
  http.defaults.adapter = async config => {
    calls.push({ url: config.url, method: config.method, body: JSON.parse(config.data), signal: config.signal });
    return { data: { code: 'OK', data: { items: [] } }, status: 200, statusText: 'OK', headers: {}, config };
  };
  try {
    await getCurrentNasInitializationRuns([501, 502], signal);
    for (const ids of [[], [1, 1], [0], [-1], [NaN], [Infinity], [1.5], Array.from({ length: 51 }, (_, i) => i + 1)]) {
      await assert.rejects(() => getCurrentNasInitializationRuns(ids));
    }
  } finally { http.defaults.adapter = original; }
  assert.deepEqual(calls, [{ url: `${base}/projects:current`, method: 'post', body: { projectIds: [501, 502] }, signal }]);
});

test('history is a bounded read for the selected opaque project and propagates cancellation', async () => {
  const original = http.defaults.adapter;
  const signal = new AbortController().signal;
  const calls: { url: unknown; method: unknown; params: unknown; signal: unknown }[] = [];
  const page = { items: [], nextBeforeGeneration: null };
  http.defaults.adapter = async config => {
    calls.push({ url: config.url, method: config.method, params: config.params, signal: config.signal });
    return { data: { code: 'OK', data: page }, status: 200, statusText: 'OK', headers: {}, config };
  };
  try {
    assert.equal(await getNasInitializationHistory(project, 3, 10, signal), page);
    assert.equal(await getNasInitializationHistory(project), page);
    for (const limit of [0, -1, 101, NaN, Infinity, 1.5]) await assert.rejects(() => getNasInitializationHistory(project, null, limit));
    for (const before of [0, -1, NaN, Infinity, 1.5]) await assert.rejects(() => getNasInitializationHistory(project, before));
    await assert.rejects(() => getNasInitializationHistory(candidate));
  } finally { http.defaults.adapter = original; }
  assert.deepEqual(calls, [
    { url: `${base}/projects/${project}/runs`, method: 'get', params: { beforeGeneration: 3, limit: 10 }, signal },
    { url: `${base}/projects/${project}/runs`, method: 'get', params: { limit: 20 }, signal: undefined }
  ]);
});

test('accepts the actual unified backend OK success code and rejects invented success codes', async () => {
  const original = http.defaults.adapter;
  const discovery = { scanHandle: 'fixture', projects: [], observedAt: '2026-10-25T00:00:00Z', excludedEntries: 0 };
  try {
    http.defaults.adapter = async config => ({ data: { code: 'OK', data: discovery }, status: 200, statusText: 'OK', headers: {}, config });
    assert.deepEqual(await discoverNasProjects(), discovery);
    http.defaults.adapter = async config => ({ data: { code: 'SUCCESS', data: discovery }, status: 200, statusText: 'OK', headers: {}, config });
    await assert.rejects(() => discoverNasProjects(), /无效结果/);
  } finally { http.defaults.adapter = original; }
});

test('uses the exact shared NAS routes, versions, cancellation signals and retry key', async () => {
  const original = http.defaults.adapter;
  const requests: { url: string; method: string; body: unknown; key: unknown; signal: unknown }[] = [];
  const response = { isolated: true };
  const adapter: AxiosAdapter = async (config) => {
    requests.push({ url: config.url ?? '', method: config.method ?? '', body: config.data ? JSON.parse(config.data) : null,
      key: config.headers.get('Idempotency-Key'), signal: config.signal });
    return { data: { code: 'OK', data: response }, status: 200, statusText: 'OK', headers: {}, config };
  };
  http.defaults.adapter = adapter;
  const signal = new AbortController().signal;
  const start = { expectedCandidateRowVersion: 7, expectedRootRowVersion: 12, mode: 'REBUILD' as const, createProject: false };
  const resume = { candidateHandle: candidate, expectedCandidateRowVersion: 8, expectedRowVersion: 15 };
  const rebind = { projectHandle: project, expectedCandidateRowVersion: 9, expectedRootRowVersion: 16 };
  try {
    assert.equal(await discoverNasProjects(signal), response);
    assert.equal(await preflightNasProject(candidate, signal), response);
    assert.equal(await initializeNasProject(candidate, start, 'isolated-request-001', signal), response);
    assert.equal(await getNasInitializationRun(project, run, signal), response);
    assert.equal(await cancelNasInitializationRun(project, run, { expectedRowVersion: 14 }, signal), response);
    assert.equal(await resumeNasInitializationRun(project, run, resume, signal), response);
    assert.equal(await rebindNasProject(candidate, rebind, signal), response);
  } finally { http.defaults.adapter = original; }
  assert.deepEqual(requests.map(({ url, method, body }) => ({ url, method, body })), [
    { url: `${base}/discoveries`, method: 'post', body: null },
    { url: `${base}/candidates/${candidate}:preflight`, method: 'post', body: null },
    { url: `${base}/candidates/${candidate}:initialize`, method: 'post', body: start },
    { url: `${base}/projects/${project}/runs/${run}`, method: 'get', body: null },
    { url: `${base}/projects/${project}/runs/${run}:cancel`, method: 'post', body: { expectedRowVersion: 14 } },
    { url: `${base}/projects/${project}/runs/${run}:resume`, method: 'post', body: resume },
    { url: `${base}/candidates/${candidate}:rebind`, method: 'post', body: rebind }
  ]);
  assert.equal(requests[2].key, 'isolated-request-001');
  assert.ok(requests.every((request) => request.signal === signal));
});

test('retries initialization with the supplied key rather than generating a new operation', async () => {
  const original = http.defaults.adapter;
  const keys: unknown[] = [];
  http.defaults.adapter = async (config) => {
    keys.push(config.headers.get('Idempotency-Key'));
    return { data: { code: 'OK', data: {} }, status: 200, statusText: 'OK', headers: {}, config };
  };
  try {
    const request = { expectedCandidateRowVersion: 1, expectedRootRowVersion: 0, mode: 'INITIALIZE' as const,
      createProject: true, projectManagerUserId: 42 };
    await initializeNasProject(candidate, request, 'isolated-request-002');
    await initializeNasProject(candidate, request, 'isolated-request-002');
  } finally { http.defaults.adapter = original; }
  assert.deepEqual(keys, ['isolated-request-002', 'isolated-request-002']);
});

test('malformed handles and missing idempotency cannot reach the network', async () => {
  const original = http.defaults.adapter;
  let calls = 0;
  http.defaults.adapter = async () => { calls++; throw new Error('must not reach the network'); };
  try {
    for (const value of ['../../admin', `${candidate}?projectId=1`, '1', '', 'nsc_00000000-0000-0000-0000-000000000000']) {
      await assert.rejects(() => preflightNasProject(value));
    }
    await assert.rejects(() => getNasInitializationRun(candidate, run));
    await assert.rejects(() => getNasInitializationRun(project, candidate));
    for (const key of ['', 'short', undefined, null, 'with spaces', 'a'.repeat(129)] as unknown[]) {
      await assert.rejects(() => initializeNasProject(candidate,
        { expectedCandidateRowVersion: 1, expectedRootRowVersion: 0, mode: 'INITIALIZE', createProject: true }, key as string));
    }
  } finally { http.defaults.adapter = original; }
  assert.equal(calls, 0);
});

test('a successful HTTP status cannot turn an empty or rejected envelope into success', async () => {
  const original = http.defaults.adapter;
  try {
    for (const data of [{ code: 'OK', data: null }, { code: 'ERROR', data: {} }, '<html>gateway error</html>']) {
      http.defaults.adapter = async (config) => ({ data, status: 200, statusText: 'OK', headers: {}, config });
      await assert.rejects(() => discoverNasProjects(), /初始化服务返回无效结果/);
    }
  } finally { http.defaults.adapter = original; }
});
