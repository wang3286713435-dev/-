import assert from 'node:assert/strict';
import test from 'node:test';
import { setCollaborationCsrf, clearCollaborationCsrf } from '@/lib/session';
import { createFileNotificationsApi } from './file-notifications';

test('reads this project’s inbox and persists one read using the employee session', async t => {
  const calls: Array<[string, string]> = [];
  const id = '9223372036854775807';
  const base = '/api/collaboration/projects/844/files-v2/notifications';
  const item = { id, title: '文件已入库', message: '周报.docx · V2', createdAt: '2026-11-24T07:00:00Z', readAt: null };
  setCollaborationCsrf({ csrfToken: 'test-csrf', expiresAt: '2099-01-01T00:00:00Z' });
  t.after(clearCollaborationCsrf);
  const api = createFileNotificationsApi(async (url, init) => {
    const path = String(url);
    const method = init?.method ?? '';
    calls.push([method, path]);
    assert.equal(init?.credentials, 'include');
    assert.equal(init?.cache, 'no-store');
    assert.equal(new Headers(init?.headers).get('X-CSRF-Token'), method === 'PATCH' ? 'test-csrf' : null);
    const data = method === 'PATCH' ? null : path.endsWith('/unread-count') ? { unreadCount: 24 } : { items: [item], unreadCount: 24 };
    return Response.json({ code: 'OK', data });
  });
  const signal = new AbortController().signal;
  assert.equal(await api.count(844, signal), 24);
  assert.deepEqual(await api.list(844, false, signal), { items: [item], unreadCount: 24 });
  await api.markRead(844, id, signal);
  assert.deepEqual(calls, [['GET', base + '/unread-count'], ['GET', base + '?limit=20'], ['PATCH', base + '/' + id + ':read']]);
});
