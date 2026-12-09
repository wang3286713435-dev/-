#!/usr/bin/env node
// Isolated, bounded public-SDK animation diagnostic. Never modifies the viewer or source artifacts.
// --mode animation (default) | wire-copy | calibration; calibration is forensic only.
// Normal Chromium GPU selection by default; --gpu software explicitly disables GPU.
import fs from 'node:fs/promises';
import path from 'node:path';
import http from 'node:http';
import crypto from 'node:crypto';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

const repo = fileURLToPath(new URL('../../../', import.meta.url));
const runtimeRequire = createRequire(path.join(repo, 'packages/bim-viewer-runtime/package.json'));
const require = createRequire(import.meta.url);
const args = Object.fromEntries(process.argv.slice(2).reduce((all, value, i, values) => {
  if (value.startsWith('--')) all.push([value.slice(2), values[i + 1]]);
  return all;
}, []));
args.mode ??= 'animation';
if (!['animation', 'wire-copy', 'calibration'].includes(args.mode)) throw new Error('Unknown diagnostic mode');
if (!args.artifacts || !args.output) throw new Error('Required: --artifacts DIR --output NEWDIR');
const artifacts = path.resolve(args.artifacts), output = path.resolve(args.output);
const timeoutMs = Number(args['timeout-ms'] || 60000);
if (!Number.isFinite(timeoutMs) || timeoutMs < 1000 || timeoutMs > 60000) throw new Error('Timeout must be 1000..60000ms');
await fs.mkdir(output, { recursive: false, mode: 0o700 });
const sha = data => crypto.createHash('sha256').update(data).digest('hex');
const fragmentPath = path.join(artifacts, 'model.frag');
const originalBytes = await fs.readFile(fragmentPath);
const manifestBytes = await fs.readFile(path.join(artifacts, 'manifest.json'));
const manifest = JSON.parse(manifestBytes);
const indexBytes = await fs.readFile(path.join(artifacts, 'component-index.json'));
const fragmentDescriptor = manifest.artifacts.find(x => x.path === 'model.frag');
if (!fragmentDescriptor || sha(originalBytes) !== fragmentDescriptor.checksum) throw new Error('Source fragment hash mismatch');
const sdk = path.join(path.dirname(runtimeRequire.resolve('@thatopen/fragments')), 'index.mjs');
const sdkRoot = path.dirname(sdk);
const threeRoot = path.dirname(path.dirname(runtimeRequire.resolve('three')));
const webIfc = path.join(path.dirname(runtimeRequire.resolve('web-ifc')), 'web-ifc-api.js');
const playwright = args['playwright-module'] ? require(path.resolve(args['playwright-module'])) : require('playwright');
const report = { status: 'RUNNING_ISOLATED_SEMANTIC_EXPLOSION_DIAGNOSTIC', startedAt: new Date().toISOString(),
  sourceSha256: manifest.source.checksum, fragmentSha256: sha(originalBytes), sourceSizeBytes: manifest.source.sizeBytes,
  manifestSha256: sha(manifestBytes), sdkSha256: sha(await fs.readFile(sdk)),
  parameters: { mode: args.mode || 'calibration', progress: args.mode === 'animation' ? 0.6 : null, gpuRequested: args.gpu || 'hardware-allowed', displacementFactor: 0.14, deadlineMs: timeoutMs, maxWorkers: 2,
    browserJsHeapLimitMiB: 1536, perFrameEdits: false, saveCalled: false, lodMode: 'DEFAULT' }, stages: [], consoleErrors: [] };

