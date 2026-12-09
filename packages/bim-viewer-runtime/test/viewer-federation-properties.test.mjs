import test from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {createFederatedPropertiesRouter} from '../src/viewer-federation-properties.mjs';
import {createComponentPropertiesClient,createComponentPropertiesProtocol} from '../src/viewer-component-properties-worker.mjs';

const component = Object.freeze({stableId:'1YvctVUK5A9uCtEqgw4Gxb',localIds:Object.freeze([16])});
const encode = value => new TextEncoder().encode(JSON.stringify(value));
function harness({timeoutMs=30000}={}){
 const workers=[],fetches=[];
 const createClient=()=>{
  const events=new Map();
  const worker={disposed:0,addEventListener(name,fn){events.set(name,fn);},removeEventListener(name,fn){if(events.get(name)===fn)events.delete(name);},
   postMessage(message){queueMicrotask(()=>{if(!this.disposed)protocol.handleMessage(message);});},terminate(){this.disposed++;}};
  const protocol=createComponentPropertiesProtocol({postMessage:message=>queueMicrotask(()=>events.get('message')?.({data:message}))});
  workers.push(worker);return createComponentPropertiesClient({worker,timeoutMs});
 };
 const member=(key,revisionId='rev-1')=>{
  const bytes=encode({schemaVersion:'bim-lw-properties/1',records:[{localId:16,sourceStableId:component.stableId,attributes:{Name:key+' component'},propertySets:[]}]});
  return {key,request:{projectId:'project',modelId:key+'-model',revisionId,properties:'/assets/properties.json',propertiesSizeBytes:bytes.byteLength,
    allowedActions:['VIEW_MODEL','VIEW_COMPONENT_PROPERTIES']},async fetchArtifact(path,options){fetches.push({key,path,options});return new Response(bytes);}};
 };
 return {workers,fetches,member,createClient,router:createFederatedPropertiesRouter({createClient})};
}
test('equal raw GUIDs and local IDs query only their source worker and reuse the current standard cache',async()=>{
 const h=harness(),a=h.member('A'),b=h.member('B');
 const first=await h.router.query({member:a,component,generation:1});
 assert.equal(first.detail.name,'A component');
 const second=await h.router.query({member:b,component,generation:2});
 assert.equal(second.detail.name,'B component');
 const third=await h.router.query({member:b,component,generation:3});
 assert.equal(third.detail.name,'B component');
 assert.deepEqual(h.fetches.map(f=>f.key),['A','B']);
 assert.equal(h.workers[0].disposed,1);assert.equal(h.workers[1].disposed,0);
 assert.equal(third.detail.stableId,component.stableId);assert.deepEqual(third.detail.localIds,[16]);
 h.router.dispose();assert.equal(h.workers[1].disposed,1);
});

const deferred=()=>{let resolve;const promise=new Promise(r=>{resolve=r;});return {promise,resolve};};
const tick=()=>new Promise(resolve=>setImmediate(resolve));

test('an opted-in Collab overlay can read an authorized selected member after 138 seconds',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const h=harness(),member=h.member('slow-member');
 const router=createFederatedPropertiesRouter({createClient:h.createClient,employeeFederatedPropertiesDeadline:true,
  isBoundEmployeeMember:source=>source===member});
 const bytes=encode({schemaVersion:'bim-lw-properties/1',records:[{localId:16,sourceStableId:component.stableId,
  attributes:{Name:'slow member property'},propertySets:[]}]});
 member.request.surface='collaboration';member.request.propertiesSizeBytes=bytes.byteLength;
 member.fetchArtifact=async()=>({ok:true,body:{getReader(){
  let step=0;
  return {read(){
   if(++step===1)return Promise.resolve({done:false,value:bytes.subarray(0,1)});
   if(step===2)return new Promise(resolve=>setTimeout(()=>resolve({done:false,value:bytes.subarray(1)}),138_000));
   return Promise.resolve({done:true});
  },cancel(){},releaseLock(){}};
 }}});
 try{
  let outcome='pending';
  const result=router.query({member,component,generation:1}).then(
   ({detail})=>outcome=detail.name,error=>outcome=error.message,
  );
  await tick();t.mock.timers.tick(29_999);await tick();assert.equal(outcome,'pending');
  t.mock.timers.tick(1);await tick();
  assert.equal(outcome,'pending','an eligible member must remain readable across the old 30s limit');
  t.mock.timers.tick(108_000);
  assert.equal(await result,'slow member property');
 }finally{router.dispose();h.router.dispose();}
});

