#!/usr/bin/env node
// Synthetic GPU acceptance. Launches its own Chrome for Testing, never external CDP.
const fs = require('node:fs/promises'), path = require('node:path'), os = require('node:os');
const http = require('node:http'), crypto = require('node:crypto'), assert = require('node:assert/strict');
const { createRequire } = require('node:module'), { pathToFileURL } = require('node:url');
const root = path.resolve(__dirname, '../../..');
const previewRequire = createRequire(path.join(root, 'workers/bim-fragments-worker/viewer-preview/package.json'));
const { chromium } = require('playwright');
const capsPath = path.join(root, 'packages/bim-viewer-runtime/src/viewer-section-caps.mjs');
const hash = bytes => crypto.createHash('sha256').update(bytes).digest('hex');

function harness() { return `
import * as THREE from 'three';
import {createViewerSectionCaps} from ${JSON.stringify(capsPath)};
const W=600,H=400, errors=[];
const renderer=new THREE.WebGLRenderer({antialias:false,stencil:true,preserveDrawingBuffer:true});
renderer.setPixelRatio(1);renderer.setSize(W,H);renderer.localClippingEnabled=true;
renderer.debug.onShaderError=(gl,program,vs,fs)=>errors.push({program:gl.getProgramInfoLog(program),vertex:gl.getShaderInfoLog(vs),fragment:gl.getShaderInfoLog(fs)});
document.body.append(renderer.domElement);
const scene=new THREE.Scene();scene.background=new THREE.Color('#112233');
scene.add(new THREE.AmbientLight(0xffffff,2));
const camera=new THREE.OrthographicCamera(-4.5,4.5,3,-3,.01,100);camera.position.set(0,0,12);camera.lookAt(0,0,0);camera.updateMatrixWorld();
const gl=renderer.getContext(),debug=gl.getExtension('WEBGL_debug_renderer_info');
let model,backdrop,planes=[],bounds,caps,disposedSource={geometry:0,material:0};
function render(){renderer.clippingPlanes=planes;renderer.render(scene,camera);gl.finish();return gl.getError();}
function pixelAt(x,y){const p=new Uint8Array(4);gl.readPixels(Math.round(x),H-1-Math.round(y),1,1,gl.RGBA,gl.UNSIGNED_BYTE,p);return [...p];}
function screen(point){const p=point.clone().project(camera);return {x:(p.x+1)*W/2,y:(1-p.y)*H/2,ndc:p.toArray()};}
function sample(point){const projected=screen(point);return {...projected,rgba:pixelAt(projected.x,projected.y)};}
function frame(){const bytes=new Uint8Array(W*H*4);gl.readPixels(0,0,W,H,gl.RGBA,gl.UNSIGNED_BYTE,bytes);return bytes;}
function framePixel(bytes,point){const p=screen(point),x=Math.round(p.x),y=Math.round(p.y);if(x<0||x>=W||y<0||y>=H)return null;const offset=((H-1-y)*W+x)*4;return [...bytes.slice(offset,offset+4)];}
function snapshot(){const bytes=new Uint8Array(W*H*4);gl.readPixels(0,0,W,H,gl.RGBA,gl.UNSIGNED_BYTE,bytes);let n=0,minX=W,minY=H,maxX=-1,maxY=-1;const bg=pixelAt(3,3);for(let y=0;y<H;y++)for(let x=0;x<W;x++){const p=(y*W+x)*4;if(Math.max(...[0,1,2].map(k=>Math.abs(bytes[p+k]-bg[k])))>8){n++;minX=Math.min(minX,x);maxX=Math.max(maxX,x);minY=Math.min(minY,H-1-y);maxY=Math.max(maxY,H-1-y);}}let checksum=2166136261;for(const v of bytes)checksum=Math.imul(checksum^v,16777619);return {background:bg,foregroundPixels:n,bbox:{minX,minY,maxX,maxY},checksum:checksum>>>0,calls:renderer.info.render.calls,glError:gl.getError()};}
function make(kind){if(caps)caps.dispose();if(model){scene.remove(model);model.traverse(o=>{o.geometry?.dispose();for(const material of [].concat(o.material??[]))material.dispose();});}if(backdrop){scene.remove(backdrop);backdrop.geometry.dispose();backdrop.material.dispose();}
 disposedSource={geometry:0,material:0};model=new THREE.Group();scene.add(model);
 let geometry;if(kind==='tube'){const shape=new THREE.Shape();shape.moveTo(-2,-2);shape.lineTo(2,-2);shape.lineTo(2,2);shape.lineTo(-2,2);shape.closePath();const hole=new THREE.Path();hole.moveTo(-.9,-.9);hole.lineTo(-.9,.9);hole.lineTo(.9,.9);hole.lineTo(.9,-.9);hole.closePath();shape.holes.push(hole);geometry=new THREE.ExtrudeGeometry(shape,{depth:4,bevelEnabled:false,steps:1});geometry.translate(0,0,-2);}else if(kind==='open-outside'){geometry=new THREE.PlaneGeometry(4,4);geometry.translate(0,0,-1);}else geometry=new THREE.BoxGeometry(4,4,4);
 const material=new THREE.MeshLambertMaterial({color:'#376b99'});geometry.addEventListener('dispose',()=>disposedSource.geometry++);material.addEventListener('dispose',()=>disposedSource.material++);
 if(kind==='gpu-only-groups'){
  geometry.clearGroups();for(let copy=0;copy<12;copy++)for(let start=0;start<geometry.index.count;start+=3)geometry.addGroup(start,3,0);
  geometry.computeBoundingBox();geometry.computeBoundingSphere();
  for(const attribute of [...Object.values(geometry.attributes),geometry.index])attribute.onUpload(function(){delete this.array;});
 }
 model.add(new THREE.Mesh(geometry,kind==='gpu-only-groups'?[material]:material));model.updateMatrixWorld(true);bounds=new THREE.Box3().setFromObject(model);
 // This orange witness is outside the model/cap inputs and behind the actual
 // cutting plane. Its un-clipped shader makes transparent gaps objectively
 // distinguishable from an opaque hatch background or a falsely filled cavity.
 backdrop=new THREE.Mesh(new THREE.PlaneGeometry(5.4,5.4),new THREE.ShaderMaterial({
  vertexShader:'void main(){gl_Position=projectionMatrix*modelViewMatrix*vec4(position,1.0);}',
  fragmentShader:'void main(){gl_FragColor=vec4(0.835294,0.376471,0.2,1.0);}',depthWrite:true,depthTest:true}));
 backdrop.matrixAutoUpdate=false;backdrop.matrix.makeTranslation(0,0,-3);scene.add(backdrop);
 caps=createViewerSectionCaps({scene,getModel:()=>model,getPlanes:()=>planes,getBounds:()=>bounds,maxDrawMeshes:kind==='gpu-only-groups'?20:5000});
 camera.position.set(0,0,12);camera.up.set(0,1,0);camera.lookAt(0,0,0);camera.updateMatrixWorld();
}
window.sectionQA={
 info:()=>({renderer:gl.getParameter(debug?.UNMASKED_RENDERER_WEBGL??gl.RENDERER),vendor:gl.getParameter(debug?.UNMASKED_VENDOR_WEBGL??gl.VENDOR),version:gl.getParameter(gl.VERSION),stencilBits:gl.getParameter(gl.STENCIL_BITS),three:THREE.REVISION,viewport:{width:W,height:H}}),
 run(name){
  make(name==='hollow-tube'?'tube':name==='many-groups-uploaded'?'gpu-only-groups':name==='open-shell-outside-cut'?'open-outside':'box');planes=[new THREE.Plane(new THREE.Vector3(0,0,-1),0)];
  if(name==='two-planes-placed'){
   model.position.set(.65,-.35,.2);model.rotation.set(.16,.35,-.1);model.scale.set(1.2,.8,1.4);model.updateMatrixWorld(true);bounds.setFromObject(model);
   planes=[new THREE.Plane(new THREE.Vector3(0,0,-1),0),new THREE.Plane(new THREE.Vector3(-1,0,0),0)].map(p=>p.applyMatrix4(model.matrixWorld));
   camera.position.copy(new THREE.Vector3(8,5,8).applyMatrix4(model.matrixWorld));camera.lookAt(new THREE.Vector3().applyMatrix4(model.matrixWorld));camera.updateMatrixWorld();
   backdrop.matrix.multiplyMatrices(model.matrixWorld,new THREE.Matrix4().makeTranslation(0,0,-3));
  }
  const beforeError=render(),before=snapshot(),beforeFrame=frame(),state=caps.update();const afterError=render(),after=snapshot(),afterFrame=frame();
  const localToWorld=p=>p.clone().applyMatrix4(model.matrixWorld);
  const ring=[];for(const p of [[-1.4,0,0],[1.4,0,0],[0,-1.4,0],[0,1.4,0]])ring.push(sample(localToWorld(new THREE.Vector3(...p))));
  const center=[];for(const x of [-.4,0,.4])for(const y of [-.4,0,.4])center.push(sample(localToWorld(new THREE.Vector3(x,y,0))));
  const hatch=[];for(let x=318;x<350;x++)hatch.push({x,y:215,rgba:pixelAt(x,215)});
  const cuts=name==='two-planes-placed'?[[-1,0,0],[0,0,-1]].map(p=>sample(localToWorld(new THREE.Vector3(...p)))):[];
  const probe=(point)=>({point:point.toArray(),before:framePixel(beforeFrame,localToWorld(point)),after:framePixel(afterFrame,localToWorld(point))});
  const cutProbes=[],voidProbes=[],outsideProbes=[];
  for(let row=0;row<32;row++)for(let col=0;col<32;col++){
   const a=-1.8+3.6*col/31,b=-1.8+3.6*row/31;
   if(name==='two-planes-placed'){
    cutProbes.push({...probe(new THREE.Vector3(-.2-1.6*col/31,b,0)),face:'Z'});
    cutProbes.push({...probe(new THREE.Vector3(0,b,-.2-1.6*col/31)),face:'X'});
   }else if(name==='hollow-tube'&&Math.abs(a)<.8&&Math.abs(b)<.8)voidProbes.push(probe(new THREE.Vector3(a,b,0)));
   else if(name!=='hollow-tube'||Math.abs(a)>1.05||Math.abs(b)>1.05)cutProbes.push(probe(new THREE.Vector3(a,b,0)));
   if(name!=='two-planes-placed')outsideProbes.push(probe(new THREE.Vector3(2.2+.3*col/31,-1.5+3*row/31,0)));
  }
  const repeat=[];for(let n=0;n<3;n++){render();repeat.push(snapshot().checksum);}
  const source=model.children[0].geometry;return {name,state,before,after,beforeError,afterError,ring,center,hatch,cuts,cutProbes,voidProbes,outsideProbes,repeat,sourceGroups:source.groups.length,
   gpuOnlySource:[...Object.values(source.attributes),source.index].filter(Boolean).map(attribute=>!attribute.array),shaderErrors:[...errors],worldBounds:{min:bounds.min.toArray(),max:bounds.max.toArray()},matrixWorld:model.matrixWorld.toArray(),planes:planes.map(p=>({normal:p.normal.toArray(),constant:p.constant}))};
 },
 cleanup(){const initial={...disposedSource};caps.clear();render();const clear=snapshot();caps.dispose();planes=[];render();const after=snapshot();return {initial,disposedSource:{...disposedSource},state:caps.getState(),clear,after,center:sample(new THREE.Vector3().applyMatrix4(model.matrixWorld)),sourceProbe:sample(new THREE.Vector3(1.4,0,0).applyMatrix4(model.matrixWorld)),shaderErrors:[...errors]};},
 shutdown(){caps?.dispose();renderer.dispose();}
};
window.sectionReady=true;
`; }

