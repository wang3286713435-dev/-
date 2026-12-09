// Configuration and ownership tests only. Actual stencil pixels require GPU QA.
import test from 'node:test';
import assert from 'node:assert/strict';
import * as THREE from 'three';
import { createViewerSectionCaps } from '../src/viewer-section-caps.mjs';

function fixture(options={}) {
  const scene=new THREE.Scene(),object=new THREE.Group();scene.add(object);
  const geometry=new THREE.BoxGeometry(2,2,2),material=new THREE.MeshLambertMaterial({color:'#88aabb'}),source=new THREE.Mesh(geometry,material);
  object.add(source);const model={object};let planes=[new THREE.Plane(new THREE.Vector3(1,0,0),0)],renders=0;
  const bounds=new THREE.Box3(new THREE.Vector3(-1,-1,-1),new THREE.Vector3(1,1,1));
  const caps=createViewerSectionCaps({scene,getModel:()=>model,getPlanes:()=>planes,getBounds:()=>bounds,requestRender:()=>renders++,...options});
  return {scene,object,model,source,geometry,material,bounds,caps,setPlanes:value=>{planes=value;},get planes(){return planes;},get renders(){return renders;}};
}
const meshes=f=>{const list=[];f.scene.getObjectByName('viewer-section-caps')?.traverse(node=>{if(node.isMesh)list.push(node);});return list;};
const pass=(f,name)=>meshes(f).filter(mesh=>mesh.userData.sectionCapPass===name);