test('an opted-in selected read still aborts at the absolute 180s member limit',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const h=harness(),member=h.member('slow-member'),never=new Promise(()=>{});
 let transferSignal,cancelled=false;
 const router=createFederatedPropertiesRouter({createClient:h.createClient,employeeFederatedPropertiesDeadline:true,
  isBoundEmployeeMember:source=>source===member});
 member.request.surface='collaboration';
 member.fetchArtifact=async(_path,{signal})=>{
  transferSignal=signal;
  return {ok:true,body:{getReader(){return {read:()=>never,cancel(){cancelled=true;return never;},releaseLock(){}};}}};
 };
 try{
  const pending=assert.rejects(router.query({member,component,generation:1}),{message:'INSPECTION_READ_TIMEOUT'});
  await tick();t.mock.timers.tick(179_999);assert.equal(transferSignal.aborted,false);
  t.mock.timers.tick(1);await pending;assert.equal(transferSignal.aborted,true);assert.equal(cancelled,true);
  assert.equal(h.workers.length,0);
 }finally{router.dispose();h.router.dispose();}
});

test('the overlay flag alone keeps an unbound selected member on the normal 30s read limit',async t=>{
 t.mock.timers.enable({apis:['setTimeout']});
 const h=harness(),member=h.member('A'),never=new Promise(()=>{});
 let transferSignal;
 const router=createFederatedPropertiesRouter({createClient:h.createClient,employeeFederatedPropertiesDeadline:true,
  isBoundEmployeeMember:()=>false});
 member.request.surface='collaboration';
 member.fetchArtifact=async(_path,{signal})=>{transferSignal=signal;return never;};
 try{
  const pending=assert.rejects(router.query({member,component,generation:1}),{message:'INSPECTION_READ_TIMEOUT'});
  await tick();t.mock.timers.tick(29_999);assert.equal(transferSignal.aborted,false);
  t.mock.timers.tick(1);await pending;assert.equal(transferSignal.aborted,true);assert.equal(h.workers.length,0);
 }finally{router.dispose();h.router.dispose();}
});

test('aborting the overlay lifetime cancels a retained body even after the selection detaches',async()=>{
 const h=harness(),member=h.member('A'),lifetime=new AbortController(),never=new Promise(()=>{});
 let transferSignal,started=false,cancelled=false;
 const router=createFederatedPropertiesRouter({createClient:h.createClient,employeeFederatedPropertiesDeadline:true,
  isBoundEmployeeMember:source=>source===member});
 member.request.surface='collaboration';
 member.fetchArtifact=async(_path,{signal})=>{
  transferSignal=signal;
  return {ok:true,body:{getReader(){return {read(){started=true;return never;},
   cancel(){cancelled=true;return never;},releaseLock(){}};}}};
 };
 try{
  const pending=assert.rejects(router.query({member,component,generation:1,signal:lifetime.signal}),{name:'AbortError'});
  await tick();assert.equal(started,true);
  router.cancel();await pending;
  assert.equal(transferSignal.aborted,false,'the same-source index remains available for a new selection');
  lifetime.abort();await tick();
  assert.equal(transferSignal.aborted,true);assert.equal(cancelled,true);assert.equal(h.workers.length,0);
 }finally{router.dispose();h.router.dispose();}
});

test('switching selected overlay members aborts a stalled body without touching the next source worker',async()=>{
 const h=harness(),a=h.member('A'),b=h.member('B'),lifetime=new AbortController(),never=new Promise(()=>{});
 let aSignal,readStarted=false,cancelled=false;
 const router=createFederatedPropertiesRouter({createClient:h.createClient,employeeFederatedPropertiesDeadline:true,
  isBoundEmployeeMember:source=>source===a||source===b});
 a.request.surface=b.request.surface='collaboration';
 a.fetchArtifact=async(_path,{signal})=>{
  aSignal=signal;
  return {ok:true,body:{getReader(){return {read(){readStarted=true;return never;},
   cancel(){cancelled=true;return never;},releaseLock(){}};}}};
 };
 try{
  const old=assert.rejects(router.query({member:a,component,generation:1,signal:lifetime.signal}),{name:'AbortError'});
  await tick();assert.equal(readStarted,true);assert.deepEqual(h.fetches,[],'B is not prefetched');
  const result=await router.query({member:b,component,generation:2,signal:lifetime.signal});
  await old;assert.equal(aSignal.aborted,true);assert.equal(cancelled,true);assert.equal(result.detail.name,'B component');
  assert.deepEqual(h.fetches.map(entry=>entry.key),['B']);assert.equal(h.workers.length,1);assert.equal(h.workers[0].disposed,0);
 }finally{router.dispose();h.router.dispose();}
});

