import assert from 'node:assert/strict';
import { test } from 'node:test';

import { handoffFileDownload, ProjectDownloadQueue } from './transfer-download';

test('only the same pending revision is deduplicated, and other file work can finish independently', async () => {
  let first!: (url: string) => void;
  const calls: string[] = [];
  const handoffs: string[] = [];
  const queue = new ProjectDownloadQueue({
    issue: ({ fileId }) => {
      calls.push(fileId);
      return fileId === 'first' ? new Promise(resolve => { first = resolve; }) : Promise.resolve('/second.ifc');
    },
    handoff: url => handoffs.push(url),
    isCurrent: () => true
  });
  const file = { fileId: 'first', name: '构件模型.ifc', revisionId: 'r1' };
  const pending = queue.request(file);
  assert.equal(await queue.request({ ...file, requestRevisionId: 'r1' }), false);
  assert.equal(await queue.request({ fileId: 'second', name: '另一模型.ifc' }), true);
  assert.deepEqual(handoffs, ['/second.ifc']);
  assert.equal(queue.isPreparing(file), true);
  first('/first.ifc');
  assert.equal(await pending, true);
  assert.deepEqual(calls, ['first', 'second']);
  assert.deepEqual(handoffs, ['/second.ifc', '/first.ifc']);
  assert.ok(queue.rows.every(row => row.status === 'HANDED_OFF'));
});

test('a result from a lost project or login scope never hands off bytes or repopulates rows', async () => {
  let complete!: (url: string) => void;
  const calls: string[] = [];
  const queue = new ProjectDownloadQueue({
    issue: () => new Promise(resolve => { complete = resolve; }),
    handoff: url => calls.push(url),
    isCurrent: () => true
  });

  const pending = queue.request({ fileId: 'f', name: '甲.ifc', revisionId: 'old', requestRevisionId: 'old' });
  queue.reset();
  complete('/api/downloads/old');
  assert.equal(await pending, false);
  assert.deepEqual(queue.rows, []);
  assert.deepEqual(calls, []);
});

test('a failed prepare is isolated and explicitly retrying it reuses its idempotency key', async () => {
  const attempted: Array<{ key: string; revision?: string | null }> = [];
  const queue = new ProjectDownloadQueue({
    issue: async (target, key) => {
      attempted.push({ key, revision: target.requestRevisionId });
      if (attempted.length === 1) throw new Error('network unavailable');
      return { url: '/api/downloads/old', detail: '下载通道：高速缓存' };
    },
    handoff: () => {},
    isCurrent: () => true
  });
  const target = { fileId: 'f', name: '中文+旧版.ifc', revisionId: 'old', requestRevisionId: 'old' };
  assert.equal(await queue.request(target), false);
  assert.equal(queue.rows[0]?.status, 'FAILED');
  assert.equal(await queue.request(target), true);
  assert.equal(queue.rows[0]?.status, 'HANDED_OFF');
  assert.equal(queue.rows[0]?.detail, '下载通道：高速缓存');
  assert.deepEqual(attempted, [attempted[0], attempted[0]]);
  assert.equal(attempted[0]?.revision, 'old');
});

test('handoffFileDownload keeps same-origin /api downloads in-page and uses _blank for external URLs', () => {
  const originalDocument = globalThis.document;
  const created: Array<{ href: string; download: string; target?: string; rel?: string; hidden: boolean; clicked: boolean; removed: boolean }> = [];
  Object.defineProperty(globalThis, 'document', {
    configurable: true,
    value: {
      createElement: () => {
        const el = {
          href: '',
          download: '',
          hidden: false,
          clicked: false,
          removed: false,
          click() { el.clicked = true; },
          remove() { el.removed = true; }
        } as { href: string; download: string; target?: string; rel?: string; hidden: boolean; clicked: boolean; removed: boolean; click(): void; remove(): void };
        created.push(el);
        return el;
      },
      body: { append() {} }
    }
  });
  try {
    handoffFileDownload('/api/collaboration/asset-content/abc');
    handoffFileDownload('https://cos.example.com/signed');
  } finally {
    Object.defineProperty(globalThis, 'document', { configurable: true, value: originalDocument });
  }
  assert.equal(created.length, 2);
  assert.equal(created[0]?.target, undefined);
  assert.equal(created[0]?.rel, undefined);
  assert.equal(created[0]?.clicked, true);
  assert.equal(created[0]?.removed, true);
  assert.equal(created[1]?.target, '_blank');
  assert.equal(created[1]?.rel, 'noopener noreferrer');
  assert.equal(created[1]?.clicked, true);
  assert.equal(created[1]?.removed, true);
});
