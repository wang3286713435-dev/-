import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import type { AxiosAdapter, AxiosResponse } from 'axios';
import { http } from '@/app/http';
import { fileReadRepairApi } from '../api/fileReadRepair.ts';
import { ReadRepairWorkflow, canUseReadRepair } from './fileReadRepairWorkflow.ts';

test('single-file maintenance uses the existing authenticated client and exact two-stage commands', async () => {
  Object.defineProperty(globalThis, 'window', {configurable: true, value: {
    localStorage: {getItem: () => null, setItem: () => undefined, removeItem: () => undefined},
    location: {pathname: '/', search: '', hash: '', assign: () => undefined, origin: 'http://localhost'}
  }});
  const calls: Array<{url?: string; body: unknown; timeout?: number}> = [];
  const adapter = http.defaults.adapter;
  http.defaults.adapter = (async config => {
    calls.push({url: config.url, body: JSON.parse(config.data), timeout: config.timeout});
    return {config, status: 200, statusText: 'OK', headers: {}, data: {code: 'SUCCESS', data: {requestId: 'receipt'}}} as AxiosResponse;
  }) satisfies AxiosAdapter;
  try {
    await fileReadRepairApi.preview(505, {requestId: 'preview', fileId: 13198, targetObjectVersionId: 84759});
    await fileReadRepairApi.execute(505, {requestId: 'execute', previewRequestId: 'preview', previewHash: 'a'.repeat(64), confirmed: true});
    await fileReadRepairApi.rollback(505, {requestId: 'rollback', executionRequestId: 'execute', confirmed: true});
    await assert.rejects(fileReadRepairApi.preview(Number.NaN, {requestId: 'invalid', fileId: 1, targetObjectVersionId: 2}));
  } finally { http.defaults.adapter = adapter; }
  assert.deepEqual(calls.map(call => call.url), [
    '/api/data-steward/projects/505/file-read-repairs:preview',
    '/api/data-steward/projects/505/file-read-repairs:execute',
    '/api/data-steward/projects/505/file-read-repairs:rollback'
  ]);
  assert.equal(calls[1]?.body && (calls[1].body as {confirmed: boolean}).confirmed, true);
  assert(calls.every(call => call.timeout === 120000));
});

test('an uncertain execution retries the identical command UUID and requires explicit confirmation', async () => {
  const calls: string[] = [];
  const preview = {requestId: 'preview', fileId: 13198, revisionId: 17, oldObjectVersionId: 85,
    targetObjectVersionId: 84759, currentBindingId: 17, fileRowVersion: 1, sourceRowVersion: 2,
    sizeBytes: 10, checksum: 'a'.repeat(64), previewHash: 'b'.repeat(64),
    sourceObservedAt: '2026-10-30T00:00:00Z', expiresAt: '2099-01-01T00:00:00Z'};
  let sequence = 0;
  const flow = new ReadRepairWorkflow({
    preview: async () => preview,
    execute: async (_project, command) => {
      calls.push(command.requestId);
      if (calls.length === 1) throw new Error('connection interrupted');
      return {requestId: command.requestId, status: 'SUCCEEDED', reused: true, fileId: 13198,
        revisionId: 17, bindingId: 100, objectVersionId: 84759, fileRowVersion: 2, sourceObservedAt: preview.sourceObservedAt};
    },
    rollback: async () => { throw new Error('not called'); }
  }, () => `command-${++sequence}`);
  await flow.prepare({projectId: 505, fileId: 13198, targetObjectVersionId: 84759});
  await assert.rejects(flow.execute(false), /确认/);
  assert.equal(calls.length, 0);
  await assert.rejects(flow.execute(true), /connection interrupted/);
  assert.throws(() => flow.reset(), /回执/);
  await assert.rejects(flow.prepare({projectId: 506, fileId: 18656, targetObjectVersionId: 84751}), /回执/);
  await flow.execute(true);
  assert.deepEqual(calls, ['command-2', 'command-2']);
  assert.equal(flow.execution?.objectVersionId, 84759);
  await assert.rejects(flow.rollbackRecorded(505, '8c3db110-dfa1-4c7f-9746-537f456ead10', true), /不属于/);
  assert.equal(flow.rollbackResult, null);
  assert.equal(flow.execution?.requestId, 'command-2');
});

