import assert from 'node:assert/strict';
import test from 'node:test';

import { ApiError } from './api';
import { ProjectWorkspaceRenewalCoordinator } from './project-workspace-renewal';

test('renewal failures are explicit results and do not replay the application operation', async () => {
  let calls = 0;
  let writes = 0;
  let due = true;
  const coordinator = new ProjectWorkspaceRenewalCoordinator({
    isCurrent: () => true, isRenewalDue: () => due, onPending: () => undefined,
    renew: async () => {
      calls += 1;
      return calls === 1
        ? { ok: false, code: 'REQUEST_FAILED', cause: new ApiError('NETWORK', '请重试') }
        : { ok: true };
    }
  });
  await assert.rejects(coordinator.run(async () => { writes += 1; }), { code: 'NETWORK' });
  assert.equal(writes, 0);
  due = false;
  await assert.rejects(coordinator.run(async () => { writes += 1; }), { code: 'NETWORK' });
  assert.equal(calls, 1);
  assert.deepEqual(await coordinator.renew(), { ok: true });
  await coordinator.run(async () => { writes += 1; });
  assert.equal(writes, 1);
});

test('invalidation releases queued renewals without granting a late write', async () => {
  let finish!: () => void;
  const operation = new Promise<void>((resolve) => { finish = resolve; });
  let renewals = 0;
  const coordinator = new ProjectWorkspaceRenewalCoordinator({
    isCurrent: () => true, isRenewalDue: () => false, onPending: () => undefined,
    renew: async () => { renewals += 1; return { ok: true }; }
  });
  const inflight = coordinator.run(() => operation);
  const renewal = coordinator.renew();
  coordinator.invalidate();
  assert.deepEqual(await renewal, { ok: false, code: 'SCOPE_CHANGED' });
  finish();
  await assert.rejects(inflight, { code: 'COLLAB_SESSION_STALE' });
  await assert.rejects(coordinator.run(async () => 'forbidden'), { code: 'COLLAB_SESSION_STALE' });
  assert.equal(renewals, 0);
});
