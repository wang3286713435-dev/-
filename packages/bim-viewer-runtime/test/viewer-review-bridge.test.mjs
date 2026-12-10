import test from 'node:test';
import assert from 'node:assert/strict';
import {MessageChannel} from 'node:worker_threads';
import {validateViewerReviewBridgeCall,installViewerReviewBridge,createViewerReviewBridgeStore,serveViewerReviewBridge} from '../src/viewer-review-bridge.mjs';

const binding=()=>({projectId:'844',sources:[{modelId:'native-a',revisionId:'snapshot-a',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:1}]});
test('bridge accepts only project-bound ReviewStore calls and rejects arbitrary paths or credential fields',()=>{
 const value=validateViewerReviewBridgeCall({id:1,method:'list',args:[binding(),{offset:0,limit:5,includeDeleted:false}]},{projectId:'844'});
 assert.equal(value.args[0].projectId,'844');assert.equal(Object.isFrozen(value.args[0]),true);
 assert.throws(()=>validateViewerReviewBridgeCall({id:1,method:'fetch',args:['/api/admin']},{projectId:'844'}));
 assert.throws(()=>validateViewerReviewBridgeCall({id:1,method:'authorize',args:[{...binding(),projectId:'503'}]},{projectId:'844'}));
 assert.throws(()=>validateViewerReviewBridgeCall({id:1,method:'list',args:[binding(),{headers:{'X-CSRF-Token':'secret'}}]},{projectId:'844'}));
});

test('real MessageChannel carries only DTO calls and forwards draft cancellation before any late mutation',async()=>{
 const channel=new MessageChannel(),calls=[];let blockedSignal,release,startedResolve;const started=new Promise(resolve=>startedResolve=resolve);
 const authorization={projectId:'844',userId:'1',memberId:'2',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-20T00:00:00Z',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const server=serveViewerReviewBridge({port:channel.port2,projectId:'844',getStore:async()=>({authorize:async(value,options)=>{calls.push(value);return authorization;},get:async(_id,_binding,{signal})=>{blockedSignal=signal;startedResolve();await new Promise(resolve=>release=resolve);signal.throwIfAborted();throw new Error('unexpected late read');}})});
 const client=createViewerReviewBridgeStore({projectId:'844',connect:async()=>({port:channel.port1})});
 try{assert.equal((await client.authorize(binding())).memberId,'2');assert.deepEqual(calls,[binding()]);const controller=new AbortController(),pending=client.get('record-opaque',binding(),{signal:controller.signal});await started;controller.abort();await assert.rejects(pending,error=>error.name==='AbortError');await new Promise(setImmediate);assert.equal(blockedSignal.aborted,true);release();await new Promise(setImmediate);}
 finally{client.dispose();server.dispose();}
});

test('closing the login while its connection is pending releases a late port without any store mutation',async()=>{
 let resolveConnection,disposed=0,posted=0,closed=0;
 const store=createViewerReviewBridgeStore({projectId:'844',connect:()=>new Promise(resolve=>resolveConnection=resolve)}),job=new AbortController();
 const result=store.authorize(binding(),{signal:job.signal});await new Promise(setImmediate);job.abort();
 resolveConnection({port:{addEventListener(){},removeEventListener(){},start(){},postMessage(){posted++;},close(){closed++;}},dispose(){disposed++;}});
 await assert.rejects(result,error=>error.name==='AbortError');assert.equal(disposed,1);assert.equal(closed,1);assert.equal(posted,0);store.dispose();
});

test('bridge handshake binds exact parent origin and source, consumes one port once, and never accepts arbitrary embedding',()=>{
 const listeners=new Set(),parent={},windowObject={parent,addEventListener(_type,fn){listeners.add(fn);},removeEventListener(_type,fn){listeners.delete(fn);}},accepted=[];
 const install=installViewerReviewBridge({windowObject,parentOrigin:'https://viewer-preview.zhuoyusmart.top',projectId:'844',getStore:()=>{throw new Error('not authenticated');},onConnected:()=>accepted.push(true)});
 const makePort=()=>({events:[],addEventListener(){},removeEventListener(){},start(){},close(){this.closed=true;},postMessage(value){this.events.push(value);}});
 const port=makePort(),data={protocol:'zhuoyu-viewer-review-bridge/1',type:'connect',nonce:'a'.repeat(64)};
 const fire=event=>[...listeners].forEach(fn=>fn(event));
 fire({origin:'https://evil.example',source:parent,data,ports:[port]});
 fire({origin:'https://viewer-preview.zhuoyusmart.top',source:{},data,ports:[port]});assert.equal(accepted.length,0);
 fire({origin:'https://viewer-preview.zhuoyusmart.top',source:parent,data,ports:[port]});assert.equal(accepted.length,1);assert.equal(port.events[0].nonce,data.nonce);
 fire({origin:'https://viewer-preview.zhuoyusmart.top',source:parent,data,ports:[makePort()]});assert.equal(accepted.length,1);
 install.dispose();assert.equal(port.closed,true);assert.equal(listeners.size,0);
});

test('load crosses the fixed bridge as one typed operation and validates every summary against its authorization',async()=>{
 const channel=new MessageChannel(),calls=[];
 const authorization={projectId:'844',userId:'1',memberId:'2',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-20T00:00:00Z',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const summary={id:'r1',kind:'viewpoint',name:'视点',version:1,createdBy:'1',updatedBy:'1',createdAt:'2026-11-15T00:00:00Z',updatedAt:'2026-11-15T00:00:00Z',deletedAt:null,imageAvailable:false,projectId:'844',bindingDigest:authorization.bindingDigest};let wrong=false;
 const server=serveViewerReviewBridge({port:channel.port2,projectId:'844',getStore:async()=>({load:async(value,options)=>{calls.push({value,options});return {authorization,records:[{...summary,...(wrong?{bindingDigest:'b'.repeat(64)}:{})}]};}})});
 const client=createViewerReviewBridgeStore({projectId:'844',connect:async()=>({port:channel.port1})});
 try{await client.prepare();assert.equal(calls.length,0,'preparing a trusted channel is not a team record read');const loaded=await client.load(binding(),{offset:5,limit:5,includeDeleted:true});assert.equal(calls.length,1);assert.equal(calls[0].value.projectId,'844');assert.equal(calls[0].options.offset,5);assert.equal(loaded.records[0].id,'r1');assert.equal(loaded.authorization.memberId,'2');wrong=true;await assert.rejects(client.load(binding()));assert.throws(()=>validateViewerReviewBridgeCall({id:9,method:'load',args:[binding(),{authorization}]},{projectId:'844'}));}
 finally{client.dispose();server.dispose();}
});

test('disconnecting a connecting bridge rejects its late channel instead of reviving an authenticated connection',async()=>{
 let resolveConnection,disposed=0,closed=0,posted=0;const client=createViewerReviewBridgeStore({projectId:'844',connect:()=>new Promise(resolve=>resolveConnection=resolve)});
 const pending=client.prepare();await new Promise(setImmediate);client.disconnect();resolveConnection({port:{addEventListener(){},removeEventListener(){},start(){},postMessage(){posted++;},close(){closed++;}},dispose(){disposed++;}});
 await assert.rejects(pending,error=>error.name==='AbortError');assert.equal(disposed,1);assert.equal(closed,1);assert.equal(posted,0);client.dispose();
});
