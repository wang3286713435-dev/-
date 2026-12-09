import { Matrix4, ShaderMaterial, Color, Group, Mesh, MeshBasicMaterial, BufferGeometry, Uint8BufferAttribute } from 'three';
import test from 'node:test';
import assert from 'node:assert/strict';
import { buildSemanticOffsetTexture, patchSemanticExplosionShader, buildSemanticWireOverlay, createSemanticExplosionAnimation } from '../src/viewer-semantic-explosion-animation.mjs';

test('offset texels follow public internal-item mapping and reuse one offset for all parts', async () => {
  const model = {
    getGlobalTransformsIds: async () => [41, 91],
    getGlobalTransforms: async ids => { assert.deepEqual(ids, [41, 91]); return new Map([[91, {itemId:100}], [41, {itemId:900}]]); },
  };
  const lookup = await buildSemanticOffsetTexture(model, new Map([[100, [3, 4, 5]], [900, [-2, 0, 1]]]));
  assert.deepEqual(lookup.localIds, [900, 100]);
  assert.deepEqual([...lookup.texture.image.data], [-2, 0, 1, 1, 3, 4, 5, 1]);
  assert.equal(lookup.texture.image.width, 2);
  assert.equal(lookup.texture.image.height, 1);
  lookup.texture.dispose();
});

test('incomplete or nonfinite offsets fail before allocating a rendering resource', async () => {
  const model = { getGlobalTransformsIds: async () => [11], getGlobalTransforms: async () => new Map([[11, {itemId:101}]]) };
  await assert.rejects(buildSemanticOffsetTexture(model, new Map()), /Missing finite world offset/);
  await assert.rejects(buildSemanticOffsetTexture(model, new Map([[101, [NaN, 0, 0]]])), /Missing finite world offset/);
});


test('Shell hook moves every vertex by its semantic texel in tile coordinates without changing normals', () => {
  const shader = { uniforms: {}, vertexShader: '#include <common>\nvoid main(){\n#include <begin_vertex>\n#include <project_vertex>\n}' };
  const uniforms = { semanticOffsets: {}, semanticTextureSize: {}, semanticCoefficient: {}, semanticWorldToLocal: {} };
  patchSemanticExplosionShader(shader, uniforms, 'shell');
  assert.match(shader.vertexShader, /16777216\.0/);
  assert.match(shader.vertexShader, /semanticWorldToLocal \* semanticOffset/);
  assert.match(shader.vertexShader, /transformed \+=/);
  assert.equal(shader.uniforms.semanticCoefficient, uniforms.semanticCoefficient);
  assert.doesNotMatch(shader.vertexShader, /normal \+=/);
  assert.throws(() => patchSemanticExplosionShader({ uniforms: {}, vertexShader: 'unsupported' }, uniforms, 'shell'), /Unsupported Shell shader/);
});


test('public Wire copies keep multipart semantic identity, sample transform, hidden state and alpha', async () => {
  let calls = 0;
  const model = {
    getItemsGeometry: async (ids, lod) => {calls++;assert.deepEqual(ids,[900,100]);assert.equal(lod,1);return [
      [0,10].map(x => ({localId:900, positions:new Float32Array([0,0,0,0,1,0]), transform:new Matrix4().makeTranslation(x,0,0)})),
      [{localId:100, positions:new Float32Array([0,0,0,0,0,2]),transform:new Matrix4()}],
    ];},
    getVisible: async () => [true,false],
    getHighlight: async () => [{color:{r:1,g:0,b:0},opacity:0.35},{}],
  };
  const material = new ShaderMaterial({vertexShader:'void main() { vec4 rawFirst = vec4(itemFirst, 1.0); vec4 rawLast = vec4(itemLast, 1.0); }',
    fragmentShader:'void main(){ float alpha = mix(lodOpacity, highlightOpacity, vHighlight); }',
    uniforms:{lodColor:{value:new Color(0.2,0.3,0.4)},lodOpacity:{value:1}}});
  const result = await buildSemanticWireOverlay(model, [900,100], material);
  assert.equal(calls,1);
  assert.deepEqual([...result.mesh.geometry.getAttribute('semanticIndex').array],[0,0,1]);
  assert.deepEqual([...result.mesh.geometry.getAttribute('itemFirst').array],[0,0,0,10,0,0,0,0,0]);
  assert.deepEqual([...result.mesh.geometry.getAttribute('itemFilter').array],[2,2,0]);
  assert.ok(Math.abs(result.mesh.geometry.getAttribute('semanticAlpha').array[0]-0.35)<1e-7);
  assert.equal(result.stats.wireSegments,3);
  assert.equal(result.stats.wireSemanticCount,2);
  result.mesh.geometry.dispose();result.mesh.material.dispose();material.dispose();
});


