import test from 'node:test';
import assert from 'node:assert/strict';
import {Group,Box3,Vector3,Matrix4} from 'three';
import {createRealSdkGeometryFixture} from './fixtures/exploded-picking-fixture.mjs';
import {createFederatedModel} from '../src/viewer-federation-model.mjs';
import {createFederationNativeStage as nativeMembers,waitForFederationNativeDrawState} from './fixtures/federation-native-stage.mjs';

const event=()=>{const values=new Set();return {add:fn=>values.add(fn),remove:fn=>values.delete(fn),trigger:value=>{for(const fn of values)fn(value);},get size(){return values.size;}};};
async function member(key,options={}){
 const fixture=await createRealSdkGeometryFixture(options),raw=fixture.model,object=new Group();object.position.fromArray(options.position??[0,0,0]);
 const localIds=raw.getItemsIdsWithGeometry(),visible=new Map(localIds.map(id=>[id,true]));
 const model={modelId:key,object,onViewUpdated:event(),tiles:new Map(),
  getItemsIdsWithGeometry:()=>raw.getItemsIdsWithGeometry(),getCategories:()=>raw.getCategories(),getItemsOfCategories:patterns=>raw.getItemsOfCategories(patterns),
  getItemsGeometry:(ids,lod)=>raw.getItemsGeometry(ids,lod),getSamples:ids=>raw.getSamples(ids),getMaterials:ids=>raw.getMaterials(ids),getGlobalTransforms:ids=>raw.getGlobalTransforms(ids),
  async getBoxes(ids=localIds){object.updateWorldMatrix(true,false);return ids.map(id=>{const box=new Box3();for(const part of raw.getItemsGeometry([id])[0])for(let i=0;i<part.positions.length;i+=3)box.expandByPoint(new Vector3().fromArray(part.positions,i).applyMatrix4(part.transform).applyMatrix4(object.matrixWorld));return box;});},
  async setVisible(ids=localIds,value){for(const id of ids)visible.set(id,value);},async getVisible(ids){return ids.map(id=>visible.get(id));},async resetVisible(){for(const id of localIds)visible.set(id,true);},
 };
 Object.defineProperty(model,'box',{get(){const box=new Box3();object.updateWorldMatrix(true,false);for(const parts of raw.getItemsGeometry(localIds))for(const part of parts)for(let i=0;i<part.positions.length;i+=3)box.expandByPoint(new Vector3().fromArray(part.positions,i).applyMatrix4(part.transform).applyMatrix4(object.matrixWorld));return box;}});
 model.tiles.onItemSet=event();model.tiles.onItemUpdated=event();model.tiles.onItemDeleted=event();
 return {key,name:key,model,sourceBytes:fixture.bytes,raw,dispose:()=>raw.dispose()};
}

test('independent converted IFC members with the same source local ID stay independently addressable',async()=>{
 const a=await member('A',{dimensions:[2,1,3]}),b=await member('B',{dimensions:[4,1,2],position:[10,0,0]});
 let model;
 try{
  assert.deepEqual(a.raw.getItemsIdsWithGeometry(),[16]);assert.deepEqual(b.raw.getItemsIdsWithGeometry(),[16]);
  model=await createFederatedModel({members:[a,b],modelId:'combined'});
  const first=model.toRuntimeId('A',16),second=model.toRuntimeId('B',16);
  assert.notEqual(first,second);assert.deepEqual(await model.getItemsIdsWithGeometry(),[first,second]);
  assert.deepEqual(model.resolveId(second),{runtimeId:second,modelKey:'B',sourceLocalId:16});
  await model.setVisible([first],false);assert.deepEqual(await a.model.getVisible([16]),[false]);assert.deepEqual(await b.model.getVisible([16]),[true]);
  model.setMemberVisible('B',false);assert.deepEqual(await model.getVisible([first,second]),[false,false]);
  model.setMemberVisible('B',true);assert.deepEqual(await model.getVisible([first,second]),[false,true]);
  assert.equal(a.raw.getItemsIdsWithGeometry()[0],16);assert.equal(b.raw.getItemsIdsWithGeometry()[0],16);
 }finally{model?.dispose();a.dispose();b.dispose();}
});

test('federated geometry retains shared placement and source vertex data without applying world boxes twice',async()=>{
 const a=await member('A'),b=await member('B',{position:[10,20,30]});let model;
 try{
  model=await createFederatedModel({members:[a,b]});const id=model.toRuntimeId('B',16);
  const original=b.raw.getItemsGeometry([16])[0][0],saved=[...original.transform.elements];
  const parts=(await model.getItemsGeometry([id],0))[0];assert.equal(parts[0].localId,id);assert.notEqual(parts[0],original);
  assert.deepEqual([...original.transform.elements],saved,'source mesh data must never be rewritten for federation');
  const expected=(await b.model.getBoxes([16]))[0],observed=(await model.getBoxes([id]))[0];assert(observed.equals(expected));
  const geometryBounds=new Box3();for(const part of parts)for(let offset=0;offset<part.positions.length;offset+=3)geometryBounds.expandByPoint(new Vector3().fromArray(part.positions,offset).applyMatrix4(part.transform).applyMatrix4(model.object.matrixWorld));
  assert(geometryBounds.min.distanceTo(expected.min)<1e-7);assert(geometryBounds.max.distanceTo(expected.max)<1e-7);
  assert((await model.getMergedBox([id])).equals(expected));
 }finally{model?.dispose();a.dispose();b.dispose();}
});

