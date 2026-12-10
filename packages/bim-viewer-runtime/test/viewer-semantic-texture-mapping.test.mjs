// Pure synthetic public-contract tests; no GPU, IFC importer, Worker or business data.
import test from 'node:test';
import assert from 'node:assert/strict';
import * as THREE from 'three';
import { buildSemanticOffsetTexture, createSemanticExplosionAnimation } from '../src/viewer-semantic-explosion-animation.mjs';

const offsets = () => new Map([[42,[3,4,5]],[10,[-6,0,8]],[73,[0,9,-2]]]);
const deferred = () => { let resolve; const promise=new Promise(done=>{resolve=done;});return {promise,resolve}; };
const nextTurn = () => new Promise(resolve=>setImmediate(resolve));
const settledByNextTurn = promise => Promise.race([
  promise.then(value=>({settled:true,value}),error=>({settled:true,error})),
  nextTurn().then(()=>({settled:false})),
]);
function textureCheckpoint() { const texture=new THREE.DataTexture();const id=texture.id;texture.dispose();return id; }
function modelFixture({ids=[900,12,88,5],owners=new Map([[900,42],[12,10],[88,42],[5,73]]),metadataHook}={}) {
  const calls={ids:0,metadata:[],legacy:0};
  const model={
    async getGlobalTransformsIds(){calls.ids++;return ids;},
    async getGlobalTransforms(requested){
      assert.ok(Array.isArray(requested),'global metadata must use a public batch, not an omitted/all-ID request');
      calls.metadata.push(requested.slice());
      if(metadataHook)return metadataHook(requested);
      return new Map(requested.slice().reverse().filter(id=>owners.has(id)).map(id=>[id,{itemId:owners.get(id)}]));
    },
    async getLocalIdsFromItemIds(){calls.legacy++;throw new Error('FORBIDDEN_DEDUPLICATING_ITEM_ID_RPC');},
  };
  return {model,calls};
}

test('GT-vector ordinal owns its texel even with reversed metadata Map and repeated localId owners',async()=>{
  const f=modelFixture();const lookup=await buildSemanticOffsetTexture(f.model,offsets());
  try{
    assert.equal(f.calls.legacy,0);assert.deepEqual(f.calls.metadata,[[900,12,88,5]]);
    assert.deepEqual(lookup.internalLocalIds,[42,10,42,73]);
    assert.deepEqual(lookup.localIds,[42,10,73]);
    assert.deepEqual([...lookup.texelIndexByLocalId],[[42,0],[10,1],[73,3]]);
    assert.deepEqual([...lookup.texture.image.data],[3,4,5,1,-6,0,8,1,3,4,5,1,0,9,-2,1]);
    assert.equal(lookup.texture.image.width,4);assert.equal(lookup.texture.image.height,1);
  }finally{lookup.texture.dispose();}
});

test('public GT metadata stays batched at or below 16384 rows and preserves ordinal alignment across a boundary',async()=>{
  const ids=Array.from({length:16387},(_,index)=>100_000+index*7);
  const owners=new Map(ids.map((id,index)=>[id,index===16386?73:index%2?10:42]));
  const f=modelFixture({ids,owners});const lookup=await buildSemanticOffsetTexture(f.model,offsets());
  try{
    assert.equal(f.calls.legacy,0);assert.deepEqual(f.calls.metadata.flat(),ids);
    assert.ok(f.calls.metadata.every(batch=>batch.length>0&&batch.length<=16384));
    assert.ok(f.calls.metadata.length>1&&f.calls.metadata.length<ids.length/2,'metadata must not issue one RPC per transform');
    assert.deepEqual(lookup.internalLocalIds.slice(-3),[42,10,73]);
    assert.equal(lookup.internalLocalIds.length,ids.length);assert.equal(lookup.texelIndexByLocalId.get(73),16386);
    assert.deepEqual([...lookup.texture.image.data.slice(16384*4,16387*4)],[3,4,5,1,-6,0,8,1,0,9,-2,1]);
  }finally{lookup.texture.dispose();}
});

