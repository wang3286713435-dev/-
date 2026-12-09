import test from 'node:test';
import assert from 'node:assert/strict';
import * as pipeline from '../src/viewer-federation-loading.mjs';
const deferred=()=>{let resolve;const promise=new Promise(done=>{resolve=done;});return {promise,resolve};};
const tick=()=>new Promise(resolve=>setImmediate(resolve));

test('two preparations overlap, remain bounded while SDK consumption stays in source order',async()=>{
 const members=['A','E','M','P','S'].map(key=>({key})),gates=new Map(members.map(m=>[m.key,deferred()]));
 const parseA=deferred(),started=[],parsed=[];let preparing=0,maximum=0,parsing=0,maxParsing=0;
 assert.equal(typeof pipeline.runOrderedFederationPipeline,'function');
 const result=pipeline.runOrderedFederationPipeline({members,
  prepare:async member=>{started.push(member.key);preparing++;maximum=Math.max(maximum,preparing);await gates.get(member.key).promise;preparing--;return member.key;},
  load:async(member,prepared)=>{assert.equal(prepared,member.key);parsed.push(member.key);parsing++;maxParsing=Math.max(maxParsing,parsing);if(member.key==='A')await parseA.promise;parsing--;return member.key;},
 });
 await tick();assert.deepEqual(started,['A','E']);gates.get('E').resolve();await tick();
 assert.deepEqual(parsed,[]);assert.deepEqual(started,['A','E'],'finished prefetched bytes still occupy their queue slot');
 gates.get('A').resolve();await tick();assert.deepEqual(parsed,['A']);assert.deepEqual(started,['A','E','M']);
 for(const gate of gates.values())gate.resolve();parseA.resolve();
 assert.deepEqual(await result,['A','E','M','P','S']);assert.equal(maximum,2);assert.equal(maxParsing,1);
});

test('abort settles promptly even if a source ignores cancellation and no later SDK/result is published',async()=>{
 const controller=new AbortController(),gate=deferred(),signals=[],parsed=[],published=[];
 const observed=pipeline.runOrderedFederationPipeline({members:[{key:'A'},{key:'E'},{key:'M'}],signal:controller.signal,
  prepare:async(member,{signal})=>{signals.push(signal);await gate.promise;return member;},
  load:async member=>{parsed.push(member.key);return member;},onLoaded:member=>published.push(member.key),
 }).catch(error=>error);
 await tick();controller.abort();
 const marker=Symbol('blocked'),value=await Promise.race([observed,new Promise(resolve=>setTimeout(()=>resolve(marker),100))]);
 assert.notEqual(value,marker);assert.equal(value.name,'AbortError');assert.equal(signals.length,2);assert(signals.every(s=>s.aborted));
 gate.resolve();await tick();assert.deepEqual(parsed,[]);assert.deepEqual(published,[]);
});

test('an early rejected prefetched source is observed and later healthy sources still load in order',async()=>{
 const gate=deferred(),parsed=[],failed=[],sourceError=Object.assign(new Error('checksum refused'),{code:'CHECKSUM_MISMATCH'});
 const pending=pipeline.runOrderedFederationPipeline({members:[{key:'A'},{key:'E'},{key:'M'}],
  prepare:async member=>{if(member.key==='E')throw sourceError;if(member.key==='A')await gate.promise;return member.key;},
  load:async(member,value)=>{parsed.push(member.key);return value;},onFailed:(member,error)=>failed.push([member.key,error]),
 });
 await tick();assert.deepEqual(parsed,[]);assert.deepEqual(failed,[]);gate.resolve();
 assert.deepEqual(await pending,['A','M']);assert.deepEqual(parsed,['A','M']);assert.equal(failed[0][0],'E');assert.equal(failed[0][1],sourceError);
});
