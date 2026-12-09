import assert from 'node:assert/strict';
import test from 'node:test';
import type { NasInitializationRun, NasProjectPreflight } from '../api/nasInitialization';
import { createNasInitializationPanel, type NasInitializationPanelPort } from './nasInitializationPanel';

const candidate = 'nsc_11111111-1111-4111-8111-111111111111';
const other = 'nsc_22222222-2222-4222-8222-222222222222';
const project = 'nsp_33333333-3333-4333-8333-333333333333';
const run: NasInitializationRun = { projectHandle: project, runHandle: 'nsr_44444444-4444-4444-8444-444444444444', generation: 1,
  rowVersion: 4, mode: 'INITIALIZE', status: 'QUEUED', phase: 'DISCOVER', updatedAt: '2026-10-25T00:00:00Z', canCancel: true, canResume: false,
  canPause: false, canRetry: false, projectNavigationPath: null,
  progress: { observed: 0, eligible: 0, objectified: 0, verified: 0, excluded: 0, waiting: 0, problem: 0, observedBytes: 0, verifiedBytes: 0,
    inventoryComplete: false, totalFiles: null, totalBytes: null, transferredBytes: null } };
function proof(handle = candidate, isNew = false): NasProjectPreflight {
  return { candidateHandle: handle, name: handle === candidate ? '项目甲' : '项目乙', disposition: isNew ? 'NEW_PROJECT' : 'EXISTING_PROJECT',
    canInitialize: !isNew, projectHandle: isNew ? null : project, rootRowVersion: isNew ? null : 7, reasonCode: null, candidateRowVersion: 3,
    proofExpiresAt: '2099-10-25T00:00:00Z', canCreateProject: isNew, currentRun: null };
}
function ports(overrides: Partial<NasInitializationPanelPort> = {}): NasInitializationPanelPort {
  return { discover: async () => ({ scanHandle: 'scan', observedAt: '2026-10-25T00:00:00Z', excludedEntries: 2,
    projects: [{ candidateHandle: candidate, name: '项目甲', identityAvailable: true }, { candidateHandle: other, name: '项目乙', identityAvailable: true }] }),
  preflight: async handle => proof(handle), initialize: async () => run, getRun: async () => run,
  cancel: async () => ({ ...run, status: 'CANCELLED', rowVersion: 5, canCancel: false, canResume: true }),
  resume: async () => ({ ...run, rowVersion: 6 }),
  rebind: async () => ({ projectHandle: project, rowVersion: 8, latestGeneration: 2, publishedGeneration: 0, ruleVersion: 'nas-authority-v1' }),
  key: () => 'nas-request-fixed-key', now: () => Date.parse('2026-10-25T00:00:00Z'), ...overrides };
}

test('new project sends its selected folder kind and attributes as one idempotent request', async () => {
  const requests: Array<{ request: unknown; key: string }> = [];
  const panel = createNasInitializationPanel(ports({
    preflight: async () => proof(candidate, true),
    initialize: async (_handle, request, key) => {
      requests.push({ request, key });
      throw new Error('结果尚未确认');
    }
  }));
  const options = { creationKind: 'EMPTY_FOLDER' as const, projectAttributes: {
    projectName: '新项目', projectProgressPercent: null, budgetAmount: 120000,
    currencyCode: 'CNY', contractClientName: '甲方公司',
    plannedStartDate: null, plannedDeliveryDate: null
  } };
  await panel.inspect(candidate);
  await panel.start('INITIALIZE', 42, options);
  await panel.start('INITIALIZE', 42, options);
  assert.equal(requests.length, 2);
  assert.equal(requests[0].key, requests[1].key);
  assert.deepEqual(requests[0].request, {
    expectedCandidateRowVersion: 3, expectedRootRowVersion: 0,
    mode: 'INITIALIZE', createProject: true, projectManagerUserId: 42, ...options
  });
});

