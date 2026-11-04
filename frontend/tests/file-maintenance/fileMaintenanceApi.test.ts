import assert from 'node:assert/strict';
import test, { beforeEach, afterEach } from 'node:test';
import { http } from '@/app/http';
import { getFileMaintenance, changeFileMaintenance } from '../../src/modules/data-steward/api/fileMaintenance';
const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window');
beforeEach(() => Object.defineProperty(globalThis, 'window', { configurable: true, value: {
  localStorage: { getItem: () => null, setItem: () => undefined, removeItem: () => undefined }
} }));
afterEach(() => { if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow); else Reflect.deleteProperty(globalThis, 'window'); });
const status = { runId: 'runtime', buildSha256: 'a'.repeat(64), work: { mode: 'QUIESCENT', rowVersion: 7, activeWork: 0, activeByKind: {} } };
test('normal authenticated client uses exact maintenance paths, fresh command shape and never auth-replays', async () => {
  const before = http.defaults.adapter;
  const calls: Array<{ url: unknown; method: unknown; data: unknown; skip: unknown }> = [];
  http.defaults.adapter = async config => {
    calls.push({ url: config.url, method: config.method, data: config.data ? JSON.parse(config.data) : null,
      skip: Reflect.get(config, '_skipAuthRefresh') });
    return { data: { code: 'OK', data: status }, status: 200, statusText: 'OK', headers: {}, config };
  };
  try {
    assert.deepEqual(await getFileMaintenance(), status);
    await changeFileMaintenance('resume', { runId: status.runId, buildSha256: status.buildSha256, expectedVersion: 7 });
    assert.deepEqual(calls, [
      { url: '/api/data-steward/file-maintenance', method: 'get', data: null, skip: true },
      { url: '/api/data-steward/file-maintenance:resume', method: 'post', data: { runId: 'runtime', buildSha256: 'a'.repeat(64), expectedVersion: 7 }, skip: true }
    ]);
  } finally { http.defaults.adapter = before; }
});
test('HTTP failure status is preserved and mutation is never replayed on 401', async () => {
  const { AxiosError } = await import('axios'); const previous = http.defaults.adapter; let count = 0;
  http.defaults.adapter = async config => { count++; throw new AxiosError('denied', 'ERR_BAD_REQUEST', config, undefined,
    { status: 401, statusText: 'Unauthorized', config, headers: {}, data: { code: 'UNAUTHORIZED' } }); };
  try {
    await assert.rejects(() => changeFileMaintenance('resume', { runId: 'runtime', buildSha256: 'a'.repeat(64), expectedVersion: 1 }),
      error => error instanceof AxiosError && error.response?.status === 401);
    assert.equal(count, 1);
  } finally { http.defaults.adapter = previous; }
});
test('malformed status cannot create enabled controls', async () => {
  const { parseFileMaintenance } = await import('../../src/modules/data-steward/api/fileMaintenance');
  for (const bad of [null, {}, { ...status, buildSha256: 'invalid' }, { ...status, work: { ...status.work, rowVersion: 0 } },
    { ...status, work: { ...status.work, activeWork: -1 } }, { ...status, work: { ...status.work, mode: 'UNKNOWN' } }]) {
    assert.throws(() => parseFileMaintenance(bad), /状态无效/);
  }
});
