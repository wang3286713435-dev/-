import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readGeometryArtifact, readGeometryResponse } from '../src/viewer-download.mjs';

test('known-size streamed output keeps the bytes that were hashed even if a reader reuses its scratch view',async()=>{
 let part=0;const scratch=new Uint8Array(2),response={ok:true,headers:{get:()=>null},body:{getReader:()=>({
  async read(){if(part===2)return{done:true};scratch.set(part++===0?[1,2]:[3,4]);return{done:false,value:scratch};},releaseLock(){},cancel(){}})}};
 const result=await readGeometryResponse(response,{expectedBytes:4});assert.deepEqual([...new Uint8Array(result)],[1,2,3,4]);
});

test('a stalled geometry body is cancelled and produces a retryable error instead of an endless download',async()=>{
 let cancelled=0;const response=new Response(new ReadableStream({cancel(){cancelled++;}}));let timer;
 try{await assert.rejects(Promise.race([readGeometryResponse(response,{expectedBytes:3,idleTimeoutMs:15}),new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error('reader never enforced its idle deadline')),120);})]),{code:'GEOMETRY_DOWNLOAD_STALLED'});}
 finally{clearTimeout(timer);}
 assert.equal(cancelled,1);
});

const digest = (bytes) => createHash('sha256').update(bytes).digest('hex');

test('manifest-bound geometry rejects same-length altered bytes before returning a model buffer', async () => {
  const source = new Uint8Array([1, 2, 3, 4]);
  await assert.rejects(readGeometryResponse(new Response(new Uint8Array([1, 2, 3, 5])), {
    expectedBytes: source.byteLength, expectedSha256: digest(source),
  }), { code: 'GEOMETRY_CHECKSUM_MISMATCH' });
});

test('bound geometry hashes every streamed chunk while preserving byte progress', async () => {
  const chunks = [new Uint8Array([1, 2]), new Uint8Array([3, 4])];
  const events = [];
  const response = new Response(new ReadableStream({ start(controller) {
    for (const chunk of chunks) controller.enqueue(chunk);
    controller.close();
  } }));
  const buffer = await readGeometryResponse(response, { expectedBytes: 4,
    expectedSha256: digest(new Uint8Array([1, 2, 3, 4])), onProgress: (event) => events.push(event) });
  assert.deepEqual([...new Uint8Array(buffer)], [1, 2, 3, 4]);
  assert.deepEqual(events, [{ loaded: 2, total: 4 }, { loaded: 4, total: 4 }]);
});

test('explicit missing or malformed geometry digest cannot silently disable the sample binding', async () => {
  for (const expectedSha256 of [null, '', 'a'.repeat(63), 'g'.repeat(64), 0]) {
    await assert.rejects(readGeometryResponse(new Response(new Uint8Array([1])), { expectedSha256 }),
      { code: 'GEOMETRY_CHECKSUM_INVALID' });
  }
});

test('aborting a bound hanging geometry stream settles and cancels its reader', { timeout: 1000 }, async () => {
  let cancelled = 0;
  const controller = new AbortController();
  const response = new Response(new ReadableStream({ cancel() { cancelled++; } }));
  const pending = readGeometryResponse(response, { expectedSha256: digest(new Uint8Array([1])), signal: controller.signal });
  controller.abort();
  await assert.rejects(pending, { name: 'AbortError' });
  assert.equal(cancelled, 1);
});

test('bound geometry retains its size and stream-availability guards', async () => {
  const bytes = new Uint8Array([1, 2, 3, 4]);
  await assert.rejects(readGeometryResponse(new Response(bytes), { expectedBytes: 3, expectedSha256: digest(bytes) }),
    /大小与产物清单不一致/);
  let fallbackCalled = false;
  await assert.rejects(readGeometryResponse({ ok: true, headers: new Headers(), body: null,
    arrayBuffer() { fallbackCalled = true; return bytes.buffer; } }, { expectedSha256: digest(bytes) }),
  { code: 'GEOMETRY_STREAM_UNAVAILABLE' });
  assert.equal(fallbackCalled, false);
});

test('compressed transfer length never becomes a false decoded geometry total', async () => {
  const response = new Response(new Uint8Array([1, 2, 3, 4]), { headers: { 'content-length': '2', 'content-encoding': 'gzip' } });
  const events = [];
  const bytes = await readGeometryResponse(response, { onProgress: (event) => events.push(event) });
  assert.equal(bytes.byteLength, 4);
  assert.equal(events[0].total, undefined);
});

