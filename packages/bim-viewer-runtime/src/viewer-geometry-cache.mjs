import { sha256Hex } from './viewer-sha256.mjs';

const cacheError=()=>new Error('本机模型缓存暂不可用');
/** Blob data and small metadata are separate, so pruning never loads model bytes. */
function browserStore(indexedDB){
 let opening=null,closed=false;
 const open=()=>opening??=new Promise((resolve,reject)=>{
  let done=false,request;const finish=(error,db)=>{if(done){db?.close();return;}done=true;clearTimeout(timer);error?reject(error):resolve(db);};
  const timer=setTimeout(()=>finish(cacheError()),5000);
  try{request=indexedDB.open('zhuoyu-viewer-verified-geometry-v1',1);}catch{finish(cacheError());return;}
  request.onupgradeneeded=()=>{const db=request.result;for(const n of ['metadata','blobs'])if(!db.objectStoreNames.contains(n))db.createObjectStore(n);};
  request.onerror=request.onblocked=()=>finish(cacheError());
  request.onsuccess=()=>{const db=request.result;db.onversionchange=()=>db.close();if(closed){db.close();finish(cacheError());}else finish(null,db);};
 });
 const run=async(mode,action)=>{
  if(closed)throw cacheError();const db=await open();if(closed)throw cacheError();
  return new Promise((resolve,reject)=>{
   let tx,value,done=false;const finish=error=>{if(done)return;done=true;clearTimeout(timer);error?reject(error):resolve(value);};
   const timer=setTimeout(()=>{try{tx?.abort();}catch{}finish(cacheError());},5000);
   try{tx=db.transaction(['metadata','blobs'],mode);tx.oncomplete=()=>finish();tx.onerror=tx.onabort=()=>finish(cacheError());action(tx,v=>{value=v;});}catch{finish(cacheError());}
  });
 };
 return {get:key=>run('readonly',(tx,set)=>{let meta,blob;const a=tx.objectStore('metadata').get(key),b=tx.objectStore('blobs').get(key);a.onsuccess=()=>{meta=a.result;set(meta?{...meta,blob}:null);};b.onsuccess=()=>{blob=b.result;set(meta?{...meta,blob}:null);};}),
  list:()=>run('readonly',(tx,set)=>{const r=tx.objectStore('metadata').getAll();r.onsuccess=()=>set(r.result);}),
  put:record=>run('readwrite',tx=>{const {blob,...meta}=record;tx.objectStore('metadata').put(meta,record.key);tx.objectStore('blobs').put(blob,record.key);}),
  delete:key=>run('readwrite',tx=>{tx.objectStore('metadata').delete(key);tx.objectStore('blobs').delete(key);}),
  close(){closed=true;opening?.then(db=>db.close()).catch(()=>{});}};
}

/** Only a freshly authorized, SHA-bound request may reuse bytes. No token or URL
 * is stored. Transactions commit before load is declared prepared. Storage failure
 * is best-effort; it never blocks the network fallback or creates a retry loop. */