test('missing metadata and invalid localId owners reject without allocating a Texture',async t=>{
  for(const owner of [undefined,0,-1,1.5,'42',NaN,Infinity,Number.MAX_SAFE_INTEGER+1])await t.test(String(owner),async()=>{
    const owners=new Map([[900,42],[12,10],[88,42],[5,73]]);
    if(owner===undefined)owners.delete(12);else owners.set(12,owner);
    const f=modelFixture({owners}),before=textureCheckpoint();
    await assert.rejects(buildSemanticOffsetTexture(f.model,offsets()));
    assert.equal(f.calls.legacy,0);assert.equal(f.calls.metadata.length,1);
    assert.equal(textureCheckpoint(),before+1,'invalid metadata must not create a hidden texture allocation');
  });
});

test('duplicate GT ids and the one-million-transform budget reject before any metadata RPC',async t=>{
  for(const ids of [[900,12,900],Array.from({length:1_000_001},(_,index)=>index)])await t.test(`count-${ids.length}`,async()=>{
    const f=modelFixture({ids}),before=textureCheckpoint();
    await assert.rejects(buildSemanticOffsetTexture(f.model,offsets()));
    assert.equal(f.calls.metadata.length,0);assert.equal(f.calls.legacy,0);
    assert.equal(textureCheckpoint(),before+1);
  });
});

test('missing or malformed offsets reject before creating a texture even when owner metadata is complete',async t=>{
  for(const offset of [undefined,[1,2],[1,2,NaN],[1,Infinity,3]])await t.test(String(offset),async()=>{
    const world=offsets();if(offset===undefined)world.delete(10);else world.set(10,offset);
    const f=modelFixture(),before=textureCheckpoint();
    await assert.rejects(buildSemanticOffsetTexture(f.model,world));
    assert.equal(f.calls.legacy,0);assert.equal(textureCheckpoint(),before+1);
  });
});

test('abort-before performs no model RPC or Texture allocation',async()=>{
  const abort=new AbortController();abort.abort(new DOMException('synthetic cancellation','AbortError'));
  const f=modelFixture(),before=textureCheckpoint();
  await assert.rejects(buildSemanticOffsetTexture(f.model,offsets(),{signal:abort.signal}),{name:'AbortError'});
  assert.deepEqual(f.calls,{ids:0,metadata:[],legacy:0});assert.equal(textureCheckpoint(),before+1);
});

test('aborting a pending GT-vector RPC rejects immediately and ignores its late result',async()=>{
  const gate=deferred(),entered=deferred(),abort=new AbortController();let metadataCalls=0;
  const f=modelFixture();f.model.getGlobalTransformsIds=()=>{f.calls.ids++;entered.resolve();return gate.promise;};
  f.model.getGlobalTransforms=()=>{metadataCalls++;throw new Error('late metadata must not be read');};
  const before=textureCheckpoint();const pending=buildSemanticOffsetTexture(f.model,offsets(),{signal:abort.signal});
  await entered.promise;abort.abort(new DOMException('synthetic cancellation','AbortError'));
  const outcome=await settledByNextTurn(pending);
  assert.equal(outcome.settled,true,'abort cannot wait for the uncancellable source RPC');assert.equal(outcome.error?.name,'AbortError');
  gate.resolve([900,12,88,5]);await nextTurn();
  assert.equal(metadataCalls,0);assert.equal(f.calls.legacy,0);assert.equal(textureCheckpoint(),before+1);
});

test('aborting a deferred metadata batch stops the next batch and never allocates a late texture',async()=>{
  const ids=Array.from({length:16387},(_,index)=>100_000+index),gate=deferred(),entered=deferred(),abort=new AbortController();
  const f=modelFixture({ids,metadataHook:requested=>{entered.resolve(requested);return gate.promise;}});
  const before=textureCheckpoint();const pending=buildSemanticOffsetTexture(f.model,offsets(),{signal:abort.signal});
  const first=await Promise.race([entered.promise,pending.then(()=>null,()=>null)]);
  assert.ok(first?.length>0,'the implementation must enter a public metadata batch');
  abort.abort(new DOMException('synthetic cancellation','AbortError'));
  const outcome=await settledByNextTurn(pending);
  assert.equal(outcome.settled,true);assert.equal(outcome.error?.name,'AbortError');
  gate.resolve(new Map(first.map(id=>[id,{itemId:42}])));await nextTurn();
  assert.equal(f.calls.metadata.length,1,'late first batch must not start a second RPC');assert.equal(f.calls.legacy,0);
  assert.equal(textureCheckpoint(),before+1,'late metadata must not allocate an orphan Texture');
});

