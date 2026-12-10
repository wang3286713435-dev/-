import test from 'node:test';
import assert from 'node:assert/strict';
import {resolveViewerRenderBudget} from '../src/viewer-render-budget.mjs';
test('large engineering scenes bound total drawing pixels across desktop and phone without changing source geometry',()=>{
 const desktop=resolveViewerRenderBudget({width:1920,height:1080,devicePixelRatio:2,triangleCount:28000000,geometryCount:50000,mobile:false});
 const phone=resolveViewerRenderBudget({width:390,height:844,devicePixelRatio:3,triangleCount:28000000,geometryCount:50000,mobile:true});
 assert(desktop.pixelRatio<1);assert(desktop.pixelRatio**2*1920*1080<=1500001);
 assert(phone.pixelRatio<=1.25);assert(phone.graphicsQuality<desktop.graphicsQuality,'phone large-scene budget is deliberately lighter after the iOS memory regression');assert(desktop.graphicsQuality<1);
 const detail=resolveViewerRenderBudget({width:800,height:600,devicePixelRatio:2,triangleCount:1000,geometryCount:2,mobile:false});
 assert.equal(detail.graphicsQuality,1);assert.equal(detail.pixelRatio,2);
});

test('large desktop and roaming views budget pixels independently of source geometry and restore detail outside roaming',()=>{
 const input={width:1920,height:1080,devicePixelRatio:2,triangleCount:44000000,geometryCount:55771,mobile:false};
 const desktop=resolveViewerRenderBudget(input),roam=resolveViewerRenderBudget({...input,roaming:true});
 assert(desktop.pixelRatio**2*input.width*input.height<=1000001);assert(roam.pixelRatio**2*input.width*input.height<=750001);
 assert(roam.graphicsQuality<desktop.graphicsQuality);assert.equal(roam.sourceGeometryChanged,false);
 assert.equal(resolveViewerRenderBudget({...input,roaming:false}).graphicsQuality,desktop.graphicsQuality);
});

test('bootstrap stays safe and phone roaming uses coarser native distance LOD without a distance cutoff',()=>{
 const input={width:390,height:844,devicePixelRatio:3,mobile:true};
 const boot=resolveViewerRenderBudget({...input,loading:true}),large=resolveViewerRenderBudget({...input,triangleCount:44000000,roaming:true});
 assert(boot.graphicsQuality<.35,'initial SDK creation must not start at full detail before large-scene metadata arrives');
 assert(boot.pixelRatio**2*input.width*input.height<=600001);assert.equal(large.roamLodFieldOfView,100);
 const desktop=resolveViewerRenderBudget({...input,mobile:false,triangleCount:44000000,roaming:true});assert.equal(desktop.roamLodFieldOfView,85);
 assert(large.graphicsQuality<desktop.graphicsQuality);assert.equal(large.sourceGeometryChanged,false);
});