test('a late A fetch cannot create a worker, return a detail, or dispose the newer B worker',async()=>{
 const h=harness(),a=h.member('A'),b=h.member('B'),gate=deferred(),aFetch=a.fetchArtifact;let fetchSignal;
 a.fetchArtifact=async(path,options)=>{fetchSignal=options.signal;await gate.promise;return aFetch(path,options);};
 const pending=h.router.query({member:a,component,generation:1});const observed=pending.catch(error=>error);
 await tick();assert.equal(fetchSignal.aborted,false);
 const result=await h.router.query({member:b,component,generation:2});
 assert.equal(result.detail.name,'B component');assert.equal((await observed).name,'AbortError');assert.equal(fetchSignal.aborted,true);
 gate.resolve();await tick();await tick();
 assert.equal(h.workers.length,1);assert.equal(h.workers[0].disposed,0,'late A cleanup must not touch the live B client');
 assert.equal((await h.router.query({member:b,component,generation:3})).detail.name,'B component');
 assert.equal(h.fetches.filter(item=>item.key==='B').length,1);h.router.dispose();
});

test('a restricted source has no fetch or worker, including a non-array permission claim',async()=>{
 const h=harness(),restricted=h.member('private');restricted.request.allowedActions=['VIEW_MODEL'];
 await assert.rejects(h.router.query({member:restricted,component,generation:1}),/属性查看权限/);
 assert.equal(h.fetches.length,0);assert.equal(h.workers.length,0);
 restricted.request.allowedActions='VIEW_COMPONENT_PROPERTIES';
 await assert.rejects(h.router.query({member:restricted,component,generation:2}),/属性查看权限/);
 assert.equal(h.fetches.length,0);assert.equal(h.workers.length,0);h.router.dispose();
});

test('cancelling a selection retains an in-flight same-source standard cache for the next selection',async()=>{
 const h=harness(),member=h.member('A'),gate=deferred(),original=member.fetchArtifact,caller=new AbortController();let fetchSignal,fetchCount=0;
 member.fetchArtifact=async(path,options)=>{fetchSignal=options.signal;fetchCount++;await gate.promise;return original(path,options);};
 const old=h.router.query({member,component,generation:1,signal:caller.signal});const observed=old.catch(error=>error);
 await tick();caller.abort();assert.equal((await observed).name,'AbortError');assert.equal(fetchSignal.aborted,false,'viewport cancellation does not cancel the retained source load');
 const next=h.router.query({member,component,generation:2});gate.resolve();
 assert.equal((await next).detail.name,'A component');assert.equal(fetchCount,1);assert.equal(h.workers.length,1);
 h.router.dispose();assert.equal(fetchSignal.aborted,true);assert.equal(h.workers[0].disposed,1);
});

test('fixed-revision changes and revoked inspection grants release the previous source worker',async()=>{
 const h=harness();
 await h.router.query({member:h.member('A','rev-1'),component,generation:1});
 await h.router.query({member:h.member('A','rev-2'),component,generation:2});
 assert.equal(h.fetches.length,2);assert.equal(h.workers[0].disposed,1);
 const denied=h.member('A','rev-2');denied.request.allowedActions=['VIEW_MODEL'];
 await assert.rejects(h.router.query({member:denied,component,generation:3}),/属性查看权限/);
 assert.equal(h.fetches.length,2);assert.equal(h.workers[1].disposed,1);h.router.dispose();
});

test('disposal aborts the old source fetch and a late response never allocates a client',async()=>{
 const h=harness(),member=h.member('A'),gate=deferred(),original=member.fetchArtifact;let fetchSignal;
 member.fetchArtifact=async(path,options)=>{fetchSignal=options.signal;await gate.promise;return original(path,options);};
 const pending=h.router.query({member,component,generation:1});const observed=pending.catch(error=>error);
 await tick();h.router.dispose();h.router.dispose();
 assert.equal((await observed).name,'AbortError');assert.equal(fetchSignal.aborted,true);
 gate.resolve();await tick();await tick();assert.equal(h.workers.length,0);
 await assert.rejects(h.router.query({member,component,generation:2}),{name:'AbortError'});
 assert.equal(h.fetches.length,1,'only the deliberately released old fetch ran');
});

