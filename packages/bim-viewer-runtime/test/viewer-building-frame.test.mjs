import test from 'node:test';import assert from 'node:assert/strict';
import {validateBuildingFrameSet,buildingFrameTranslation} from '../src/viewer-building-frame.mjs';
const matrix=(x=0,y=0,z=0)=>[1,0,0,x,0,1,0,y,0,0,1,z,0,0,0,1];
const frame=(source='b',xyz=[0,0,0])=>({schemaVersion:'viewer-building-frame/1',evidence:'SOURCE_IFC_BUILDING_PLACEMENT',sourceSha256:source.repeat(64),fragmentSha256:'f'.repeat(64),auditSha256:'d'.repeat(64),referenceSourceSha256:'a'.repeat(64),axisConvention:'IFC_Z_UP_TO_VIEWER_Y_UP',sourceBuilding:{globalId:'0'+'A'.repeat(21),matrixMeters:matrix(...xyz)},referenceBuilding:{globalId:'0'+'A'.repeat(21),matrixMeters:matrix(12,34,5)}});
const member=(source,xyz)=>({sourceSha256:source.repeat(64),geometryUnit:{metersPerUnit:1,fragmentSha256:'f'.repeat(64)},sourceFrame:frame(source,xyz)});
test('building frames derive a bounded translation from source matrices, retaining height and IFC-to-viewer axes',()=>{
 const a=member('a',[12,34,5]),b=member('b',[2,4,5]);validateBuildingFrameSet([a,b]);assert.deepEqual(buildingFrameTranslation(b.sourceFrame,{sourceSha256:b.sourceSha256,fragmentSha256:b.geometryUnit.fragmentSha256}),[10,0,-30]);assert.deepEqual(buildingFrameTranslation(a.sourceFrame),[0,0,0]);
});
test('legacy sources keep the unchanged native frame',()=>{validateBuildingFrameSet([{sourceSha256:'a'.repeat(64)}]);assert.deepEqual(buildingFrameTranslation(),[0,0,0]);});
test('wrong source/fragment, rotated, scaled, missing references or partial frame sets fail closed',()=>{
 const a=member('a',[12,34,5]),b=member('b',[2,4,5]);
 for(const change of [f=>f.sourceSha256='c'.repeat(64),f=>f.fragmentSha256='e'.repeat(64),f=>f.sourceBuilding.matrixMeters[0]=2,f=>f.sourceBuilding.matrixMeters[1]=.3,f=>f.sourceBuilding.matrixMeters[3]=NaN,f=>f.referenceSourceSha256='c'.repeat(64),f=>f.referenceBuilding.matrixMeters[3]=13]){
  const invalid=structuredClone(b);change(invalid.sourceFrame);assert.throws(()=>validateBuildingFrameSet([a,invalid]));
 }
 assert.throws(()=>validateBuildingFrameSet([a,{...b,sourceFrame:undefined}]));
});
