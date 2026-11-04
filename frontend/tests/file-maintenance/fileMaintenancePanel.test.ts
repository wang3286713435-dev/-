import assert from 'node:assert/strict';
import test from 'node:test';
import type { FileMaintenanceStatus } from '../../src/modules/data-steward/api/fileMaintenance';
import { createFileMaintenancePanel } from '../../src/modules/data-steward/utils/fileMaintenancePanel';
const snapshot = (version: number, mode: FileMaintenanceStatus['work']['mode'] = 'OPEN', activeWork = 0): FileMaintenanceStatus =>
  ({ runId: `run-${version}`, buildSha256: 'a'.repeat(64), work: { rowVersion: version, mode, activeWork, activeByKind: {} } });
test('confirmed mutation re-reads state and binds all three fresh identities', async () => {
  const events: unknown[] = []; let version = 1;
  const panel = createFileMaintenancePanel({ authorized: () => true, read: async () => { events.push('get'); return snapshot(version++); },
    confirm: async () => { events.push('confirm'); return true; },
    change: async (action, command) => { events.push({ action, command }); return snapshot(3, 'QUIESCENT'); } });
  await panel.refresh(); await panel.act('drain');
  assert.deepEqual(events, ['get', 'confirm', 'get', { action: 'drain', command: { runId: 'run-2', buildSha256: 'a'.repeat(64), expectedVersion: 2 } }]);
  assert.equal(panel.state.snapshot?.work.mode, 'QUIESCENT');
});
test('cancelled confirmation and lost authorization never submit a mutation', async () => {
  for (const cancel of [true, false]) {
    let allowed = true; let writes = 0; let reads = 0;
    const panel = createFileMaintenancePanel({ authorized: () => allowed, read: async () => { reads++; return snapshot(1); },
      confirm: async () => { if (!cancel) allowed = false; return !cancel; }, change: async () => { writes++; return snapshot(2); } });
    await panel.refresh(); await panel.act('drain'); assert.equal(writes, 0); assert.equal(reads, 1);
  }
});
test('resume requires fresh QUIESCENT with zero active work; recovery cannot be drained', async () => {
  for (const [mode, active] of [['OPEN', 0], ['DRAINING', 0], ['QUIESCENT', 1], ['RECOVERY_REQUIRED', 0]] as const) {
    let writes = 0;
    const panel = createFileMaintenancePanel({ authorized: () => true, read: async () => snapshot(1, mode, active), confirm: async () => true,
      change: async () => { writes++; return snapshot(2); } });
    await panel.refresh(); await panel.act('resume'); assert.equal(writes, 0);
    if (mode === 'RECOVERY_REQUIRED') { await panel.act('drain'); assert.equal(writes, 0); }
  }
  let reads = 0; let writes = 0;
  const panel = createFileMaintenancePanel({ authorized: () => true, read: async () => snapshot(++reads, 'QUIESCENT', reads > 1 ? 1 : 0),
    confirm: async () => true, change: async () => { writes++; return snapshot(4); } });
  await panel.refresh(); await panel.act('resume'); assert.equal(writes, 0); assert.match(panel.state.error, /状态已变化/);
});
test('CAS, 403, 404 and transport errors refresh GET without replaying POST or enabling actions', async () => {
  for (const code of [409, 403, 404, 503]) {
    let reads = 0; let writes = 0;
    const panel = createFileMaintenancePanel({ authorized: () => true, read: async () => snapshot(++reads), confirm: async () => true,
      change: async () => { writes++; throw { response: { status: code } }; } });
    await panel.refresh(); await panel.act('drain');
    assert.equal(writes, 1); assert.equal(reads, 3); assert.equal(panel.can('drain'), false); assert.ok(panel.state.error);
    if (code === 404) assert.match(panel.state.error, /当前版本暂不支持/);
    if (code === 403) assert.match(panel.state.error, /没有.*权限/);
  }
});
test('legacy 404 disables both actions; permission check prevents even initial GET', async () => {
  const panel = createFileMaintenancePanel({ authorized: () => true, read: async () => { throw { status: 404 }; },
    confirm: async () => { throw new Error('unexpected'); }, change: async () => { throw new Error('unexpected'); } });
  await panel.refresh(); assert.equal(panel.state.snapshot, null); assert.match(panel.state.error, /当前版本暂不支持/);
  assert.equal(panel.can('drain'), false); assert.equal(panel.can('resume'), false);
  const employee = createFileMaintenancePanel({ authorized: () => false, read: async () => { throw new Error('unexpected read'); },
    confirm: async () => false, change: async () => { throw new Error('unexpected write'); } });
  await employee.refresh(); assert.equal(employee.state.snapshot, null);
});
test('double click and disposed late read cannot send duplicate or stale mutation', async () => {
  let resolve!: (yes: boolean) => void; let writes = 0;
  const panel = createFileMaintenancePanel({ authorized: () => true, read: async () => snapshot(1),
    confirm: () => new Promise<boolean>(r => { resolve = r; }), change: async () => { writes++; return snapshot(2); } });
  await panel.refresh(); const operation = panel.act('drain'); await panel.act('drain');
  panel.dispose(); resolve(true); await operation; assert.equal(writes, 0); assert.equal(panel.state.snapshot, null);
});