function same(p,q,tolerance=2){return p.every((value,index)=>Math.abs(value-q[index])<=tolerance);}
function changed(probe){return !same(probe.before,probe.after,3);}
function validate(result){
 const outside=result.name==='open-shell-outside-cut';
 assert.equal(result.state.status,outside?'NO_INTERSECTION':'READY');assert.equal(result.state.capScope,'LOADED_SHELLS_ONLY');
 assert.equal(result.state.planes,result.name==='two-planes-placed'?2:1);
 assert.equal(result.after.calls-result.before.calls,result.state.drawCount,'actual GPU render-call increase must match the bounded stencil plan');
 assert.equal(result.afterError,0);assert.equal(result.beforeError,0);assert.equal(result.after.glError,0);assert.deepEqual(result.shaderErrors,[]);
 assert.ok(result.after.foregroundPixels>15000,'actual model or rear witness pixels must be rendered');
 if(result.name!=='two-planes-placed')assert.ok(result.after.bbox.minX>10&&result.after.bbox.maxX<590&&result.after.bbox.minY>10&&result.after.bbox.maxY<390,'surface bbox must fit inside viewport');
 assert.ok(result.repeat.every(hash=>hash===result.after.checksum),'stencil must clear cleanly across repeated frames');
 const cuts=result.cutProbes.filter(p=>p.before&&p.after),marked=cuts.filter(changed),gaps=cuts.filter(p=>!changed(p));
 const exterior=result.outsideProbes.filter(p=>p.before&&p.after),cavity=result.voidProbes.filter(p=>p.before&&p.after);
 result.pixelEvidence={cutSamples:cuts.length,hatchSamples:marked.length,transparentGapSamples:gaps.length,
  hatchCoverage:marked.length/Math.max(1,cuts.length),outsideSamples:exterior.length,outsideChanged:exterior.filter(changed).length,
  cavitySamples:cavity.length,cavityChanged:cavity.filter(changed).length};
 if(outside){
  assert.equal(result.after.checksum,result.before.checksum,'an open sheet outside the plane is not a real section and cannot cast a false cap');
  assert.equal(result.state.drawCount,0);assert.equal(marked.length,0);return;
 }
 assert(cuts.length>=500,'substantial actual cut-area pixels must be observed');
 assert(marked.length>cuts.length*.03,'real cut areas contain visible diagonal marks');
 assert(gaps.length>cuts.length*.65,'most of each cut remains exact unchanged rear geometry/background');
 assert.equal(exterior.filter(changed).length,0,'outside the true section footprint no hatch pixels may be painted');
 assert.equal(cavity.filter(changed).length,0,'a hollow cavity must preserve exact rear geometry, never a bounds-filled polygon');
 if(result.name==='two-planes-placed'){
  for(const face of ['X','Z']){
   const pixels=cuts.filter(p=>p.face===face),lines=pixels.filter(changed);
   assert(lines.length>pixels.length*.03,'both real clipping faces must have independent visible stencil marks: '+face);
   assert(lines.length<pixels.length*.35,'both clipping faces must preserve transparent gaps: '+face);
  }
  assert.ok(Math.hypot(result.cuts[0].x-result.cuts[1].x,result.cuts[0].y-result.cuts[1].y)>30,'the two plane probes are spatially distinct');
 }else{
  assert(marked.every(p=>p.before[0]>200&&p.after[0]>130&&p.after[0]<p.before[0]-5),'the rear orange witness stays visible THROUGH each hatch line as a partial blend, rather than an opaque blue-gray mark');
 }
 if(result.name==='many-groups-uploaded'){
  assert(result.sourceGroups>=100);assert(result.gpuOnlySource.every(Boolean),'source CPU arrays must already be deleted after GPU upload');
  assert.equal(result.state.drawCount,3,'overlapping adjacent color groups union to one back/front interval and one hatch draw');
 }
}

