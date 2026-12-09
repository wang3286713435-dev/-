import assert from 'node:assert/strict';
import test from 'node:test';
import {createHash} from 'node:crypto';
import {createServer} from 'node:http';
import {once} from 'node:events';
import {canReadSelectedPropertyRecords} from '../src/viewer-property-record-authority.mjs';

const sha = value => createHash('sha256').update(value).digest('hex');
const geometry = new Uint8Array([1, 2, 3]).buffer;
function setup(change = {}) {
  const geom = sha(new Uint8Array(geometry)), props = sha('canonical'), set = sha('one fixed set');
  const manifest = {manifestSchemaVersion:'bim-lw-artifact-set/3', artifactSetDigest:set,
    converter:{name:'THAT_OPEN_FRAGMENTS', version:'3.4.7',workerBuildId:'sha256:57f1e1865ffbe1d1a47a864cdf212c04c8dce29443175547a8dcd1f02299893c'},
    configHash:'a5865e5bd100d1a13196f94bf06789d9ffeee88a5cf8c0aeada3cce954237b7a',
    payloads:[{slot:'FRAGMENTS_MODEL',sizeBytes:3,checksum:geom},{slot:'PROPERTIES',sizeBytes:9,checksum:props}], ...change};
  const bytes = new TextEncoder().encode(JSON.stringify(manifest));
  const request = {surface:'collaboration', properties:'/fixed/property',fragmentSizeBytes:3,propertiesSizeBytes:9,
    allowedActions:['VIEW_MODEL','VIEW_COMPONENT_PROPERTIES'],
    propertyRecordProof:{manifest:'/fixed/manifest',manifestSizeBytes:bytes.length,manifestSha256:sha(bytes),fragmentSha256:geom,propertiesSha256:props,artifactSetDigest:set}};
  const calls=[];
  const fetchArtifact = async (url, options={}) => {
    calls.push([url,options.propertyWitness?'GET 0-0':'GET']);
    return url===request.propertyRecordProof.manifest ? new Response(bytes) : new Response(new Uint8Array([123]),
      {status:206,headers:{'Content-Type':'application/json','Content-Range':'bytes 0-0/9'}});
  };
  return {request, geometry, calls, fetchArtifact,signal:new AbortController().signal};
}
test('authorizes one selected click with a single bound one-byte range, independent of Content-Length',async()=>{
  const f=setup(), original=f.fetchArtifact, seen=[];
  f.fetchArtifact=(url,options)=>{
    if(url!==f.request.properties)return original(url,options);
    seen.push(url);
    assert.equal(options.propertyWitness,true);
    return new Response(new Uint8Array([123]),{status:206,headers:{'Content-Type':'application/json','Content-Range':'bytes 0-0/9'}});
  };
  assert.equal(await canReadSelectedPropertyRecords(f),true);
  assert.deepEqual(seen,['/fixed/property']);
});

test('an ignored Range (including a 200 JSON response) or wrong MIME is cancelled without reading a whole body',async()=>{
  for(const [status,type,redirected] of [[200,'application/json',false],[206,'text/html',false],[206,'application/json',true]]){
  const f=setup(), original=f.fetchArtifact;
  let cancelled=false;
  f.fetchArtifact=(url,o)=>o.propertyWitness ? {status,redirected,headers:new Headers({'Content-Type':type,'Content-Range':'bytes 0-0/9'}),
    body:{getReader(){assert.fail('unbounded body read')},cancel(){cancelled=true;return new Promise(()=>{});}}}:original(url,o);
  await assert.rejects(canReadSelectedPropertyRecords(f),/INSPECTION_FETCH_FAILED/);
  assert.equal(cancelled,true);
  }
});

test('a previous good click is not a grant for the next one; no full property GET on authorization failure',async()=>{
  for(const status of [401,403,404,409,410]){
    const f=setup();
    assert.equal(await canReadSelectedPropertyRecords(f),true);
    f.fetchArtifact=(url,opts)=>{assert.equal(url,'/fixed/property');assert.equal(opts.propertyWitness,true);return new Response(null,{status});};
    await assert.rejects(canReadSelectedPropertyRecords(f),e=>e.status===status);
  }
});

