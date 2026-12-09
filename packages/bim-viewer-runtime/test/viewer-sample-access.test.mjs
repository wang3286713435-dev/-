import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';

const url=new URL('../src/viewer-sample-access.mjs',import.meta.url),api=existsSync(url)?await import(url):{};
const source=(modelId='model-A',revisionId='revision-A',fragmentSha256='a'.repeat(64))=>({modelId,revisionId,fragmentSha256,placement:[1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1],geometryScale:null});
function capabilities(){return {projectId:'503',userId:'1001',memberId:'member-A',principalKind:'INTERNAL',authVersion:1,expiresAt:'2026-11-16T02:00:00Z',bindingDigest:'c'.repeat(64),binding:{projectId:'503',sources:[source(),source('model-B','revision-B','b'.repeat(64))]},sources:[{modelId:'model-A',revisionId:'revision-A',allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']},{modelId:'model-B',revisionId:'revision-B',allowedActions:['VIEW_MODEL']}]};}

test('the host-only adapter sends the live session in a header with strict request policy and preserves caller cancellation',async()=>{
 assert.equal(typeof api.createViewerSampleAccess,'function');
 const calls=[],controller=new AbortController(),marker='fixture-private-header-only',dto=capabilities();
 const access=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:dto,getSessionHeader:()=>marker,fetchImpl:async(input,init)=>{calls.push({input,init});return new Response('geometry');}});
 const response=await access.fetch('/models/A/assets/model.frag',{signal:controller.signal,credentials:'include',cache:'force-cache',redirect:'follow',headers:{'X-Collaboration-Session':'stale','X-Test':'preserved'}});
 assert.equal(await response.text(),'geometry');assert.equal(calls[0].input,'https://viewer-candidate.test/models/A/assets/model.frag');
 const request=calls[0].init;assert.equal(new Headers(request.headers).get('X-Collaboration-Session'),marker);assert.equal(new Headers(request.headers).get('X-Test'),'preserved');
 assert.equal(request.signal,controller.signal);assert.equal(request.credentials,'omit');assert.equal(request.cache,'no-store');assert.equal(request.redirect,'error');
 assert(Object.isFrozen(access));assert.equal(JSON.stringify(access),'{}');assert(!calls[0].input.includes(marker));
 const grants=access.getAllowedActions({modelId:'model-B',revisionId:'revision-B',fragmentSha256:'b'.repeat(64)});assert.deepEqual(grants,['VIEW_MODEL']);assert(Object.isFrozen(grants));assert(!JSON.stringify(grants).includes(marker));
 dto.sources[1].allowedActions.push('VIEW_COMPONENT_PROPERTIES');assert.deepEqual(access.getAllowedActions({modelId:'model-B',revisionId:'revision-B'}),['VIEW_MODEL']);
});

test('only same-origin fixed business resources with GET or HEAD can reach the session getter or transport',async()=>{
 let headers=0,requests=0;const access=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:capabilities(),getSessionHeader:()=>{headers++;return 'fixture-header';},fetchImpl:async()=>{requests++;return new Response('ok');}});
 for(const input of ['https://outside.test/models/A/assets/model.frag','//outside.test/models/A/assets/model.frag','https://user:pass@viewer-candidate.test/models/A/assets/model.frag','/models/A/assets/model.frag?ticket=value','/models/A/assets/model.frag?','/models/A/assets/model.frag#value','/models/A/assets/model.frag#','/models/A/assets/../assets/model.frag','/models/A/assets/%2e%2e/assets/model.frag','/models/A/assets/properties/../model.frag','/models/A/assets/unknown.json','/assets/model.frag','/api/collaboration/projects/503','/models/A/assets/model.frag\n'])await assert.rejects(access.fetch(input));
 for(const init of [{method:'POST'},{method:'DELETE'},{body:'x'},{body:null},{method:'HEAD',body:''}])await assert.rejects(access.fetch('/models/A/assets/model.frag',init));
 await assert.rejects(access.fetch(new Request('https://viewer-candidate.test/models/A/assets/model.frag',{method:'POST',body:'x'})));
 assert.equal(headers,0);assert.equal(requests,0);
 await access.fetch('/assets/federation.json');await access.fetch('/models/A/assets/properties/component-123.json',{method:'HEAD'});assert.equal(requests,2);
});