function animationFixture() {
  const f=modelFixture({ids:[5],owners:new Map([[5,42]])});
  const geometry=new THREE.BufferGeometry();geometry.setAttribute('id',new THREE.Uint8BufferAttribute([0,0,0,1],4));
  const original=new THREE.MeshBasicMaterial(),mesh=new THREE.Mesh(geometry,original),object=new THREE.Group();object.add(mesh);
  Object.assign(f.model,{object,tiles:new Map([[1,mesh]]),frozen:false});
  const calls={renders:0,frames:0};
  const params={model:f.model,worldOffsets:new Map([[42,[3,4,5]]]),settle:async()=>{},requestRender:()=>{calls.renders++;},
    requestFrame:()=>{calls.frames++;return calls.frames;},cancelFrame:()=>{},now:()=>0};
  return {...f,mesh,original,geometry,calls,params};
}

test('same-model preparation is single-flight and an aborted late settle cannot unlock or overwrite its successor',async t=>{
  const f=animationFixture(),gate=deferred(),entered=deferred(),abort=new AbortController();
  let firstSettles=0,duplicateSettles=0,successor,third;
  t.after(()=>{gate.resolve();successor?.dispose();third?.dispose();f.geometry.dispose();f.original.dispose();});
  const pending=createSemanticExplosionAnimation({...f.params,signal:abort.signal,settle:()=>{firstSettles++;entered.resolve();return gate.promise;}});
  pending.catch(()=>{});
  await entered.promise;
  await assert.rejects(createSemanticExplosionAnimation({...f.params,settle:async()=>{duplicateSettles++;}}));
  assert.equal(duplicateSettles,0,'single-flight must reject before touching model state or starting its own drain');
  abort.abort(new DOMException('synthetic cancellation','AbortError'));
  const outcome=await settledByNextTurn(pending);
  assert.equal(outcome.settled,true,'prepare cancellation must not await an uncancellable settle');assert.equal(outcome.error?.name,'AbortError');
  assert.equal(f.mesh.material,f.original);assert.equal(f.model.frozen,false);
  successor=await createSemanticExplosionAnimation(f.params);
  const successorMaterial=f.mesh.material;assert.notEqual(successorMaterial,f.original);assert.equal(f.model.frozen,true);
  gate.resolve();await nextTurn();
  assert.equal(firstSettles,1,'late first drain cannot start another drain after abort');
  assert.equal(f.mesh.material,successorMaterial);assert.equal(f.model.frozen,true);
  await assert.rejects(createSemanticExplosionAnimation(f.params),'late aborted cleanup must not remove the successor single-flight lock');
  successor.dispose();assert.equal(f.mesh.material,f.original);assert.equal(f.model.frozen,false);
  third=await createSemanticExplosionAnimation(f.params);third.dispose();
});

test('dispose while onStart awaits settles playback immediately and late onStart cannot mutate the next animation',async t=>{
  const f=animationFixture(),gate=deferred(),entered=deferred();let first,successor;
  t.after(()=>{gate.resolve();first?.dispose();successor?.dispose();f.geometry.dispose();f.original.dispose();});
  first=await createSemanticExplosionAnimation(f.params);
  const playback=first.play({fromProgress:0,targetProgress:.5,onStart:()=>{entered.resolve();return gate.promise;}});
  playback.catch(()=>{});
  await entered.promise;
  assert.equal(first.dispose().status,'DISPOSED');
  const outcome=await settledByNextTurn(playback);
  assert.equal(outcome.settled,true,'dispose must settle playback even if caller onStart has not resolved');assert.equal(outcome.value?.status,'DISPOSED');
  assert.equal(f.mesh.material,f.original);assert.equal(f.model.frozen,false);
  successor=await createSemanticExplosionAnimation(f.params);const successorMaterial=f.mesh.material;
  const rendersBefore=f.calls.renders;gate.resolve();await nextTurn();
  assert.equal(f.mesh.material,successorMaterial);assert.equal(f.model.frozen,true);
  assert.equal(f.calls.frames,0,'disposed late play cannot schedule an animation frame');assert.equal(f.calls.renders,rendersBefore);
  successor.dispose();assert.equal(f.mesh.material,f.original);assert.equal(f.model.frozen,false);
});

