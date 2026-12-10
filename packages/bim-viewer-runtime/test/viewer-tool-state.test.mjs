import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerToolState } from '../src/viewer-tool-state.mjs';
test('tree show restores only its IDs from a bulk hide, preserving other owners and allowing the group to hide again', () => {
  const state=createViewerToolState({revisionKey:'r',geometryIds:[1,2,3,4]});
  state.setManualHidden([1,4]);
  const bulk=state.activate('hide',{key:'similar:spaces',label:'相似房间',localIds:[1,2,3]});
  state.activate('hide',{key:'other',localIds:[2,4]});
  state.revealIds([2]);
  assert.deepEqual(state.hiddenIds(),[1,3,4]);
  assert.deepEqual(state.get(bulk.id).target.localIds,[1,3]);
  state.activate('hide',{key:'similar:spaces',label:'相似房间',localIds:[1,2,3]});
  assert.deepEqual(state.hiddenIds(),[1,2,3,4]);
  state.close(bulk.id);
  assert.deepEqual(state.hiddenIds(),[1,4], 'closing the bulk operation preserves previous manual and unrelated hides');
});
test('closing one hide preserves overlapping manual and other tool visibility', () => {
  const state = createViewerToolState({revisionKey:'r1', geometryIds:[1,2,3]});
  state.setManualHidden([1]);
  const a=state.activate('hide',{key:'a',localIds:[1,2]}), b=state.activate('hide',{key:'b',localIds:[2,3]});
  state.close(a.id); assert.deepEqual(state.hiddenIds(), [1,2,3]);
  state.close(b.id); assert.deepEqual(state.hiddenIds(), [1]);
});
test('group show removes a similar-group owner while preserving independent component hides',()=>{
  const state=createViewerToolState({revisionKey:'r',geometryIds:[1,2,3]});state.setManualHidden([1,2]);
  const independent=state.activate('hide',{key:'single',localIds:[1]});
  const similar=state.activate('hide',{key:'similar',scope:'similar',localIds:[1,2]});
  state.revealIds([1,2],{groupsOnly:true});
  assert.deepEqual(state.hiddenIds(),[1]);
  assert.equal(state.get(similar.id),null);assert.equal(state.get(independent.id),independent);
  assert.deepEqual(state.manualHiddenIds(),[]);
});
test('dimensions and ghost isolate keep independent immutable targets across selection changes', () => {
  const state=createViewerToolState({revisionKey:'r',geometryIds:[1,2]});
  const target={key:'a',localIds:[1]}; const d=state.activate('dimensions',target);
  target.localIds[0]=2;
  const i=state.activate('isolate',{key:'b',localIds:[2]});
  assert.deepEqual(state.get(d.id).target.localIds,[1]);
  state.close(d.id); assert.equal(state.get(i.id),i);
  const i2=state.activate('isolate',{key:'a',localIds:[1]});
  assert.equal(state.get(i.id),null); assert.equal(state.find('isolate'),i2);
  state.dispose(); assert.throws(()=>state.activate('hide',{key:'a',localIds:[1]}),/disposed/);
});
test('invalid visibility updates leave the last valid state and geometry identities intact', () => {
  const state=createViewerToolState({revisionKey:'r',geometryIds:[1,2]});state.setManualHidden([1]);
  assert.throws(()=>state.setManualHidden([999]),/Unknown/);assert.deepEqual(state.hiddenIds(),[1]);
  assert.throws(()=>createViewerToolState({revisionKey:'r',geometryIds:[0,1]}),/geometry/);
});
test('a retried federation member extends geometry without losing existing visibility owners',()=>{
 const state=createViewerToolState({revisionKey:'set-r1',geometryIds:[1,2]});state.setManualHidden([1]);
 const hidden=state.activate('hide',{key:'A-a',localIds:[2]});state.extendGeometry([3,4]);
 state.activate('dimensions',{key:'S-b',localIds:[3]});assert.equal(state.get(hidden.id),hidden);assert.deepEqual(state.hiddenIds(),[1,2]);
 assert.throws(()=>state.extendGeometry([0,5]),/geometry/);assert.throws(()=>state.activate('hide',{key:'bad',localIds:[5]}),/geometry/);
});
