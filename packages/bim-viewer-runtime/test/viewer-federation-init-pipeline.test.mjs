import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import {runOrderedFederationPipeline} from '../src/viewer-federation-loading.mjs';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const tick=()=>new Promise(resolve=>setImmediate(resolve));
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return{promise,resolve};};

test('shared Viewer initialization wires bounded preparation to ordered SDK loading and reports parse stages',async()=>{
 const members=['A','E','M'].map(key=>({key,name:key,request:{fragmentSizeBytes:4,revisionId:'fixed'}}));
 const gates=new Map(members.map(m=>[m.key,deferred()])),started=[],loaded=[],progress=[];
 const context=vm.createContext({ensureFederationPanel(){},federationMembers:[],federationStates:new Map(),syncFederationPanel(){},viewerDisposed:false,
  viewerAbort:new AbortController(),geometryCacheClient:null,fragments:{baseCoordinates:[0,0,0]},camera:{},assertActive(){},
  reportViewerProgress:(phase,metrics)=>progress.push({phase,...metrics}),document:{querySelector:()=>({textContent:''})},
  runOrderedFederationPipeline,
  prepareFederationMember:async({member,onProgress})=>{started.push(member.key);await gates.get(member.key).promise;onProgress?.({loaded:4,total:4});return{sourceBytes:new ArrayBuffer(4)};},
  loadFederationMember:async({member,prepared,onStage})=>{loaded.push(member.key);onStage?.({phase:'parsing'});return{...member,...prepared,sourceBytes:prepared?.sourceBytes??new ArrayBuffer(4)};},
  validateFederationCoordinates:()=>({status:'COORDINATED'}),createFederatedModel:async({members})=>({members}),updateFederationMetadata(){},syncAlignmentBanner(){},
 });
 const start=source.indexOf('async function initFederationModels('),end=source.indexOf('\nasync function setFederationVisibility(',start);
 vm.runInContext(source.slice(start,end)+'\nglobalThis.initialize=initFederationModels;',context);
 const task=context.initialize({members});await tick();
 try{assert.deepEqual(started,['A','E'],'real main must start both bounded reads before entering SDK');}
 finally{for(const gate of gates.values())gate.resolve();}
 const result=await task;assert.deepEqual(loaded,['A','E','M']);assert.equal(result.members.length,3);
 assert(progress.some(p=>p.phase==='PARSING_COMPONENTS'&&p.memberProgress?.activity==='parsing'));
 assert.equal(progress.at(-1).completedUnits,3);
});
