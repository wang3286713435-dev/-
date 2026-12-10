import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerReviewAccount} from '../src/viewer-review-account.mjs';

class Element{
 constructor(tag,document){this.tagName=tag;this.ownerDocument=document;this.children=[];this.parentNode=null;this.attributes=new Map();this.dataset={};this.listeners=new Map();this.textContent='';}
 append(...nodes){for(const node of nodes){node.parentNode=this;this.children.push(node);}}
 remove(){if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(node=>node!==this);this.parentNode=null;}
 setAttribute(name,value){this.attributes.set(name,String(value));}getAttribute(name){return this.attributes.get(name)??null;}
 addEventListener(type,listener){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(listener);}removeEventListener(type,listener){this.listeners.get(type)?.delete(listener);}
 fire(type){for(const listener of this.listeners.get(type)??[])listener({type,target:this});}
}
const flush=()=>new Promise(setImmediate);
const binding=revisionId=>({projectId:'503',sources:[{modelId:'model-fixture',revisionId}]});
const grant=(extra={})=>({projectId:'503',userId:'1001',memberId:'2001',principalKind:'INTERNAL',authVersion:1,expiresAt:new Date(Date.now()+60_000).toISOString(),bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true},...extra});
function fixture({status='guest',initialBinding=binding('revision-a'),checkImpl=async()=>{}}={}){
 const document={createElement:tag=>new Element(tag,document),createElementNS:(_namespace,tag)=>new Element(tag,document),defaultView:{setTimeout,clearTimeout}};
 const container=document.createElement('header'),listeners=new Set(),calls={checks:[],opens:[],authorizations:[],access:[],reasons:[],loginRequired:[]};let currentBinding=initialBinding,state={status,projectId:'503',projectAccess:status==='authenticated'?'allowed':'unknown'};
 const account={getState:()=>state,subscribe(fn){listeners.add(fn);return()=>listeners.delete(fn);},async check(options){calls.checks.push(options);await checkImpl(options);},async open(options){calls.opens.push(options);}};
 const store={authorize(value,options){return new Promise((resolve,reject)=>calls.authorizations.push({binding:value,options,resolve,reject}));}};
 const ui=createViewerReviewAccount({container,document,store,account,getBinding:()=>currentBinding,onAccessChange:(value,reason,details)=>{if(calls.access.at(-1)!==value)calls.access.push(value);calls.reasons.push(reason);calls.loginRequired.push(details?.loginRequired);}});
 return {ui,container,listeners,calls,button:()=>container.children.find(node=>node.tagName==='button'),state:()=>state,
  changeBinding(value){currentBinding=value;ui.syncContext();},emit(status,projectId='503',projectAccess=status==='authenticated'?'allowed':'unknown'){state={status,projectId,projectAccess};for(const fn of listeners)fn(state);},emitProfile(profile){state={...state,profile};for(const fn of listeners)fn(state);}};
}

test('guest avatar opens the host account panel without invoking team authorization or blocking model context',async()=>{
 const f=fixture({initialBinding:null});try{
  f.ui.syncContext();await flush();assert.equal(f.calls.checks.length,1);assert.deepEqual(f.calls.access,[false]);assert.equal(f.calls.loginRequired.at(-1),true);assert.match(f.button().getAttribute('aria-label'),/游客.*打开账号面板/);
  f.changeBinding(binding('revision-a'));f.ui.syncContext();await flush();assert.equal(f.calls.checks.length,1);assert.equal(f.calls.authorizations.length,0);
  f.button().fire('click');await flush();assert.equal(f.calls.opens.length,1);assert.equal(f.calls.authorizations.length,0);
 }finally{f.ui.dispose();}
});

test('an account restored during model loading reuses the same identity and permission when the avatar or viewpoint opens login',async()=>{
 const f=fixture({status:'unknown',initialBinding:null});try{
  await flush();assert.equal(f.calls.checks.length,1);
  f.emit('authenticated');f.emitProfile({displayName:'张工程师',username:'zhang.engineer'});
  assert.match(f.button().getAttribute('aria-label'),/张工程师/);assert.equal(f.calls.loginRequired.at(-1),false);
  assert.equal(f.calls.authorizations.length,0,'Restored identity must wait for the complete model binding');
  f.changeBinding(binding('revision-a'));await flush();assert.equal(f.calls.authorizations.length,1);
  f.calls.authorizations[0].resolve(grant());await flush();assert.equal(f.calls.access.at(-1),true);

  f.button().fire('click');assert.equal(f.calls.opens.length,1,'Avatar opens in the user event');
  await f.ui.open();await flush();assert.equal(f.calls.opens.length,2);
  assert.equal(f.calls.checks.length,1);assert.equal(f.calls.authorizations.length,1);
  assert.match(f.button().getAttribute('aria-label'),/张工程师/);assert.equal(f.calls.access.at(-1),true);

  f.emit('guest');assert.equal(f.calls.loginRequired.at(-1),true);assert.equal(f.calls.access.at(-1),false);
  assert.doesNotMatch(f.button().getAttribute('aria-label'),/张工程师/);
 }finally{f.ui.dispose();}
});

test('authenticated host status cannot unlock tools until the current fixed binding is authorized by the server',async()=>{
 const f=fixture();try{
  f.ui.syncContext();await flush();f.emit('authenticated');await flush();assert.equal(f.calls.authorizations.length,1);assert.deepEqual(f.calls.access,[false]);assert.match(f.button().getAttribute('aria-label'),/检查中/);
  f.calls.authorizations[0].resolve(grant());await flush();assert.deepEqual(f.calls.access,[false,true]);assert.match(f.button().getAttribute('aria-label'),/已登录/);
  for(let n=0;n<5;n++)f.ui.syncContext();await flush();assert.equal(f.calls.checks.length,1);assert.equal(f.calls.authorizations.length,1);
  f.emit('guest');assert.equal(f.calls.access.at(-1),false);assert.equal(f.calls.authorizations.length,1);
 }finally{f.ui.dispose();}
});

