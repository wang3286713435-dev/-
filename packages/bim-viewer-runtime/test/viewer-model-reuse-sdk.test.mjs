import test from 'node:test';
import assert from 'node:assert/strict';
import { createRealSdkGeometryFixture } from './fixtures/exploded-picking-fixture.mjs';
import { buildSemanticComponentIndex,resolveSemanticSelection } from '../src/viewer-selection.mjs';
import { createViewerToolState } from '../src/viewer-tool-state.mjs';
import { readModelMaterialOpacitySource } from '../src/viewer-material-style.mjs';
import { buildGhostOpacityPlan } from '../src/viewer-ghost-isolation.mjs';
test('the same tools handle a second independently converted millimetre model using its actual SDK geometry', async()=>{
  const fixture=await createRealSdkGeometryFixture({dimensions:[1000,250,500],millimetres:true});
  try {
    const ids=fixture.model.getItemsIdsWithGeometry();
    const box=new fixture.three.Box3();
    for(const parts of fixture.model.getItemsGeometry(ids))for(const part of parts){
      for(let i=0;i<part.positions.length;i+=3)box.expandByPoint(new fixture.three.Vector3().fromArray(part.positions,i).applyMatrix4(part.transform));
    }
    const size=box.getSize(new fixture.three.Vector3());
    const sides=size.toArray().sort((a,b)=>a-b);
    for(const [i,value]of [.25,.5,1].entries())assert(Math.abs(sides[i]-value)<1e-5,`converted world side ${i}: ${sides[i]}`);
    const index=buildSemanticComponentIndex({schemaVersion:'bim-lw-component-index/1',components:ids.map(localId=>({localId,sourceStableId:'independent-fixture'}))},new Set(ids));
    const target=resolveSemanticSelection(index,ids[0]);
    const state=createViewerToolState({revisionKey:'other-model/fixed-r',geometryIds:ids});
    const dimensions=state.activate('dimensions',{key:target.stableId,localIds:target.localIds});
    const isolate=state.activate('isolate',{key:target.stableId,localIds:target.localIds});
    const source=await readModelMaterialOpacitySource({model:fixture.model,geometryIds:ids});
    const plan=buildGhostOpacityPlan({...source,geometryIds:ids,targetIds:target.localIds});
    assert(plan.groups.every(g=>g.opacity===1));
    state.close(dimensions.id);assert.equal(state.get(isolate.id),isolate);
  } finally {fixture.model.dispose();}
});
