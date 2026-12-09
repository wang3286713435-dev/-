import test from 'node:test';
import assert from 'node:assert/strict';
import {Vector3} from 'three';
import {createFederationNativeStage} from './fixtures/federation-native-stage.mjs';
import {createFederatedExplosionController} from '../src/viewer-federation-explosion.mjs';

test('independently converted single-component models explode from one shared reference instead of each own center',{timeout:30000},async()=>{
 const stage=await createFederationNativeStage();let controller;
 try{
  controller=createFederatedExplosionController({fragments:stage.fragments,model:stage.facade,camera:stage.camera});
  const offsets=await controller.getWorldOffsets(),a=stage.facade.toRuntimeId('A',16),b=stage.facade.toRuntimeId('B',16);
  assert(offsets.get(a)[0]<0);assert(offsets.get(b)[0]>0);
  const expected=stage.facade.allBounds.getSize(new Vector3()).length()*.14;
  for(const value of offsets.values())assert(Math.abs(new Vector3(...value).length()-expected)<1e-8);
  const members=await controller.getAnimationMembers();assert.equal(members.length,2);assert(members.every(member=>member.worldOffsets.has(16)));assert(members.every(member=>member.baseModel===member.renderModel));
 }finally{await controller?.dispose();await stage.close();}
});

test('one outer commit edits all native members, preserves IDs and restores every source at zero',{timeout:30000},async()=>{
 const stage=await createFederationNativeStage();let controller;const busy=[],commits=[];
 try{
  const ids=await stage.facade.getItemsIdsWithGeometry();
  controller=createFederatedExplosionController({fragments:stage.fragments,model:stage.facade,camera:stage.camera,debounceMs:0,onBusy:value=>busy.push(value),
   onRenderModel(model,info){commits.push({progress:info.progress,parents:model.getMembers().map(member=>model.getMemberModel(member.key).parentModelId)});}});
  const before=await stage.facade.getBoxes(ids),offsets=await controller.getWorldOffsets();
  assert.equal((await controller.request(.5,{immediate:true})).status,'APPLIED');
  assert.equal(commits.length,1);assert(commits[0].parents.every(Boolean));assert.equal(controller.getProgress(),.5);
  const after=await stage.facade.getBoxes(ids);
  ids.forEach((id,i)=>{const actual=after[i].getCenter(new Vector3()).sub(before[i].getCenter(new Vector3())),expected=new Vector3(...offsets.get(id)).multiplyScalar(.5);assert(actual.distanceTo(expected)<1e-4);});
  assert.equal((await controller.request(0,{immediate:true})).status,'APPLIED');
  assert.equal(commits.length,2);assert(commits[1].parents.every(parent=>!parent));assert.deepEqual(await stage.facade.getItemsIdsWithGeometry(),ids);
  const restored=await stage.facade.getBoxes(ids);ids.forEach((id,i)=>{assert(restored[i].min.distanceTo(before[i].min)<1e-7);assert(restored[i].max.distanceTo(before[i].max)<1e-7);});
  assert.deepEqual(busy,[true,false,true,false]);
 }finally{await controller?.dispose();await stage.close();}
});

const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
test('duplicate joint targets do not repeat native member edits or the aggregate animation callback',{timeout:30000},async()=>{
 const stage=await createFederationNativeStage();let controller,edits=0,commits=0;const entered=deferred(),release=deferred(),busy=[];
 const edit=stage.fragments.editor.edit.bind(stage.fragments.editor);
 stage.fragments.editor.edit=(...args)=>{edits++;return edit(...args);};
 try{
  controller=createFederatedExplosionController({fragments:stage.fragments,model:stage.facade,camera:stage.camera,debounceMs:0,
   onBusy:value=>busy.push(value),onRenderModel:async()=>{commits++;entered.resolve();await release.promise;}});
  const input=controller.request(.5,{immediate:true});await entered.promise;
  const change=controller.request(.5,{immediate:true});release.resolve();
  const receipts=await Promise.all([input,change]);assert(receipts.every(receipt=>receipt.status==='APPLIED'));
  assert.equal(edits,2,'each source is edited once for the one joint target');
  assert.equal(commits,1,'same aggregate target cannot replay its animation');assert.deepEqual(busy,[true,false]);
  assert.equal((await controller.request(.5,{immediate:true})).status,'APPLIED');
  assert.equal(edits,2);assert.equal(commits,1);assert.deepEqual(busy,[true,false]);
 }finally{release.resolve();await controller?.dispose();await stage.close();}
});
test('the outer busy gate coalesces newer targets and pending cancellation never edits one source alone',{timeout:30000},async()=>{
 const stage=await createFederationNativeStage();let controller;const gate=deferred(),commits=[];
 try{
  controller=createFederatedExplosionController({fragments:stage.fragments,model:stage.facade,camera:stage.camera,debounceMs:200,onBusy:busy=>busy?gate.promise:undefined,onRenderModel:(_,info)=>commits.push(info.progress)});
  const first=controller.request(.2,{immediate:true}),middle=controller.request(.6),last=controller.request(.8);
  assert.equal((await first).status,'SUPERSEDED');assert.equal((await middle).status,'SUPERSEDED');assert.equal(stage.fragments.models.list.size,2,'no editor starts before the shared busy gate');
  gate.resolve();assert.equal((await last).status,'APPLIED');assert.deepEqual(commits,[.8]);
  const cancelled=controller.request(.4);controller.cancelPending();assert.equal((await cancelled).status,'CANCELLED');assert.equal(controller.getProgress(),.8);
  await controller.dispose();assert(stage.facade.getMembers().every(member=>!stage.facade.getMemberModel(member.key).parentModelId));assert.equal(stage.fragments.models.list.size,2);
  await assert.rejects(controller.request(.5),/disposed/);
 }finally{gate.resolve();await controller?.dispose();await stage.close();}
});

test('a joint restyle failure restores all sources to zero before rejecting the target',{timeout:30000},async()=>{
 const stage=await createFederationNativeStage();let controller,fail=true;const recovered=[];
 try{
  controller=createFederatedExplosionController({fragments:stage.fragments,model:stage.facade,camera:stage.camera,onRenderModel:(_,info)=>{if(fail){fail=false;throw new Error('test style failure');}recovered.push(info);}});
  await assert.rejects(controller.request(.5,{immediate:true}),/test style failure/);
  assert.equal(controller.getProgress(),0);assert.equal(recovered.length,1);assert.equal(recovered[0].recovery,true);
  assert(stage.facade.getMembers().every(member=>!stage.facade.getMemberModel(member.key).parentModelId));assert.equal(stage.fragments.models.list.size,2);
 }finally{await controller?.dispose();await stage.close();}
});

test('disposal releases every native delta even when the final busy observer rejects',{timeout:30000},async()=>{
 const stage=await createFederationNativeStage();let controller;let reject;
 const finish=new Promise((_,fail)=>{reject=fail;});
 try{
  controller=createFederatedExplosionController({fragments:stage.fragments,model:stage.facade,camera:stage.camera,onBusy:busy=>busy?undefined:finish});
  assert.equal((await controller.request(.5,{immediate:true})).status,'APPLIED');
  const closing=controller.dispose();reject(new Error('busy observer failed'));
  await assert.rejects(closing,/failed/);assert.equal(stage.fragments.models.list.size,2,'rejected observer must not leak editor delta models');
  assert(stage.facade.getMembers().every(member=>!stage.facade.getMemberModel(member.key).parentModelId));
 }finally{reject?.(new Error('test cleanup'));await controller?.dispose();await stage.close();}
});