async function browserProbe() {
  const THREE = await import('three');
  const { FragmentsModels } = await import('@thatopen/fragments');
  const stage = async (name, data={}) => {window.__stage=name; await window.recordStage({name, atMs:performance.now(), ...data});};
  let camera = new THREE.PerspectiveCamera(60, 1, 0.01, 100000);
  const core = new FragmentsModels('/worker.mjs', {maxWorkers:2});
  core.settings.maxUpdateRate = 0;
  let renderer;
  try {
    const model = await core.load(new Uint8Array(await (await fetch('/model.frag')).arrayBuffer()), {modelId:'semantic-wire-calibration',camera});
    const box=model.box, center=box.getCenter(new THREE.Vector3()), diag=box.getSize(new THREE.Vector3()).length();
    camera.position.copy(center).add(new THREE.Vector3(diag,diag,diag));camera.lookAt(center);camera.updateMatrixWorld(true);
    const scene=new THREE.Scene();scene.add(model.object);
    scene.add(new THREE.AmbientLight(0xffffff,2));
    renderer=new THREE.WebGLRenderer({canvas:document.querySelector('canvas'),preserveDrawingBuffer:true});
    renderer.setSize(600,600,false);
    const gl=renderer.getContext(), debug=gl.getExtension('WEBGL_debug_renderer_info');
    const rendererName=gl.getParameter(debug?debug.UNMASKED_RENDERER_WEBGL:gl.RENDERER);
    await stage('gl-context',{renderer:rendererName,vendor:gl.getParameter(debug?debug.UNMASKED_VENDOR_WEBGL:gl.VENDOR),software:/swiftshader|llvmpipe|software/i.test(rendererName)});
    for(let i=0;i<3;i++){await core.update(true); await new Promise(r=>setTimeout(r,40));}
    renderer.render(scene,camera);
    const itemCount=(await model.getGlobalTransformsIds()).length;
    const ids=await model.getLocalIdsFromItemIds(Array.from({length:itemCount},(_,i)=>i));
    if(itemCount<5 && window.__fixtureOrtho){camera=new THREE.OrthographicCamera(-60,60,20,-20,0.01,1000);camera.position.copy(center).add(new THREE.Vector3(0,0,100));camera.lookAt(center);camera.updateMatrixWorld(true);model.useCamera(camera);renderer.setSize(1200,400,false);await core.update(true);await core.update(true);renderer.render(scene,camera);}
    const wireTiles=()=>[...model.tiles.values()].filter(x=>x.geometry.getAttribute('itemFirst'));
    const meshSnapshot=wireTiles().map(mesh=>({mesh,geometry:mesh.geometry,count:mesh.geometry.getAttribute('itemFirst').count,instanceCount:mesh.geometry.instanceCount,ids:new Uint32Array(mesh.geometry.getAttribute('itemFirst').count)}));
    await stage('settled', {itemCount,wireTiles:meshSnapshot.length,wireInstances:meshSnapshot.reduce((n,x)=>n+x.count,0), shellTiles:[...model.tiles.values()].filter(x=>x.geometry.getAttribute('id')).length});
    if(!meshSnapshot.length && window.__probeMode === 'calibration')throw new Error('No loaded Wire LOD in fixed camera');
    if (window.__probeMode === 'wire-copy') {
      const start = performance.now();
      const geometries = await model.getItemsGeometry(ids, 1);
      let records=0,vertices=0,bytes=0;
      for(const list of geometries) for(const g of list) {records++;vertices+=(g.positions?.length??0)/3;bytes+=(g.positions?.byteLength??0)+(g.indices?.byteLength??0);}
      const extraction={elapsedMs:performance.now()-start,lists:geometries.length,records,vertices,bytes,partCounts:geometries.length<5?geometries.map(x=>x.map(g=>g.localId)):undefined};
      await stage('wire-copy',{extraction});return {extraction};
    }
    if (window.__probeMode === 'animation') {
      const { createSemanticExplosionAnimation } = await import('/animation.mjs');
      const { EditRequestType } = await import('@thatopen/fragments');
      const cameraBefore=camera.matrixWorld.toArray();
      const worldOffsets=new Map(ids.map((id,i)=>[id, ids.length<5 ? [8, 8, 0] : null]));
      const boxes=await model.getBoxes(ids);
      if(ids.length>=5) ids.forEach((id,i)=> {const direction=boxes[i].getCenter(new THREE.Vector3()).sub(center);if(direction.lengthSq()>1e-20)direction.normalize();worldOffsets.set(id,direction.multiplyScalar(diag*0.14).toArray());});
      const transforms=await model.getGlobalTransforms(), targetProgress=0.6;
      const inverse=new THREE.Matrix3().setFromMatrix4(model.object.matrixWorld).invert();
      const actions=[...transforms].map(([localId,data])=>{const offset=new THREE.Vector3().fromArray(worldOffsets.get(data.itemId)).multiplyScalar(targetProgress).applyMatrix3(inverse);return {type:EditRequestType.UPDATE_GLOBAL_TRANSFORM,localId,data:{...data,position:data.position.map((x,i)=>x+offset.getComponent(i))}};});
      const editStart=performance.now();await core.editor.edit(model.modelId,actions,{removeRedo:true});
      const target=[...core.models.list.values()].find(x=>x.parentModelId===model.modelId);if(!target)throw new Error('No official target delta');
      await stage('official-target',{elapsedMs:performance.now()-editStart,actionCount:actions.length});
      await core.update(true);await core.update(true);
      const render=()=>renderer.render(scene,camera);
      const frames=[];
      const originals=[...target.tiles.values()].map(mesh=>({mesh,material:mesh.material,frustumCulled:mesh.frustumCulled,visible:mesh.visible}));
      const animation=await createSemanticExplosionAnimation({model:target,worldOffsets,settle:()=>core.update(true),requestRender:render,
        styleFor:id=>({color:ids.indexOf(id)%2?'#1e8fff':'#ef7544',opacity:1}),isVisible:()=>true,
        onFrame:frame=>{if(frames.length<3&&(frames.length===0||frame.elapsedMs>=(frames.length===1?180:380)))frames.push({ ...frame,png:renderer.domElement.toDataURL('image/png') });}});
      const receipt=await animation.play({fromProgress:0,targetProgress,onStart:()=>{frames.push({stage:'old-position-rendered',coefficient:animation.getCoefficient(),png:renderer.domElement.toDataURL('image/png')});}});
      frames.push({stage:'official-final',coefficient:0,png:renderer.domElement.toDataURL('image/png')});
      await window.recordFrames(frames);
      const finalBoxes=await target.getBoxes(ids.slice(0,3));
      const bboxErrors=finalBoxes.map((b,i)=>b.getCenter(new THREE.Vector3()).sub(boxes[i].getCenter(new THREE.Vector3())).distanceTo(new THREE.Vector3().fromArray(worldOffsets.get(ids[i])).multiplyScalar(targetProgress)));
      const restored=originals.every(x=>x.mesh.material===x.material&&x.mesh.frustumCulled===x.frustumCulled&&x.mesh.visible===x.visible);
      const cameraFixed=JSON.stringify(camera.matrixWorld.toArray())===JSON.stringify(cameraBefore);
      await stage('animation-complete',{receipt,cameraFixed,bboxErrors,restored});
      return {receipt,cameraFixed,bboxErrors,restored};
    }
    const originalFrozen=model.frozen;model.frozen=false;
    // Deliberately establish non-default color, alpha, selection and hidden state.
    await model.setColor([ids[0]],new THREE.Color(0.2,0.4,0.6));
    await model.setOpacity([ids[0]],0.35);
    await model.setVisible([ids[1]],false);
    await core.update(true);
    const highlights=await model.getHighlight(ids), visible=await model.getVisible(ids);
    const before=performance.now();
    const rounds=Math.ceil(Math.log2(itemCount));
    const timings=[];
    for(let bit=0;bit<rounds;bit++){
      const t=performance.now();
      await model.setColor(ids,new THREE.Color(0,0,0));
      await model.setColor(ids.filter((_,i)=>(i & (1<<bit))!==0),new THREE.Color(1,1,1));
      await core.update(true); await core.update(true);
      for(const state of meshSnapshot){
        if(!wireTiles().includes(state.mesh)||state.mesh.geometry!==state.geometry||state.geometry.instanceCount!==state.instanceCount||state.geometry.getAttribute('itemFirst').count!==state.count)throw new Error('Wire geometry/instance identity changed during calibration');
        const colors=state.geometry.getAttribute('itemHighlightColor');
        if(!colors?.array||colors.count!==state.count)throw new Error('Wire public highlight attribute missing');
        for(let i=0;i<state.count;i++){
          const x=colors.array[i*3];
          if(x!==0&&x!==1)throw new Error('Nonbinary Wire color');
          if(x===1)state.ids[i]|=(1<<bit);
        }
      }
      timings.push(performance.now()-t);
    }
    const elapsedMs=performance.now()-before;
    let invalid=0;for(const state of meshSnapshot)for(const i of state.ids)if(i>=itemCount)invalid++;
    await stage('calibrated',{elapsedMs,rounds,timings,invalid,mappedInstances:meshSnapshot.reduce((n,x)=>n+x.count,0)});
    const restoreStart=performance.now();
    await model.resetHighlight(ids);
    const groups=new Map();
    for(let i=0;i<ids.length;i++){
      const def=highlights[i];if(!def||Object.keys(def).length===0)continue;
      const key=JSON.stringify(def);if(!groups.has(key))groups.set(key,{def,ids:[]});groups.get(key).ids.push(ids[i]);
    }
    for(const {def,ids:group} of groups.values())await model.highlight(group,def);
    await core.update(true);
    const after=await model.getHighlight(ids),afterVisible=await model.getVisible(ids);
    const restore={elapsedMs:performance.now()-restoreStart,highlightEqual:JSON.stringify(highlights)===JSON.stringify(after),visibilityEqual:JSON.stringify(visible)===JSON.stringify(afterVisible),groups:groups.size};
    model.frozen=originalFrozen;
    // Wire extraction alternative remains public and has localId identity.
    const t=performance.now(); const geometries=await model.getItemsGeometry(ids,1);
    let records=0,vertices=0,bytes=0;
    for(const list of geometries)for(const g of list){records++;vertices+=g.positions.length/3;bytes+=(g.positions?.byteLength??0)+(g.indices?.byteLength??0);}
    const extraction={elapsedMs:performance.now()-t,lists:geometries.length,records,vertices,bytes};
    await stage('restored',{restore,extraction});
    return {calibration:{elapsedMs,rounds,timings,invalid},restore,extraction};
  } finally {renderer?.dispose();await core.dispose();}
}