test('420ms playback changes one uniform, preserves original hooks and returns rendering authority on cancel', async () => {
  const geometry = new BufferGeometry(); geometry.setAttribute('id',new Uint8BufferAttribute([0,0,0,1],4));
  const original = new MeshBasicMaterial();let originalHook=0;original.onBeforeCompile=()=>originalHook++;
  const mesh = new Mesh(geometry,original), object = new Group();object.add(mesh);
  object.scale.set(2,3,4);object.rotation.z=Math.PI/2;object.updateMatrixWorld(true);
  let drains=0,renders=0,frame;
  const model={object,tiles:new Map([[1,mesh]]),frozen:false,getGlobalTransformsIds:async()=>[3],getGlobalTransforms:async()=>new Map([[3,{itemId:99}]])};
  const animation=await createSemanticExplosionAnimation({model,worldOffsets:new Map([[99,[3,2,0]]]),
    settle:async()=>drains++,requestRender:()=>renders++,requestFrame:callback=>{frame=callback;return 1;},cancelFrame:()=>{},now:()=>0});
  assert.equal(drains,2);assert.equal(model.frozen,true);assert.equal(mesh.frustumCulled,false);assert.notEqual(mesh.material,original);
  const shader={uniforms:{},vertexShader:'#include <project_vertex>'};mesh.material.onBeforeCompile(shader,{});
  assert.equal(originalHook,1);
  const p=animation.play({fromProgress:0,targetProgress:0.5});await Promise.resolve();await Promise.resolve();
  assert.equal(shader.uniforms.semanticCoefficient.value,-0.5);
  const local=new (await import('three')).Vector3(3,2,0).applyMatrix3(shader.uniforms.semanticWorldToLocal.value);
  assert.ok(Math.abs(local.x-1)<1e-7&&Math.abs(local.y+1)<1e-7);
  frame(210);
  assert.ok(shader.uniforms.semanticCoefficient.value>-0.5&&shader.uniforms.semanticCoefficient.value<0);
  const receipt=animation.cancel();assert.equal(receipt.status,'CANCELLED');
  assert.equal((await p).status,'CANCELLED');assert.equal(model.frozen,false);assert.equal(mesh.material,original);
  assert.equal(mesh.frustumCulled,true);assert.ok(renders>=2);
  geometry.dispose();original.dispose();
});

test('Wire adapter copies public ShaderMaterial state without calling a subclass constructor without parameters', async () => {
  class RequiresParameters extends ShaderMaterial { constructor(options) { if (!options) throw new Error('required parameters'); super(options); } }
  const material = new RequiresParameters({uniforms:{lodColor:{value:new Color(0xffffff)}}});
  const model={getItemsGeometry:async()=>[[{localId:1,positions:new Float32Array([0,0,0,1,0,0]),transform:new Matrix4()}]],getVisible:async()=>[true],getHighlight:async()=>[{}]};
  const overlay=await buildSemanticWireOverlay(model,[1],material);
  assert.equal(overlay.mesh.material.isShaderMaterial,true);
  assert.notEqual(overlay.mesh.material.uniforms,material.uniforms);
  overlay.mesh.geometry.dispose();overlay.mesh.material.dispose();material.dispose();
});

test('completed playback ends at the official target and releases resources without reading uploaded Shell arrays', async () => {
  const geometry = new BufferGeometry(), id = new Uint8BufferAttribute([0,0,0,1],4);
  Object.defineProperty(id,'array',{get(){throw new Error('uploaded CPU array unavailable');}});
  geometry.setAttribute('id',id);
  const original=new MeshBasicMaterial(), mesh=new Mesh(geometry,original),object=new Group();object.add(mesh);
  const model={object,tiles:new Map([[1,mesh]]),frozen:true,getGlobalTransformsIds:async()=>[8],getGlobalTransforms:async()=>new Map([[8,{itemId:77}]])};
  let nextFrame,cancelled=0,markScheduled;
  const scheduled=new Promise(resolve=>{markScheduled=resolve;});
  const animation=await createSemanticExplosionAnimation({model,worldOffsets:new Map([[77,[4,0,0]]]),settle:async()=>{},
    requestFrame:cb=>{nextFrame=cb;markScheduled();return 1;},cancelFrame:()=>cancelled++,now:()=>0});
  const playback=animation.play({fromProgress:0.6,targetProgress:0});await scheduled;
  assert.equal(animation.getCoefficient(),0.6);
  nextFrame(420);
  const result=await playback;
  assert.equal(result.status,'COMPLETED');assert.equal(result.actualDurationMs,420);assert.equal(result.frameCount,1);
  assert.equal(result.finalCoefficient,0);assert.equal(result.copiedShellVertexBytes,0);
  assert.equal(mesh.material,original);assert.equal(model.frozen,true);assert.ok(cancelled>0);
  assert.deepEqual(animation.dispose(),result);original.dispose();geometry.dispose();
});

