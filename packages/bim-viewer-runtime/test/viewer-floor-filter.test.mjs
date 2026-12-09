import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerFloorFilter} from '../src/viewer-floor-filter.mjs';

test('a floor owns only its mask and clearing it preserves every independent manual/tool hide',()=>{
 const filter=createViewerFloorFilter(),data={floorOptions:[{id:'f3',name:'F3',matchEvidence:'IFC_BUILDING_AND_STOREY_GUID',sourceFloors:[{modelKey:'A'},{modelKey:'E'}]}],
  getFloorLocalIds:id=>id==='f3'?[11,21]:[31]};
 filter.setFilter({floorId:'f3',data,geometryIds:[11,12,21,22,31]});
 assert.deepEqual(filter.hiddenIds(),[12,22,31]);assert.deepEqual(filter.composeHidden([11,22]),[11,12,22,31]);
 assert.equal(filter.getState().active,true);assert.equal(filter.getState().sourceFloorCount,2);
 filter.clear();assert.deepEqual(filter.hiddenIds(),[]);assert.deepEqual(filter.composeHidden([11,22]),[11,22]);
 assert.equal(filter.getState().active,false);assert(Object.isFrozen(filter.hiddenIds()));
});

test('an invalid floor or foreign runtime identity cannot corrupt the last valid mask',()=>{
 const filter=createViewerFloorFilter(),data={floorOptions:[{id:'known',name:'F3'},{id:'foreign',name:'F4'}],getFloorLocalIds:id=>id==='known'?[101]:[999]};
 filter.setFilter({floorId:'known',data,geometryIds:[101,201]});const previous=filter.getState();
 assert.throws(()=>filter.setFilter({floorId:'missing',data,geometryIds:[101,201]}),/Unknown floor/);
 assert.throws(()=>filter.setFilter({floorId:'foreign',data,geometryIds:[101,201]}),/does not belong/);
 assert.equal(filter.getState(),previous);assert.deepEqual(filter.hiddenIds(),[201]);
 assert.throws(()=>filter.composeHidden([999]),/Unknown independent/);assert.deepEqual(filter.hiddenIds(),[201]);
 filter.setFilter({floorId:'unassigned',data:{getFloorLocalIds:()=>[201]},geometryIds:[101,201]});
 assert.deepEqual(filter.hiddenIds(),[101]);assert.equal(filter.getState().label,'未分配楼层');
});
