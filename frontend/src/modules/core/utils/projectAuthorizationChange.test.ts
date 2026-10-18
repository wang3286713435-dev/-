import assert from 'node:assert/strict';
import test from 'node:test';

import {
  confirmProjectAuthorizationChange,
  prepareProjectAuthorizationChange
} from './projectAuthorizationChange.ts';

test('prepares an explicit confirmed request with an accurate change summary', () => {
  const change = prepareProjectAuthorizationChange(
    [
      { projectId: 101, roleCode: 'PROJECT_VIEWER' },
      { projectId: 102, roleCode: 'DELIVERY_ENGINEER' }
    ],
    [
      { projectId: 101, roleCode: 'PROJECT_ADMIN' },
      { projectId: 103, roleCode: 'PROJECT_VIEWER' }
    ]
  );

  assert.deepEqual(change.counts, { added: 1, changed: 1, removed: 1 });
  assert.equal(change.payload.confirmed, true);
  assert.deepEqual(change.payload.assignments, [
    { projectId: 101, roleCode: 'PROJECT_ADMIN' },
    { projectId: 103, roleCode: 'PROJECT_VIEWER' }
  ]);
  assert.equal(change.message, '将新增 1 个项目、调整 1 个项目、移除 1 个项目的授权。确认保存吗？');
});

test('does not invoke the writer when confirmation is cancelled', async () => {
  let writes = 0;

  await assert.rejects(() => confirmProjectAuthorizationChange({
    currentAssignments: [],
    nextAssignments: [{ projectId: 101, roleCode: 'PROJECT_VIEWER' }],
    confirm: async () => Promise.reject('cancel'),
    write: async () => {
      writes += 1;
    }
  }), (error) => error === 'cancel');

  assert.equal(writes, 0);
});
