import test from 'node:test';import assert from 'node:assert/strict';
import {createViewerReviewStore} from '../src/viewer-review-store.mjs';
test('team adapter never replaces authorization failure with local cached records',async()=>{
 const calls=[],store=createViewerReviewStore({baseUrl:'http://127.0.0.1:18766',projectId:'503',fetchImpl:async(url,options)=>{calls.push({url,options});return new Response(JSON.stringify({message:'revoked'}),{status:403,headers:{'Content-Type':'application/json'}});}});
 await assert.rejects(store.authorize({projectId:'503',sources:[]}),/权限/);assert.equal(calls.length,1);assert.equal(calls[0].options.credentials,'include');
 assert.match(calls[0].url,/projects\/503\/viewer-records:authorize$/);
});

test('list parses the platform envelope into bounded summaries without retaining full snapshots',async()=>{
 const summary={id:'r1',kind:'viewpoint',name:'总图',version:1,createdBy:'7',updatedBy:'8',createdAt:'2026-11-15T00:00:00Z',updatedAt:'2026-11-15T00:00:00Z',deletedAt:null,imageAvailable:false,projectId:'503',bindingDigest:'a'.repeat(64)};
 const authorization={projectId:'503',userId:'8',memberId:'81',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-17T00:00:00Z',bindingDigest:summary.bindingDigest,capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const calls=[],store=createViewerReviewStore({projectId:'503',fetchImpl:async(url,options)=>{calls.push(url);return new Response(JSON.stringify({code:'OK',data:url.endsWith(':authorize')?authorization:[summary]}),{headers:{'Content-Type':'application/json'}});}});
 const list=await store.list({projectId:'503',sources:[]});assert.equal(list[0].name,'总图');assert.equal(Object.hasOwn(list[0],'payload'),false);assert.match(calls[1],/limit=5&offset=0$/);
});

test('opening a second record releases the previous detailed snapshot and reloads it before editing',async()=>{
 const {resolveViewerStyle}=await import('../src/viewer-colors.mjs');
 const binding={projectId:'503',sources:[{modelId:'m',revisionId:'r',fragmentSha256:'a'.repeat(64),placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:1}]};
 const payload={schemaVersion:'bim-viewer-viewpoint/1',binding,camera:{position:[1,2,3],target:[0,0,0],up:[0,1,0],fov:50,zoom:1},appearance:resolveViewerStyle(),visibility:{models:[{modelId:'m',revisionId:'r',visible:true}],manualHidden:[],tools:[]},floor:{kind:'all'},sections:[]};
 const record=id=>({id,kind:'viewpoint',name:id,binding,payload,version:1,createdBy:'7',updatedBy:'7',createdAt:'2026-11-15T00:00:00Z',updatedAt:'2026-11-15T00:00:00Z',deletedAt:null,imageAvailable:false});
 const calls=[],store=createViewerReviewStore({projectId:'503',fetchImpl:async(url,options)=>{calls.push([url,options.method]);const id=url.split('/').at(-1);return new Response(JSON.stringify({code:'OK',data:options.method==='PATCH'?{...record(id),version:2,name:'changed'}:record(id)}),{headers:{'Content-Type':'application/json'}});}});
 await store.get('a',binding);await store.get('b',binding);const updated=await store.update('a',{name:'changed'},{binding,expectedVersion:1});assert.equal(updated.version,2);
 assert.equal(calls.filter(([url,method])=>url.endsWith('/a')&&method==='GET').length,2,'an older full snapshot must not accumulate in a cache');
});

test('load obtains one live authorization and its matching summaries without a second authorization round trip',async()=>{
 const authorization={projectId:'503',userId:'8',memberId:'81',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-17T00:00:00Z',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const summary={id:'r1',kind:'viewpoint',name:'当前记录',version:1,createdBy:'7',updatedBy:'8',createdAt:'2026-11-15T00:00:00Z',updatedAt:'2026-11-15T00:00:00Z',deletedAt:null,imageAvailable:false,projectId:'503',bindingDigest:authorization.bindingDigest};
 const calls=[],store=createViewerReviewStore({projectId:'503',fetchImpl:async(url,options)=>{calls.push({url,options});return new Response(JSON.stringify({code:'OK',data:url.endsWith(':authorize')?authorization:[summary]}),{headers:{'Content-Type':'application/json'}});}});
 const controller=new AbortController(),loaded=await store.load({projectId:'503',sources:[]},{signal:controller.signal,offset:5,includeDeleted:true});
 assert.equal(calls.length,2);assert.equal(calls.filter(call=>call.url.endsWith(':authorize')).length,1);assert.match(calls[1].url,/bindingDigest=a{64}&includeDeleted=true&limit=5&offset=5$/);
 assert(calls.every(call=>call.options.signal===controller.signal));assert.equal(loaded.authorization.memberId,'81');assert.equal(loaded.records[0].name,'当前记录');assert(Object.isFrozen(loaded));assert(Object.isFrozen(loaded.records));
 await store.load({projectId:'503',sources:[]});assert.equal(calls.filter(call=>call.url.endsWith(':authorize')).length,2,'another business load rechecks current authority instead of keeping it cached');
});

test('load refuses summaries from another binding and never sends a list after an authorization denial',async()=>{
 const authorization={projectId:'503',userId:'8',memberId:'81',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-17T00:00:00Z',bindingDigest:'a'.repeat(64),capabilities:{read:true,create:true,edit:true,delete:true,restore:true,attachImage:true}};
 const summary={id:'r1',kind:'viewpoint',name:'错误绑定',version:1,createdBy:'7',updatedBy:'8',createdAt:'2026-11-15T00:00:00Z',updatedAt:'2026-11-15T00:00:00Z',deletedAt:null,imageAvailable:false,projectId:'503',bindingDigest:'b'.repeat(64)};
 let deny=false;const calls=[],store=createViewerReviewStore({projectId:'503',fetchImpl:async url=>{calls.push(url);return deny?new Response('{}',{status:403}):new Response(JSON.stringify({code:'OK',data:url.endsWith(':authorize')?authorization:[summary]}),{headers:{'Content-Type':'application/json'}});}});
 await assert.rejects(store.load({projectId:'503',sources:[]}));deny=true;const before=calls.length;await assert.rejects(store.load({projectId:'503',sources:[]}),error=>error.status===403);assert.equal(calls.length,before+1);assert(calls.at(-1).endsWith(':authorize'));
});
