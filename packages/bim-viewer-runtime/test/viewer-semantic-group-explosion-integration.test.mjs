// Pure synthetic public-contract integration. No IFC conversion, Worker, GPU,
// business model, or real-model acceptance claim is involved in these tests.
import test from 'node:test';
import assert from 'node:assert/strict';
import * as THREE from 'three';
import { createNativeExplosionController } from '../src/viewer-native-explosion.mjs';
import { buildSemanticComponentIndex, resolveSemanticSelection } from '../src/viewer-selection.mjs';
import { NativeSelectionController } from '../src/native-selection-controller.mjs';
import { partitionIsolation } from '../src/viewer-visibility.mjs';
import { readNativeComponentBounds } from '../src/viewer-selected-bounds.mjs';
import { buildSemanticOffsetTexture } from '../src/viewer-semantic-explosion-animation.mjs';

const box = (min, max) => new THREE.Box3(new THREE.Vector3(...min), new THREE.Vector3(...max));
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };
const closeVector = (actual, expected, message) => assert.ok(actual.distanceTo(expected) < 1e-10,
  `${message}: ${actual.toArray()} != ${expected.toArray()}`);

function fixture({ editHook, onRenderModel } = {}) {
  const ids = [12, 21, 11], internalIds = [21, 11, 12];
  const parts = new Map([
    [11, [box([-10,-1,-1],[-8,1,1]), box([-7,-1,-1],[-6,1,1])]],
    [12, [box([-2,6,-1],[0,8,1]), box([1,9,-1],[2,10,1])]],
    [21, [box([12,-5,-1],[14,-3,1])]],
  ]);
  const transforms = new Map([
    [902, { itemId: 12, position: [4,-1,2], xDirection:[1,0,0], yDirection:[0,1,0] }],
    [803, { itemId: 21, position: [-2,1,0], xDirection:[1,0,0], yDirection:[0,1,0] }],
    [407, { itemId: 11, position: [1,2,0], xDirection:[1,0,0], yDirection:[0,1,0] }],
  ]);
  const semantic = buildSemanticComponentIndex({ schemaVersion:'bim-lw-component-index/1', components:[
    {sourceStableId:'synthetic-whole-A',localId:11}, {sourceStableId:'synthetic-whole-A',localId:12},
    {sourceStableId:'synthetic-other-B',localId:21},
  ] }, new Set(ids));
  const semanticGroups = new Map([['synthetic-whole-A', Object.freeze([11,12])]]);
  const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(), calls = [], busy = [];
  const core = { models:{list:new Map()}, editor:{} };
  let base, active, deltaNumber = 0;
  const partBoxes = (model, id) => {
    model.object.updateWorldMatrix(true, false);
    const offset = model.offsets.get(id) ?? new THREE.Vector3();
    return parts.get(id).map(part => part.clone().translate(offset).applyMatrix4(model.object.matrixWorld));
  };
  const merged = (model, localIds) => localIds.reduce((result,id) => {
    for (const part of partBoxes(model,id)) result.union(part); return result;
  }, new THREE.Box3());
  const makeModel = (modelId, parentModelId = null, offsets = new Map()) => ({
    modelId, parentModelId, deltaModelId:null, object:new THREE.Group(), camera, offsets,
    visible:new Map(ids.map(id=>[id,true])), colors:new Map(), opacity:new Map([[11,.3],[12,.7],[21,1]]),
    get box() { return merged(this, ids); },
    async getItemsIdsWithGeometry() { return ids.slice(); },
    async getGlobalTransforms(requested) {
      // GPU mapping may read a committed delta. Match the public metadata
      // contract, including its current placement, without deriving new edits here.
      return new Map([...transforms].filter(([id])=>!requested||requested.includes(id)).map(([id,value])=>[id,
        {...structuredClone(value),position:value.position.map((coordinate,axis)=>coordinate+(this.offsets.get(value.itemId)?.getComponent(axis)??0))}]));
    },
    async getGlobalTransformsIds() { return internalIds.map(item=>[...transforms].find(([,value])=>value.itemId===item)[0]); },
    async getLocalIdsFromItemIds(requested) { return [...requested].map(index=>internalIds[index]); },
    async getBoxes(requested) { return requested.map(id=>merged(this,[id])); },
    async getMergedBox(requested) { calls.push({type:'merged',modelId,ids:requested.slice()});return merged(this,requested); },
    async getVisible(requested) { return requested.map(id=>this.visible.get(id)); },
    async resetVisible() { ids.forEach(id=>this.visible.set(id,true)); },
    async setVisible(requested,value) { requested.forEach(id=>this.visible.set(id,value)); },
    async setColor(requested,color) { calls.push({type:'color',modelId,ids:requested.slice()});requested.forEach(id=>this.colors.set(id,color.getHexString())); },
  });
  base = makeModel('synthetic-source'); active = base;
  base.object.rotation.z = .37; base.object.scale.set(2,.75,1.5); base.object.position.set(6,-2,3);
  scene.add(base.object); scene.updateMatrixWorld(true); core.models.list.set(base.modelId,base);
  core.editor.edit = async (id, actions) => {
    calls.push({type:'edit',actions:structuredClone(actions)}); await editHook?.(actions);
    const offsets = new Map(actions.map(action=>[action.data.itemId,
      new THREE.Vector3(...action.data.position).sub(new THREE.Vector3(...transforms.get(action.localId).position))]));
    const delta = makeModel(`synthetic-delta-${++deltaNumber}`,id,offsets);
    base.object.add(delta.object);base.deltaModelId=delta.modelId;core.models.list.set(delta.modelId,delta);
  };
  core.editor.reset = async id => { calls.push({type:'reset'});for(const [key,model] of core.models.list)if(model.parentModelId===id){model.object.removeFromParent();core.models.list.delete(key);} };
  core.disposeModel = async id => { calls.push({type:'dispose'});core.models.list.get(id).object.removeFromParent();core.models.list.delete(id); };
  core.load = async bytes => { calls.push({type:'reload',bytes:[...bytes]});base=makeModel('synthetic-source');core.models.list.set(base.modelId,base);return base; };
  core.update = async () => {};
  const controller = createNativeExplosionController({ fragments:core,getModel:()=>active,
    sourceBytes:new Uint8Array([7,8,9]),modelId:base.modelId,camera,semanticGroups,debounceMs:0,
    onBusy:value=>busy.push(value),onRenderModel:async(next,info)=>{active=next;await onRenderModel?.(next,info);} });
  return {controller,core,calls,busy,scene,semantic,semanticGroups,ids,parts,partBoxes,merged,getActive:()=>active};
}

