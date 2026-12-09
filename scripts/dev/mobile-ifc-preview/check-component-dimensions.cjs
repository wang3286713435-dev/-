#!/usr/bin/env node
// Actual B1 component properties, component-frame lines and native isolation X.
// The scene/model observation bridge exists only in this temporary thin host.
// No product API, source model, Worker contract or user browser is modified.
const fs=require('node:fs/promises'),path=require('node:path'),os=require('node:os'),http=require('node:http'),crypto=require('node:crypto'),assert=require('node:assert/strict');
const {createRequire}=require('node:module'),{pathToFileURL}=require('node:url');
const root=path.resolve(__dirname,'../../..'),req=createRequire(path.join(root,'workers/bim-fragments-worker/viewer-preview/package.json'));
const {chromium}=require('playwright'),THREE=req('three');
const hash=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const target={stableId:'0afGEJ6Mv9seRVSKLgAzPb',localId:1105166,search:'2510873',backgroundId:1105258};
const geometrySha256='0108d7dd4095eee04d4113485fd5c159069813be9702d38c921df64b8d1774cc';

async function sourceManifest(directory) {
 const entries=[];
 for(const entry of (await fs.readdir(directory,{withFileTypes:true})).sort((a,b)=>a.name.localeCompare(b.name))){
  const file=path.join(directory,entry.name);
  if(entry.isDirectory())entries.push(...await sourceManifest(file));
  else entries.push({path:path.relative(root,file),sizeBytes:(await fs.stat(file)).size,sha256:hash(await fs.readFile(file))});
 }
 return entries;
}
function compareLines(snapshot) {
 const objectMatrix=new THREE.Matrix4().fromArray(snapshot.geometry.objectMatrix),first=snapshot.geometry.parts[0];
 const frame=new THREE.Matrix4().multiplyMatrices(objectMatrix,new THREE.Matrix4().fromArray(first.transform)),inverse=frame.clone().invert(),box=new THREE.Box3();
 for(const part of snapshot.geometry.parts){
  const matrix=new THREE.Matrix4().multiplyMatrices(objectMatrix,new THREE.Matrix4().fromArray(part.transform));
  for(let index=0;index<part.positions.length;index+=3)box.expandByPoint(new THREE.Vector3().fromArray(part.positions,index).applyMatrix4(matrix).applyMatrix4(inverse));
 }
 const min=box.min.toArray(),max=box.max.toArray(),checks=[];
 assert.equal(snapshot.lines.length,3,'All three actual scene line objects must exist');
 for(const [index,axis]of ['x','y','z'].entries()){
  const line=snapshot.lines.find(value=>value.axis===axis);assert(line,`Missing actual ${axis} line`);
  const points=line.world.map(value=>new THREE.Vector3(...value)),local=points.map(point=>point.clone().applyMatrix4(inverse).toArray());
  const expected=[min.slice(),min.map((value,coordinate)=>coordinate===index?max[index]:value)];
  const endpointErrors=local.map((value,end)=>Math.hypot(...value.map((coordinate,k)=>coordinate-expected[end][k])));
  assert(endpointErrors.every(error=>error<=1e-7),`${axis}: line must lie on the actual component-frame edge, errors ${endpointErrors}`);
  const delta=points[1].clone().sub(points[0]),basis=new THREE.Vector3().fromArray(frame.elements,index*4).normalize();
  const directionError=1-Math.abs(delta.clone().normalize().dot(basis));
  assert(directionError<=1e-10,`${axis}: line direction must follow the actual component transform`);
  checks.push({axis,worldEndpoints:line.world,componentFrameEndpoints:local,expectedEndpoints:expected,endpointErrors,directionError,worldLength:delta.length(),pixels:line.pixels});
 }
 return {frame:frame.toArray(),min,max,componentWorldCenter:box.getCenter(new THREE.Vector3()).applyMatrix4(frame).toArray(),checks};
}
function assertDrawOpacity(snapshot,localId,opacity,label) {
 assert.equal(snapshot.truncated,false,label+': actual draw evidence cannot be truncated');
 const samples=snapshot.samples.filter(sample=>sample.localId===localId&&!sample.lodGeometry);
 assert(samples.length>0,label+': the selected actual Shell draw materials must be loaded');
 assert(samples.every(sample=>Math.abs(sample.opacity-opacity)<=1e-6),label+': every actual drawn Shell material must have the expected alpha');
 return samples;
}
function assertSelectedMaterial(snapshot,label) {
 const samples=assertDrawOpacity(snapshot,target.localId,.72,label+' selected component');
 assert(samples.every(sample=>sample.color==='#FFD400'),label+': isolation must preserve the independently selected highlight color');
 return samples;
}

