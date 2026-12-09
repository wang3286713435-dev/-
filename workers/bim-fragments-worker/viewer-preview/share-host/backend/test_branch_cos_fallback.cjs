const {test}=require('node:test'),assert=require('node:assert/strict'),vm=require('node:vm'),fs=require('node:fs'),path=require('node:path');
const bootstrap=fs.readFileSync(path.join(__dirname,'branch-cos-fallback.js'),'utf8');
const base='https://viewer.example/p/share/b/abcd/';
function prepare(native) {
 const window={fetch:native};
 vm.runInNewContext(bootstrap,{document:{baseURI:base},window,URL,Request,Response,ReadableStream,Headers});
 return window.fetch;
}
test('CORS or unavailable COS retries fixed same-origin route, preserving auth',async()=>{
 const seen=[];
 const fetch=prepare(async (req,opts)=>{
   seen.push([new URL(req instanceof Request?req.url:req,base).href,opts]);
   if(seen.length===1)throw Error('network');
   return new Response('correct');
 });
 assert.equal(await(await fetch('assets/model.frag',{redirect:'error'})).text(),'correct');
 assert.equal(seen[0][1].redirect,'follow');
 assert.equal(seen[1][0],base+'assets/model.frag?delivery=local');
 assert.equal(seen[1][1].credentials,'same-origin');assert.equal(seen[1][1].redirect,'error');
});
test('interrupted decoded cloud bytes resume once from local with exact offset',async()=>{
 let c=0,n=0;
 const fetch=prepare(async(req,opt)=>{
   if(++c===1){
    const response=new Response(new ReadableStream({pull(controller){if(n++===0)controller.enqueue(Uint8Array.of(1,2));else controller.error(Error('interrupted'));}}));
    Object.defineProperties(response,{url:{value:'https://zhuoyu-viewer-preview-1410265976.cos.ap-guangzhou.myqcloud.com/test'},redirected:{value:true}});
    return response;
   }
   assert.equal(opt.headers.get('range'),'bytes=2-');
   return new Response(Uint8Array.of(3,4),{status:206,headers:{'Content-Range':'bytes 2-3/4'}});
 });
 assert.deepEqual([...new Uint8Array(await(await fetch('assets/model.frag')).arrayBuffer())],[1,2,3,4]);assert.equal(c,2);
});
test('non-model API, local 403, and cancellation do not trigger a second request',async()=>{
 let calls=0;
 const get=prepare(async()=>{calls++;return new Response('',{status:403});});
 assert.equal((await get('team/authorize',{method:'POST'})).status,403);
 assert.equal((await get('assets/model.frag')).status,403);
 const ctrl=new AbortController();ctrl.abort();
 const abort=prepare(async()=>{calls++;throw Error('aborted');});
 await assert.rejects(abort('assets/model.frag',{signal:ctrl.signal}),/aborted/);assert.equal(calls,3);
});
test('multi-model federation asset paths for arbitrary discipline keys fall back cleanly',async()=>{
 const seen=[];
 const fetch=prepare(async(req,opts)=>{
  seen.push([new URL(req instanceof Request?req.url:req,base).href,opts]);
  if(seen.length===1)throw Error('cos blocked');
  return new Response('fed-ok');
 });
 assert.equal(await(await fetch('models/AXIS2425/assets/model.frag')).text(),'fed-ok');
 assert.equal(seen[1][0],base+'models/AXIS2425/assets/model.frag?delivery=local');
});