test('a late preview cannot attach to a cleared or different target', async () => {
  let resolve!: (value: never) => void;
  const pending = new Promise<never>(done => { resolve = done; });
  const flow = new ReadRepairWorkflow({preview: async () => pending,
    execute: async () => { throw new Error('not called'); }, rollback: async () => { throw new Error('not called'); }});
  const old = flow.prepare({projectId: 505, fileId: 13198, targetObjectVersionId: 84759});
  flow.reset();
  resolve({requestId: 'old', fileId: 13198} as never);
  await old;
  assert.equal(flow.preview, null);
  assert.equal(flow.target, null);
});

test('an expired preview never starts an execution request', async () => {
  let called = false;
  const flow = new ReadRepairWorkflow({preview: async () => ({requestId: 'expired', fileId: 13198,
    revisionId: 17, oldObjectVersionId: 85, targetObjectVersionId: 84759, currentBindingId: 17,
    fileRowVersion: 1, sourceRowVersion: 2, sizeBytes: 10, checksum: 'a'.repeat(64), previewHash: 'b'.repeat(64),
    sourceObservedAt: '2000-01-01T00:00:00Z', expiresAt: '2000-01-01T00:05:00Z'}),
    execute: async () => { called = true; throw new Error('must not call'); },
    rollback: async () => { throw new Error('not called'); }});
  await flow.prepare({projectId: 505, fileId: 13198, targetObjectVersionId: 84759});
  await assert.rejects(flow.execute(true), /过期/);
  assert.equal(called, false);
});

test('rollback recovery retains its UUID across interruption and prevents re-execution', async () => {
  const calls: string[] = [];
  const flow = new ReadRepairWorkflow({preview: async () => { throw new Error('not called'); },
    execute: async () => { throw new Error('not called'); },
    rollback: async (_project, command) => {
      calls.push(command.requestId);
      if (calls.length === 1) throw new Error('network');
      return {requestId: command.requestId, status: 'SUCCEEDED', reused: true, fileId: 13198,
        revisionId: 17, bindingId: 17, objectVersionId: 85, fileRowVersion: 3, sourceObservedAt: null};
    }}, () => 'rollback-command');
  const execution = '8c3db110-dfa1-4c7f-9746-537f456ead10';
  await assert.rejects(flow.rollbackRecorded(505, execution, false), /确认/);
  await assert.rejects(flow.rollbackRecorded(505, execution, true), /network/);
  await flow.rollbackRecorded(505, execution, true);
  assert.deepEqual(calls, ['rollback-command', 'rollback-command']);
  assert.equal(flow.rollbackResult?.objectVersionId, 85);
  await assert.rejects(flow.execute(true), /已回滚/);
});

test('a new recovery request cannot display an older recovery result under the new reference', async () => {
  let calls = 0;
  const flow = new ReadRepairWorkflow({preview: async () => { throw new Error('not called'); },
    execute: async () => { throw new Error('not called'); }, rollback: async (_project, command) => {
      if (++calls > 1) throw new Error('network');
      return {requestId: command.requestId, status: 'SUCCEEDED', reused: false, fileId: 13198,
        revisionId: 17, bindingId: 17, objectVersionId: 85, fileRowVersion: 3, sourceObservedAt: null};
    }});
  await flow.rollbackRecorded(505, '8c3db110-dfa1-4c7f-9746-537f456ead10', true);
  await assert.rejects(flow.rollbackRecorded(506, '8c3db110-dfa1-4c7f-9746-537f456ead11', true), /network/);
  assert.equal(flow.rollbackResult, null);
  assert.equal(flow.rollbackReference?.projectId, 506);
});

test('the normal-login maintenance route and menu are restricted to the platform super administrator', () => {
  assert.equal(canUseReadRepair(['PROJECT_ADMIN', 'COMPANY_MANAGEMENT']), false);
  assert.equal(canUseReadRepair(['SUPER_ADMIN']), true);
  const router = readFileSync(new URL('../../../router/index.ts', import.meta.url), 'utf8');
  assert.match(router, /path: 'admin\/file-read-repairs'[\s\S]{0,300}superAdminOnly: true/);
  assert.match(router, /to\.meta\.superAdminOnly && !canUseReadRepair/);
  const page = readFileSync(new URL('../pages/SingleFileReadRepairPage.vue', import.meta.url), 'utf8');
  assert.match(page, /v-if="allowed"/);
  assert.match(page, /ElMessageBox\.confirm/);
  assert.match(page, /flow\.execute\(true\)/);
  assert.match(page, /flow\.rollbackRecorded/);
  assert.match(page, /@media[\s\S]*\.read-repair-page\s*\{\s*padding-bottom:/);
});