test('an empty-folder conflict explains how to continue without creating a project', async () => {
  const panel = createNasInitializationPanel(ports({
    preflight: async () => proof(candidate, true),
    initialize: async () => { throw Object.assign(new Error('初始化冲突'), { code: 'NAS_METADATA_DIRECTORY_NOT_EMPTY' }); }
  }));
  await panel.inspect(candidate);
  await panel.start('INITIALIZE', 42, { creationKind: 'EMPTY_FOLDER' });
  assert.equal(panel.state.run, null);
  assert.match(panel.state.error, /添加已有项目/);
});

test('permission revocation clears the privileged current project and its runnable proof', async () => {
  const panel = createNasInitializationPanel(ports({
    preflight: async () => ({ ...proof(), currentRun: run }),
    getRun: async () => { throw Object.assign(new Error('无权访问此项目'), { status: 403 }); }
  }));
  await panel.inspect(candidate);
  await panel.refreshRun();
  assert.equal(panel.state.run, null);
  assert.equal(panel.state.preflight, null);
  assert.equal(panel.state.selectedHandle, null);
  assert.equal(panel.hasActiveRun(), false);
  assert.equal(panel.state.error, '无权访问此项目');
});

test('a preflight cannot attach another project run or enable its management commands', async () => {
  let mutations = 0;
  const panel = createNasInitializationPanel(ports({
    preflight: async () => ({ ...proof(), currentRun: { ...run,
      projectHandle: 'nsp_55555555-5555-4555-8555-555555555555', canPause: true } }),
    pause: async () => { mutations += 1; return run; }
  }));
  await panel.inspect(candidate);
  await panel.pause();
  assert.equal(panel.state.preflight, null);
  assert.equal(panel.state.run, null);
  assert.equal(mutations, 0);
  assert.match(panel.state.error, /项目/);
});

test('pause uses the exact current version and stays active until the server confirms a safe stop', async () => {
  const calls: number[] = [];
  const panel = createNasInitializationPanel(ports({
    preflight: async () => ({ ...proof(), currentRun: { ...run, canPause: true } }),
    pause: async (_project, _run, request) => {
      calls.push(request.expectedRowVersion);
      return { ...run, rowVersion: 5, status: 'PAUSING', canPause: false };
    }
  }));
  await panel.inspect(candidate);
  await panel.pause();
  assert.deepEqual(calls, [4]);
  assert.equal(panel.state.run?.status, 'PAUSING');
  assert.equal(panel.hasActiveRun(), true);
  await panel.pause();
  assert.equal(calls.length, 1);
});

test('retry only targets the recorded run when the server explicitly allows failed-item retry', async () => {
  const calls: unknown[] = [];
  const panel = createNasInitializationPanel(ports({
    preflight: async () => ({ ...proof(), currentRun: { ...run, status: 'FAILED', canRetry: true } }),
    retryFailed: async (targetProject, targetRun, request) => {
      calls.push([targetProject, targetRun, request.expectedRowVersion]);
      return { ...run, rowVersion: 5, status: 'QUEUED', canRetry: false };
    }
  }));
  await panel.inspect(candidate);
  await panel.retryFailed();
  assert.deepEqual(calls, [[project, run.runHandle, 4]]);
  assert.equal(panel.state.run?.generation, run.generation);
  await panel.retryFailed();
  assert.equal(calls.length, 1);
});

test('late preflight cannot replace the newly selected NAS project', async () => {
  let finish!: (value: NasProjectPreflight) => void;
  const panel = createNasInitializationPanel(ports({ preflight: handle => handle === candidate
    ? new Promise(resolve => { finish = resolve; }) : Promise.resolve(proof(handle)) }));
  await panel.discover();
  const first = panel.inspect(candidate);
  await panel.inspect(other);
  finish(proof());
  await first;
  assert.equal(panel.state.preflight?.candidateHandle, other);
  assert.equal(panel.state.selectedHandle, other);
  assert.equal(panel.state.busy, false);
});

