import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
const path=new URL('../src/viewer-interaction-mode.mjs',import.meta.url);
const {createViewerInteractionMode}=existsSync(path)?await import(path):{};

test('switching input modes cancels pending work once and invalidates late results without owning model visibility',()=>{
  assert.equal(typeof createViewerInteractionMode,'function');
  const changes=[],mode=createViewerInteractionMode({revisionKey:'fixed-r1',onChange:state=>changes.push(state.mode)});
  mode.enter('point-measure');const ticket=mode.ticket();let cancelled=0;
  mode.onCancel(()=>cancelled++);mode.enter('roam');
  assert.equal(cancelled,1);assert.equal(mode.isCurrent(ticket),false);
  assert.equal(mode.getState().mode,'roam');mode.enter('roam');assert.equal(cancelled,1);
  mode.bindRevision('fixed-r2');assert.equal(mode.getState().mode,'browse');
  mode.dispose();assert.equal(mode.isCurrent(mode.ticket()),false);
  assert.throws(()=>mode.enter('point-measure'),/disposed/);
  assert.deepEqual(changes,['point-measure','roam','browse','browse']);
});