test('one synthetic stable component spanning two localIds and four parts receives one rigid world offset', async t => {
  const f=fixture();t.after(()=>f.controller.dispose());
  const source=f.getActive();
  const initialParts=new Map([11,12].map(id=>[id,f.partBoxes(source,id)]));
  const groupBox=f.merged(source,[11,12]);
  const expected=groupBox.getCenter(new THREE.Vector3()).sub(source.box.getCenter(new THREE.Vector3())).normalize()
    .multiplyScalar(source.box.getSize(new THREE.Vector3()).length()*.14);
  await f.controller.request(.5,{immediate:true});
  const offsets=await f.controller.getWorldOffsets();
  closeVector(new THREE.Vector3(...offsets.get(11)),new THREE.Vector3(...offsets.get(12)),
    'different localIds belonging to the same stableId must not separate');
  closeVector(new THREE.Vector3(...offsets.get(11)),expected,'group direction must use the union world box');
  for(const id of [11,12]) f.partBoxes(f.getActive(),id).forEach((part,index)=>{
    closeVector(part.getCenter(new THREE.Vector3()).sub(initialParts.get(id)[index].getCenter(new THREE.Vector3())),
      expected.clone().multiplyScalar(.5),`part ${id}/${index} follows the complete group`);
    closeVector(part.getSize(new THREE.Vector3()),initialParts.get(id)[index].getSize(new THREE.Vector3()),'rigid part dimensions');
  });
});