test('section marks leave transparent gaps and cannot write an opaque depth sheet over interior components',()=>{
  const f=fixture();
  f.setPlanes([new THREE.Plane(new THREE.Vector3(1,0,0),0),new THREE.Plane(new THREE.Vector3(0,1,0),0)]);
  f.caps.update();
  const passes=meshes(f).sort((a,b)=>a.renderOrder-b.renderOrder);
  assert(passes.every(mesh=>mesh.material.transparent),'all stencil and hatch passes must stay in one transparent render queue');
  assert.deepEqual(passes.map(mesh=>mesh.userData.sectionCapPass),['back','front','cap','back','front','cap']);
  for(const cap of pass(f,'cap')){
    assert(cap.material.opacity>0&&cap.material.opacity<=.35,'hatch lines remain translucent even for an unreliable open-shell stencil');
    assert.equal(cap.material.depthWrite,false,'the cut marker must not occlude geometry behind the section');
    assert.equal(cap.material.depthTest,true);
    assert.equal(cap.material.forceSinglePass,true,'a double-sided translucent plane must not blend twice');
    const shader={fragmentShader:'#include <opaque_fragment>'};cap.material.onBeforeCompile(shader);
    assert.match(shader.fragmentShader,/if\s*\([^)]*sectionHatch[^)]*\)\s*discard/,'space between diagonal marks must have zero coverage');
  }
  f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('an out-of-bounds plane cannot turn an unverified open shell winding into a false section sheet',()=>{
  const f=fixture();f.setPlanes([new THREE.Plane(new THREE.Vector3(0,0,1),3)]);
  const state=f.caps.update();
  assert.equal(state.status,'NO_INTERSECTION');assert.equal(state.active,false);assert.equal(state.drawCount,0);
  assert.equal(pass(f,'cap').length,0);
  f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('stencil masks use the same semantic displacement shader as the displayed Shell',()=>{
 const f=fixture();let patches=0;
 f.source.userData.viewerPatchSemanticShader=shader=>{patches++;shader.uniforms.semanticCoefficient={value:.5};shader.vertexShader+='\nsemantic-position';};
 f.caps.update();const material=pass(f,'back')[0].material;
 const shader={uniforms:{},vertexShader:'#include <project_vertex>',fragmentShader:'#include <clipping_planes_fragment>'};
 material.onBeforeCompile(shader);
 assert.equal(patches,1);assert.equal(shader.uniforms.semanticCoefficient.value,.5);assert(shader.vertexShader.includes('semantic-position'));
 f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('stencil back/front wrappers share uploaded Shell buffers and cap pixels require a nonzero stencil mask',()=>{
  const f=fixture();let sourceGeometryDisposed=0,sourceMaterialDisposed=0;
  f.geometry.addEventListener('dispose',()=>sourceGeometryDisposed++);f.material.addEventListener('dispose',()=>sourceMaterialDisposed++);
  for(const attribute of [f.geometry.getAttribute('position'),f.geometry.index])Object.defineProperty(attribute,'array',{get(){throw new Error('business vertex CPU arrays are unavailable');}});
  const state=f.caps.update();assert.equal(state.status,'READY');assert.equal(state.meshCount,1);assert.equal(state.planes,1);assert.equal(state.drawCount,3);
  assert.equal(state.capScope,'LOADED_SHELLS_ONLY');assert.equal(state.pendingGPUVerification,true);
  const [back]=pass(f,'back'),[front]=pass(f,'front'),[cap]=pass(f,'cap');
  for(const mesh of [back,front]){
    assert.notEqual(mesh.geometry,f.geometry);assert.equal(mesh.geometry.index,f.geometry.index);
    assert.equal(mesh.geometry.getAttribute('position'),f.geometry.getAttribute('position'));
    assert.notEqual(mesh.geometry.attributes,f.geometry.attributes);assert.notEqual(mesh.material,f.material);assert.equal(mesh.frustumCulled,false);
    assert.equal(mesh.material.colorWrite,false);assert.equal(mesh.material.depthWrite,false);assert.equal(mesh.material.depthTest,false);
    assert.equal(mesh.material.stencilWrite,true);assert.equal(mesh.material.stencilFunc,THREE.AlwaysStencilFunc);
    assert.equal(mesh.material.stencilRef,0);
  }
  assert.equal(back.material.side,THREE.BackSide);assert.equal(back.material.stencilZPass,THREE.IncrementWrapStencilOp);
  assert.equal(front.material.side,THREE.FrontSide);assert.equal(front.material.stencilZPass,THREE.DecrementWrapStencilOp);
  assert.equal(cap.material.stencilFunc,THREE.NotEqualStencilFunc);assert.equal(cap.material.stencilWrite,true);
  assert.equal(cap.material.stencilRef,0);assert.equal(cap.material.colorWrite,true);assert.notEqual(cap.geometry,f.geometry);
  cap.updateWorldMatrix(true,false);assert.ok(f.planes[0].distanceToPoint(cap.getWorldPosition(new THREE.Vector3()))>0,'cap is pushed toward the kept side');
  let clears=0;const global=f.planes;cap.onAfterRender({clearStencil(){clears++;}});
  assert.equal(clears,1);assert.equal(f.planes,global,'renderer global planes stay owned by the caller');
  f.caps.clear();assert.equal(meshes(f).length,0);assert.equal(sourceGeometryDisposed,0);assert.equal(sourceMaterialDisposed,0);
  assert.equal(f.source.geometry,f.geometry);assert.equal(f.source.material,f.material);
  f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('stencil shaders clip only their current global plane while caps keep every global cut and add hatch shading',()=>{
  const f=fixture();f.setPlanes([new THREE.Plane(new THREE.Vector3(1,0,0),0),new THREE.Plane(new THREE.Vector3(0,1,0),-.25)]);
  const before=f.planes.map(plane=>[...plane.normal.toArray(),plane.constant]);f.caps.update();
  const shader=()=>({uniforms:{},fragmentShader:'#include <clipping_planes_pars_fragment>\nvoid main(){\n#include <clipping_planes_fragment>\nvec3 outgoingLight=vec3(1.0);\n#include <opaque_fragment>\n}'});
  for(const name of ['back','front'])pass(f,name).forEach((mesh,index)=>{
    const compiled=shader();mesh.material.onBeforeCompile(compiled,{});
    assert.match(compiled.fragmentShader,new RegExp(`clippingPlanes\\[${index}\\]`));
    assert.doesNotMatch(compiled.fragmentShader,/#include <clipping_planes_fragment>/,'other cuts must not open the winding-count shell');
    assert.equal(mesh.material.clippingPlanes,null,'caller global planes must not be duplicated as local planes');
  });
  const [first,second]=pass(f,'cap');
  const compiled=shader();first.material.onBeforeCompile(compiled,{});
  assert.match(compiled.fragmentShader,/#include <clipping_planes_fragment>/);assert.match(compiled.fragmentShader,/gl_FragCoord/);
  assert.match(compiled.fragmentShader,/outgoingLight/);assert.equal(first.material.clippingPlanes,null);
  assert.notEqual(pass(f,'back')[0].material.customProgramCacheKey(),pass(f,'back')[1].material.customProgramCacheKey());
  let clears=0;for(const cap of [first,second])cap.onAfterRender({clearStencil:()=>clears++});assert.equal(clears,2);
  assert.deepEqual(f.planes.map(plane=>[...plane.normal.toArray(),plane.constant]),before);
  f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('loaded Wire LOD is reported explicitly and never filled by a bounds-only rectangle',()=>{
  const f=fixture(),wireGeometry=new THREE.BoxGeometry(),wireMaterial=new THREE.ShaderMaterial();
  wireGeometry.setAttribute('itemFirst',new THREE.InstancedBufferAttribute(new Float32Array([0,0,0]),3));
  const wire=new THREE.Mesh(wireGeometry,wireMaterial);f.object.add(wire);
  let state=f.caps.update();assert.equal(state.status,'PARTIAL');assert.equal(state.meshCount,1);assert.equal(state.unsupportedLODCount,1);
  assert.equal(state.drawCount,3);assert.equal(pass(f,'cap').length,1);
  f.source.visible=false;state=f.caps.update();assert.equal(state.status,'UNSUPPORTED_LOD');assert.equal(state.meshCount,0);
  assert.equal(state.drawCount,0);assert.equal(pass(f,'cap').length,0,'no Shell means no mask and no painted cap');
  f.caps.dispose();f.geometry.dispose();f.material.dispose();wireGeometry.dispose();wireMaterial.dispose();
});

test('plane and disjoint visible-range draw budgets fail closed rather than filling a truncated set of shells',()=>{
  const small=fixture({maxDrawMeshes:2});let state=small.caps.update();
  assert.equal(state.status,'BUDGET_EXCEEDED');assert.equal(state.drawCount,0);assert.equal(state.requiredDrawCount,3);assert.equal(meshes(small).length,0);
  small.caps.dispose();small.geometry.dispose();small.material.dispose();
  const limited=fixture({maxPlanes:1});limited.setPlanes([new THREE.Plane(new THREE.Vector3(1,0,0),0),new THREE.Plane(new THREE.Vector3(0,1,0),0)]);
  state=limited.caps.update();assert.equal(state.status,'PLANE_LIMIT');assert.equal(state.drawCount,0);assert.equal(meshes(limited).length,0);
  limited.caps.dispose();limited.geometry.dispose();limited.material.dispose();
  const grouped=fixture({maxDrawMeshes:12}),second=new THREE.MeshLambertMaterial();grouped.source.material=[grouped.material,second];
  grouped.geometry.clearGroups();for(let index=0;index<6;index++)grouped.geometry.addGroup(index*6,3,index%2);
  state=grouped.caps.update();assert.equal(state.status,'BUDGET_EXCEEDED');assert.equal(state.requiredDrawCount,13,'six disjoint visible ranges still require twelve stencil draws and one cap');
  assert.equal(state.drawCount,0);assert.equal(meshes(grouped).length,0);
  grouped.caps.dispose();grouped.geometry.dispose();grouped.material.dispose();second.dispose();
});

test('unchanged updates reuse passes, world matrices stay exact, and rebuild/clear dispose only owned resources',()=>{
  const f=fixture();f.scene.position.set(10,-1,7);f.scene.rotation.z=.2;f.scene.scale.set(.5,1.5,1);
  f.object.rotation.y=.3;f.object.scale.set(2,.5,1);f.source.position.set(3,4,5);f.source.updateWorldMatrix(true,false);
  f.bounds.copy(new THREE.Box3(new THREE.Vector3(-1,-1,-1),new THREE.Vector3(1,1,1)).applyMatrix4(f.source.matrixWorld));
  f.setPlanes([new THREE.Plane(new THREE.Vector3(1,0,0),-f.bounds.getCenter(new THREE.Vector3()).x)]);
  f.caps.update();const firstRoot=f.scene.getObjectByName('viewer-section-caps'),firstPass=pass(f,'back')[0];
  assert.ok(firstPass.matrixWorld.elements.every((value,index)=>Math.abs(value-f.source.matrixWorld.elements[index])<1e-10));
  const owned=new Set(meshes(f).flatMap(mesh=>[...(Array.isArray(mesh.material)?mesh.material:[mesh.material]),...(mesh.userData.sectionCapPass==='cap'?[mesh.geometry]:[])]));
  const disposed=new Map([...owned].map(resource=>[resource,0]));owned.forEach(resource=>resource.addEventListener('dispose',()=>disposed.set(resource,disposed.get(resource)+1)));
  let sourceDisposals=0;f.geometry.addEventListener('dispose',()=>sourceDisposals++);f.material.addEventListener('dispose',()=>sourceDisposals++);
  const renders=f.renders;f.caps.update();assert.ok(f.scene.getObjectByName('viewer-section-caps')===firstRoot,'unchanged metadata must preserve the same pass group');assert.equal(f.renders,renders);
  assert.ok([...disposed.values()].every(value=>value===0));
  f.planes[0].constant+=.2;f.caps.update();assert.ok(f.scene.getObjectByName('viewer-section-caps')!==firstRoot);
  assert.ok([...disposed.values()].every(value=>value===1));assert.equal(firstRoot.parent,null);assert.equal(sourceDisposals,0);
  f.source.position.x+=1;f.caps.update();const moved=pass(f,'back')[0];
  assert.ok(moved.matrixWorld.elements.every((value,index)=>Math.abs(value-f.source.matrixWorld.elements[index])<1e-10));
  f.source.visible=false;f.caps.update();assert.equal(meshes(f).length,0);
  f.source.visible=true;f.caps.update();f.caps.clear();f.caps.clear();f.caps.dispose();f.caps.dispose();
  assert.equal(f.caps.getState().status,'DISPOSED');assert.equal(f.caps.update().active,false);assert.equal(sourceDisposals,0);
  f.geometry.dispose();f.material.dispose();
});

test('a synthetic hollow double shell retains opposite inner winding and is never replaced by a solid bounds polygon',()=>{
  const f=fixture(),outer=new THREE.BoxGeometry(4,4,4),inner=new THREE.BoxGeometry(2,2,2);
  const outerPositions=outer.getAttribute('position').array,innerPositions=inner.getAttribute('position').array;
  const positions=new Float32Array(outerPositions.length+innerPositions.length);positions.set(outerPositions);positions.set(innerPositions,outerPositions.length);
  const indices=[...outer.index.array],offset=outer.getAttribute('position').count;
  for(let index=0;index<inner.index.count;index+=3)indices.push(inner.index.array[index]+offset,inner.index.array[index+2]+offset,inner.index.array[index+1]+offset);
  const hollow=new THREE.BufferGeometry().setAttribute('position',new THREE.Float32BufferAttribute(positions,3));hollow.setIndex(indices);hollow.computeVertexNormals();
  const volume=(first,last)=>{let sum=0;for(let index=first;index<last;index+=3){
    const a=new THREE.Vector3().fromArray(positions,indices[index]*3),b=new THREE.Vector3().fromArray(positions,indices[index+1]*3),c=new THREE.Vector3().fromArray(positions,indices[index+2]*3);
    sum+=a.dot(b.cross(c))/6;
  }return sum;};
  assert.ok(volume(0,36)>0);assert.ok(volume(36,72)<0,'inner shell has cavity winding, not a second solid');
  f.source.geometry=hollow;f.bounds.min.set(-2,-2,-2);f.bounds.max.set(2,2,2);
  const originalPosition=hollow.getAttribute('position'),originalIndex=hollow.index;let sourceDisposals=0;hollow.addEventListener('dispose',()=>sourceDisposals++);
  for(const attribute of [originalPosition,originalIndex])Object.defineProperty(attribute,'array',{get(){throw new Error('do not inspect source mesh vertices');}});
  const state=f.caps.update();assert.equal(state.status,'READY');assert.equal(state.pendingGPUVerification,true);
  assert.equal(pass(f,'back')[0].geometry.index,originalIndex);assert.equal(pass(f,'front')[0].geometry.index,originalIndex);
  assert.equal(pass(f,'back')[0].geometry.getAttribute('position'),originalPosition);
  assert.equal(pass(f,'cap')[0].material.stencilFunc,THREE.NotEqualStencilFunc);
  assert.equal(hollow.index,originalIndex);assert.equal(hollow.getAttribute('position'),originalPosition);
  f.caps.dispose();assert.equal(sourceDisposals,0);
  hollow.dispose();outer.dispose();inner.dispose();f.geometry.dispose();f.material.dispose();
});

test('invalid bounds or planes remove old caps and report an explicit unavailable state',()=>{
  let supplied={min:[-1,-1,-1],max:[1,1,1]};const f=fixture({getBounds:()=>supplied});
  assert.equal(f.caps.update().active,true);
  supplied={min:[0,0],max:[1,1]};assert.equal(f.caps.update().status,'INVALID_BOUNDS');assert.equal(meshes(f).length,0);
  supplied={min:[NaN,0,0],max:[1,1,1]};assert.equal(f.caps.update().status,'INVALID_BOUNDS');
  supplied={min:[-1,-1,-1],max:[1,1,1]};assert.equal(f.caps.update().active,true);
  f.setPlanes([new THREE.Plane(new THREE.Vector3(0,0,0),0)]);assert.equal(f.caps.update().status,'INVALID_PLANES');assert.equal(meshes(f).length,0);
  f.setPlanes([]);assert.equal(f.caps.update().status,'CLEARED');assert.equal(f.caps.getState().drawCount,0);
  f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('SDK-style material arrays and live geometry visibility groups remain authoritative without touching source buffers',()=>{
  const f=fixture();f.source.material=[f.material];f.geometry.groups.forEach(group=>{group.materialIndex=0;});
  const index=f.geometry.index,position=f.geometry.getAttribute('position');
  for(const attribute of [position,index])Object.defineProperty(attribute,'array',{get(){throw new Error('source vertices must stay GPU-owned');}});
  let state=f.caps.update();assert.equal(state.status,'READY');assert.equal(state.drawCount,3);
  const back=pass(f,'back')[0];assert.equal(Array.isArray(back.material),false);assert.notEqual(back.geometry,f.geometry);
  assert.equal(back.geometry.index,index);assert.equal(back.geometry.getAttribute('position'),position);
  f.geometry.clearGroups();state=f.caps.update();assert.equal(state.drawCount,0);assert.equal(pass(f,'cap').length,0,'no visible groups means no fill');
  f.geometry.addGroup(0,36,0);state=f.caps.update();assert.equal(state.drawCount,3);assert.notEqual(pass(f,'back')[0].geometry.groups,f.geometry.groups);
  assert.equal(f.geometry.index,index);assert.equal(f.geometry.getAttribute('position'),position);
  f.caps.dispose();f.geometry.dispose();f.material.dispose();
});

test('adjacent and overlapping visible material groups become one drawRange intersection without source-array reads',()=>{
  const f=fixture({maxDrawMeshes:3}),second=new THREE.MeshLambertMaterial();
  f.source.material=[f.material,second];f.geometry.clearGroups();
  for(let index=0;index<144;index++) {
    const start=index%12*3;f.geometry.addGroup(start,Math.min(6,36-start),index%2);
  }
  f.geometry.setDrawRange(3,30);
  const groups=f.geometry.groups.map(group=>({...group})),attributes={...f.geometry.attributes},sourceIndex=f.geometry.index;
  for(const attribute of [...Object.values(attributes),sourceIndex])Object.defineProperty(attribute,'array',{get(){throw new Error('uploaded source arrays are not available');}});
  const state=f.caps.update();
  assert.equal(state.status,'READY','144 colour/highlight groups cover one continuous visible stencil interval');
  assert.equal(state.drawCount,3);assert.equal(state.meshCount,1);
  for(const mesh of [...pass(f,'back'),...pass(f,'front')]) {
    assert.notEqual(mesh.geometry,f.geometry);assert.notEqual(mesh.geometry.attributes,f.geometry.attributes);
    assert.equal(mesh.geometry.index,sourceIndex);assert.deepEqual(mesh.geometry.attributes,attributes);
    assert.deepEqual(mesh.geometry.drawRange,{start:3,count:30});assert.equal(mesh.geometry.groups.length,0);
    assert.equal(Array.isArray(mesh.material),false,'stencil winding does not need a material per colour group');
    assert(mesh.geometry.boundingBox?.isBox3&&mesh.geometry.boundingSphere?.isSphere,'GPU-only wrappers never ask Three to rebuild bounds from arrays');
  }
  assert.deepEqual(f.geometry.groups,groups);assert.deepEqual(f.geometry.drawRange,{start:3,count:30});
  f.caps.dispose();f.geometry.dispose();f.material.dispose();second.dispose();
});

test('range union preserves invisible and zero-opacity holes across planes and rebuilds live visibility',()=>{
  const f=fixture({maxDrawMeshes:14}),hidden=new THREE.MeshLambertMaterial({visible:false}),zero=new THREE.MeshLambertMaterial({opacity:0}),translucent=new THREE.MeshLambertMaterial({opacity:.2});
  f.source.material=[f.material,hidden,zero,translucent];f.geometry.clearGroups();
  [[0,6,0],[6,6,1],[12,6,0],[18,6,2],[24,6,3],[30,6,0],[0,3,3]].forEach(group=>f.geometry.addGroup(...group));
  f.geometry.setDrawRange(3,30);const groups=f.geometry.groups.map(group=>({...group}));
  for(const attribute of [...Object.values(f.geometry.attributes),f.geometry.index])Object.defineProperty(attribute,'array',{get(){throw new Error('visibility union must not read uploaded indices');}});
  f.setPlanes([new THREE.Plane(new THREE.Vector3(1,0,0),0),new THREE.Plane(new THREE.Vector3(0,1,0),0)]);
  let state=f.caps.update();assert.equal(state.status,'READY');assert.equal(state.drawCount,14);
  const originalRoot=f.scene.getObjectByName('viewer-section-caps'),wrapper=pass(f,'back')[0].geometry;
  assert.deepEqual(wrapper.groups,[{start:3,count:3,materialIndex:0},{start:12,count:6,materialIndex:0},{start:24,count:9,materialIndex:0}]);
  for(const mesh of [...pass(f,'back'),...pass(f,'front')]) {
    assert.equal(mesh.geometry,wrapper);assert.equal(mesh.material.length,1);assert.equal(mesh.material[0].visible,true);
  }
  translucent.opacity=0;state=f.caps.update();assert.equal(state.drawCount,14);
  assert.notEqual(f.scene.getObjectByName('viewer-section-caps'),originalRoot);
  assert.deepEqual(pass(f,'back')[0].geometry.groups,[{start:3,count:3,materialIndex:0},{start:12,count:6,materialIndex:0},{start:30,count:3,materialIndex:0}]);
  hidden.visible=true;state=f.caps.update();assert.equal(state.drawCount,10);
  assert.deepEqual(pass(f,'back')[0].geometry.groups,[{start:3,count:15,materialIndex:0},{start:30,count:3,materialIndex:0}]);
  assert.deepEqual(f.geometry.groups,groups);assert.deepEqual(f.geometry.drawRange,{start:3,count:30});
  f.caps.dispose();f.geometry.dispose();for(const material of f.source.material)material.dispose();
});

test('wrapper cleanup detaches shared GPU buffers before disposal and source disposal immediately invalidates every pass',()=>{
  const f=fixture();f.geometry.computeBoundingBox();f.geometry.computeBoundingSphere();
  const sourceListeners=new Set(),add=f.geometry.addEventListener.bind(f.geometry),remove=f.geometry.removeEventListener.bind(f.geometry);
  f.geometry.addEventListener=(type,listener)=>{if(type==='dispose')sourceListeners.add(listener);return add(type,listener);};
  f.geometry.removeEventListener=(type,listener)=>{if(type==='dispose')sourceListeners.delete(listener);return remove(type,listener);};
  const attributes={...f.geometry.attributes},index=f.geometry.index,sourceBox=f.geometry.boundingBox,sourceSphere=f.geometry.boundingSphere;
  for(const attribute of [...Object.values(attributes),index])delete attribute.array;
  f.setPlanes([new THREE.Plane(new THREE.Vector3(1,0,0),0),new THREE.Plane(new THREE.Vector3(0,1,0),0)]);
  assert.equal(f.caps.update().status,'READY');let wrapper=pass(f,'back')[0].geometry,disposals=0;
  const watch=geometry=>geometry.addEventListener('dispose',()=>{
    disposals++;assert.equal(geometry.index,null);assert.deepEqual(Object.keys(geometry.attributes),[], 'dispose must not delete buffers shared by the source');
    assert.equal(f.geometry.index,index);for(const [name,attribute]of Object.entries(attributes))assert.equal(f.geometry.getAttribute(name),attribute);
  });
  watch(wrapper);assert.notEqual(wrapper.boundingBox,sourceBox);assert.deepEqual(wrapper.boundingBox,sourceBox);
  assert.notEqual(wrapper.boundingSphere,sourceSphere);assert.deepEqual(wrapper.boundingSphere,sourceSphere);
  assert.equal(new Set([...pass(f,'back'),...pass(f,'front')].map(mesh=>mesh.geometry)).size,1);
  f.caps.clear();assert.equal(disposals,1);assert.equal(wrapper.index,null);assert.equal(meshes(f).length,0);
  assert.equal(sourceListeners.size,0,'clear releases the source listener as well as wrapper VAOs');
  assert.equal(f.caps.update().status,'READY');wrapper=pass(f,'back')[0].geometry;watch(wrapper);
  f.geometry.dispose();assert.equal(disposals,2);assert.equal(f.caps.getState().status,'SOURCE_DISPOSED');
  assert.equal(f.caps.getState().active,false);assert.equal(meshes(f).length,0,'disposed source buffers cannot remain referenced by any rendered wrapper');
  assert.equal(sourceListeners.size,0);
  assert.equal(f.caps.update().status,'UNSUPPORTED_GEOMETRY','the same disposed GPU-only geometry is never rewrapped for reupload');
  assert.equal(meshes(f).length,0);f.caps.clear();f.caps.dispose();assert.equal(disposals,2);
  for(const [name,attribute]of Object.entries(attributes))assert.equal(f.geometry.getAttribute(name),attribute);
  assert.equal(f.geometry.index,index);f.material.dispose();
});