test('new NAS project requires a real employee ID and retains the same idempotency key after an uncertain request', async () => {
  const requests: Array<{ request: unknown; key: string }> = [];
  let uncertain = true;
  const panel = createNasInitializationPanel(ports({ preflight: async () => proof(candidate, true), initialize: async (_handle, request, key) => {
    requests.push({ request, key });
    if (uncertain) { uncertain = false; throw new Error('连接中断，结果尚未确认'); }
    return run;
  } }));
  await panel.inspect(candidate);
  await panel.start('INITIALIZE', null);
  assert.equal(requests.length, 0);
  assert.match(panel.state.error, /负责人/);
  await panel.start('INITIALIZE', 42);
  assert.match(panel.state.error, /连接中断/);
  await panel.start('INITIALIZE', 42);
  assert.equal(requests.length, 2);
  assert.equal(requests[0].key, requests[1].key);
  assert.deepEqual(requests[1].request, { expectedCandidateRowVersion: 3, expectedRootRowVersion: 0, mode: 'INITIALIZE', createProject: true, projectManagerUserId: 42 });
  assert.equal(panel.state.run?.runHandle, run.runHandle);
});

test('expired/blocked proofs and unsupported new-project rebuild do not call initialize', async () => {
  let writes = 0;
  let result = proof();
  const panel = createNasInitializationPanel(ports({ preflight: async () => result, initialize: async () => { writes++; return run; } }));
  result = { ...proof(), proofExpiresAt: '2020-01-01T00:00:00Z' };
  await panel.inspect(candidate); await panel.start('INITIALIZE', null);
  result = { ...proof(), canInitialize: false, disposition: 'BLOCKED' };
  await panel.inspect(candidate); await panel.start('INITIALIZE', null);
  result = proof(candidate, true);
  await panel.inspect(candidate); await panel.start('REBUILD', 42);
  assert.equal(writes, 0);
});

test('run actions use the latest exact row version and server capabilities', async () => {
  let cancelVersion = -1;
  const panel = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), currentRun: run }),
    getRun: async () => ({ ...run, rowVersion: 8 }), cancel: async (_p, _r, request) => {
      cancelVersion = request.expectedRowVersion; return { ...run, rowVersion: 9, status: 'CANCELLED', canCancel: false, canResume: true };
    } }));
  await panel.inspect(candidate); await panel.refreshRun(); await panel.cancel();
  assert.equal(cancelVersion, 8);
  await panel.cancel();
  assert.equal(cancelVersion, 8);
  assert.equal(panel.state.run?.rowVersion, 9);
});

test('disposing invalidates late responses without applying a false successful run', async () => {
  let finish!: (value: NasInitializationRun) => void;
  const panel = createNasInitializationPanel(ports({ initialize: () => new Promise(resolve => { finish = resolve; }) }));
  await panel.inspect(candidate);
  const pending = panel.start('INITIALIZE', null);
  panel.dispose(); finish(run); await pending;
  assert.equal(panel.state.run, null);
  assert.equal(panel.state.busy, false);
});

test('foreign or regressed mutation results cannot replace the current run', async () => {
  const panel = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), currentRun: run }),
    cancel: async () => ({ ...run, projectHandle: 'nsp_55555555-5555-4555-8555-555555555555' }) }));
  await panel.inspect(candidate); await panel.cancel();
  assert.match(panel.state.error, /运行标识/);
  assert.equal(panel.state.run?.projectHandle, project);
  const old = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), currentRun: run }),
    getRun: async () => ({ ...run, rowVersion: 3 }) }));
  await old.inspect(candidate); await old.refreshRun();
  assert.equal(old.state.run?.rowVersion, 4);
  assert.match(old.state.error, /版本/);
  const badStart = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), currentRun: { ...run, status: 'COMPLETED', canCancel: false } }),
    initialize: async () => ({ ...run, rowVersion: -1 }) }));
  await badStart.inspect(candidate); await badStart.start('RECONCILE', null);
  assert.equal(badStart.state.run?.status, 'COMPLETED');
});

