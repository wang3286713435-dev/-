import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {MessageChannel} from 'node:worker_threads';
import {webcrypto} from 'node:crypto';

// Node does not load CSS; retain the production host and its real protocol implementation.
const path=new URL('../../../workers/bim-fragments-worker/viewer-preview/federation/review-bridge-host.mjs',import.meta.url);
const source=(await readFile(path,'utf8')).replace("import './review-bridge-host.css';",'').replace("'../../../../packages/bim-viewer-runtime/src/viewer-review-bridge.mjs'",JSON.stringify(new URL('../src/viewer-review-bridge.mjs',import.meta.url).href)).replace("'../../../../packages/bim-viewer-runtime/src/viewer-review-profile.mjs'",JSON.stringify(new URL('../src/viewer-review-profile.mjs',import.meta.url).href));
const {createPublicViewerReviewBridge}=await import(`data:text/javascript;base64,${Buffer.from(source).toString('base64')}`);
const protocol='zhuoyu-viewer-review-bridge/1',flush=()=>new Promise(setImmediate);
async function settle(){await flush();await flush();}
class Element{
 constructor(tag,document){this.tagName=tag;this.ownerDocument=document;this.children=[];this.parentNode=null;this.listeners=new Map();this.attributes={};this.open=false;this.hidden=false;this.isConnected=true;}
 append(...nodes){for(const node of nodes){node.parentNode=this;this.children.push(node);}}
 setAttribute(key,value){this.attributes[key]=String(value);}
 addEventListener(type,callback){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(callback);}
 removeEventListener(type,callback){this.listeners.get(type)?.delete(callback);}
 fire(type){for(const callback of [...this.listeners.get(type)??[]])callback({type,preventDefault(){}});}
 showModal(){this.open=true;}close(){this.open=false;}focus(){this.ownerDocument.activeElement=this;}
 remove(){this.isConnected=false;if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(node=>node!==this);this.parentNode=null;}
}
function fixture(){
 const made=[],commands=[],handshakes=[];
 const document={activeElement:{isConnected:true,focus(){document.focusReturned=true;}},createElement(tag){const node=new Element(tag,document);made.push(node);if(tag==='iframe')node.contentWindow={postMessage(value,origin,ports){handshakes.push({value,origin});node.remote=ports[0];node.remote.addEventListener('message',event=>commands.push(event.data));node.remote.start();node.remote.postMessage({protocol,type:'connected',nonce:value.nonce});}};return node;}};
 document.body=document.createElement('body');
 const store=createPublicViewerReviewBridge({projectId:'844',document,windowObject:{MessageChannel,crypto:webcrypto}});
 const frame=()=>made.find(node=>node.tagName==='iframe'&&node.isConnected),dialog=()=>made.find(node=>node.tagName==='dialog'&&node.isConnected),close=()=>made.find(node=>node.tagName==='button'&&node.isConnected);
 return {store,document,made,commands,handshakes,frame,dialog,close,status(status,projectAccess='unknown',extra={}){frame().remote.postMessage({protocol,type:'account-status',state:{status,projectId:'844',projectAccess,...extra}});}};
}
async function connect(f){await settle();f.frame().fire('load');await settle();}

test('account check is silent, reuses one trusted frame, and anonymous guest selection never performs team reads or logout',async()=>{
 const f=fixture();
 try{
  const checked=f.store.account.check();await connect(f);f.status('guest');await checked;assert.equal(f.dialog().open,false);assert.deepEqual(f.store.account.getState(),{status:'guest',projectId:'844',projectAccess:'unknown'});
  await f.store.account.open();await settle();assert.equal(f.dialog().open,true);assert.equal(f.made.filter(node=>node.tagName==='iframe').length,1);f.status('guest');await settle();
  f.frame().remote.postMessage({protocol,type:'account-guest'});await settle();assert.equal(f.dialog(),undefined);assert.equal(f.store.account.getState().status,'guest');assert.equal(f.commands.some(value=>value.type==='call'||value.command==='logout'),false);assert.equal(f.handshakes[0].origin,'https://collab.zhuoyusmart.top');assert.equal(f.handshakes[0].value.nonce.length,64);
 }finally{f.store.dispose();}
});