(async()=>{
 const directory=await fs.realpath(await fs.mkdtemp(path.join(process.env.COMPONENT_DIMENSIONS_QA_DIR||os.tmpdir(),'viewer-component-dimensions-')));
 const input=path.join(directory,'host'),output=path.join(directory,'build');await fs.mkdir(input);
 await fs.copyFile(__filename,path.join(directory,'check-component-dimensions.cjs'));
 const report={schemaVersion:'viewer-component-dimensions-browser-qa/1',scope:'PRIVATE_THIN_HOST_REAL_B1_NATIVE_INPUT_COMPONENT_FRAME_AND_OPACITY',deviceAcceptance:'CHROME_FOR_TESTING_DESKTOP_AND_PHONE_TOUCH_EMULATION_NOT_PHYSICAL',startedAt:new Date().toISOString(),result:'FAIL',directory,target,sourceFiles:[],scenarios:[],assets:[]};
 report.explorationOnly=process.env.COMPONENT_DIMENSIONS_QA_STAGE==='explore';
 let browser,server,context,page;const pending=[];
 try{
  report.sourceFiles=await sourceManifest(path.join(root,'packages/bim-viewer-runtime/src'));
  for(const file of [path.join(root,'packages/bim-viewer-runtime/package.json'),__filename])report.sourceFiles.push({path:path.relative(root,file),sizeBytes:(await fs.stat(file)).size,sha256:hash(await fs.readFile(file))});
  if(process.env.COMPONENT_DIMENSIONS_SOURCE_MANIFEST){
   const file=await fs.realpath(process.env.COMPONENT_DIMENSIONS_SOURCE_MANIFEST),bytes=await fs.readFile(file),expected=JSON.parse(bytes);
   const actual=new Map(report.sourceFiles.filter(row=>row.path.startsWith('packages/bim-viewer-runtime/')).map(row=>[row.path.slice('packages/bim-viewer-runtime/'.length),row]));
   assert.equal(actual.size,expected.fileCount);assert.equal(expected.files.length,expected.fileCount);
   for(const row of expected.files){assert.equal(actual.get(row.path)?.sha256,row.sha256,'Frozen runtime SHA mismatch: '+row.path);assert.equal(actual.get(row.path)?.sizeBytes,row.sizeBytes,'Frozen runtime size mismatch: '+row.path);}
   report.runtimeManifestBinding={path:file,fileSha256:hash(bytes),declaredManifestSha256:expected.manifestSHA256,runtimeVersion:expected.runtimeVersion,verifiedFileCount:actual.size};
  }
  const main=path.join(root,'packages/bim-viewer-runtime/src/main.js');
  const threeDir=path.dirname(req.resolve('three')),sdk=req.resolve('@thatopen/fragments').replace(/index\.cjs$/,'index.mjs');
  const threeObservation=path.join(input,'three-observation.mjs'),sdkObservation=path.join(input,'fragments-observation.mjs');
  // Both libraries expose some methods as instance fields. A QA-only ESM proxy
  // wraps those actual instance methods; changing a prototype would observe none.
  await fs.writeFile(threeObservation,`export * from ${JSON.stringify(path.join(threeDir,'three.module.js'))};import {WebGLRenderer as BaseRenderer} from ${JSON.stringify(path.join(threeDir,'three.module.js'))};export class WebGLRenderer extends BaseRenderer{constructor(...args){super(...args);const render=this.render;this.render=(scene,camera)=>{if(this.domElement?.id==='stage')globalThis.__DIMENSION_QA_FRAME__={renderer:this,scene,camera};return render.call(this,scene,camera);};}}`);
  await fs.writeFile(sdkObservation,`export * from ${JSON.stringify(sdk)};import {FragmentsModels as BaseModels} from ${JSON.stringify(sdk)};export class FragmentsModels extends BaseModels{constructor(...args){super(...args);const load=this.load;this.load=async(...loadArgs)=>{const model=await load.apply(this,loadArgs);(globalThis.__DIMENSION_QA_MODELS__??=[]).push(model);return model;};}}`);
  await fs.writeFile(path.join(input,'index.html'),'<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"><link rel="icon" href="data:,"><title>Private B1 component dimension acceptance</title></head><body><div id="app"></div><script type="module" src="/entry.mjs"></script></body></html>');
  await fs.writeFile(path.join(input,'entry.mjs'),`
import * as THREE from 'three';import {mountViewer} from ${JSON.stringify(main)};
const life=new AbortController(),events=[];
const viewer=mountViewer({mode:'sample',title:'B1 构件局部尺寸验收',workerPath:'/fragments-worker.mjs',signal:life.signal,
 geometryUnit:{symbol:'m',metersPerUnit:1,evidence:'CONVERTER_GEOMETRY_FRAME',fragmentSha256:${JSON.stringify(geometrySha256)}},
 sampleSidecars:{classification:{path:'/assets/engineering-classification-v2.json',sizeBytes:5638526,checksum:'6f9bd7e20779f763c8cfbcdd7215390a294473e44af12ec1c53bcc8ba6d9b05b'},material:{path:'/assets/model-appearance.json',sizeBytes:89547,checksum:'8967c72734f6e54ccfdda70a25040739a70667a78b879e7878fba66f00a5da1b'}}});
window.toolQA={state:()=>viewer.getState(),command:c=>viewer.execute(c),capabilities:()=>viewer.getCapabilities()};
const rect=element=>{if(!element)return null;const r=element.getBoundingClientRect();return {left:r.left,top:r.top,width:r.width,height:r.height};};
for(const type of ['pointerdown','pointerup','pointercancel','lostpointercapture','mousedown','mouseup','click'])document.addEventListener(type,event=>{
 if(events.length>=2000)return;const button=event.target.closest?.('.viewer-tool-overlay__close');
 events.push({type,isTrusted:event.isTrusted,pointerId:event.pointerId??null,pointerType:event.pointerType??null,time:performance.now(),target:event.target.getAttribute?.('aria-label')??event.target.tagName,toolId:button?.closest('[data-tool-id]')?.dataset.toolId??null,card:rect(button?.closest('[data-tool-id]'))});
},true);
window.dimensionProbe={
 events:()=>events.slice(),clearEvents:()=>{events.length=0;},
 async snapshot(){
  const frame=globalThis.__DIMENSION_QA_FRAME__,models=globalThis.__DIMENSION_QA_MODELS__??[];
  if(!frame||!models.length)throw Error('Private observation is not ready');
  const model=models[0],parts=(await model.getItemsGeometry([${target.localId}],0))[0];model.object.updateWorldMatrix(true,false);frame.scene.updateMatrixWorld(true);frame.camera.updateMatrixWorld(true);
  const inScene=object=>{for(let node=object;node;node=node.parent)if(node===frame.scene)return true;return false;};
  const displayedModel=models.slice().reverse().find(candidate=>candidate.object?.visible&&inScene(candidate.object));if(!displayedModel)throw Error('No actual displayed Fragments model');
  const canvasRect=frame.renderer.domElement.getBoundingClientRect(),group=frame.scene.getObjectByName('viewer-axis-dimensions'),lines=[];
  for(const axis of ['x','y','z']){const line=group?.getObjectByName('axis-dimension-'+axis);if(!line)continue;const positions=line.geometry.getAttribute('position');
   const points=[0,1].map(index=>new THREE.Vector3().fromBufferAttribute(positions,index).applyMatrix4(line.matrixWorld));
   lines.push({axis,visible:line.visible&&group.visible,color:line.material.color.getHexString(),world:points.map(point=>point.toArray()),pixels:points.map(point=>{const p=point.clone().project(frame.camera);return {x:canvasRect.left+(p.x+1)*canvasRect.width/2,y:canvasRect.top+(1-p.y)*canvasRect.height/2,z:p.z};})});}
  const geometry={objectMatrix:model.object.matrixWorld.toArray(),parts:parts.map(part=>({localId:part.localId,representationId:part.representationId,transform:Array.from(part.transform.elements),positions:Array.from(part.positions)}))};
  const gpu=frame.renderer.getContext(),debug=gpu.getExtension('WEBGL_debug_renderer_info');
  return {geometry,geometryModelId:model.modelId,displayedModelId:displayedModel.modelId,lines,highlights:await displayedModel.getHighlight([${target.localId},${target.backgroundId}]),labels:[...document.querySelectorAll('[data-axis-dimensions] [data-axis]')].map(element=>({axis:element.dataset.axis,text:element.textContent,hidden:element.hidden})),annotation:document.querySelector('[data-axis-dimensions]')?.innerText??null,note:[...document.querySelectorAll('[data-dimension-note]')].map(element=>({text:element.textContent,hidden:element.hidden})),
   gpu:{renderer:gpu.getParameter(debug?debug.UNMASKED_RENDERER_WEBGL:gpu.RENDERER),version:gpu.getParameter(gpu.VERSION)},view:viewer.getState().view};
 },
 readAxisFramebuffer(){
  const frame=globalThis.__DIMENSION_QA_FRAME__;if(!frame)throw Error('No observed frame');
  frame.renderer.render(frame.scene,frame.camera);const gl=frame.renderer.getContext(),size=frame.renderer.getDrawingBufferSize(new THREE.Vector2()),pixels=new Uint8Array(size.x*size.y*4);
  gl.readPixels(0,0,size.x,size.y,gl.RGBA,gl.UNSIGNED_BYTE,pixels);if(gl.getError()!==gl.NO_ERROR)throw Error('Actual framebuffer read failed');
  const colors={x:[229,57,53],y:[22,163,74],z:[37,99,235]},counts={x:0,y:0,z:0},sums=[0,0,0];let nonzeroPixels=0;
  for(let i=0;i<pixels.length;i+=4){for(let c=0;c<3;c++)sums[c]+=pixels[i+c];if(pixels[i]||pixels[i+1]||pixels[i+2])nonzeroPixels++;for(const [axis,rgb]of Object.entries(colors))if(rgb.every((value,c)=>Math.abs(value-pixels[i+c])<=2))counts[axis]++;}
  return {width:size.x,height:size.y,counts,expectedRgb:colors,meanRgb:sums.map(sum=>sum/(size.x*size.y)),nonzeroPixels,renderTargetIsDefault:frame.renderer.getRenderTarget()===null,scope:'PRIVATE_EXPLICIT_RENDER_AND_IMMEDIATE_REAL_GPU_READBACK'};
 },
 async drawMaterials(){return window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials([${target.localId},${target.backgroundId}]);},
 abort(){life.abort();delete globalThis.__DIMENSION_QA_FRAME__;delete globalThis.__DIMENSION_QA_MODELS__;}
};
`);
  const {build}=await import(pathToFileURL(req.resolve('vite')).href);
  await build({configFile:false,root:input,logLevel:'error',resolve:{alias:[{find:/^three$/,replacement:threeObservation},{find:/^three\/(.*)$/,replacement:path.resolve(threeDir,'..')+'/$1'},{find:/^@thatopen\/fragments$/,replacement:sdkObservation}]},build:{target:'es2022',outDir:output,emptyOutDir:true}});
  if(!report.explorationOnly)assert.deepEqual(await sourceManifest(path.join(root,'packages/bim-viewer-runtime/src')),report.sourceFiles.filter(file=>file.path.startsWith('packages/bim-viewer-runtime/src/')),'Runtime sources must stay frozen during this acceptance build');
  const upstream=process.env.PREVIEW_URL||'http://127.0.0.1:15443/';report.upstream=upstream;
  server=http.createServer(async(request,response)=>{try{
   const relative=decodeURIComponent(new URL(request.url,'http://localhost').pathname).replace(/^\//,'')||'index.html',file=path.resolve(output,relative);
   if(!file.startsWith(output+path.sep))throw Error('Invalid local path');let bytes,type;
   try{bytes=await fs.readFile(file);type=file.endsWith('.html')?'text/html; charset=utf-8':file.endsWith('.css')?'text/css':'text/javascript';}
   catch{if(!/^fragments-worker\.mjs$|^assets\/(?:[\w.-]+|properties\/component-\d+\.json)$/.test(relative))throw Error('Invalid artifact path');const remote=await fetch(new URL(relative,upstream));response.statusCode=remote.status;bytes=Buffer.from(await remote.arrayBuffer());type=remote.headers.get('content-type')||'application/octet-stream';}
   response.setHeader('Content-Type',type);response.end(bytes);
  }catch{response.statusCode=404;response.end();}});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));report.url='http://127.0.0.1:'+server.address().port+'/';
  browser=await chromium.launch({headless:true,args:['--use-angle=metal']});
  for(const device of [{name:'desktop',width:1280,height:900,touch:false},{name:'phone',width:390,height:844,touch:true}]){
   const scenario={device,result:'FAIL',states:[],pageErrors:[],consoleErrors:[]};report.scenarios.push(scenario);
   context=await browser.newContext({viewport:{width:device.width,height:device.height},isMobile:device.touch,hasTouch:device.touch});page=await context.newPage();
   page.on('pageerror',error=>scenario.pageErrors.push(error.message));page.on('console',message=>{if(message.type()==='error')scenario.consoleErrors.push(message.text());});
   page.on('response',response=>{if(/\.(js|css|mjs)$/.test(new URL(response.url()).pathname))pending.push(response.body().then(bytes=>report.assets.push({device:device.name,url:response.url(),sha256:hash(bytes),sizeBytes:bytes.length})));});
   const click=async locator=>device.touch?locator.tap():locator.click();
   const state=async label=>{const value=await page.evaluate(()=>window.toolQA.state());scenario.states.push({label,...value});return value;};
   await page.goto(report.url);await page.waitForFunction(()=>window.toolQA?.state().ready||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:180000});
   assert.equal((await state('ready')).ready,true,await page.locator('#progress').innerText());scenario.capabilities=await page.evaluate(()=>window.toolQA.capabilities());
   scenario.workerCompatibility=await page.evaluate(()=>document.documentElement.dataset.viewerWorkerCompatibility??null);
   const bound=await state('unit-bound');assert.equal(bound.geometryUnit.status,'BOUND');assert.equal(bound.geometryUnit.fragmentSha256,geometrySha256);assert.equal(bound.geometryUnit.unit.metersPerUnit,1);
   if(!await page.locator('#component-tree-panel').isVisible()){
    await click(page.locator('#component-tree-toggle'));
   }
   await page.locator('#component-tree-search').fill(target.search);
   const row=page.locator('#component-tree-list > li[data-stable-id="'+target.stableId+'"]');
   for(let attempt=0;attempt<12&&!await row.count();attempt++){
    await page.waitForTimeout(200);
    const collapsed=page.locator('#component-tree-list > li[aria-expanded="false"]');if(await collapsed.count())await click(collapsed.first());
   }
   await row.waitFor({state:'visible',timeout:10000});await click(row);
   await page.waitForFunction(id=>JSON.stringify(window.toolQA.state().selectedLocalIds)===JSON.stringify([id]),target.localId,{timeout:10000});
   await page.waitForFunction(()=>document.querySelector('#component-details-panel')?.getAttribute('aria-busy')==='false'&&document.querySelector('#component-details-content')?.textContent.includes('349.999'),null,{timeout:15000});
   if(device.touch)await click(page.locator('#component-details-drag-handle'));
   scenario.propertyPanel=await page.locator('#component-details-content').innerText();assert.match(scenario.propertyPanel,/1000/);assert.match(scenario.propertyPanel,/78\.082/);assert.match(scenario.propertyPanel,/600/);
   await page.screenshot({path:path.join(directory,device.name+'-source-properties.png'),fullPage:true});
   await click(page.locator('#component-focus'));
   await page.waitForFunction(stableId=>document.documentElement.dataset.focusedComponent===stableId,target.stableId,{timeout:15000});
   let previous=null,stable=0;for(let sample=0;sample<40&&stable<2;sample++){await page.waitForTimeout(200);const value=JSON.stringify((await state('focus-settling-'+sample)).view);stable=value===previous?stable+1:0;previous=value;}assert(stable>=2,'Actual UI focus must settle before measuring');
   if(await page.locator('#component-tree-panel').isVisible())await click(page.locator('#component-tree-close'));
   if(await page.locator('#component-details-panel').isVisible())await click(page.locator('#component-details-close'));
   if(await page.locator('#extra-tools').isVisible())await click(page.locator('#close-tools'));
   previous=null;stable=0;for(let sample=0;sample<40&&stable<2;sample++){await page.waitForTimeout(200);const value=JSON.stringify((await state('canvas-settling-'+sample)).view);stable=value===previous?stable+1:0;previous=value;}assert(stable>=2,'Closing the UI panels must settle the actual canvas before dimensions');
   if(report.explorationOnly){scenario.snapshot=await page.evaluate(()=>window.dimensionProbe.snapshot());scenario.result='EXPLORATION_ONLY_NOT_ACCEPTED';await page.screenshot({path:path.join(directory,device.name+'-exploration-focus.png'),fullPage:true});}
   else{
    assert.equal(await page.evaluate(()=>window.toolQA.command({type:'tool.activate',kind:'dimensions'})),true);
    await page.waitForFunction(()=>document.querySelectorAll('[data-axis-dimensions] [data-axis]').length===3,null,{timeout:10000});
    scenario.dimensions=await page.evaluate(()=>window.dimensionProbe.snapshot());
    const labels=Object.fromEntries(scenario.dimensions.labels.map(label=>[label.axis,label.text]));
    assert.equal(labels.x,'X 长度 78.0824 mm');assert.equal(labels.y,'Y 宽度 600 mm');assert.equal(labels.z,'Z Length 350 mm');
    assert.match(scenario.dimensions.annotation,/高度 1000 mm.*与当前几何范围不同/);
    assert(scenario.dimensions.note.some(note=>!note.hidden&&/高度 1000 mm.*与当前几何范围不同/.test(note.text)),'The source-height mismatch explanation must be visible');
    assert(scenario.dimensions.labels.every(label=>!label.hidden),'Every complete axis value must remain visible or in the explicit summary');
    scenario.independentGeometryChecks=compareLines(scenario.dimensions);
    scenario.actualFocusTargetError=Math.hypot(...scenario.dimensions.view.target.map((value,index)=>value-scenario.independentGeometryChecks.componentWorldCenter[index]));
    assert(scenario.actualFocusTargetError<=1e-5,'The real UI focus must reach the selected component before its axis pixels are evaluated');
    assert(scenario.dimensions.lines.every(line=>line.visible),'All three actual scene lines must be visible');
    assert(/Metal/i.test(scenario.dimensions.gpu.renderer)&&!/software|swiftshader|llvmpipe/i.test(scenario.dimensions.gpu.renderer),'Actual Metal GPU required');
    scenario.actualAxisFramebuffer=await page.evaluate(()=>window.dimensionProbe.readAxisFramebuffer());assert(Object.values(scenario.actualAxisFramebuffer.counts).every(count=>count>0),'Every axis color must occur in the actual GPU framebuffer');
    scenario.beforeIsolationMaterials=await page.evaluate(()=>window.dimensionProbe.drawMaterials());
    scenario.beforeIsolationSelectedShells=assertSelectedMaterial(scenario.beforeIsolationMaterials,'before isolation');
    await page.screenshot({path:path.join(directory,device.name+'-component-local-dimensions.png'),fullPage:true});
    scenario.isolationCycles=[];
    for(let cycle=1;cycle<=3;cycle++){
     const evidence={cycle,result:'FAIL'};scenario.isolationCycles.push(evidence);
     evidence.activateResult=await page.evaluate(()=>window.toolQA.command({type:'tool.activate',kind:'isolate'}));
     evidence.activateState=await state('isolate-'+cycle+'-activate-return');evidence.activateStatus=await page.locator('#status').innerText();
     assert.equal(evidence.activateResult,true,'Isolation cycle '+cycle+' must succeed without retry; '+evidence.activateStatus);
     await page.waitForFunction(()=>window.toolQA.state().tools.some(tool=>tool.kind==='isolate'),null,{timeout:15000});
     evidence.isolated=await page.evaluate(()=>window.dimensionProbe.snapshot());evidence.isolatedMaterials=await page.evaluate(()=>window.dimensionProbe.drawMaterials());
     assert.equal(evidence.isolated.highlights[1]?.opacity,.06,'The independent adjacent component must actually be ghosted');
     evidence.isolatedBackgroundShells=assertDrawOpacity(evidence.isolatedMaterials,target.backgroundId,.06,'isolation active');
     evidence.isolatedSelectedShells=assertSelectedMaterial(evidence.isolatedMaterials,'isolation active');
     const isolatedState=await state('isolate-'+cycle+'-active'),isolationId=isolatedState.tools.find(tool=>tool.kind==='isolate').id;
     await page.evaluate(()=>window.dimensionProbe.clearEvents());
     await page.screenshot({path:path.join(directory,device.name+'-cycle-'+cycle+'-dimensions-and-isolation.png'),fullPage:true});
     await click(page.locator('[data-tool-id="'+isolationId+'"] .viewer-tool-overlay__close'));
     // Public tool state removes the entry before its awaited material writes.
     // DOM reconciliation happens after both forced SDK refreshes have settled.
     await page.waitForFunction(()=>!window.toolQA.state().tools.some(tool=>tool.kind==='isolate')&&!document.querySelector('.viewer-tool-overlay__tool[data-kind="isolate"]'),null,{timeout:15000});
     const closed=await state('isolate-'+cycle+'-native-X-closed');assert.deepEqual(closed.tools.map(tool=>tool.kind),['dimensions']);assert.deepEqual(closed.selectedLocalIds,[target.localId]);
     evidence.afterClose=await page.evaluate(()=>window.dimensionProbe.snapshot());evidence.afterCloseMaterials=await page.evaluate(()=>window.dimensionProbe.drawMaterials());evidence.closeEvents=await page.evaluate(()=>window.dimensionProbe.events());
     assert.equal(evidence.afterClose.highlights[1]?.opacity,.72,'Native X must restore the adjacent actual SDK opacity override');
     evidence.restoredBackgroundShells=assertDrawOpacity(evidence.afterCloseMaterials,target.backgroundId,.72,'native X restored');
     evidence.restoredSelectedShells=assertSelectedMaterial(evidence.afterCloseMaterials,'native X restored');
     const delivered=evidence.closeEvents.filter(event=>event.type==='click'&&event.toolId===isolationId);assert.equal(delivered.length,1,'Exactly one real native click must reach the isolation X');assert(delivered[0].isTrusted);
     for(const eventType of ['pointerdown','pointerup'])assert(evidence.closeEvents.some(event=>event.type===eventType&&event.toolId===isolationId&&event.isTrusted),'Trusted '+eventType+' must reach the same isolation X');
     assert.deepEqual(evidence.afterClose.labels,scenario.dimensions.labels,'Closing ghost must retain dimension values');
     assert.deepEqual(evidence.afterClose.lines,scenario.dimensions.lines,'Closing ghost must retain the actual component-frame lines and camera projection');
     await page.screenshot({path:path.join(directory,device.name+'-cycle-'+cycle+'-native-X-restored-opacity.png'),fullPage:true});
     assert.equal(scenario.pageErrors.length,0,scenario.pageErrors.join('\n'));assert.equal(scenario.consoleErrors.length,0,scenario.consoleErrors.join('\n'));evidence.result='PASS';
    }
    assert.equal(scenario.pageErrors.length,0,scenario.pageErrors.join('\n'));assert.equal(scenario.consoleErrors.length,0,scenario.consoleErrors.join('\n'));scenario.result='PASS';
   }
   await page.evaluate(()=>window.dimensionProbe.abort());await page.waitForFunction(()=>window.toolQA.state().disposed,null,{timeout:10000});await context.close();context=null;page=null;
  }
  if(!report.explorationOnly)assert.deepEqual(await sourceManifest(path.join(root,'packages/bim-viewer-runtime/src')),report.sourceFiles.filter(file=>file.path.startsWith('packages/bim-viewer-runtime/src/')),'Runtime sources must stay frozen through this acceptance run');
  await Promise.all(pending);report.result=report.explorationOnly?'EXPLORATION_ONLY_NOT_ACCEPTED':report.scenarios.every(scenario=>scenario.result==='PASS')?'PASS':'FAIL';
 }catch(error){
  report.failure=error.stack;
  if(page){const scenario=report.scenarios.at(-1);scenario.failure=error.stack;scenario.failureState=await page.evaluate(()=>window.toolQA?.state()).catch(()=>null);scenario.failureStatus=await page.locator('#status').innerText().catch(()=>null);scenario.failureEvents=await page.evaluate(()=>window.dimensionProbe?.events()).catch(()=>null);await page.screenshot({path:path.join(directory,'failure.png'),fullPage:true}).catch(()=>{});}
 }
 finally{
  await context?.close();await browser?.close();await new Promise(resolve=>server?server.close(resolve):resolve());report.finishedAt=new Date().toISOString();
  await fs.writeFile(path.join(directory,'report.json'),JSON.stringify(report,null,2));console.log(JSON.stringify({directory,result:report.result,scenarios:report.scenarios.map(scenario=>({device:scenario.device.name,result:scenario.result})),failure:report.failure}));
  if(!['PASS','EXPLORATION_ONLY_NOT_ACCEPTED'].includes(report.result))process.exitCode=1;
 }
})().catch(error=>{console.error(error);process.exitCode=1;});