test('an unavailable request-key provider fails closed with an actionable error', async () => {
  let writes = 0;
  const panel = createNasInitializationPanel(ports({ key: () => { throw new Error('请求标识生成失败，请刷新页面'); },
    initialize: async () => { writes++; return run; } }));
  await panel.inspect(candidate);
  await panel.start('INITIALIZE', null);
  assert.equal(writes, 0);
  assert.match(panel.state.error, /请求标识生成失败/);
});

test('rapid repeated starts issue only one in-flight command', async () => {
  let finish!: (value: NasInitializationRun) => void;
  let writes = 0;
  const panel = createNasInitializationPanel(ports({ initialize: () => { writes++; return new Promise(resolve => { finish = resolve; }); } }));
  await panel.inspect(candidate);
  const first = panel.start('INITIALIZE', null);
  for (let i = 0; i < 9; i++) await panel.start('INITIALIZE', null);
  assert.equal(writes, 1);
  finish(run); await first;
  assert.equal(panel.state.run?.runHandle, run.runHandle);
});

test('an existing mapped project without an admitted root can initialize with the server-proven zero root version', async () => {
  const requests: unknown[] = [];
  const panel = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), projectHandle: null, rootRowVersion: 0 }),
    initialize: async (_candidate, request) => { requests.push(request); return run; } }));
  await panel.inspect(candidate); await panel.start('INITIALIZE', null);
  assert.equal(panel.state.run?.runHandle, run.runHandle);
  assert.deepEqual(requests, [{ expectedCandidateRowVersion: 3, expectedRootRowVersion: 0, mode: 'INITIALIZE', createProject: false }]);
});

test('a missing root identity cannot authorize a non-initial mode or an incoherent positive root version', async () => {
  let writes = 0;
  let rootRowVersion = 0;
  const panel = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), projectHandle: null, rootRowVersion }),
    initialize: async () => { writes++; return run; } }));
  await panel.inspect(candidate); await panel.start('REBUILD', null);
  rootRowVersion = 7;
  await panel.inspect(candidate); await panel.start('INITIALIZE', null);
  assert.equal(writes, 0);
});

test('reviewed rebind uses only the server-proven target and versions, then requires a fresh successful preflight', async () => {
  const calls: unknown[] = [];
  let rebound = false;
  const panel = createNasInitializationPanel(ports({ preflight: async () => rebound ? { ...proof(), rootRowVersion: 8 }
    : { ...proof(), disposition: 'RENAME_REVIEW', canInitialize: false, reasonCode: 'NAS_ROOT_REBIND_REQUIRED' },
    rebind: async (handle, request) => { calls.push({ handle, request }); rebound = true;
      return { projectHandle: project, rowVersion: 8, latestGeneration: 2, publishedGeneration: 0, ruleVersion: 'nas-authority-v1' }; } }));
  await panel.inspect(candidate); await panel.rebind();
  assert.deepEqual(calls, [{ handle: candidate, request: { projectHandle: project, expectedCandidateRowVersion: 3, expectedRootRowVersion: 7 } }]);
  assert.equal(panel.state.preflight?.disposition, 'EXISTING_PROJECT');
  assert.equal(panel.state.preflight?.rootRowVersion, 8);
});

test('an ordinary proof or mismatched rebind result never becomes a confirmed mapping', async () => {
  let writes = 0;
  const ordinary = createNasInitializationPanel(ports({ rebind: async () => { writes++; throw new Error('must not call'); } }));
  await ordinary.inspect(candidate); await ordinary.rebind();
  assert.equal(writes, 0);
  const wrong = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), disposition: 'RENAME_REVIEW', canInitialize: false }),
    rebind: async () => ({ projectHandle: 'nsp_55555555-5555-4555-8555-555555555555', rowVersion: 8, latestGeneration: 2, publishedGeneration: 0, ruleVersion: 'nas-authority-v1' }) }));
  await wrong.inspect(candidate); await wrong.rebind();
  assert.equal(wrong.state.preflight?.disposition, 'RENAME_REVIEW');
  assert.match(wrong.state.error, /绑定/);
});