test('aborting animation metadata restores state, fences the outstanding RPC, then allows safe reuse after its late result',async t=>{
  const f=animationFixture(),gate=deferred(),entered=deferred(),abort=new AbortController();let successor;
  const getMetadata=f.model.getGlobalTransforms;
  f.model.getGlobalTransforms=requested=>{entered.resolve(requested);return gate.promise;};
  t.after(()=>{gate.resolve(new Map([[5,{itemId:42}]]));successor?.dispose();f.geometry.dispose();f.original.dispose();});
  const pending=createSemanticExplosionAnimation({...f.params,signal:abort.signal});pending.catch(()=>{});
  const first=await Promise.race([entered.promise,pending.then(()=>null,()=>null)]);
  assert.deepEqual(first,[5]);assert.equal(f.model.frozen,true,'fixture must reach frozen metadata preparation');
  abort.abort(new DOMException('synthetic cancellation','AbortError'));
  const outcome=await settledByNextTurn(pending);
  assert.equal(outcome.settled,true);assert.equal(outcome.error?.name,'AbortError');
  assert.equal(f.model.frozen,false);assert.equal(f.mesh.material,f.original);
  f.model.getGlobalTransforms=getMetadata;
  await assert.rejects(createSemanticExplosionAnimation(f.params),'an uncancellable old RPC must fence repeat preparations');
  assert.equal(f.model.frozen,false);assert.equal(f.mesh.material,f.original);
  const beforeLate=textureCheckpoint();gate.resolve(new Map([[5,{itemId:42}]]));await nextTurn();
  assert.equal(textureCheckpoint(),beforeLate+1,'old metadata must not allocate a late texture');
  assert.equal(f.mesh.material,f.original);assert.equal(f.model.frozen,false);
  successor=await createSemanticExplosionAnimation(f.params);const installed=f.mesh.material;await nextTurn();
  assert.equal(f.mesh.material,installed);assert.equal(f.model.frozen,true);
  await assert.rejects(createSemanticExplosionAnimation(f.params));
  successor.dispose();assert.equal(f.mesh.material,f.original);assert.equal(f.model.frozen,false);
});

test('temporary Wire overlay uses each unique owner first GT ordinal so later owners do not shift after a repeated owner',async t=>{
  const f=modelFixture(),object=new THREE.Group(),geometry=new THREE.InstancedBufferGeometry();
  geometry.setAttribute('itemFirst',new THREE.InstancedBufferAttribute(new Float32Array([0,0,0]),3));
  const template=new THREE.ShaderMaterial({
    vertexShader:'void main(){ vec4 rawFirst = vec4(itemFirst, 1.0); vec4 rawLast = vec4(itemLast, 1.0); }',
    fragmentShader:'void main(){ float alpha = mix(lodOpacity, highlightOpacity, vHighlight); }',
    uniforms:{lodColor:{value:new THREE.Color('#888888')},lodOpacity:{value:1},lodSize:{value:new THREE.Vector2(1,1)}},
  });
  const native=new THREE.Mesh(geometry,[template]);object.add(native);
  Object.assign(f.model,{object,tiles:new Map([[1,native]]),frozen:false,
    getItemsGeometry:async(ids,lod)=>{assert.equal(lod,1);return ids.map(localId=>[{localId,positions:new Float32Array([0,0,0,0,0,1]),transform:new THREE.Matrix4()}]);},
  });
  let animation;
  t.after(()=>{animation?.dispose();geometry.dispose();template.dispose();});
  animation=await createSemanticExplosionAnimation({model:f.model,worldOffsets:offsets(),settle:async()=>{},requestRender:()=>{},
    styleFor:()=>({color:'#888888',opacity:1}),isVisible:()=>true,requestFrame:()=>1,cancelFrame:()=>{},now:()=>0});
  const overlay=object.getObjectByName('semantic-explosion-public-wire-overlay');assert.ok(overlay);
  assert.deepEqual([...overlay.geometry.getAttribute('semanticIndex').array],[0,1,3],
    'owner 73 must read texel 3 rather than owner 42 at deduped index 2');
  assert.equal(native.visible,false);animation.dispose();assert.equal(native.visible,true);assert.equal(f.model.frozen,false);
});