test('an authenticated account denied project access remains signed in, and closing its account dialog preserves the channel',async()=>{
 const f=fixture();
 try{
  const checked=f.store.account.check();await connect(f);f.status('authenticated','denied');await checked;assert.equal(f.store.account.getState().status,'authenticated');assert.equal(f.store.account.getState().projectAccess,'denied');
  await f.store.account.open();f.status('authenticated','denied');await settle();assert.equal(f.dialog().open,true);f.close().fire('click');assert.equal(f.dialog().open,false);assert.equal(f.made.filter(node=>node.tagName==='iframe').length,1);assert.equal(f.store.account.getState().status,'authenticated');
  await f.store.account.open();f.status('authenticated','denied');await settle();assert.equal(f.made.filter(node=>node.tagName==='iframe').length,1);assert.equal(f.dialog().open,true);assert.equal(f.document.focusReturned,true);
  f.frame().remote.postMessage({protocol,type:'account-status',state:{status:'guest',projectId:'another-project',projectAccess:'unknown'}});f.status('guest','unknown',{csrfToken:'must-not-cross'});await settle();assert.equal(f.store.account.getState().status,'authenticated','malformed or cross-project DTOs are ignored');
 }finally{f.store.dispose();}
});

test('closing during session restore keeps the trusted connection but does not reopen the panel',async()=>{
 const f=fixture();
 try{
  const pending=f.store.account.open();await settle();assert.equal(f.dialog().open,true);
  f.close().fire('click');assert.equal(f.dialog().open,false);
  f.frame().fire('load');await pending;
  f.status('authenticated','allowed',{profile:{displayName:'恢复成员',username:'viewer.member'}});await settle();
  assert.equal(f.store.account.getState().status,'authenticated');assert.equal(f.dialog().open,false);
  assert.equal(f.handshakes.length,1);assert.equal(f.commands.length,0);
 }finally{f.store.dispose();}
});

test('disposing an active silent status wait cancels that wait without late account state notifications',async()=>{
 const f=fixture(),states=[];f.store.account.subscribe(state=>states.push(state));
 const checked=f.store.account.check(),outcome=assert.rejects(checked,error=>error.name==='AbortError');await connect(f);f.store.dispose();await outcome;const count=states.length;await settle();assert.equal(states.length,count);assert.equal(f.dialog(),undefined);
});

test('trusted optional profile uses only official display fields, survives project denial and clears with root logout',async()=>{
 const f=fixture(),profile={displayName:'官方成员',username:'official.member'};
 try{
  const checked=f.store.account.check();await connect(f);f.status('authenticated','allowed',{profile});await checked;assert.deepEqual(f.store.account.getState().profile,profile);assert(Object.isFrozen(f.store.account.getState().profile));
  f.status('authenticated','denied',{profile});await settle();assert.equal(f.store.account.getState().status,'authenticated');assert.equal(f.store.account.getState().projectAccess,'denied');assert.deepEqual(f.store.account.getState().profile,profile);
  f.status('authenticated','allowed',{profile:{...profile,csrfToken:'must-not-cross'}});f.status('authenticated','allowed',{profile:{...profile,avatarUrl:'https://private.invalid/avatar'}});f.status('guest','unknown',{profile});await settle();assert.equal(f.store.account.getState().projectAccess,'denied');assert.deepEqual(f.store.account.getState().profile,profile,'extra secret/image fields and guest profiles are rejected');
  f.status('guest');await settle();assert.equal(f.store.account.getState().status,'guest');assert.equal(f.store.account.getState().profile,undefined);
 }finally{f.store.dispose();assert.equal(f.store.account.getState().profile,undefined);}
});

test('reopening an authenticated avatar shows its trusted profile without any extra checks',async()=>{
 const f=fixture(), profile={displayName:'测试成员',username:'viewer.member'};
 try{
  const checked=f.store.account.check();await connect(f);f.status('authenticated','allowed',{profile});await checked;
  await f.store.account.open();assert.equal(f.dialog().open,true);f.close().fire('click');
  await f.store.account.open();assert.equal(f.dialog().open,true);await settle();
  f.status('authenticated','allowed');await settle();
  assert.deepEqual(f.store.account.getState().profile,profile);
  assert.equal(f.handshakes.length,1);assert.equal(f.commands.length,0);
 }finally{f.store.dispose();}
});