function sharded(h){
 const member=h.member('S'),bodies=new Map(),records=[
  {localId:16,sourceStableId:component.stableId,attributes:{Name:'first complete shard'},propertySets:[]},
  {localId:17,sourceStableId:'0SvctVUK5A9uCtEqgw4Gxb',attributes:{Name:'second complete shard'},propertySets:[]},
 ];
 member.request.localPreviewProperties={shards:records.map(record=>{
  const bytes=encode({schemaVersion:'bim-lw-local-component-properties/1',record}),path=`/assets/properties/component-${record.localId}.json`;bodies.set(path,bytes);
  return {localId:record.localId,sourceStableId:record.sourceStableId,path:path.slice('/assets/'.length),sizeBytes:bytes.byteLength,checksum:createHash('sha256').update(bytes).digest('hex')};
 })};
 member.fetchArtifact=async(path,options)=>{h.fetches.push({key:'S',path,options});assert(bodies.has(path));return new Response(bodies.get(path));};
 return {member,second:{stableId:records[1].sourceStableId,localIds:[17]}};
}
test('sharded sources read complete selected raw records and retain at most one worker',async()=>{
 const h=harness(),{member,second}=sharded(h);
 const one=await h.router.query({member,component,generation:1});assert.equal(one.detail.name,'first complete shard');
 const two=await h.router.query({member,component:second,generation:2});assert.equal(two.detail.name,'second complete shard');
 assert.deepEqual(two.detail.localIds,[17]);assert.equal(two.detail.stableId,second.stableId);
 assert.deepEqual(h.fetches.map(item=>item.path),['/assets/properties/component-16.json','/assets/properties/component-17.json']);
 assert.equal(h.workers.length,2);assert.equal(h.workers[0].disposed,1);assert.equal(h.workers[1].disposed,0);h.router.dispose();
});

test('an old source initializer failure cannot dispose or invalidate the live source cache',async()=>{
 const h=harness(),a=h.member('A'),b=h.member('B'),gate=deferred();let count=0;
 const router=createFederatedPropertiesRouter({createClient(){
  const client=h.createClient();if(++count!==1)return client;
  return {...client,async initialize(){await gate.promise;throw new Error('old initializer failed');}};
 }});
 const old=router.query({member:a,component,generation:1}),observed=old.catch(error=>error);
 await tick();await tick();assert.equal(h.workers.length,1);
 assert.equal((await router.query({member:b,component,generation:2})).detail.name,'B component');
 assert.equal((await observed).name,'AbortError');assert.equal(h.workers[0].disposed,1);
 gate.resolve();await tick();await tick();
 assert.equal(h.workers[1].disposed,0);
 assert.equal((await router.query({member:b,component,generation:3})).detail.name,'B component');
 assert.equal(h.fetches.filter(f=>f.key==='B').length,1);router.dispose();h.router.dispose();
});

test('a cancelled old shard cannot overwrite the next selected shard or dispose its worker',async()=>{
 const h=harness(),{member,second}=sharded(h),original=member.fetchArtifact,gate=deferred();let count=0,oldSignal;
 member.fetchArtifact=async(path,options)=>{if(++count===1){oldSignal=options.signal;await gate.promise;}return original(path,options);};
 const old=h.router.query({member,component,generation:1}),observed=old.catch(error=>error);
 await tick();h.router.cancel();assert.equal((await observed).name,'AbortError');assert.equal(oldSignal.aborted,true);
 assert.equal((await h.router.query({member,component:second,generation:2})).detail.name,'second complete shard');
 gate.resolve();await tick();await tick();assert.equal(h.workers.length,1);assert.equal(h.workers[0].disposed,0);
 h.router.dispose();assert.equal(h.workers[0].disposed,1);
});

test('a reused source cache does not drop a new host generation that restarts at one',async()=>{
 const h=harness({timeoutMs:50}),member=h.member('A');
 assert.equal((await h.router.query({member,component,generation:10})).detail.name,'A component');
 assert.equal((await h.router.query({member,component,generation:1})).detail.name,'A component');
 assert.equal(h.fetches.length,1);h.router.dispose();
});

test('a response arriving after its source was retired is cancelled before parsing its body',async()=>{
 const h=harness(),a=h.member('A'),b=h.member('B'),gate=deferred(),original=a.fetchArtifact;let acquired=0,cancelled=0;
 a.fetchArtifact=async(path,options)=>{await gate.promise;const response=await original(path,options),body=response.body;
  const getReader=body.getReader.bind(body),cancel=body.cancel.bind(body);
  body.getReader=(...args)=>{acquired++;return getReader(...args);};body.cancel=(...args)=>{cancelled++;return cancel(...args);};return response;};
 const pending=h.router.query({member:a,component,generation:1}),observed=pending.catch(error=>error);
 await tick();await h.router.query({member:b,component,generation:2});assert.equal((await observed).name,'AbortError');
 gate.resolve();await tick();await tick();
 try{assert.equal(acquired,0,'retired source bodies must not allocate the full property buffer');assert.equal(cancelled,1);}
 finally{h.router.dispose();}
});