(async()=>{
 const directory=await fs.realpath(await fs.mkdtemp(path.join(process.env.SECTION_CAPS_QA_DIR||os.tmpdir(),'section-caps-gpu-')));
 const harnessDir=path.join(directory,'harness'),buildDir=path.join(directory,'build');await fs.mkdir(harnessDir);
 const sourceBytes=await fs.readFile(capsPath);
 const report={result:'FAIL',startedAt:new Date().toISOString(),scope:'SYNTHETIC_STENCIL_PIXEL_ACCEPTANCE_ONLY',browserOwnership:'SELF_LAUNCHED_CHROME_FOR_TESTING_NO_EXTERNAL_CDP',directory,source:{path:capsPath,sha256:hash(sourceBytes)},assets:[],cases:[],pageErrors:[],consoleErrors:[]};
 let browser,context,server,page;const pending=[];
 try{
  await fs.writeFile(path.join(harnessDir,'index.html'),'<!doctype html><html><head><meta charset="utf-8"><link rel="icon" href="data:,"><title>Synthetic section caps GPU QA</title><style>html,body{margin:0;width:600px;height:400px;overflow:hidden}canvas{display:block}</style></head><body><script type="module" src="/entry.mjs"></script></body></html>');
  await fs.writeFile(path.join(harnessDir,'entry.mjs'),harness());
  const {build}=await import(pathToFileURL(previewRequire.resolve('vite')).href);
  await build({configFile:false,root:harnessDir,base:'./',logLevel:'error',resolve:{alias:[{find:/^three$/,replacement:previewRequire.resolve('three').replace(/three\.cjs$/,'three.module.js')}]},build:{outDir:buildDir,emptyOutDir:true,minify:false}});
  server=http.createServer(async(req,res)=>{try{const pathname=decodeURIComponent(new URL(req.url,'http://localhost').pathname);const file=path.join(buildDir,pathname==='/'?'index.html':pathname);if(!file.startsWith(buildDir+path.sep))throw new Error('Invalid path');const bytes=await fs.readFile(file);res.setHeader('Content-Type',file.endsWith('.html')?'text/html':file.endsWith('.js')?'text/javascript':'application/octet-stream');res.end(bytes);}catch{res.statusCode=404;res.end();}});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const base='http://127.0.0.1:'+server.address().port+'/';report.base=base;
  report.executablePath=chromium.executablePath();report.launchArguments=['--use-angle=metal'];browser=await chromium.launch({headless:true,executablePath:report.executablePath,args:report.launchArguments});report.browserVersion=browser.version();
  context=await browser.newContext({viewport:{width:600,height:400},deviceScaleFactor:1});page=await context.newPage();
  page.on('pageerror',error=>report.pageErrors.push(error.message));page.on('console',message=>{if(message.type()==='error')report.consoleErrors.push(message.text());});
  page.on('response',response=>{if(!response.url().startsWith(base)||!response.url().endsWith('.js'))return;pending.push(response.body().then(bytes=>report.assets.push({url:response.url(),status:response.status(),sizeBytes:bytes.length,sha256:hash(bytes)})).catch(error=>report.assets.push({url:response.url(),error:error.message})));});
  await page.goto(base,{waitUntil:'networkidle',timeout:30000});await page.waitForFunction(()=>window.sectionReady,null,{timeout:15000});report.gpu=await page.evaluate(()=>window.sectionQA.info());report.gpu.software=/swiftshader|llvmpipe|software|lavapipe/i.test(report.gpu.renderer);
  assert.ok(report.gpu.stencilBits>0,'real stencil buffer is required');
  for(const name of ['solid-box','hollow-tube','two-planes-placed','many-groups-uploaded','open-shell-outside-cut']){
   const result=await page.evaluate(name=>window.sectionQA.run(name),name);report.cases.push(result);
   await page.screenshot({path:path.join(directory,name+'.png')});
   try{validate(result);result.result='PASS';}catch(error){result.result='FAIL';result.failure=error.stack;}
   console.log(JSON.stringify({case:name,result:result.result,pixels:result.pixelEvidence,failure:result.failure}));
   result.cleanup=await page.evaluate(()=>window.sectionQA.cleanup());
   assert.deepEqual(result.cleanup.disposedSource,{geometry:0,material:0},'caps must not dispose source assets');
   assert.equal(result.cleanup.clear.checksum,result.before.checksum,'clear must restore the original clipped source image exactly');
   assert.equal(result.cleanup.state.status,'DISPOSED');assert.equal(result.cleanup.after.glError,0);
   const sourcePixel=result.cleanup.sourceProbe.rgba;assert.ok(sourcePixel[2]>sourcePixel[0]+15,'source must remain renderable after cap disposal');
   assert.deepEqual(result.cleanup.shaderErrors,[]);
   await page.screenshot({path:path.join(directory,name+'-source-after-dispose.png')});
  }
  await Promise.all(pending);assert.ok(report.assets.some(asset=>asset.status===200&&asset.sha256),'actual JS asset SHA is required');
  assert.deepEqual(report.pageErrors,[]);assert.deepEqual(report.consoleErrors,[]);
  assert.equal(hash(await fs.readFile(capsPath)),report.source.sha256,'frozen source must remain unchanged');
  report.result=report.cases.every(c=>c.result==='PASS')?'PASS':'FAIL';
 }catch(error){report.failure=error.stack;if(page)await page.screenshot({path:path.join(directory,'failure.png')}).catch(()=>{});}
 finally{
  await page?.evaluate(()=>window.sectionQA?.shutdown()).catch(()=>{});await context?.close();await browser?.close();
  if(server)await new Promise(resolve=>server.close(resolve));await Promise.allSettled(pending);
  report.screenshots=[];for(const name of (await fs.readdir(directory)).filter(name=>name.endsWith('.png'))){const bytes=await fs.readFile(path.join(directory,name));report.screenshots.push({name,sizeBytes:bytes.length,sha256:hash(bytes)});}
  report.finishedAt=new Date().toISOString();await fs.writeFile(path.join(directory,'report.json'),JSON.stringify(report,null,2),{flag:'wx'});
  console.log(JSON.stringify({directory,result:report.result,gpu:report.gpu,failure:report.failure,cases:report.cases.map(({name,result})=>({name,result}))}));
  if(report.result!=='PASS')process.exitCode=1;
 }
})().catch(error=>{console.error(error);process.exitCode=1;});
