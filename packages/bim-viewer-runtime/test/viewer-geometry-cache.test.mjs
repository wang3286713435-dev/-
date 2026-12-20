import test from 'node:test';
import assert from 'node:assert/strict';
import {createVerifiedGeometryCache} from '../src/viewer-geometry-cache.mjs';
import {createHash} from 'node:crypto';

const bytes=new TextEncoder().encode('abc').buffer,sha='ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad';
function fixture(){const rows=new Map();let reads=0;const store={async get(k){reads++;return rows.get(k);},async put(v){rows.set(v.key,v);},async delete(k){rows.delete(k);},async list(){return [...rows.values()];},close(){}};return{store,rows,reads:()=>reads};}
test('verified complete geometry survives a new cache instance, but authorization is checked before disk access',async()=>{
 const f=fixture(),d={sha256:sha,sizeBytes:3,authorized:true},options={store:f.store,now:()=>1000,expiresAt:10000,maxBytes:20};
 const first=createVerifiedGeometryCache(options);assert.equal(await first.put(d,bytes),true);first.dispose();
 const second=createVerifiedGeometryCache(options);assert.deepEqual(new Uint8Array(await second.get(d)),new Uint8Array(bytes));
 const before=f.reads();assert.equal(await second.get({...d,authorized:false}),null);assert.equal(f.reads(),before);assert.equal(second.getState().hits,1);second.dispose();
});

test('expired or corrupted stored geometry is discarded instead of entering the model loader',async()=>{
 const f=fixture(),d={sha256:sha,sizeBytes:3,authorized:true};let clock=1000;
 const cache=createVerifiedGeometryCache({store:f.store,now:()=>clock,expiresAt:10000,maxAgeMs:100,maxBytes:20});
 await cache.put(d,bytes);clock=1101;assert.equal(await cache.get(d),null);assert.equal(f.rows.size,0);
 clock=1200;await cache.put(d,bytes);const r=[...f.rows.values()][0];r.blob=new Blob(['xyz']);assert.equal(await cache.get(d),null);assert.equal(f.rows.size,0);assert.equal(cache.getState().corrupt,1);cache.dispose();
});

test('committed cache entries evict the least recently used geometry within both byte and entry bounds',async()=>{
 const f=fixture();let clock=1000;
 const cache=createVerifiedGeometryCache({store:f.store,now:()=>clock,expiresAt:10000,maxBytes:6,maxEntries:2});
 const item=text=>{const bytes=new TextEncoder().encode(text).buffer;return{bytes,d:{sha256:createHash('sha256').update(new Uint8Array(bytes)).digest('hex'),sizeBytes:bytes.byteLength,authorized:true}};};
 const a=item('abc'),b=item('def'),c=item('ghi');
 await cache.put(a.d,a.bytes);clock++;await cache.put(b.d,b.bytes);clock++;await cache.get(a.d);clock++;
 await cache.put(c.d,c.bytes);
 assert.equal(await cache.get(b.d),null);assert.equal((await cache.get(a.d)).byteLength,3);assert.equal((await cache.get(c.d)).byteLength,3);
 assert.equal(f.rows.size,2);assert.equal([...f.rows.values()].reduce((n,r)=>n+r.sizeBytes,0),6);cache.dispose();
});

test('expired share authorization does not read disk and quota failures preserve an existing verified entry',async()=>{
 const f=fixture();let clock=1000;
 const cache=createVerifiedGeometryCache({store:f.store,now:()=>clock,expiresAt:2000,maxBytes:20});
 const d={sha256:sha,sizeBytes:3,authorized:true};await cache.put(d,bytes);
 const committed=f.rows.get(`${sha}:3`);f.store.put=async()=>{throw new DOMException('Quota exhausted','QuotaExceededError');};
 assert.equal(await cache.put(d,bytes),false);assert.equal(f.rows.get(`${sha}:3`),committed);
 assert.deepEqual(new Uint8Array(await cache.get(d)),new Uint8Array(bytes));
  clock=2001;const reads=f.reads();assert.equal(await cache.get(d),null);assert.equal(f.reads(),reads);cache.dispose();
});

test('SHA-only descriptors cache verified variable-size artifacts, enforce auth/corruption guards, and track LRU bytes',async()=>{
 const f=fixture();let clock=1000;
 const cache=createVerifiedGeometryCache({store:f.store,now:()=>clock,expiresAt:10000,maxBytes:6,maxEntries:4});
 const entry=text=>{const buf=new TextEncoder().encode(text).buffer;return{buf,d:{sha256:createHash('sha256').update(new Uint8Array(buf)).digest('hex'),authorized:true}};};
 const a=entry('abcd'),b=entry('efg');
 assert.equal(await cache.put(a.d,a.buf),true);
 assert.deepEqual(new Uint8Array(await cache.get(a.d)),new Uint8Array(a.buf));
 assert.equal(await cache.get({...a.d,authorized:false}),null);
 clock++;
 assert.equal(await cache.put(b.d,b.buf),true);
 assert.equal(await cache.get(a.d),null,'evicted when SHA-only entry size pushes past maxBytes');
 assert.deepEqual(new Uint8Array(await cache.get(b.d)),new Uint8Array(b.buf));
 const row=[...f.rows.values()][0];row.blob=new Blob(['zzz']);
 assert.equal(await cache.get(b.d),null);assert.equal(cache.getState().corrupt,1);
 cache.dispose();
});