test('pinned real SDK multipart Wire endpoints share the same public internal-item texel', async t => {
  const { createRealSdkGeometryFixture } = await import('./fixtures/exploded-picking-fixture.mjs');
  const { model } = await createRealSdkGeometryFixture({ multipleParts: true });
  t.after(() => model.dispose());
  const lookup = await buildSemanticOffsetTexture(model, new Map([[16,[6,-2,0]],[27,[-3,0,5]]]));
  const template=new ShaderMaterial({uniforms:{lodColor:{value:new Color(0xffffff)}}});
  const overlay=await buildSemanticWireOverlay(model,lookup.localIds,template,{styleFor:()=>({color:'#eeeeee',opacity:1}),isVisible:()=>true});
  const semanticIds=[...overlay.mesh.geometry.getAttribute('semanticIndex').array];
  const first=overlay.mesh.geometry.getAttribute('itemFirst').array;
  const firstIndex=lookup.localIds.indexOf(16);
  const partIndices=semanticIds.flatMap((id,index)=>id===firstIndex?[index]:[]);
  assert.equal(partIndices.length,2);
  assert.ok(Math.abs(first[partIndices[1]*3]-first[partIndices[0]*3]-100)<1e-7);
  assert.deepEqual([...lookup.texture.image.data.slice(firstIndex*4,firstIndex*4+3)],[6,-2,0]);
  assert.equal(overlay.stats.wireSemanticCount,2);assert.equal(overlay.stats.wireSegments,3);
  overlay.mesh.geometry.dispose();overlay.mesh.material.dispose();template.dispose();lookup.texture.dispose();
});

test('aborting from an animation frame leaves no scheduled successor frame', async () => {
  const geometry=new BufferGeometry();geometry.setAttribute('id',new Uint8BufferAttribute([0,0,0,1],4));
  const original=new MeshBasicMaterial(),mesh=new Mesh(geometry,original),object=new Group();object.add(mesh);
  const model={object,tiles:new Map([[1,mesh]]),frozen:false,getGlobalTransformsIds:async()=>[8],getGlobalTransforms:async()=>new Map([[8,{itemId:77}]])};
  const abort=new AbortController(),pending=new Map();let serial=0,scheduled;
  const ready=new Promise(resolve=>{scheduled=resolve;});
  const animation=await createSemanticExplosionAnimation({model,worldOffsets:new Map([[77,[4,0,0]]]),signal:abort.signal,settle:async()=>{},
    requestFrame:callback=>{const id=++serial;pending.set(id,callback);scheduled();return id;},cancelFrame:id=>pending.delete(id),now:()=>0,
    onFrame:()=>abort.abort()});
  const playback=animation.play({fromProgress:0,targetProgress:.5});await ready;
  const [id,callback]=pending.entries().next().value;pending.delete(id);callback(210);
  assert.equal((await playback).status,'CANCELLED');
  assert.equal(pending.size,0,'a cancelled frame must not schedule another rAF after cleanup');
  assert.equal(mesh.material,original);assert.equal(model.frozen,false);
  animation.dispose();geometry.dispose();original.dispose();
});

test('a target whose GT vector changes during metadata reading cannot publish a texture', async () => {
  let reads=0;
  const model={getGlobalTransformsIds:async()=>++reads===1?[900,12]:[12,900],
    getGlobalTransforms:async()=>new Map([[12,{itemId:77}],[900,{itemId:77}]])};
  await assert.rejects(buildSemanticOffsetTexture(model,new Map([[77,[4,0,0]]])),/changed during animation preparation/);
  assert.equal(reads,2,'snapshot validation must run after the public metadata read');
});
