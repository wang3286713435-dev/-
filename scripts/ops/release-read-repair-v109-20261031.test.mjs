import assert from 'node:assert/strict';
import test from 'node:test';
import {assertApproval, drained, renderStatic, assertKnownSite, assertRollbackStable} from './release-read-repair-v109-20261031.mjs';

test('explicit approved batch required for release and rollback', () => {
  assert.doesNotThrow(() => assertApproval('APPROVED_READ_REPAIR_RELEASE_20261031'));
  for (const value of [undefined, '', 'APPROVED_DATAHUB_FRONTEND_NAVIGATION_20261030']) assert.throws(() => assertApproval(value));
});
test('old PID, listener and old health must all be gone before bootstrap', () => {
  assert.equal(drained(false, [], false), true);
  assert.equal(drained(true, [], false), false);
  assert.equal(drained(false, [2228], false), false);
  assert.equal(drained(false, [], true), false);
});
test('static replacement changes both roots without changing API proxy', () => {
  const oldRoot = '/opt/zhuoyu-datahub/releases/entry-performance-20261030';
  const source = `root ${oldRoot};\nlocation /api/ { proxy_pass http://127.0.0.1:18080; }\nlocation /assets/ { root ${oldRoot}; }`;
  const result = renderStatic(source);
  assert(!result.includes(oldRoot));
  assert.equal(result.match(/read-repair-57073f5-20261031/g)?.length, 2);
  assert(result.includes('proxy_pass http://127.0.0.1:18080;'));
  assert.throws(() => renderStatic(source + source));
  assert.throws(() => renderStatic('server {}'));
});
test('rollback only accepts its current CORS-era DataHub static or own successor', () => {
  assert.doesNotThrow(() => assertKnownSite('/etc/nginx/sites-available/datahub.zhuoyusmart.top.entry-performance-20261030'));
  assert.doesNotThrow(() => assertKnownSite('/etc/nginx/sites-available/datahub.zhuoyusmart.top.read-repair-57073f5-20261031'));
  assert.throws(() => assertKnownSite('/etc/nginx/sites-available/collab.zhuoyusmart.top'));
});
test('application rollback preserves legitimate later file repairs, but still rejects BIM drift', () => {
  const before = {counts: '4/11/4/4/0', nodes: 'same', repairBindings: 'original'};
  const current = {...before, repairBindings: 'legitimately-repaired'};
  assert.deepEqual(assertRollbackStable(current, before), {
    before: 'original', current: 'legitimately-repaired', domainRollbackPerformed: false,
  });
  assert.throws(() => assertRollbackStable({...current, counts: '5/11/4/4/0'}, before));
});