export function createVerifiedGeometryCache({store,indexedDB=globalThis.indexedDB,now=Date.now,expiresAt=Infinity,maxBytes=128*1024*1024,maxEntries=64,maxAgeMs=7*86400000}={}){
 if(!Number.isSafeInteger(maxBytes)||maxBytes<1||!Number.isSafeInteger(maxEntries)||maxEntries<1)throw new TypeError('Invalid model cache bounds');
 store??=indexedDB?browserStore(indexedDB):null;
 let queue=Promise.resolve(),disposed=false,unavailable=!store,hits=0,misses=0,writes=0,errors=0,corrupt=0;
 const hasSize=d=>d?.sizeBytes!==undefined;
 const validSize=s=>Number.isSafeInteger(s)&&s>0&&s<=maxBytes;
 const valid=d=>!disposed&&!unavailable&&d?.authorized===true&&typeof d.sha256==='string'&&/^[a-f0-9]{64}$/.test(d.sha256)&&(!hasSize(d)||validSize(d.sizeBytes))&&expiresAt>now();
 const key=d=>hasSize(d)?`${d.sha256}:${d.sizeBytes}`:`sha256:${d.sha256}`;
 const ordered=fn=>{const result=queue.then(fn,fn);queue=result.catch(()=>{});return result;};
 const remove=async k=>{try{await store.delete(k);}catch{errors++;}};
 const hash=buffer=>sha256Hex(buffer);
 return Object.freeze({getState:()=>Object.freeze({status:disposed?'DISPOSED':unavailable?'UNAVAILABLE':'AVAILABLE',hits,misses,writes,errors,corrupt,maxBytes,maxEntries}),
  get(d,{signal}={}){
   signal?.throwIfAborted();if(!valid(d)){misses++;return Promise.resolve(null);}
   return ordered(async()=>{
    signal?.throwIfAborted();if(!valid(d)){misses++;return null;}
    try{
     const r=await store.get(key(d));signal?.throwIfAborted();
     const expectedSize=hasSize(d)?d.sizeBytes:r?.sizeBytes;
     if(!r||r.expiresAt<=now()||!validSize(expectedSize)||r.sizeBytes!==expectedSize||r.sha256!==d.sha256||r.blob?.size!==expectedSize||typeof r.blob?.arrayBuffer!=='function'){
      if(r)await remove(key(d));misses++;return null;
     }
     const bytes=await r.blob.arrayBuffer();signal?.throwIfAborted();
     const actualSha=await hash(bytes);signal?.throwIfAborted();
     if(bytes.byteLength!==expectedSize||actualSha!==d.sha256){corrupt++;misses++;await remove(key(d));return null;}
     // Touching the LRU cannot make a verified cache hit fail.
     try{await store.put({...r,lastUsed:now()});}catch{errors++;}
     signal?.throwIfAborted();hits++;return bytes;
    }catch(error){signal?.throwIfAborted();errors++;unavailable=true;misses++;return null;}
   });
  },
  put(d,bytes,{signal}={}){
   signal?.throwIfAborted();if(!valid(d)||!(bytes instanceof ArrayBuffer)||!validSize(bytes.byteLength)||(hasSize(d)&&bytes.byteLength!==d.sizeBytes))return Promise.resolve(false);
   const sizeBytes=hasSize(d)?d.sizeBytes:bytes.byteLength;
   return ordered(async()=>{
    signal?.throwIfAborted();if(!valid(d))return false;
    const actualSha=await hash(bytes);signal?.throwIfAborted();
    if(actualSha!==d.sha256){corrupt++;return false;}
    try{
     const current=now(),records=await store.list();signal?.throwIfAborted();let used=0,count=0;
     const keep=[];
     for(const r of records){
      if(r.key===key(d))continue;
      if(r.expiresAt<=current||!Number.isSafeInteger(r.sizeBytes)||r.sizeBytes<1){await store.delete(r.key);continue;}
      used+=r.sizeBytes;count++;keep.push(r);
     }
     keep.sort((a,b)=>(a.lastUsed??0)-(b.lastUsed??0));
     while(keep.length&&(used+sizeBytes>maxBytes||count+1>maxEntries)){const r=keep.shift();await store.delete(r.key);used-=r.sizeBytes;count--;}
     signal?.throwIfAborted();if(used+sizeBytes>maxBytes||count+1>maxEntries)return false;
     await store.put({key:key(d),sha256:d.sha256,sizeBytes,lastUsed:current,expiresAt:Math.min(expiresAt,current+maxAgeMs),blob:new Blob([bytes],{type:'application/octet-stream'})});
     writes++;return true;
    }catch(error){signal?.throwIfAborted();errors++;return false;}
   });
  },
  dispose(){if(disposed)return;disposed=true;store?.close?.();},
 });
}