test('0/50/100/0 preserves stable mapping, rigid four-part spacing, and consumable per-item shader texels', async t => {
  const f=fixture();t.after(()=>f.controller.dispose());
  const source=f.getActive(), originalGroup=f.merged(source,[11,12]);
  const originalParts=new Map([11,12].map(id=>[id,f.partBoxes(source,id)]));
  const originalOffsets=await f.controller.getWorldOffsets();
  const expected=new THREE.Vector3(...originalOffsets.get(11));
  closeVector(expected,new THREE.Vector3(...originalOffsets.get(12)),'stable group shares original 0-to-1 direction');
  const fallback=f.merged(source,[21]).getCenter(new THREE.Vector3()).sub(source.box.getCenter(new THREE.Vector3())).normalize()
    .multiplyScalar(source.box.getSize(new THREE.Vector3()).length()*.14);
  closeVector(new THREE.Vector3(...originalOffsets.get(21)),fallback,'unmapped geometry retains its own world-box direction');
  assert.ok(expected.distanceTo(fallback)>1,'the ungrouped item must not be merged into group A');
  for(const progress of [0,.5,1,0]) {
    const result=await f.controller.request(progress,{immediate:true});assert.equal(result.status,'APPLIED');
    const model=f.getActive(), offsets=await f.controller.getWorldOffsets();
    assert.equal(f.controller.getProgress(),progress);
    assert.deepEqual(new Set(await model.getItemsIdsWithGeometry()),new Set([11,12,21]));
    for(const picked of [11,12]) {
      const resolved=resolveSemanticSelection(f.semantic,picked);
      assert.equal(resolved.stableId,'synthetic-whole-A');assert.equal(resolved.mode,'SEMANTIC_GROUP');
      assert.deepEqual(resolved.localIds,[11,12]);assert.equal(resolved.pickedLocalId,picked);
      closeVector(new THREE.Vector3(...offsets.get(picked)),expected,'offsets must remain unscaled by current progress');
      f.partBoxes(model,picked).forEach((part,index)=>{
        closeVector(part.getCenter(new THREE.Vector3()).sub(originalParts.get(picked)[index].getCenter(new THREE.Vector3())),
          expected.clone().multiplyScalar(progress),`no accumulated displacement at ${progress}`);
      });
    }
    closeVector(f.merged(model,[11,12]).getSize(new THREE.Vector3()),originalGroup.getSize(new THREE.Vector3()),'all localIds retain group dimensions');
    const lookup=await buildSemanticOffsetTexture(model,offsets);
    try {
      assert.deepEqual(lookup.localIds,[21,11,12]);
      const data=lookup.texture.image.data;
      assert.deepEqual([...data.slice(4,8)],[...data.slice(8,12)],'different internal item IDs share equal semantic group texels');
      assert.ok(new THREE.Vector3(...data.slice(4,7)).distanceTo(expected)<1e-6,
        'Float32 shader texels consume world offsets without order assumptions');
    } finally {lookup.texture.dispose();}
    assert.equal(f.core.models.list.size,progress===0?1:2);
    assert.equal(f.scene.children.length,1,'only the current base remains attached to the scene');
    assert.equal(f.scene.children[0],f.controller.getBaseModel().object);
  }
  assert.equal(f.calls.filter(x=>x.type==='edit').length,2,'only official 50% and 100% targets require edits');
  assert.equal(f.calls.filter(x=>x.type==='reload').length,1);
  assert.deepEqual(f.calls.find(x=>x.type==='reload').bytes,[7,8,9]);
});

test('selection, isolation, hiding and native focus operate on every localId of the same stable component after each target', async t => {
  const hidden=new Set([21]);let selection;
  const f=fixture({onRenderModel:async model=>{
    await model.resetVisible();await model.setVisible([...hidden],false);
    selection=new NativeSelectionController({model,fragments:f.core,resolveBaseColor:()=> '#789abc',createColor:value=>new THREE.Color(value)});
    const complete=resolveSemanticSelection(f.semantic,12);
    assert.equal((await selection.select({...complete,color:'#ffd400'})).accepted,true);
  }});
  t.after(()=>f.controller.dispose());
  const source=f.getActive(), originalGroup=f.merged(source,[11,12]);
  const direction=new THREE.Vector3(...(await f.controller.getWorldOffsets()).get(11));
  const resolved=resolveSemanticSelection(f.semantic,11);
  const partition=partitionIsolation(new Set(f.ids),resolved.localIds);
  assert.deepEqual(partition.visible,[11,12]);assert.deepEqual(partition.hidden,[21]);
  for(const progress of [0,.5,1,0]) {
    await f.controller.request(progress,{immediate:true});const model=f.getActive();
    assert.equal(selection.current.stableId,'synthetic-whole-A');assert.deepEqual(selection.current.localIds,[11,12]);
    assert.equal(model.colors.get(11),'ffd400');assert.equal(model.colors.get(12),'ffd400');assert.equal(model.colors.has(21),false);
    assert.equal(model.opacity.get(11),.3);assert.equal(model.opacity.get(12),.7,'selection must not replace source alpha across grouped localIds');
    assert.deepEqual(await model.getVisible([11,12,21]),[true,true,false]);
    const focused=await readNativeComponentBounds({model,localIds:resolved.localIds,hiddenLocalIds:hidden,geometryLocalIds:new Set(f.ids)});
    assert.equal(focused.localIdCount,2);assert.deepEqual(f.calls.filter(x=>x.type==='merged').at(-1).ids,[11,12]);
    const expected=originalGroup.clone().translate(direction.clone().multiplyScalar(progress));
    closeVector(new THREE.Vector3(...focused.bounds.min),expected.min,'focus includes first through last group parts');
    closeVector(new THREE.Vector3(...focused.bounds.max),expected.max,'focus includes complete moved group');
    await model.setVisible(resolved.localIds,false);resolved.localIds.forEach(id=>hidden.add(id));
    const readsBefore=f.calls.filter(x=>x.type==='merged').length;
    assert.equal(await readNativeComponentBounds({model,localIds:resolved.localIds,hiddenLocalIds:hidden,geometryLocalIds:new Set(f.ids)}),null);
    assert.equal(f.calls.filter(x=>x.type==='merged').length,readsBefore,'all-hidden whole component must not request scene-wide bounds');
    await model.setVisible(resolved.localIds,true);resolved.localIds.forEach(id=>hidden.delete(id));
    assert.deepEqual(await model.getVisible([11,12,21]),[true,true,false]);
  }
  assert.equal(await selection.clear(),true);assert.equal(f.getActive().colors.get(11),'789abc');assert.equal(f.getActive().colors.get(12),'789abc');
});

