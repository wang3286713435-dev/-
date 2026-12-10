import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerSimilarSelection,getViewerSelectionToolTarget} from '../src/viewer-similar-selection.mjs';
import {createViewerToolState} from '../src/viewer-tool-state.mjs';
import {createGhostIsolationController} from '../src/viewer-ghost-isolation.mjs';

test('similar selection preserves its anchor and gives hide and isolate the complete immutable semantic union',()=>{
 const anchor={stableId:'a',pickedLocalId:2,localIds:[1,2],source:{modelKey:'MEP',modelName:'B1机电'}};
 const group={key:'scope-MEP-slab-B1',label:'楼板',stableIds:['a','b'],localIds:[1,2,3,4],componentCount:2};
 const selection=createViewerSimilarSelection({component:anchor,group});
 assert.equal(selection.stableId,'a');assert.equal(selection.pickedLocalId,2);
 assert.equal(selection.scope,'similar');assert.equal(selection.groupKey,group.key);
 assert.equal(selection.label,'B1机电 · 已选中 2 个构件');
 assert.deepEqual(selection.localIds,[1,2,3,4]);assert.deepEqual(selection.stableIds,['a','b']);
 assert.deepEqual(selection.anchorSelection.localIds,[1,2]);
 const hide=getViewerSelectionToolTarget(selection),isolate=getViewerSelectionToolTarget(selection);
 assert.deepEqual(hide.localIds,[1,2,3,4]);assert.deepEqual(isolate,hide);assert.equal(hide.scope,'similar');
 anchor.localIds.push(99);group.localIds.push(100);group.stableIds.push('c');
 assert.deepEqual(selection.localIds,[1,2,3,4]);assert.deepEqual(selection.anchorSelection.localIds,[1,2]);
 assert.equal(Object.isFrozen(selection),true);assert.equal(Object.isFrozen(selection.localIds),true);
});

test('group hide and isolation both cover every selected part and preserve an unrelated user hide and opacity',async()=>{
 const selection=createViewerSimilarSelection({component:{stableId:'a',pickedLocalId:1,localIds:[1,2]},
  group:{key:'floor-slab-group',stableIds:['a','b'],componentCount:2,localIds:[1,2,3,4]},modelName:'建筑'});
 const target=getViewerSelectionToolTarget(selection),tools=createViewerToolState({revisionKey:'r',geometryIds:[1,2,3,4,9]});
 tools.setManualHidden([9]);const hidden=tools.activate('hide',target);assert.deepEqual(tools.hiddenIds(),[1,2,3,4,9]);
 tools.close(hidden.id);assert.deepEqual(tools.hiddenIds(),[9]);
 const isolated=tools.activate('isolate',target),alpha=new Map();
 const model={setOpacity:async(ids,value)=>{for(const id of ids)alpha.set(id,value);}};
 // A stable SDK model identity is required for every composed opacity batch.
 const stableGhost=createGhostIsolationController({getModel:()=>model,geometryIds:[1,2,3,4,9],sourceOpacityGroups:[{opacity:1,localIds:[1,2,3,4,9]}]});
 assert.equal(await stableGhost.setTarget(isolated.target.localIds,{displayOpacityGroups:[{opacity:1,localIds:[1,2,3,4]},{opacity:.8,localIds:[9]}]}),true);
 for(const id of [1,2,3,4])assert.equal(alpha.get(id),1);assert.equal(alpha.get(9),.06);
 assert.equal(await stableGhost.setTarget(null),true);assert.equal(alpha.get(9),.8);assert.deepEqual(tools.hiddenIds(),[9]);
 stableGhost.dispose();tools.dispose();
});
