import test from 'node:test';
import assert from 'node:assert/strict';
import {Group,Mesh,MeshBasicMaterial,BufferGeometry,Uint8BufferAttribute,Matrix4,Color,ShaderMaterial} from 'three';
import {createLiveExplosionLayer} from '../src/viewer-live-explosion-layer.mjs';
const shell=()=>{const geometry=new BufferGeometry();geometry.setAttribute('id',new Uint8BufferAttribute([0,0,0,1],4));return new Mesh(geometry,new MeshBasicMaterial());};
function fixture(){const mesh=shell(),object=new Group();object.add(mesh);let reads=0;const model={object,tiles:new Map([[1,mesh]]),frozen:false,getGlobalTransformsIds:async()=>[11],getGlobalTransforms:async()=>{reads++;return new Map([[11,{itemId:99}]]);}};return{model,mesh,reads:()=>reads};}
test('persistent scalar changes keep original geometry and reuse one source texture across targets',async()=>{
 const f=fixture(),original=f.mesh.material,geometry=f.mesh.geometry;let renders=0;
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]]),settle:async()=>{},requestRender:()=>renders++});
 layer.setProgress(.25);const installed=f.mesh.material;assert.notEqual(installed,original);
 const shader={uniforms:{},vertexShader:'#include <project_vertex>'};installed.onBeforeCompile(shader,{});
 assert.equal(shader.uniforms.semanticCoefficient.value,.25);assert.equal(f.mesh.geometry,geometry);assert.equal(f.model.frozen,false);
 layer.setProgress(.75);assert.equal(f.mesh.material,installed);assert.equal(shader.uniforms.semanticCoefficient.value,.75);assert.equal(f.reads(),1);
 layer.setProgress(0);assert.equal(f.mesh.material,original);assert.equal(f.mesh.frustumCulled,true);
 layer.setProgress(.5);assert.equal(f.mesh.material,installed);layer.dispose();assert.equal(f.mesh.material,original);assert(renders>=4);
 geometry.dispose();original.dispose();
});

test('active Shell exposes the same semantic shader to stencil and restores prior user data',async()=>{
 const f=fixture(),previous=()=>{},oldUniform={source:'host'};
 f.mesh.userData.viewerPatchSemanticShader=previous;f.mesh.userData.viewerLiveExplosion=oldUniform;
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]])});
 layer.setProgress(.5);const cap={uniforms:{},vertexShader:'#include <project_vertex>'};
 f.mesh.userData.viewerPatchSemanticShader(cap);
 assert.equal(cap.uniforms.semanticCoefficient.value,.5);
 assert.equal(cap.uniforms.semanticOffsets.value,f.mesh.userData.viewerLiveExplosion.semanticOffsets.value);
 layer.setProgress(0);assert.equal(f.mesh.userData.viewerPatchSemanticShader,previous);assert.equal(f.mesh.userData.viewerLiveExplosion,oldUniform);
 layer.setProgress(.9);layer.dispose();assert.equal(f.mesh.userData.viewerPatchSemanticShader,previous);assert.equal(f.mesh.userData.viewerLiveExplosion,oldUniform);
 f.mesh.geometry.dispose();f.mesh.material.dispose();
});

test('explicit appearance refresh follows in-place SDK color and alpha updates without rebuilding geometry',async()=>{
 const f=fixture(),original=f.mesh.material;
 original.color.set('#1677FF');const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]])});
 layer.setProgress(.3);const installed=f.mesh.material;original.color.set('#58C91E');original.opacity=.06;original.transparent=true;
 await layer.refresh();assert.equal(f.mesh.material,installed);assert.equal(installed.color.getHexString(),'58c91e');assert.equal(installed.opacity,.06);assert.equal(installed.transparent,true);assert.equal(f.reads(),1);
 layer.dispose();f.mesh.geometry.dispose();original.dispose();
});