test('malformed rebind versions cannot be accepted through JavaScript comparison coercion', async () => {
  for (const version of [NaN, Infinity, 8.5, 7]) {
    let reads = 0;
    const panel = createNasInitializationPanel(ports({ preflight: async () => ++reads === 1
      ? { ...proof(), disposition: 'RENAME_REVIEW', canInitialize: false } : { ...proof(), rootRowVersion: 10 },
    rebind: async () => ({ projectHandle: project, rowVersion: version, latestGeneration: 2, publishedGeneration: 0, ruleVersion: 'nas-authority-v1' }) }));
    await panel.inspect(candidate); await panel.rebind();
    assert.equal(panel.state.preflight?.disposition, 'RENAME_REVIEW');
    assert.match(panel.state.error, /绑定/);
  }
});

test('a known current active run cannot issue another initialization command', async () => {
  for (const status of ['QUEUED', 'RUNNING', 'PAUSED'] as const) {
    let writes = 0;
    const panel = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), currentRun: { ...run, status } }),
      initialize: async () => { writes++; return run; } }));
    await panel.inspect(candidate); await panel.start('REBUILD', null);
    assert.equal(writes, 0);
    assert.equal(panel.hasActiveRun(), true);
    assert.match(panel.state.error, /已有运行/);
  }
});

test('a successful new-project start cannot reuse the original create-project proof after completion', async () => {
  let writes = 0;
  let created = false;
  const complete = { ...run, status: 'COMPLETED' as const, rowVersion: 8, canCancel: false };
  const panel = createNasInitializationPanel(ports({
    preflight: async () => created ? { ...proof(), rootRowVersion: 9, currentRun: complete } : proof(candidate, true),
    initialize: async () => { writes++; created = true; return run; }, getRun: async () => complete
  }));
  await panel.inspect(candidate); await panel.start('INITIALIZE', 42); await panel.refreshRun();
  assert.equal(panel.state.run?.status, 'COMPLETED');
  assert.equal(panel.state.proofRequiresRefresh, true);
  await panel.start('INITIALIZE', 42);
  assert.equal(writes, 1);
  assert.match(panel.state.error, /重新预检/);
  await panel.inspect(candidate);
  assert.equal(panel.state.proofRequiresRefresh, false);
  await panel.start('RECONCILE', null);
  assert.equal(writes, 2);
});

test('an observed terminal transition invalidates the old proof without discarding run facts', async () => {
  const panel = createNasInitializationPanel(ports({ preflight: async () => ({ ...proof(), currentRun: run }),
    getRun: async () => ({ ...run, status: 'FAILED', rowVersion: 5, canCancel: false, canResume: true }) }));
  await panel.inspect(candidate); await panel.refreshRun();
  assert.equal(panel.state.run?.status, 'FAILED');
  assert.equal(panel.state.proofRequiresRefresh, true);
  await panel.resume();
  assert.match(panel.state.error, /重新预检/);
  assert.equal(panel.state.run?.rowVersion, 5);
});

test('an uncertain start keeps its proof and idempotency key available for result recovery', async () => {
  const keys: string[] = [];
  const panel = createNasInitializationPanel(ports({ initialize: async (_handle, _payload, key) => {
    keys.push(key); throw new Error('连接中断');
  } }));
  await panel.inspect(candidate); await panel.start('INITIALIZE', null); await panel.start('INITIALIZE', null);
  assert.equal(panel.state.proofRequiresRefresh, false);
  assert.equal(keys.length, 2);
  assert.equal(keys[0], keys[1]);
});