test('download reports actual bytes and rejects an incomplete manifest-bound stream', async () => {
  const events = [];
  const bytes = await readGeometryResponse(new Response(new Uint8Array([1, 2, 3, 4])), { expectedBytes: 4, onProgress: (event) => events.push(event) });
  assert.equal(bytes.byteLength, 4);
  assert.deepEqual(events, [{ loaded: 4, total: 4 }]);
  await assert.rejects(readGeometryResponse(new Response(new Uint8Array([1, 2])), { expectedBytes: 4 }), /下载不完整/);
});


test('geometry first-response timeout reports its stage and aborts the fetch', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let requestedSignal;
  const pending = readGeometryArtifact({
    path: '/models/A/assets/model.frag', headerTimeoutMs: 30_000,
    fetchArtifact(_path, { signal }) {
      requestedSignal = signal;
      return new Promise(() => {});
    },
  });
  const rejected = assert.rejects(pending, {
    code: 'GEOMETRY_DOWNLOAD_STALLED', reasonCode: 'GEOMETRY_RESPONSE_TIMEOUT',
  });
  await Promise.resolve();
  t.mock.timers.tick(29_999);
  assert.equal(requestedSignal.aborted, false);
  t.mock.timers.tick(1);
  await rejected;
  assert.equal(requestedSignal.aborted, true);
});

test('geometry body idle timeout retains received progress and cancels the interrupted stream', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  let cancelled = 0;
  let resolveProgress;
  const firstProgress = new Promise((resolve) => { resolveProgress = resolve; });
  const response = new Response(new ReadableStream({
    start(controller) { controller.enqueue(new Uint8Array([1])); },
    cancel() { cancelled++; },
  }));
  const pending = readGeometryResponse(response, { expectedBytes: 3, onProgress: resolveProgress });
  const rejected = assert.rejects(pending, {
    code: 'GEOMETRY_DOWNLOAD_STALLED', reasonCode: 'GEOMETRY_BODY_IDLE_TIMEOUT',
  });
  assert.deepEqual(await firstProgress, { loaded: 1, total: 3 });
  t.mock.timers.tick(29_999);
  assert.equal(cancelled, 0);
  t.mock.timers.tick(1);
  await rejected;
  assert.equal(cancelled, 1);
});

function stalledBoundTransfer(fetchTail, options = {}, firstHeaders) {
  const all = Uint8Array.of(10, 20, 30, 40, 50);
  const controller = new AbortController();
  const calls = [], progress = [];
  const firstPart = Promise.withResolvers();
  let cancelled = false;
  const result = readGeometryArtifact({
    path: '/fixed/geometry/content', authorized: true, allowRangeResume: true,
    expectedBytes: all.length, expectedSha256: digest(all), signal: controller.signal,
    fetchArtifact(path, request) {
      calls.push({ path, start: request.rangeStart });
      if (calls.length === 1) return new Response(new ReadableStream({
        start(stream) { stream.enqueue(all.slice(0, 2)); },
        cancel() { cancelled = true; },
      }),{headers:firstHeaders});
      return fetchTail(all, request);
    },
    onProgress(event) { progress.push(event.loaded); firstPart.resolve(); },
    ...options,
  });
  return { all, result, firstPart: firstPart.promise, calls, progress, controller, cancelled: () => cancelled };
}

test('an opted-in bound transfer keeps its prefix and requests exactly the missing tail on body idle', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const run = stalledBoundTransfer((all) => new Response(all.slice(2), {
    status: 206, headers: { 'content-range': 'bytes 2-4/5', 'content-length': '3' },
  }));
  await run.firstPart;
  t.mock.timers.tick(30_000);
  assert.deepEqual(new Uint8Array(await run.result), run.all);
  assert.deepEqual(run.progress, [2, 5]);
  assert.deepEqual(run.calls, [{path:'/fixed/geometry/content',start:undefined},{path:'/fixed/geometry/content',start:2}]);
  assert.equal(run.cancelled(), true);
});