test('all-semantic Wire endpoints are read once and style/visibility refresh changes only lightweight attributes',async()=>{
 const wireGeometry=new BufferGeometry();wireGeometry.setAttribute('itemFirst',new Uint8BufferAttribute([0,0,0],3));
 const template=new ShaderMaterial({vertexShader:'void main(){ vec4 rawFirst = vec4(itemFirst, 1.0); vec4 rawLast = vec4(itemLast, 1.0); }',
  fragmentShader:'void main(){ float alpha = mix(lodOpacity, highlightOpacity, vHighlight); }',uniforms:{lodColor:{value:new Color('#1677FF')},lodOpacity:{value:1}}});
 const wire=new Mesh(wireGeometry,template),object=new Group();object.position.set(10,20,30);object.add(wire);
 let reads=0,visible=true,color='#1677FF';const model={object,tiles:new Map([[1,wire]]),getGlobalTransformsIds:async()=>[1],getGlobalTransforms:async()=>new Map([[1,{itemId:99}]]),
  getItemsGeometry:async(ids,lod)=>{reads++;assert.deepEqual(ids,[99]);assert.equal(lod,1);return[[{localId:99,positions:new Float32Array([0,0,0,0,1,0]),transform:new Matrix4()}]];}};
 const layer=await createLiveExplosionLayer({model,worldOffsets:new Map([[99,[4,0,0]]]),styleFor:()=>({color,opacity:.72}),isVisible:()=>visible});
 layer.setProgress(.5);const overlay=object.getObjectByName('viewer-live-explosion-public-wire-overlay');assert(overlay);assert.equal(wire.visible,false);assert.equal(reads,1);
 const endpoints=overlay.geometry.getAttribute('itemFirst'),offsetTexture=overlay.userData.viewerLiveExplosion.semanticOffsets.value;
 visible=false;color='#E000A8';await layer.refresh();assert.equal(reads,1);assert.equal(overlay.geometry.getAttribute('itemFirst'),endpoints);
 assert.equal(overlay.geometry.getAttribute('itemFilter').getX(0),0);assert.equal(overlay.userData.viewerLiveExplosion.semanticOffsets.value,offsetTexture);
 const actual=overlay.geometry.getAttribute('itemHighlightColor').array,expected=new Color(color).toArray();expected.forEach((value,index)=>assert(Math.abs(value-actual[index])<1e-6));
 layer.setProgress(0);assert.equal(overlay.visible,false);assert.equal(wire.visible,true);layer.dispose();assert.equal(object.children.includes(overlay),false);
 template.dispose();wireGeometry.dispose();
});

test('hidden source defers endpoint reads until visible and releases its overlay when hidden again',async()=>{
 const f=fixture(),geometry=new BufferGeometry();
 geometry.setAttribute('itemFirst',new Uint8BufferAttribute([0,0,0],3));
 const template=new ShaderMaterial({uniforms:{lodColor:{value:new Color('#1677FF')},lodOpacity:{value:1}}});
 const wire=new Mesh(geometry,template);
 f.model.object.add(wire);f.model.tiles.set(2,wire);f.model.object.visible=false;
 let reads=0;
 f.model.getItemsGeometry=async(ids,lod)=>{
  reads++;assert.deepEqual(ids,[99]);assert.equal(lod,1);
  return [[{localId:99,positions:new Float32Array([0,0,0,0,1,0]),transform:new Matrix4()}]];
 };
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]]),
  styleFor:()=>({color:'#58C91E',opacity:1}),isVisible:()=>true});
 await layer.warmup(0);layer.setProgress(.5);await layer.refresh();
 const overlay=()=>f.model.object.getObjectByName('viewer-live-explosion-public-wire-overlay');
 assert.equal(reads,0);assert.equal(overlay(),undefined);
 f.model.object.visible=true;await layer.refresh({appearance:false});
 const shown=overlay();assert(shown);assert.equal(reads,1);assert.equal(shown.visible,true);
 assert.equal(shown.geometry.instanceCount,1);assert.equal(shown.geometry.getAttribute('itemFilter').getX(0),2);
 assert.equal(shown.userData.viewerLiveExplosion.semanticCoefficient.value,.5);
 assert.equal(wire.visible,false);
 let disposed=0;shown.geometry.addEventListener('dispose',()=>disposed++);
 shown.material.addEventListener('dispose',()=>disposed++);
 f.model.object.visible=false;await layer.refresh();
 assert.equal(overlay(),undefined);assert.equal(disposed,2);assert.equal(reads,1);
 f.model.object.visible=true;await layer.refresh({appearance:false});
 assert.notEqual(overlay(),shown);assert.equal(reads,2);assert.equal(overlay().geometry.instanceCount,1);
 layer.dispose();f.mesh.geometry.dispose();f.mesh.material.dispose();geometry.dispose();template.dispose();
});

