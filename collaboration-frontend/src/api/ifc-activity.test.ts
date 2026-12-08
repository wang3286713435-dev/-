import assert from 'node:assert/strict';
import test from 'node:test';
import { readIfcActivity } from './ifc-activity';

test('reads only the current project activity with a bounded same-origin, uncached request', async () => {
  const request = new AbortController();
  const row = { id: 'activity_x1', status: 'RUNNING', title: '机电.ifc', message: '正在转换',
    updatedAt: '2026-11-26T12:00:00+08:00', progressPercent: 26 };
  const rows = await readIfcActivity(842, request.signal, async (input, init) => {
    assert.equal(input, '/api/collaboration/projects/842/bim-lw/activity?limit=20');
    assert.equal(init?.signal, request.signal);
    assert.equal(init?.method, 'GET');
    assert.equal(init?.credentials, 'include');
    assert.equal(init?.cache, 'no-store');
    return Response.json({ code: 'OK', data: { projectId: '842', items: [row] }, message: '' });
  });
  assert.deepEqual(rows, [row]);
});

test('rejects an activity response pinned to a different project', async () => {
  const reply = async () => Response.json({ code: 'OK', data: { projectId: '844', items: [] } });
  await assert.rejects(readIfcActivity(842, new AbortController().signal, reply), /轻量化活动响应无效/);
});