test('a real signed-in account denied project entry remains signed in while team tools stay locked',async()=>{
 const f=fixture();try{
  f.ui.syncContext();await flush();f.emit('authenticated','503','denied');await flush();assert.equal(f.calls.authorizations.length,0);assert(f.calls.access.every(value=>value===false));assert.match(f.calls.reasons.at(-1),/当前账号没有此项目权限/);assert.match(f.button().getAttribute('aria-label'),/已登录.*没有此项目权限/);
  assert.equal(f.calls.loginRequired.at(-1),false);
  for(let n=0;n<3;n++)f.ui.syncContext();assert.equal(f.calls.authorizations.length,0);
 }finally{f.ui.dispose();}
});

test('a binding replacement aborts earlier authorization and rejects its late grant',async()=>{
 const f=fixture({status:'authenticated'});try{
  f.ui.syncContext();await flush();const first=f.calls.authorizations[0];assert(first);f.changeBinding(binding('revision-b'));await flush();assert.equal(first.options.signal.aborted,true);assert.equal(f.calls.authorizations.length,2);
  first.resolve(grant());await flush();assert.deepEqual(f.calls.access,[false]);
  f.calls.authorizations[1].resolve(grant());await flush();assert.equal(f.calls.access.at(-1),true);
 }finally{f.ui.dispose();}
});

test('denied, expired or wrong-project grants remain locked without authorization retries on each render',async()=>{
 for(const response of [grant({capabilities:{read:false,create:false,edit:false,delete:false,restore:false,attachImage:false}}),grant({expiresAt:new Date(Date.now()-1_000).toISOString()}),grant({projectId:'504'})]){
  const f=fixture({status:'authenticated'});try{
   f.ui.syncContext();await flush();f.calls.authorizations[0].resolve(response);await flush();assert(f.calls.access.every(value=>value===false));for(let n=0;n<5;n++)f.ui.syncContext();await flush();assert.equal(f.calls.authorizations.length,1);
  }finally{f.ui.dispose();}
 }
});

test('current-source authorization denial locks team tools without changing a real signed-in account to guest',async()=>{
 const f=fixture({status:'authenticated'});try{
  f.ui.syncContext();await flush();f.calls.authorizations[0].reject(Object.assign(new Error('Forbidden'),{status:403}));await flush();assert(f.calls.access.every(value=>value===false));assert.match(f.button().getAttribute('aria-label'),/已登录.*没有此模型的项目权限/);assert.equal(f.state().status,'authenticated');
  f.ui.syncContext();await flush();assert.equal(f.calls.authorizations.length,1);
 }finally{f.ui.dispose();}
});

test('authorization expiry immediately revokes tools and does not silently refresh them from an old identity event',async()=>{
 const f=fixture({status:'authenticated'});try{
  f.ui.syncContext();await flush();f.calls.authorizations[0].resolve(grant({expiresAt:new Date(Date.now()+60).toISOString()}));await flush();assert.equal(f.calls.access.at(-1),true);
  await new Promise(resolve=>setTimeout(resolve,90));assert.equal(f.calls.access.at(-1),false);f.ui.syncContext();await flush();assert.equal(f.calls.authorizations.length,1);
  await f.ui.open();await flush();assert.equal(f.calls.checks.length,1);assert.equal(f.calls.authorizations.length,2);assert.equal(f.calls.access.at(-1),false);
 }finally{f.ui.dispose();}
});

test('dispose aborts pending authorization and removes account DOM and listeners without any late unlock',async()=>{
 const f=fixture({status:'authenticated'});f.ui.syncContext();await flush();const pending=f.calls.authorizations[0];f.ui.dispose();assert.equal(pending.options.signal.aborted,true);assert.equal(f.listeners.size,0);assert.equal(f.container.children.length,0);
 pending.resolve(grant());await flush();assert.deepEqual(f.calls.access,[false]);
});

test('true server profile changes show the name and initial without granting or repeating source authorization, and logout clears them',async()=>{
 const f=fixture({status:'authenticated'}),find=className=>{const visit=node=>node.className===className?node:node.children.map(visit).find(Boolean);return visit(f.container);};
 try{
  f.ui.syncContext();await flush();f.calls.authorizations[0].resolve(grant());await flush();
  f.emitProfile({displayName:'张工程师',username:'zhang.engineer'});await flush();
  assert.equal(find('viewer-account-name').textContent,'张工程师');assert.equal(find('viewer-account-username').textContent,'zhang.engineer');assert.equal(find('viewer-account-initial').textContent,'张');assert.equal(f.calls.authorizations.length,1);assert.equal(f.calls.access.at(-1),true);
  f.emit('guest');assert.equal(find('viewer-account-name').textContent,'游客');assert.equal(find('viewer-account-username').textContent,'');assert.equal(find('viewer-account-initial').textContent,'');assert.equal(f.calls.access.at(-1),false);
 }finally{f.ui.dispose();}
});

test('real account profile on a denied project stays visible while team access remains locked',async()=>{
 const f=fixture();try{
  f.ui.syncContext();await flush();f.emit('authenticated','503','denied');f.emitProfile({displayName:'真实资料名称',username:'official.username'});await flush();
  assert.match(f.button().getAttribute('aria-label'),/已登录.*真实资料名称.*official.username.*没有此项目权限/);assert.equal(f.calls.authorizations.length,0);assert(f.calls.access.every(v=>v===false));
 }finally{f.ui.dispose();}
});