test('SDK tile replacement installs new Shell hooks and releases old clones without reading uploaded arrays',async()=>{
 const f=fixture();let listener;f.model.onViewUpdated={add(fn){listener=fn;},remove(fn){if(listener===fn)listener=null;}};
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]])});layer.setProgress(.6);
 const oldClone=f.mesh.material;let released=0;oldClone.addEventListener('dispose',()=>released++);
 const next=shell(),id=next.geometry.getAttribute('id');Object.defineProperty(id,'array',{get(){throw Error('uploaded CPU array unavailable');}});
 f.model.tiles.set(1,next);f.model.object.add(next);listener();await layer.refresh({appearance:false});
 assert.equal(released,1);assert.equal(f.mesh.material.isMeshBasicMaterial,true);assert.notEqual(next.material.color,undefined);assert(next.userData.viewerPatchSemanticShader);
 assert.equal(layer.stats.shellTiles,1);layer.dispose();assert.equal(listener,null);assert.equal(next.userData.viewerPatchSemanticShader,undefined);
 // The test's deliberately unavailable array is not passed to a renderer.
 next.geometry.dispose();next.material.dispose();f.mesh.geometry.dispose();f.mesh.material.dispose();
});

test('abort during an endpoint read retires the layer and cannot install a late overlay',async()=>{
 const f=fixture(),controller=new AbortController();let release;const geometry=new BufferGeometry();geometry.setAttribute('itemFirst',new Uint8BufferAttribute([0,0,0],3));
 const wire=new Mesh(geometry,new ShaderMaterial({uniforms:{lodColor:{value:new Color('#1677FF')}}}));f.model.object.add(wire);f.model.tiles.set(2,wire);
 f.model.getItemsGeometry=()=>new Promise(resolve=>{release=resolve;});
 const pending=createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]]),signal:controller.signal,styleFor:()=>({color:'#58C91E',opacity:1}),isVisible:()=>true});
 while(!release)await new Promise(resolve=>setImmediate(resolve));controller.abort();await assert.rejects(pending,{name:'AbortError'});
 release([[{localId:99,positions:new Float32Array([0,0,0,0,1,0]),transform:new Matrix4()}]]);await new Promise(resolve=>setImmediate(resolve));
 assert.equal(f.model.object.getObjectByName('viewer-live-explosion-public-wire-overlay'),undefined);assert.equal(f.mesh.frustumCulled,true);
 f.mesh.geometry.dispose();f.mesh.material.dispose();geometry.dispose();wire.material.dispose();
});

test('real converted multipart IFC metadata keeps every part attached to its source semantic texel',async t=>{
 const {createRealSdkGeometryFixture}=await import('./fixtures/exploded-picking-fixture.mjs');
 const source=await createRealSdkGeometryFixture({multipleParts:true});t.after(()=>source.model.dispose());
 const geometry=new BufferGeometry();geometry.setAttribute('itemFirst',new Uint8BufferAttribute([0,0,0],3));
 const template=new ShaderMaterial({uniforms:{lodColor:{value:new Color('#1677FF')},lodOpacity:{value:1}}}),wire=new Mesh(geometry,template),object=new Group();object.add(wire);
 let endpointReads=0;
 const model={object,tiles:new Map([[1,wire]]),getGlobalTransformsIds:()=>source.model.getGlobalTransformsIds(),getGlobalTransforms:ids=>source.model.getGlobalTransforms(ids),
  getItemsGeometry(ids,lod){assert.equal(lod,1,'live layer never asks the source for full Shell vertices');endpointReads++;return source.model.getItemsGeometry(ids,lod);}};
 const layer=await createLiveExplosionLayer({model,worldOffsets:new Map([[16,[6,-2,0]],[27,[-3,0,5]]]),isVisible:()=>true,styleFor:()=>({color:'#58C91E',opacity:.72})});
 layer.setProgress(.5);const overlay=object.getObjectByName('viewer-live-explosion-public-wire-overlay'),index=overlay.geometry.getAttribute('semanticIndex').array;
 assert.equal(layer.stats.semanticCount,2);assert.equal(layer.stats.wireSegments,3);assert.equal(new Set(index).size,2);assert.equal(endpointReads,1);
 const texture=overlay.userData.viewerLiveExplosion.semanticOffsets.value.image.data;
 const offsets=Array.from(new Set(index),ordinal=>[...texture.slice(ordinal*4,ordinal*4+3)]);
 assert(offsets.some(value=>JSON.stringify(value)==='[6,-2,0]'));assert(offsets.some(value=>JSON.stringify(value)==='[-3,0,5]'));
 layer.setProgress(.9);await layer.refresh();assert.equal(endpointReads,1);assert.equal(layer.stats.perFrameEditorCalls,0);assert.equal(layer.stats.copiedShellVertexBytes,0);
 layer.dispose();geometry.dispose();template.dispose();
});

