import test from 'node:test';
import assert from 'node:assert/strict';
import {Box3,Group,PerspectiveCamera,Vector3} from 'three';
import {createFederatedModel} from '../src/viewer-federation-model.mjs';

function member(key,points){
  const object=new Group();object.position.set(100,0,0);object.scale.set(2,3,4);let calls=0;
  const hits=points.map(({z,distance,snappingClass=2})=>({localId:16,itemId:99,point:new Vector3(100,0,z),distance,representationClass:1,snappingClass,
    snappedEdgeP1:new Vector3(100,0,z),snappedEdgeP2:new Vector3(101,0,z),facePoints:new Float64Array([100,0,z,101,0,z,100,1,z]),faceIndices:new Uint16Array([0,1,2])}));
  const model={modelId:key,object,tiles:new Map(),async getItemsIdsWithGeometry(){return [16];},async raycastWithSnapping(config){calls++;assert.deepEqual(config.snappingClasses,[0,1,2]);return hits;},
    get box(){object.updateWorldMatrix(true,false);return new Box3(new Vector3(-10,-10,-10),new Vector3(10,10,10)).applyMatrix4(object.matrixWorld);}};
  return {key,model,hits,get calls(){return calls;}};
}
const config=()=>{const camera=new PerspectiveCamera();camera.position.set(100,0,0);camera.updateMatrixWorld();return {camera,snappingClasses:[0,1,2]};};

test('federation snapping namespaces colliding IDs and sorts real world hits without transforming source points twice',async()=>{
  const a=member('A',[{z:2,distance:200,snappingClass:1},{z:3,distance:300,snappingClass:0}]),b=member('B',[{z:8,distance:.1}]);
  const facade=await createFederatedModel({members:[a,b]});
  try{
    assert.equal(typeof facade.raycastWithSnapping,'function');
    const hits=await facade.raycastWithSnapping(config());assert.equal(hits.length,3);assert.deepEqual(hits.map(hit=>hit.distance),[2,3,8]);
    assert.deepEqual(hits.map(hit=>hit.sourceModelKey),['A','A','B']);assert.deepEqual(hits.map(hit=>hit.sourceLocalId),[16,16,16]);
    assert.deepEqual(hits.map(hit=>hit.localId),[facade.toRuntimeId('A',16),facade.toRuntimeId('A',16),facade.toRuntimeId('B',16)]);
    assert(hits.every(hit=>hit.fragments===facade));assert.equal(hits[0].point,a.hits[0].point);assert.equal(hits[0].snappedEdgeP2,a.hits[0].snappedEdgeP2);
    assert.equal(hits[0].facePoints,a.hits[0].facePoints);assert.equal(hits[0].representationClass,1);assert.equal(hits[0].snappingClass,1);
    assert.equal(a.hits[0].localId,16);assert.equal(a.hits[0].distance,200);
  }finally{facade.dispose();}
});

test('snapping queries only enabled members and the base view remains bound to original source geometry',async()=>{
  const a=member('A',[{z:2,distance:200}]),b=member('B',[{z:8,distance:.1}]),facade=await createFederatedModel({members:[a,b]});
  try{
    facade.setMemberVisible('A',false);const visible=await facade.raycastWithSnapping(config());
    assert.equal(a.calls,0);assert.equal(b.calls,1);assert(visible.every(hit=>hit.sourceModelKey==='B'));
    facade.setMemberVisible('A',true);
    const delta={...a.model,modelId:'A-delta',parentModelId:'A',object:new Group(),raycastWithSnapping:async()=>[{...a.hits[0],point:new Vector3(100,0,20)}]};
    await facade.replaceRenderModel('A',delta,a.model);
    assert.equal((await facade.raycastWithSnapping(config()))[0].sourceModelKey,'B');
    const base=facade.getBaseView(),original=await base.raycastWithSnapping(config());assert.equal(original[0].sourceModelKey,'A');assert.equal(original[0].distance,2);assert.equal(original[0].fragments,base);
  }finally{facade.dispose();}
});

test('federation visibility, render replacement and dispose invalidate pending snap results',async()=>{
  for(const change of ['visibility','render','dispose']){
    const a=member('A',[{z:2,distance:200}]);let release;
    a.model.raycastWithSnapping=()=>new Promise(resolve=>{release=resolve;});
    const facade=await createFederatedModel({members:[a]});
    try{
      const pending=facade.raycastWithSnapping(config());
      if(change==='visibility')facade.setMemberVisible('A',false);
      if(change==='render')await facade.replaceRenderModel('A',{...a.model,modelId:'A-delta',parentModelId:'A',object:new Group()},a.model);
      if(change==='dispose')facade.dispose();
      release(a.hits);assert.equal(await pending,null,change);
    }finally{facade.dispose();}
  }
});

test('unknown owners and nonfinite world hits cannot fall back to an attractive source distance',async()=>{
  const a=member('A',[{z:2,distance:.01}]);
  a.model.raycastWithSnapping=async()=>[{...a.hits[0],localId:99},{...a.hits[0],point:new Vector3(NaN,0,0)}];
  const facade=await createFederatedModel({members:[a]});
  try{assert.equal(await facade.raycastWithSnapping(config()),null);}finally{facade.dispose();}
});