test('raw sample, material and transform namespaces retain correct opacity joins across colliding IFC IDs',async()=>{
 const a=await member('A',{multipleParts:true}),b=await member('B',{multipleParts:true,position:[10,0,0]});let model;
 try{
  model=await createFederatedModel({members:[a,b]});
  const samples=await model.getSamples(),transforms=await model.getGlobalTransforms(),materials=await model.getMaterials();
  assert.equal(samples.size,a.raw.getSamples().size+b.raw.getSamples().size);assert.equal(transforms.size,a.raw.getGlobalTransforms().size+b.raw.getGlobalTransforms().size);
  const byModel=new Map();for(const sample of samples.values()){
   const transform=transforms.get(sample.item),material=materials.get(sample.material);assert(transform);assert(material);
   const identity=model.resolveId(transform.itemId);byModel.set(identity.modelKey,(byModel.get(identity.modelKey)??0)+1);
  }
  assert(byModel.get('A')>0&&byModel.get('B')>0);
  const {readModelMaterialOpacitySource}=await import('../src/viewer-material-style.mjs');
  const opacity=await readModelMaterialOpacitySource({model,geometryIds:await model.getItemsIdsWithGeometry()});
  assert.equal(opacity.itemCount,4);assert(opacity.sourceOpacityGroups.length>0);
 }finally{model?.dispose();a.dispose();b.dispose();}
});


test('one real native member can be painted and dimmed without touching its colliding peer',{timeout:20000},async()=>{
 const stage=await nativeMembers();
 try{
  const {facade,fragments}=stage,{Color}=await import('three'),{readDisplayedMaterialSnapshot}=await import('../src/viewer-display-diagnostics.mjs');
  const a=facade.toRuntimeId('A',16),b=facade.toRuntimeId('B',16);await facade.setColor([a],new Color('#AABBCC'));await facade.setColor([b],new Color('#123456'));await facade.setOpacity([a],.25);
  const read=()=>readDisplayedMaterialSnapshot({model:facade,localIds:[a,b],geometryIds:new Set([a,b])});
  const [workerA]=await stage.a.getHighlight([16]);assert.equal(workerA.opacity,.25,'mutation acknowledgment must retain source opacity before waiting for the actual draw commit');
  const draw=await waitForFederationNativeDrawState({fragments,read,isReady:value=>value.samples.some(s=>s.localId===a&&s.color==='#AABBCC'&&s.opacity===.25)&&value.samples.some(s=>s.localId===b&&s.color==='#123456'&&s.opacity===1)});
  assert(draw.samples.some(s=>s.localId===a&&s.color==='#AABBCC'&&s.opacity===.25),JSON.stringify(draw));assert(draw.samples.some(s=>s.localId===b&&s.color==='#123456'&&s.opacity===1));
  await facade.resetOpacity([a]);
  const reset=await waitForFederationNativeDrawState({fragments,read,isReady:value=>value.samples.some(s=>s.localId===a)&&value.samples.filter(s=>s.localId===a).every(s=>s.opacity===1)});assert(reset.samples.some(s=>s.localId===a));assert(reset.samples.filter(s=>s.localId===a).every(s=>s.opacity===1));
 }finally{await stage.close();}
});

test('a common project plane cuts a translated real member in its own frame and excludes disabled members',{timeout:20000},async()=>{
 const stage=await nativeMembers();
 try{
  const {Plane}=await import('three'),{facade}=stage;facade.object.updateWorldMatrix(true,true);
  const x=stage.b.box.getCenter(new Vector3()).x,plane=new Plane(new Vector3(1,0,0),-x);
  const section=await facade.getSection(plane,await facade.getItemsIdsWithGeometry());assert(section.index>0);
  assert(section.buffer.length>section.index*3,'adapter keeps a spare capacity marker required by bounded section reader');
  for(let i=0;i<section.index*3;i+=3)assert(Math.abs(section.buffer[i]-x)<1e-5);
  facade.setMemberVisible('B',false);const hidden=await facade.getSection(plane,await facade.getItemsIdsWithGeometry());assert.equal(hidden.index,0);
 }finally{await stage.close();}
});

test('nearest real member raycast returns its stable owner and skips an invisible overlapping peer',{timeout:20000},async()=>{
 const stage=await nativeMembers();
 try{
  const {facade,camera,fragments}=stage,{Vector2}=await import('three');
  stage.b.object.position.set(0,0,-6);facade.object.updateWorldMatrix(true,true);
  const target=stage.a.box.getCenter(new Vector3());camera.position.copy(target).add(new Vector3(0,0,20));camera.lookAt(target);camera.updateMatrixWorld(true);
  await fragments.update(true);await fragments.update(true);
  const config={camera,mouse:new Vector2(450,280),dom:{clientWidth:900,clientHeight:560,getBoundingClientRect:()=>({left:0,top:0,width:900,height:560})}};
  const first=await facade.raycast(config);assert(first,'Expected a nearest world hit on the front member');assert.equal(first.sourceModelKey,'A');assert.equal(first.localId,facade.toRuntimeId('A',16));assert.equal(first.sourceLocalId,16);
  facade.setMemberVisible('A',false);const second=await facade.raycast(config);assert(second);assert.equal(second.sourceModelKey,'B');assert.equal(second.localId,facade.toRuntimeId('B',16));
 }finally{await stage.close();}
});