test('an idle stream before its first byte or after its stated last byte cannot resume', async(t)=>{
  t.mock.timers.enable({apis:['setTimeout']});
  for(const prefix of [Uint8Array.of(),Uint8Array.of(10,20,30)]) {
    const progressed=Promise.withResolvers();
    let requests=0;
    const result=readGeometryArtifact({path:'/bound',authorized:true,allowRangeResume:true,expectedBytes:3,
      expectedSha256:digest(Uint8Array.of(10,20,30)),onProgress:()=>progressed.resolve(),
      fetchArtifact(){requests++;return new Response(new ReadableStream({start(c){c.enqueue(prefix);}}));}});
    const rejected=assert.rejects(result,{reasonCode:'GEOMETRY_BODY_IDLE_TIMEOUT'});
    await progressed.promise; t.mock.timers.tick(30_000); await rejected;
    assert.equal(requests,1);
  }
});

test('resumption rejects a byte-perfect suffix unless its HTTP partial response binds this range', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const headers = { 'content-range':'bytes 2-4/5','content-length':'3' };
  for (const [status, rangeHeaders] of [
    [200, headers], [206, {}], [206, {...headers,'content-range':'bytes 0-2/5'}],
    [206,{...headers,'content-range':'bytes 2-4/6'}], [206,{...headers,'content-range':'bytes 2-3/5'}],
    [206,{...headers,'content-length':'2'}], [206,{...headers,'content-encoding':'gzip'}],
  ]) {
    const run=stalledBoundTransfer(all=>new Response(all.slice(2),{status,headers:rangeHeaders}));
    const rejected=assert.rejects(run.result, {code:'VIEWER_INVALID_DATA'});
    await run.firstPart; t.mock.timers.tick(30_000);
    await rejected;
    assert.equal(run.calls.length,2);
    assert.deepEqual(run.progress,[2]);
  }
});

test('cancellation when initial headers arrive closes the body without any range request', async () => {
  const controller=new AbortController();
  let requests=0,cancelled=0;
  const result=readGeometryArtifact({
    fetchArtifact() {
      requests++;
      controller.abort();
      return new Response(new ReadableStream({ cancel(){cancelled++;} }));
    },
    path:'/fixed/geometry/content',allowRangeResume:true,authorized:true,expectedBytes:3,
    expectedSha256:digest(Uint8Array.of(1,2,3)),signal:controller.signal,
  });
  await assert.rejects(result,{name:'AbortError'});
  assert.equal(requests,1);
  assert.equal(cancelled,1);
});

test('a valid partial HTTP response is still rejected for early EOF, excess bytes or wrong full SHA', async (t) => {
  t.mock.timers.enable({apis:['setTimeout']});
  for(const [tail,error] of [
    [[30,40],/下载不完整/], [[30,40,50,60],/大小与产物清单不一致/],
    [[30,40,51],{code:'GEOMETRY_CHECKSUM_MISMATCH'}],
  ]) {
    const run=stalledBoundTransfer(()=>new Response(Uint8Array.from(tail),{
      status:206,headers:{'content-range':'bytes 2-4/5'},
    }));
    const rejected=assert.rejects(run.result,error);
    await run.firstPart; t.mock.timers.tick(30_000); await rejected;
    assert.equal(run.calls.length,2);
  }
});

test('resumed transfer may stall once more but cannot request a second range', async (t) => {
  t.mock.timers.enable({apis:['setTimeout']});
  let tailCancelled=0;
  const run=stalledBoundTransfer(()=>new Response(new ReadableStream({
    start(c){c.enqueue(Uint8Array.of(30));}, cancel(){tailCancelled++;},
  }),{status:206,headers:{'content-range':'bytes 2-4/5'}}));
  const rejected=assert.rejects(run.result,{reasonCode:'GEOMETRY_BODY_IDLE_TIMEOUT'});
  await run.firstPart; t.mock.timers.tick(30_000);
  await new Promise(resolve=>setImmediate(resolve));
  assert.deepEqual(run.progress,[2,3]); t.mock.timers.tick(30_000);
  await rejected;
  assert.equal(tailCancelled,1);
  assert.equal(run.calls.length,2);
});

test('unbound, unauthorized or not opted-in transfers never resume a partial body', async(t)=>{
  t.mock.timers.enable({apis:['setTimeout']});
  for(const condition of [{allowRangeResume:false},{authorized:false},{expectedSha256:undefined},{expectedBytes:undefined}]) {
    const run=stalledBoundTransfer(()=>assert.fail('unexpected continuation'),condition);
    const rejected=assert.rejects(run.result,{reasonCode:'GEOMETRY_BODY_IDLE_TIMEOUT'});
    await run.firstPart; t.mock.timers.tick(30_000); await rejected;
    assert.equal(run.calls.length,1);
  }
});

