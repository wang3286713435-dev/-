import test from 'node:test';
import assert from 'node:assert/strict';
import {readGeometryArtifact} from '../src/viewer-download.mjs';
import {createVerifiedGeometryCache} from '../src/viewer-geometry-cache.mjs';
test('an authorized verified cache hit skips the geometry request and reports real cached byte progress',async()=>{
 const bytes=new Uint8Array([1,2,3]).buffer,events=[];
 const cache={async get(d){assert.equal(d.authorized,true);assert.equal(d.sizeBytes,3);return bytes;},async put(){throw Error('a hit is not rewritten');}};
 const result=await readGeometryArtifact({fetchArtifact:()=>{throw Error('cached geometry must not be downloaded again');},path:'/model.frag',expectedBytes:3,expectedSha256:'a'.repeat(64),authorized:true,cache,onProgress:p=>events.push(p)});
 assert.equal(result,bytes);assert.deepEqual(events,[{loaded:3,total:3,cached:true}]);
});

test('a verified network download commits once, survives cache recreation and needs no second geometry request',async()=>{
 const rows=new Map(),store={async get(k){return rows.get(k);},async put(r){rows.set(r.key,r);},async list(){return [...rows.values()];},async delete(k){rows.delete(k);},close(){}};
 const options={store,now:()=>1000,expiresAt:2000},descriptor={expectedBytes:3,expectedSha256:'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad',authorized:true};let requests=0;
 const fetchArtifact=async()=>{requests++;return new Response('abc');};
 const first=createVerifiedGeometryCache(options);await readGeometryArtifact({...descriptor,fetchArtifact,cache:first});first.dispose();
 const second=createVerifiedGeometryCache(options);const result=await readGeometryArtifact({...descriptor,fetchArtifact,cache:second});
 assert.equal(new TextDecoder().decode(result),'abc');assert.equal(requests,1);assert.equal(second.getState().hits,1);second.dispose();
});

test('unavailable browser storage falls back to the verified network without repeating failed disk access',async()=>{
 let reads=0,requests=0;
 const cache=createVerifiedGeometryCache({store:{async get(){reads++;throw Error('Storage denied');},close(){}},now:()=>1000,expiresAt:2000});
 const options={expectedBytes:3,expectedSha256:'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad',authorized:true,cache,fetchArtifact:async()=>{requests++;return new Response('abc');}};
 assert.equal(new TextDecoder().decode(await readGeometryArtifact(options)),'abc');
 assert.equal(new TextDecoder().decode(await readGeometryArtifact(options)),'abc');
 assert.equal(cache.getState().status,'UNAVAILABLE');assert.equal(requests,2);assert.equal(reads,1);cache.dispose();
});

test('a geometry server that never sends headers times out and aborts its request instead of trapping the loader',async()=>{
 let requestSignal;
 await assert.rejects(readGeometryArtifact({expectedBytes:3,headerTimeoutMs:20,
  fetchArtifact:(_path,{signal})=>{requestSignal=signal;return new Promise(()=>{});}}),error=>error.code==='GEOMETRY_DOWNLOAD_STALLED');
 assert.equal(requestSignal.aborted,true);
});