test('zero warmup installs displacement shaders before the animation clock without moving geometry',async()=>{
 const f=fixture(),original=f.mesh.material;
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]])});
 await layer.warmup(0);assert.equal(layer.getProgress(),0);assert.notEqual(f.mesh.material,original);
 const installed=f.mesh.material,shader={uniforms:{},vertexShader:'#include <project_vertex>'};installed.onBeforeCompile(shader,{});
 assert.equal(shader.uniforms.semanticCoefficient.value,0);assert(f.mesh.userData.viewerPatchSemanticShader);
 layer.setProgress(.1);assert.equal(f.mesh.material,installed);assert.equal(shader.uniforms.semanticCoefficient.value,.1);assert.equal(f.reads(),1);
 await layer.warmup(0);layer.setProgress(0);assert.equal(f.mesh.material,original);assert.equal(f.mesh.userData.viewerPatchSemanticShader,undefined);
 layer.dispose();f.mesh.geometry.dispose();original.dispose();
});

test('unchanged SDK acknowledgements do not request new frames at zero or displaced idle',async()=>{
 const f=fixture();let listener,renders=0;f.model.onViewUpdated={add(fn){listener=fn;},remove(){listener=null;}};
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]]),requestRender:()=>renders++});
 const flush=async()=>{for(let i=0;i<24;i++)await Promise.resolve();};
 const base=renders;for(let i=0;i<5;i++)listener();await flush();assert.equal(renders,base,'zero display delegates ordinary source updates to the owner render loop');
 layer.setProgress(.5);const active=renders;for(let i=0;i<5;i++)listener();await flush();assert.equal(renders,active,'a stable displaced tile must not feed the next SDK acknowledgement back into another draw');
 layer.dispose();f.mesh.geometry.dispose();f.mesh.material.dispose();
});

test('zero warmup reconciles SDK LOD replacements before its first patched paint',async()=>{
 const f=fixture();let listener,released=0;f.model.onViewUpdated={add(fn){listener=fn;},remove(){listener=null;}};
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]])});
 layer.setProgress(.5);f.mesh.material.addEventListener('dispose',()=>released++);layer.setProgress(0);
 const next=shell(),original=next.material;f.model.tiles.set(1,next);f.model.object.remove(f.mesh);f.model.object.add(next);listener();
 assert.equal(next.material,original,'ordinary source rendering stays native while zero');
 await layer.warmup(0);assert.notEqual(next.material,original);assert(next.userData.viewerPatchSemanticShader);assert.equal(released,1);
 const shader={uniforms:{},vertexShader:'#include <project_vertex>'};next.material.onBeforeCompile(shader,{});assert.equal(shader.uniforms.semanticCoefficient.value,0);assert.equal(f.reads(),1);
 layer.dispose();assert.equal(next.material,original);next.geometry.dispose();original.dispose();f.mesh.geometry.dispose();f.mesh.material.dispose();
});

test('warmup waits for a new zero-state Wire representation before resolving the paint barrier',async()=>{
 const f=fixture();let listener,release,completed=false;f.model.onViewUpdated={add(fn){listener=fn;},remove(){listener=null;}};
 const layer=await createLiveExplosionLayer({model:f.model,worldOffsets:new Map([[99,[4,0,0]]]),styleFor:()=>({color:'#58C91E',opacity:.72}),isVisible:()=>true});
 const geometry=new BufferGeometry();geometry.setAttribute('itemFirst',new Uint8BufferAttribute([0,0,0],3));
 const template=new ShaderMaterial({uniforms:{lodColor:{value:new Color('#1677FF')}}}),wire=new Mesh(geometry,template);
 f.model.object.add(wire);f.model.tiles.set(2,wire);f.model.getItemsGeometry=()=>new Promise(resolve=>{release=resolve;});listener();
 const warming=layer.warmup(0).then(value=>{completed=true;return value;});
 while(!release)await new Promise(resolve=>setImmediate(resolve));assert.equal(completed,false);
 release([[{localId:99,positions:new Float32Array([0,0,0,0,1,0]),transform:new Matrix4()}]]);await warming;
 const overlay=f.model.object.getObjectByName('viewer-live-explosion-public-wire-overlay');assert(overlay);assert.equal(overlay.visible,true);assert.equal(overlay.userData.viewerLiveExplosion.semanticCoefficient.value,0);assert.equal(wire.visible,false);assert.equal(f.reads(),1);
 layer.setProgress(0);assert.equal(wire.visible,true);layer.dispose();f.mesh.geometry.dispose();f.mesh.material.dispose();geometry.dispose();template.dispose();
});