test('a missing loaded geometry buffer is a binding failure, not a successful cache lookup',async()=>{
  const f=setup();
  await assert.rejects(canReadSelectedPropertyRecords({...f,geometry:undefined}),/INSPECTION_BINDING_MISMATCH/);
});
test('a changed manifest, set, geometry or properties checksum fails closed before any property-slot call',async()=>{
  for(const field of ['manifestSha256','artifactSetDigest','fragmentSha256','propertiesSha256']){
    const f=setup();
    f.request.propertyRecordProof[field]=sha('changed');
    await assert.rejects(canReadSelectedPropertyRecords(f),/INSPECTION_BINDING_MISMATCH/);
    assert.deepEqual(f.calls,[['/fixed/manifest','GET']]);
  }
  const f=setup();
  await assert.rejects(canReadSelectedPropertyRecords({...f, geometry:new Uint8Array([3,2,1]).buffer}),/INSPECTION_BINDING_MISMATCH/);
});
test('an unfamiliar producing image retains the canonical sidecar flow; geometry-only grants do not fetch',async()=>{
  const f=setup({converter:{name:'THAT_OPEN_FRAGMENTS',version:'3.4.7',workerBuildId:'different-image'}});
  assert.equal(await canReadSelectedPropertyRecords(f),false);
  assert.deepEqual(f.calls,[['/fixed/manifest','GET']]);
  const limited=setup();
  limited.request.allowedActions=['VIEW_MODEL'];
  assert.equal(await canReadSelectedPropertyRecords(limited),false);
  assert.deepEqual(limited.calls,[]);
});
test('a successful range must identify the authorized interval and the exact full length, not a partial or unspecified object',async()=>{
  for (const range of [undefined,'bytes 1-1/9','bytes 0-1/9','bytes 0-0/8','bytes 0-0/*','bytes 0-0/9, bytes 0-0/9']){
    const f=setup(), before=f.fetchArtifact;
    f.fetchArtifact=(url,o)=>o.propertyWitness?new Response(new Uint8Array([123]),{status:206,headers:{'Content-Type':'application/json',...(range?{'Content-Range':range}:{})}}):before(url,o);
    await assert.rejects(canReadSelectedPropertyRecords(f),/INSPECTION_SIZE_MISMATCH/);
  }
});
test('even an exact 206 cannot authorize an empty, oversized, interrupted or absent body',async()=>{
  const headers={'Content-Type':'application/json','Content-Range':'bytes 0-0/9'};
  for(const chunks of [[],[new Uint8Array(2)],[new Uint8Array(1),new Uint8Array(1)],null,'interrupted']){
    const f=setup(),original=f.fetchArtifact;
    const body=chunks===null?null:new ReadableStream({start(c){
      if(chunks==='interrupted'){c.enqueue(new Uint8Array(1));c.error(Error('wire interrupted'));return;}
      for(const chunk of chunks)c.enqueue(chunk);
      c.close();
    }});
    f.fetchArtifact=(url,o)=>o.propertyWitness?new Response(body,{status:206,headers}):original(url,o);
    await assert.rejects(canReadSelectedPropertyRecords(f));
  }
});
test('one byte without EOF does not grant access; changing selection immediately abandons the pending read',async()=>{
  const f=setup(), original=f.fetchArtifact, controller=new AbortController();
  f.signal=controller.signal;
  let reading, cancelled=false;
  const firstRead=new Promise(r=>{reading=r;});
  const body=new ReadableStream({start(c){c.enqueue(new Uint8Array([123]));},pull(){reading();},
    cancel(){cancelled=true;return new Promise(()=>{});}});
  f.fetchArtifact=(url,o)=>o.propertyWitness?new Response(body,{status:206,headers:{
    'Content-Type':'application/json','Content-Range':'bytes 0-0/9'}}):original(url,o);
  const attempt=canReadSelectedPropertyRecords(f);
  await firstRead;
  // Let the first read resolve; this cancels while the second read is waiting for EOF.
  await new Promise(r=>setImmediate(r));
  controller.abort();
  let guard;
  try {
    await assert.rejects(Promise.race([attempt,new Promise((_,reject)=>{guard=setTimeout(()=>reject(Error('body stuck')),250);})]),e=>e.name==='AbortError');
  } finally {clearTimeout(guard);}
  assert.equal(cancelled,true);
});

test('native fetch reads a one-byte chunked 206, never downloads an ignored or denied property response',async(t)=>{
  let mode='ok';
  const seen=[];
  const service=createServer((req,res)=>{
    seen.push([req.method,req.headers.range]);
    if(mode==='denied'){res.writeHead(403);res.end();return;}
    if(mode==='ignored'){res.writeHead(200,{'Content-Type':'application/json'});res.write('ignored');return;}
    res.writeHead(206,{'Content-Type':'application/json; charset=utf-8','Content-Range':'bytes 0-0/9'});
    res.write('{');res.end();
  });
  service.listen(0,'127.0.0.1');await once(service,'listening');
  t.after(()=>{service.closeAllConnections();return new Promise(r=>service.close(r));});
  const f=setup(),original=f.fetchArtifact;
  f.fetchArtifact=(url,o)=>o.propertyWitness ? fetch(`http://127.0.0.1:${service.address().port}/synthetic`,
    {signal:o.signal,redirect:'error',headers:{Range:'bytes=0-0'}}):original(url,o);
  assert.equal(await canReadSelectedPropertyRecords(f),true);
  mode='denied';await assert.rejects(canReadSelectedPropertyRecords(f),e=>e.status===403);
  mode='ignored';await assert.rejects(canReadSelectedPropertyRecords(f),e=>e.status===200);
  assert.deepEqual(seen,Array.from({length:3},()=>['GET','bytes=0-0']));
});

test('the same 15s witness deadline covers the missing EOF, even after a valid response and first byte',async(t)=>{
  const deadline=new AbortController();
  t.mock.method(AbortSignal,'timeout',ms=>{assert.equal(ms,15_000);return deadline.signal;});
  const f=setup(),original=f.fetchArtifact;
  let read, cancelled=false;
  const awaitingBody=new Promise(r=>{read=r;});
  f.fetchArtifact=(url,o)=>o.propertyWitness?new Response(new ReadableStream({
    start(c){c.enqueue(new Uint8Array([123]));},pull(){read();},cancel(){cancelled=true;}
  }),{status:206,headers:{'Content-Type':'application/json','Content-Range':'bytes 0-0/9'}}):original(url,o);
  const attempt=canReadSelectedPropertyRecords(f);
  await awaitingBody;
  await new Promise(r=>setImmediate(r));
  deadline.abort(new DOMException('deadline','TimeoutError'));
  await assert.rejects(attempt,/INSPECTION_READ_TIMEOUT/);
  assert.equal(cancelled,true);
});