test('cancelling while range headers are in flight aborts the same attempt and closes a late body', async(t)=>{
  t.mock.timers.enable({apis:['setTimeout']});
  const tailOpen=Promise.withResolvers(), headers=Promise.withResolvers();
  let closed=0;
  const run=stalledBoundTransfer((_all,{signal})=>{tailOpen.resolve(signal);return headers.promise;});
  const rejected=assert.rejects(run.result,{name:'AbortError'});
  await run.firstPart; t.mock.timers.tick(30_000);
  const tailSignal=await tailOpen.promise;
  run.controller.abort();
  await rejected;
  assert.equal(tailSignal.aborted,true);
  headers.resolve(new Response(new ReadableStream({cancel(){closed++;}})));
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(closed,1);
  assert.deepEqual(run.progress,[2]);
  assert.equal(run.calls.length,2);
});

test('a slow transfer that keeps making progress needs no additional requests', async(t)=>{
  t.mock.timers.enable({apis:['setTimeout']});
  const all=Uint8Array.of(7,8,9), progress=[], first=Promise.withResolvers();
  let stream,requests=0;
  const result=readGeometryArtifact({path:'/fixed/geometry/content',expectedBytes:3,expectedSha256:digest(all),
    allowRangeResume:true,authorized:true,onProgress:e=>{progress.push(e.loaded);first.resolve();},
    fetchArtifact(){requests++;return new Response(new ReadableStream({start(c){stream=c;c.enqueue(all.slice(0,1));}}));}});
  await first.promise;
  for(const index of [1,2]){
    t.mock.timers.tick(29_000);
    stream.enqueue(all.slice(index,index+1));
    await new Promise(resolve=>setImmediate(resolve));
  }
  stream.close();
  assert.deepEqual(new Uint8Array(await result),all);
  assert.deepEqual(progress,[1,2,3]);
  assert.equal(requests,1);
});

test('the reader only resumes its own idle timer, not a transport failure with the same code', async()=>{
  const reason=Object.assign(new Error('upstream read failed'),{reasonCode:'GEOMETRY_BODY_IDLE_TIMEOUT',code:'GEOMETRY_DOWNLOAD_STALLED'});
  let stream,requests=0;
  const result=readGeometryArtifact({path:'/bound',authorized:true,allowRangeResume:true,expectedBytes:3,
    expectedSha256:digest(Uint8Array.of(1,2,3)), onProgress(){stream.error(reason);},
    fetchArtifact(){requests++;return new Response(new ReadableStream({start(c){stream=c;c.enqueue(Uint8Array.of(1));}}));}});
  await assert.rejects(result,err=>err===reason);
  assert.equal(requests,1);
});

test('a body rejection without any reason is not a reader idle expiry', async()=>{
  let stream,requests=0;
  const result=readGeometryArtifact({path:'/bound',authorized:true,allowRangeResume:true,expectedBytes:3,
    expectedSha256:digest(Uint8Array.of(1,2,3)),onProgress(){stream.error();},
    fetchArtifact(){requests++;return new Response(new ReadableStream({start(c){stream=c;c.enqueue(Uint8Array.of(1));}}));}});
  assert.equal(await result.then(()=>false,()=>true),true);
  assert.equal(requests,1);
});

test('a decoded offset from a visibly compressed initial response is not used as a range offset',async t=>{
  t.mock.timers.enable({apis:['setTimeout']});
  const run=stalledBoundTransfer(()=>assert.fail('unexpected continuation'),{},{'content-encoding':'gzip'});
  const rejected=assert.rejects(run.result,{reasonCode:'GEOMETRY_BODY_IDLE_TIMEOUT'});
  await run.firstPart; t.mock.timers.tick(30_000); await rejected;
  assert.equal(run.calls.length,1);
});

test('range HTTP failures retain the exact HTTP status without a further read or retry',async t=>{
  t.mock.timers.enable({apis:['setTimeout']});
  for(const status of [401,403,409,410,416,503]){
    let cancelled=0;
    const run=stalledBoundTransfer(()=>new Response(new ReadableStream({cancel(){cancelled++;}}),{status}));
    const rejected=assert.rejects(run.result,{code:'VIEWER_HTTP_READ_FAILED',status});
    await run.firstPart; t.mock.timers.tick(30_000); await rejected;
    assert.equal(run.calls.length,2);
    assert.equal(cancelled,1);
    assert.deepEqual(run.progress,[2]);
  }
});