test('superseding in-flight grouped targets with zero removes the delta and leaves the same controller reusable', async t => {
  const entered=deferred(),release=deferred();let edits=0;
  const f=fixture({editHook:async()=>{if(++edits===1){entered.resolve();await release.promise;}}});
  t.after(()=>f.controller.dispose());
  const first=f.controller.request(.5,{immediate:true});await entered.promise;
  const middle=f.controller.request(.75,{immediate:true});
  const zero=f.controller.request(0,{immediate:true});release.resolve();
  const results=await Promise.all([first,middle,zero]);
  assert.deepEqual(results.map(result=>result.status),['SUPERSEDED','SUPERSEDED','APPLIED']);
  assert.equal(f.controller.getProgress(),0);assert.equal(f.controller.isBusy(),false);
  assert.equal(f.core.models.list.size,1);assert.equal(f.getActive().parentModelId,null);
  assert.equal(f.scene.children.length,1);
  assert.equal([...f.core.models.list.values()].some(model=>model.parentModelId==='synthetic-source'),false);
  assert.equal(f.calls.filter(call=>call.type==='edit').length,1,'discarded middle request never allocates a delta');
  await f.controller.request(1,{immediate:true});
  const offsets=await f.controller.getWorldOffsets();
  closeVector(new THREE.Vector3(...offsets.get(11)),new THREE.Vector3(...offsets.get(12)),'group survives zero cleanup and subsequent reuse');
  assert.equal(f.controller.getProgress(),1);assert.equal(f.core.models.list.size,2);
  await f.controller.request(0,{immediate:true});
  assert.equal(f.core.models.list.size,1);assert.equal(f.scene.children[0],f.controller.getBaseModel().object);
});

test('disposing during a grouped edit cleans its late delta and never disposes the viewer-owned base', async () => {
  const entered=deferred(),release=deferred();let renderCount=0;
  const f=fixture({editHook:async()=>{entered.resolve();await release.promise;},onRenderModel:()=>renderCount++});
  const pending=f.controller.request(1,{immediate:true});await entered.promise;
  const disposal=f.controller.dispose();release.resolve();
  assert.equal((await pending).status,'DISPOSED');await disposal;
  assert.equal(renderCount,0);assert.equal(f.controller.getProgress(),0);assert.equal(f.controller.isBusy(),false);
  assert.equal(f.core.models.list.size,1);assert.equal(f.core.models.list.get('synthetic-source'),f.controller.getBaseModel());
  assert.equal(f.calls.some(call=>call.type==='dispose'),false);
  assert.equal(f.scene.children.length,1);assert.equal(f.controller.getBaseModel().object.children.length,0);
  await assert.rejects(f.controller.request(.5,{immediate:true}),/disposed/i);
  await assert.rejects(f.controller.getWorldOffsets(),/disposed/i);
});
