import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createBimLwProjectDashboardController,
  type BimLwProjectDashboardPage,
  type BimLwProjectDashboardReadPort
} from './bim-lw-project-dashboard-controller';

test('a late dashboard response cannot replace the newly selected project', async () => {
  const first = deferred<BimLwProjectDashboardPage>();
  const second = deferred<BimLwProjectDashboardPage>();
  const read = (input: { projectId: number }) =>
    input.projectId === 503 ? first.promise : second.promise;
  const controller = createBimLwProjectDashboardController({
    read: read as BimLwProjectDashboardReadPort['read']
  });

  const oldLoad = controller.openProject(503);
  const currentLoad = controller.openProject(505);
  second.resolve(page(505, 'lfh_current'));
  assert.equal(await currentLoad, true);
  first.resolve(page(503, 'lfh_old'));
  assert.equal(await oldLoad, false);

  assert.equal(controller.state.projectId, 505);
  assert.deepEqual(controller.state.items.map((item) => item.fileId), ['lfh_current']);
});

test('loads every page by opaque cursor without duplicating a model row', async () => {
  const first = page(505, 'lfh_first');
  first.nextCursor = 'blw_cursor_2';
  first.hasMore = true;
  const second = page(505, 'lfh_second');
  second.items = [first.items[0]!, second.items[0]!];
  const reads: Array<{ cursor: string | null }> = [];
  const controller = createBimLwProjectDashboardController({
    async read(input) {
      reads.push({ cursor: input.cursor });
      return input.cursor === null ? first : second;
    }
  });

  await controller.openProject(505);
  assert.equal(await controller.loadMore(), true);

  assert.deepEqual(reads, [{ cursor: null }, { cursor: 'blw_cursor_2' }]);
  assert.deepEqual(
    controller.state.items.map((item) => item.fileId),
    ['lfh_first', 'lfh_second']
  );
  assert.equal(controller.state.hasMore, false);
});

test('a failed project read becomes retryable instead of leaving a permanent loader', async () => {
  const controller = createBimLwProjectDashboardController({
    async read() {
      throw new Error('网络暂时不可用');
    }
  });

  await assert.rejects(controller.openProject(505), /网络暂时不可用/);

  assert.equal(controller.state.loading, false);
  assert.equal(controller.state.projectId, 505);
});

test('refresh keeps the last reliable rows visible until the new page arrives', async () => {
  const refreshPage = deferred<BimLwProjectDashboardPage>();
  let call = 0;
  const controller = createBimLwProjectDashboardController({
    async read() {
      call += 1;
      return call === 1 ? page(505, 'lfh_before') : refreshPage.promise;
    }
  });
  await controller.openProject(505);

  const refresh = controller.refresh();
  assert.equal(controller.state.refreshing, true);
  assert.deepEqual(controller.state.items.map((item) => item.fileId), ['lfh_before']);
  refreshPage.resolve(page(505, 'lfh_after'));

  assert.equal(await refresh, true);
  assert.equal(controller.state.refreshing, false);
  assert.deepEqual(controller.state.items.map((item) => item.fileId), ['lfh_after']);
});

test('publishes the project automation policy, queue and worker state', async () => {
  const controller = createBimLwProjectDashboardController({
    async read() {
      const result = page(505, 'lfh_ifc');
      result.automation.projectEnabled = true;
      result.automation.effectiveEnabled = true;
      result.queue.manualHighWaiting = 2;
      result.queue.nextManualQueuedAt = '2099-01-01T00:00:00Z';
      result.workers = [{
        nodeHandle: 'bwn_windows_01',
        displayName: 'Windows BIM 工作站',
        status: 'ACTIVE',
        sourceFormats: ['IFC'],
        lastHeartbeatAt: '2099-01-01T00:00:00Z',
        maxConcurrency: 1,
        activeAttempts: 1,
        currentAttemptHandle: 'bwa_attempt_1'
      }];
      return result;
    }
  });

  await controller.openProject(505);

  assert.equal(controller.state.automation?.effectiveEnabled, true);
  assert.equal(controller.state.queue?.manualHighWaiting, 2);
  assert.equal(controller.state.workers[0]?.status, 'ACTIVE');
});

test('keeps the Mac capability scoped to the current project and clears it on switch or dispose', async () => {
  const mac = { route: 'MAC_OCI', availability: 'AVAILABLE', maxConcurrent: 1 } as const;
  const next = deferred<BimLwProjectDashboardPage>();
  const controller = createBimLwProjectDashboardController({
    async read({ projectId }) {
      return projectId === 505
        ? { ...page(505, 'lfh_mac'), executionCapability: mac }
        : next.promise;
    }
  });

  await controller.openProject(505);
  assert.deepEqual(controller.state.executionCapability, mac);
  const opening = controller.openProject(503);
  assert.equal(controller.state.executionCapability, null);
  next.resolve(page(503, 'lfh_legacy'));
  await opening;
  assert.equal(controller.state.executionCapability, null);
  await controller.openProject(505);
  controller.dispose();
  assert.equal(controller.state.executionCapability, null);
});

test('clears a revoked Mac capability on refresh even if a prior pagination request resolves later', async () => {
  const mac = { route: 'MAC_OCI', availability: 'AVAILABLE', maxConcurrent: 1 } as const;
  const first = { ...page(505, 'lfh_first'), executionCapability: mac, nextCursor: 'cursor_2', hasMore: true };
  const oldPage = deferred<BimLwProjectDashboardPage>();
  let initialRequests = 0;
  const controller = createBimLwProjectDashboardController({
    async read({ cursor }) {
      if (cursor !== null) return oldPage.promise;
      return initialRequests++ === 0 ? first : page(505, 'lfh_refresh');
    }
  });

  await controller.openProject(505);
  const loadingMore = controller.loadMore();
  assert.equal(await controller.refresh(), true);
  assert.equal(controller.state.executionCapability, null);
  oldPage.resolve({ ...page(505, 'lfh_prior_page'), executionCapability: mac });
  assert.equal(await loadingMore, true);
  assert.equal(controller.state.executionCapability, null);
});

function page(projectId: number, fileId: string): BimLwProjectDashboardPage {
  return {
    projectId: String(projectId),
    summary: {
      ifcTotal: 1,
      rvtTotal: 0,
      ready: 0,
      queued: 0,
      running: 0,
      failed: 0,
      notLightweighted: 1,
      sourceNotReady: 0
    },
    items: [{
      fileId,
      fileName: `${fileId}.ifc`,
      sourceFormat: 'IFC',
      sourceSizeBytes: 1024,
      state: 'NOT_LIGHTWEIGHTED',
      allowedActions: ['SUBMIT_LIGHTWEIGHT']
    }],
    automation: {
      safetyEnabled: true,
      globalEnabled: true,
      projectEnabled: false,
      effectiveEnabled: false,
      globalRowVersion: 4,
      projectRowVersion: 2,
      modifiableScopes: ['PROJECT']
    },
    workers: [],
    queue: {
      manualHighWaiting: 0,
      autoNormalWaiting: 0,
      nextManualQueuedAt: null,
      nextAutoQueuedAt: null
    },
    nextCursor: null,
    hasMore: false
  };
}

function deferred<T>(): {
  promise: Promise<T>;
  resolve: (value: T) => void;
} {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((next) => {
    resolve = next;
  });
  return { promise, resolve };
}