test('render replacement keeps the SDK delta parent and rewires namespaced tile and view events',async()=>{
 const a=await member('A'),b=await member('B');let model;
 try{
  model=await createFederatedModel({members:[a,b]});
  const views=[],tiles=[];model.onViewUpdated.add(value=>views.push(value));model.tiles.onItemSet.add(value=>tiles.push(value));
  const delta={...a.model,modelId:'A-delta',parentModelId:'A',object:new Group(),onViewUpdated:event(),tiles:new Map()};delta.tiles.onItemSet=event();delta.tiles.onItemUpdated=event();delta.tiles.onItemDeleted=event();a.model.object.add(delta.object);
  await model.replaceRenderModel('A',delta,a.model);assert.equal(delta.object.parent,a.model.object,'delta stays under its SDK base');
  a.model.onViewUpdated.trigger('old');assert.equal(views.filter(v=>v.sourceEvent==='old').length,0);
  delta.onViewUpdated.trigger('new');assert(views.some(v=>v.modelKey==='A'&&v.sourceEvent==='new'));
  delta.tiles.set(0,{name:'a'});b.model.tiles.set(0,{name:'b'});delta.tiles.onItemSet.trigger({key:0,value:delta.tiles.get(0)});b.model.tiles.onItemSet.trigger({key:0,value:b.model.tiles.get(0)});
  assert.equal(model.tiles.size,2);assert.notEqual(tiles[0].key,tiles[1].key);assert.equal(model.tiles.get(tiles[0].key).name,'a');assert.equal(model.tiles.get(tiles[1].key).name,'b');
  model.dispose();const count=views.length;delta.onViewUpdated.trigger('disposed');assert.equal(views.length,count);
 }finally{model?.dispose();a.dispose();b.dispose();}
});

test('a failed append is atomic and a later member appends IDs without renumbering prior geometry',async()=>{
 const a=await member('A'),b=await member('B',{position:[10,0,0]});let model;
 try{
  model=await createFederatedModel({members:[a]});const first=model.toRuntimeId('A',16);
  const broken={key:'broken',model:{...b.model,async getItemsIdsWithGeometry(){throw new Error('source read failed');}}};
  await assert.rejects(model.addMember(broken),/source read failed/);assert.equal(model.getMembers().length,1);assert.equal(b.model.object.parent,null);
  await model.addMember(b);assert.equal(model.toRuntimeId('A',16),first);assert.equal(model.toRuntimeId('B',16),first+1);assert.equal(model.getBaseView().box.max.x,model.box.max.x);assert(model.allBounds.max.x>10);
  await assert.rejects(model.addMember(b),/duplicate/);assert.equal((await model.getItemsIdsWithGeometry()).length,2);
 }finally{model?.dispose();a.dispose();b.dispose();}
});

test('a colliding foreign model cannot be rebound as another source member',async()=>{
 const a=await member('A'),b=await member('B');let model;
 try{
  model=await createFederatedModel({members:[a,b]});
  await assert.rejects(model.replaceRenderModel('A',b.model,a.model),/source|owner|foreign/i);
  assert.equal(model.getMemberModel('A'),a.model);assert.equal(model.getMemberModel('B'),b.model);
 }finally{model?.dispose();a.dispose();b.dispose();}
});

test('world-point distance wins over the SDK max-scale approximation for differently scaled members',{timeout:30000},async()=>{
 const stage=await nativeMembers();
 try{
  const {facade,camera,fragments}=stage,{Vector2}=await import('three');
  stage.a.object.scale.set(2,1,1);stage.b.object.position.set(0,0,-6);facade.object.updateWorldMatrix(true,true);
  const target=stage.a.box.getCenter(new Vector3());camera.position.copy(target).add(new Vector3(0,0,20));camera.lookAt(target);camera.updateMatrixWorld(true);await fragments.update(true);await fragments.update(true);
  const config={camera,mouse:new Vector2(450,280),dom:{clientWidth:900,clientHeight:560,getBoundingClientRect:()=>({left:0,top:0,width:900,height:560})}};
  const [rawA,rawB]=await Promise.all([stage.a.raycast(config),stage.b.raycast(config)]);assert(rawA&&rawB);
  assert(rawA.distance>rawB.distance,'real SDK demonstrates its max-scale distance approximation');
  assert(rawA.point.distanceTo(camera.position)<rawB.point.distanceTo(camera.position));
  assert.equal((await facade.raycast(config)).sourceModelKey,'A','federation must choose the actual nearer world hit');
 }finally{await stage.close();}
});