const html = `<!doctype html><meta charset="utf-8"><canvas width="600" height="600" style="width:600px;height:600px"></canvas>
<script type="importmap">{"imports":{"three":"/three/build/three.module.js","three/":"/three/","@thatopen/fragments":"/sdk.mjs","web-ifc":"/web-ifc.js"}}</script>
<script type="module">window.__probeMode = ${JSON.stringify(args.mode || "calibration")}; window.__fixtureOrtho = ${args["fixture-ortho"] === "true"}; window.probe = (${browserProbe.toString()})();</script>`;
const server = http.createServer(async (request, response) => {
  try {
    const pathname = new URL(request.url, 'http://127.0.0.1').pathname;
    if (pathname === '/') { response.setHeader('content-type', 'text/html'); response.end(html); return; }
    const exact = new Map([['/animation.mjs', path.join(repo, 'packages/bim-viewer-runtime/src/viewer-semantic-explosion-animation.mjs')], ['/sdk.mjs', sdk], ['/worker.mjs', path.join(sdkRoot, 'Worker/worker.mjs')],
      ['/web-ifc.js', webIfc], ['/model.frag', fragmentPath], ['/component-index.json', path.join(artifacts, 'component-index.json')]]);
    let target = exact.get(pathname);
    if (!target && pathname.startsWith('/three/')) { target = path.resolve(threeRoot, pathname.slice(7));
      if (!target.startsWith(threeRoot + path.sep)) target = undefined; }
    if (!target) { response.writeHead(404); response.end(); return; }
    response.setHeader('content-type', /\.(mjs|js)$/.test(target) ? 'text/javascript' : 'application/octet-stream');
    response.end(await fs.readFile(target));
  } catch { response.writeHead(500); response.end(); }
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const url = `http://127.0.0.1:${server.address().port}/`;
let browser;
let deadlineTimer;
let memoryTimer;
let memorySampling = false;
report.browserProcessMemory = { method: 'CURRENT_LAUNCHED_BROWSER_CDP_SystemInfo_getProcessInfo_then_exact_PID_ps_RSS',
  includesOtherSystemBrowsers: false, samples: 0, peakSumRssBytes: 0, observations: [] };
try {
  browser = await playwright.chromium.launch({ headless: true,
    args: [...(args.gpu === 'software' ? ['--disable-gpu'] : []), '--renderer-process-limit=1', '--js-flags=--max-old-space-size=1536'] });
  const cdp = await browser.newBrowserCDPSession();
  const sampleMemory = async () => {
    if (memorySampling) return;
    memorySampling = true;
    try {
      const { processInfo } = await cdp.send('SystemInfo.getProcessInfo');
      const pids = processInfo.map(x => Number(x.id)).filter(x => Number.isInteger(x) && x > 0);
      const { stdout } = await promisify(execFile)('ps', ['-o', 'pid=,rss=', '-p', pids.join(',')]);
      const rss = stdout.trim().split('\n').map(line => Number(line.trim().split(/\s+/)[1]) * 1024).filter(Number.isFinite);
      const sumRssBytes = rss.reduce((a, b) => a + b, 0);
      report.browserProcessMemory.samples++;
      report.browserProcessMemory.peakSumRssBytes = Math.max(report.browserProcessMemory.peakSumRssBytes, sumRssBytes);
      report.browserProcessMemory.observations.push({ at: new Date().toISOString(),
        afterStage: report.stages.at(-1)?.name ?? 'browser-starting', pids, sumRssBytes });
    } catch (error) { report.browserProcessMemory.measurementError = error.message; }
    finally { memorySampling = false; }
  };
  await sampleMemory();
  memoryTimer = setInterval(sampleMemory, 100);
  const context = await browser.newContext({ viewport: { width: 600, height: 600 } });
  await context.route('**/*', route => new URL(route.request().url()).origin === new URL(url).origin ? route.continue() : route.abort());
  const page = await context.newPage();
  page.on('pageerror', error => report.consoleErrors.push(error.message));
  page.on('console', message => {if(message.type() === 'error')report.consoleErrors.push(message.text());});
  await page.exposeFunction('recordFrames', async frames => { report.frames=[];for(let i=0;i<frames.length;i++){const {png,...details}=frames[i];const filename=`frame-${i}.png`;await fs.writeFile(path.join(output,filename),Buffer.from(png.split(',')[1],'base64'));report.frames.push({...details,filename});}});
  await page.exposeFunction('recordStage', async event => { report.stages.push(event);
    await fs.writeFile(path.join(output, 'progress.json'), JSON.stringify(report, null, 2) + '\n');
    console.log(JSON.stringify({ stage: event.name, elapsedMs: event.elapsedMs, heap: event.heap })); });
  const deadline = new Promise((_, reject) => { deadlineTimer = setTimeout(() => reject(new Error('DIAGNOSTIC_DEADLINE_60000MS')), timeoutMs); });
  report.result = await Promise.race([(async () => { await page.goto(url, { waitUntil: 'domcontentloaded', timeout: timeoutMs });
    return page.evaluate(() => window.probe); })(), deadline]);
  report.status = 'COMPLETED';
} catch (error) { report.status = 'FAILED_OR_TIMED_OUT'; report.error = { name: error.name, message: error.message }; }
finally {
  clearTimeout(deadlineTimer);
  clearInterval(memoryTimer);
  await browser?.close(); await new Promise(resolve => server.close(resolve));
  report.fragmentUnchanged = sha(await fs.readFile(fragmentPath)) === sha(originalBytes);
  report.finishedAt = new Date().toISOString();
  await fs.writeFile(path.join(output, 'report.json'), JSON.stringify(report, null, 2) + '\n', { flag: 'wx' });
  console.log(JSON.stringify({ status: report.status, output, fragmentUnchanged: report.fragmentUnchanged, error: report.error }));
}
process.exitCode = report.status === 'COMPLETED' ? 0 : 1;