test('401 and 403 invalidate the authenticated host once and never fall back to another resource read',async()=>{
 for(const status of [401,403]){
  let invalidations=0,requests=0;const marker='fixture-secret-not-in-errors';
  const access=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:capabilities(),getSessionHeader:()=>marker,onInvalidated:()=>invalidations++,fetchImpl:async()=>{requests++;return new Response('denied',{status});}});
  await assert.rejects(access.fetch('/assets/federation.json'),error=>error.status===status&&/失效|权限/.test(error.message)&&!error.message.includes(marker));
  assert.equal(invalidations,1);await assert.rejects(access.fetch('/models/A/assets/model.frag'),/失效|权限/);assert.equal(requests,1);
  assert.throws(()=>access.getAllowedActions({modelId:'model-A',revisionId:'revision-A'}),/失效|权限/);assert.equal(invalidations,1);assert.equal(JSON.stringify(access),'{}');
 }
});

test('only the exact server binding grants capabilities and static source action claims cannot expand them',()=>{
 const make=dto=>api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:dto,getSessionHeader:()=>{throw Error('must not read a header while resolving grants');},fetchImpl:async()=>new Response('ok')});
 const access=make(capabilities());assert.deepEqual(access.getAllowedActions({modelId:'model-A',revisionId:'revision-A'}),['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']);
 assert.throws(()=>access.getAllowedActions({modelId:'unknown',revisionId:'revision-A'}));assert.throws(()=>access.getAllowedActions({modelId:'model-A',revisionId:'different-revision'}));assert.throws(()=>access.getAllowedActions({modelId:'model-A',revisionId:'revision-A',fragmentSha256:'b'.repeat(64)}));
 assert.throws(()=>access.getAllowedActions({modelId:'model-B',revisionId:'revision-B',allowedActions:['VIEW_COMPONENT_PROPERTIES']}));
 for(const mutate of [dto=>dto.token='forbidden',dto=>dto.projectId='504',dto=>dto.sources.push(structuredClone(dto.sources[0])),dto=>dto.sources[0].allowedActions=['VIEW_MODEL','ADMIN'],dto=>dto.sources[0].allowedActions=['VIEW_MODEL','VIEW_MODEL'],dto=>dto.sources[0].modelId='outside-binding',dto=>dto.sources.pop(),dto=>dto.bindingDigest='bad',dto=>dto.expiresAt='2026-02-30T01:00:00Z',dto=>dto.authVersion=1.5]){const dto=capabilities();mutate(dto);assert.throws(()=>make(dto));}
 const denied=capabilities();denied.sources[1].allowedActions=['VIEW_COMPONENT_LIST'];assert.deepEqual(make(denied).getAllowedActions({modelId:'model-B',revisionId:'revision-B'}),[]);
});

test('one denied resource also rejects a concurrent late success and callback failures cannot disclose the session',async()=>{
 let finish,invalidations=0;const marker='fixture-private-not-error-text';
 const access=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:capabilities(),getSessionHeader:()=>marker,onInvalidated:()=>{invalidations++;throw new Error(marker);},fetchImpl:input=>input.endsWith('model.frag')?new Promise(resolve=>finish=resolve):Promise.resolve(new Response('denied',{status:403}))});
 const pending=access.fetch('/models/A/assets/model.frag').catch(error=>error);
 await assert.rejects(access.fetch('/assets/federation.json'),error=>!error.message.includes(marker)&&error.status===403);
 finish(new Response('late geometry'));const error=await pending;assert.equal(error.status,403);assert(!error.message.includes(marker));assert.equal(invalidations,1);
});

test('the session getter is live for each request and transport errors do not echo header values',async()=>{
 const received=[];let value='fixture-first';
 const access=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:capabilities(),getSessionHeader:()=>value,fetchImpl:async(_input,init)=>{received.push(new Headers(init.headers).get('X-Collaboration-Session'));return new Response('ok');}});
 await access.fetch('/assets/federation.json');value='fixture-renewed';await access.fetch('/models/A/assets/model.frag');assert.deepEqual(received,['fixture-first','fixture-renewed']);
 const broken=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:capabilities(),getSessionHeader:()=>value,fetchImpl:async()=>{throw Error(value);}});
 await assert.rejects(broken.fetch('/assets/federation.json'),error=>/读取失败/.test(error.message)&&!error.message.includes(value));
 const controller=new AbortController();controller.abort();await assert.rejects(access.fetch('/assets/federation.json',{signal:controller.signal}),error=>error.name==='AbortError');assert.equal(received.length,2);
});

test('invalid header encodings produce a Chinese error without exposing the private header value',async()=>{
 const marker='fixture-private-\u0100-header';let requests=0;
 const access=api.createViewerSampleAccess({origin:'https://viewer-candidate.test',capabilities:capabilities(),getSessionHeader:()=>marker,fetchImpl:async()=>{requests++;return new Response('ok');}});
 await assert.rejects(access.fetch('/assets/federation.json'),error=>/请求头|会话/.test(error.message)&&!error.message.includes(marker));assert.equal(requests,0);
});
