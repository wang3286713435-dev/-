#!/usr/bin/env node
// Isolated feasibility only: one frozen frag, public RGB/opacity APIs, original
// selection/ghost modules and a private restoreBaseColors subclass. No product edit.
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const { createRequire } = require('node:module');
const { execFile } = require('node:child_process');
const { promisify } = require('node:util');
const {pathToFileURL}=require('node:url');
const root = path.resolve(__dirname, '../../..');
const runtimeRequire = createRequire(path.join(root, 'packages/bim-viewer-runtime/package.json'));
const sha = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const args = Object.fromEntries(process.argv.slice(2).reduce((pairs, value, index, all) => {
  if (value.startsWith('--')) pairs.push([value.slice(2), all[index + 1]]); return pairs;
}, []));
const expectedFrag = '51718cf092188215e8a0db8f2eba6da5bb1da6569fc433ba5c436e8aa8ee67e8';
const defaultArtifacts = '/Users/vc/.zhuoyu-delivery/isolated-previews/mobile-ifc-tairun-20261104/viewer-021-validation-20261105-1f2wdteb/integration-audit/drag-box/models/metre-multipart';

async function browserProbe() {
  const THREE = await import('three');
  const { FragmentsModels, LodMode } = await import('@thatopen/fragments');
  const { NativeSelectionController } = await import('/selection.mjs');
  const { createGhostIsolationController } = await import('/ghost.mjs');
  const assert = (condition, message) => { if (!condition) throw new Error(message); };
  const stage = async (name, data = {}) => window.recordStage({ name, atMs: performance.now(), ...data });
  const hash = async bytes => [...new Uint8Array(await crypto.subtle.digest('SHA-256', bytes))].map(x => x.toString(16).padStart(2, '0')).join('');
  const width = 1400, height = 560, canvas = document.querySelector('canvas');
  const renderer = new THREE.WebGLRenderer({ canvas, preserveDrawingBuffer: true, antialias: false });
  renderer.setPixelRatio(1); renderer.setSize(width, height, false); renderer.setClearColor('#142234', 1);
  const scene = new THREE.Scene(); scene.add(new THREE.AmbientLight(0xffffff, 2));
  const camera = new THREE.OrthographicCamera(-58, 58, 23.2, -23.2, .01, 1000);
  camera.position.set(50, 7, 100); camera.lookAt(50, 7, 0); camera.updateProjectionMatrix(); camera.updateMatrixWorld(true);
  const cameraState = () => ({ matrix: camera.matrixWorld.toArray(), inverse: camera.matrixWorldInverse.toArray(), projection: camera.projectionMatrix.toArray() });
  const fixedCamera = JSON.stringify(cameraState());
  const gl = renderer.getContext(), debug = gl.getExtension('WEBGL_debug_renderer_info');
  const gpu = { renderer: gl.getParameter(debug ? debug.UNMASKED_RENDERER_WEBGL : gl.RENDERER), vendor: gl.getParameter(debug ? debug.UNMASKED_VENDOR_WEBGL : gl.VENDOR), version: gl.getParameter(gl.VERSION) };
  await stage('actual-gpu', gpu);
  assert(/M4/.test(gpu.renderer) && /Metal/i.test(gpu.renderer) && !/software|swiftshader|llvmpipe/i.test(gpu.renderer), 'Requires actual Apple M4 Metal GPU');
  renderer.debug.checkShaderErrors = true;
  renderer.debug.onShaderError = (context, program, vertex, fragment) => { throw new Error(`SHADER_ERROR ${context.getProgramInfoLog(program)} ${context.getShaderInfoLog(vertex)} ${context.getShaderInfoLog(fragment)}`); };
  let core, model, ghost;
  const restoreCalls = [], comparisons = [], outcomes = [];
  try {
    core = new FragmentsModels('/worker.mjs', { maxWorkers: 2 }); core.settings.maxUpdateRate = 0;
    model = await core.load(new Uint8Array(await (await fetch('/model.frag')).arrayBuffer()), { modelId: 'isolated-source-rgb-feasibility', camera });
    scene.add(model.object); await model.setLodMode(LodMode.ALL_VISIBLE);
    const flush = async () => { await core.update(true); await core.update(true); await core.models.forceUpdateFinish(); };
    await flush(); scene.updateMatrixWorld(true);
    const ids = Array.from(await model.getItemsIdsWithGeometry()), gtIds = Array.from(await model.getGlobalTransformsIds());
    const transforms = await model.getGlobalTransforms(gtIds), samples = await model.getSamples(), sourceMaterials = await model.getMaterials();
    assert(JSON.stringify(ids.slice().sort((a,b)=>a-b)) === '[16,27]', 'Unexpected frozen Product identities');
    assert(gtIds.filter(id => transforms.get(id).itemId === 16).length === 1, 'This feasibility uses the original shared-GT fixture, not a derived multi-GT model');
    const sourceGraph = { ids, gtIds, keyedGlobalTransforms: [...transforms].map(([globalTransformId, data]) => ({ globalTransformId, ...data })),
      keyedSamples: [...samples].map(([sampleId, data]) => ({ sampleId, ...data })), materials: [...sourceMaterials].map(([id, data]) => ({ id, ...data })) };
    assert(sourceGraph.materials.every(material => material.a === 255), 'This fixture proves source RGB only, not mixed source alpha');
    const regions = [];
    for (const list of await model.getItemsGeometry([16, 27], 0)) for (const part of list) {
      const box = new THREE.Box3();
      for (let i=0;i<part.positions.length;i+=3) box.expandByPoint(new THREE.Vector3().fromArray(part.positions,i).applyMatrix4(part.transform).applyMatrix4(model.object.matrixWorld));
      const pixels=[];for(const x of [box.min.x,box.max.x])for(const y of [box.min.y,box.max.y])for(const z of [box.min.z,box.max.z]){
        const p=new THREE.Vector3(x,y,z).project(camera);pixels.push([(p.x+1)*width/2,(1-p.y)*height/2]);
      }
      const left=Math.floor(Math.min(...pixels.map(p=>p[0])))-3,right=Math.ceil(Math.max(...pixels.map(p=>p[0])))+3;
      const top=Math.floor(Math.min(...pixels.map(p=>p[1])))-3,bottom=Math.ceil(Math.max(...pixels.map(p=>p[1])))+3;
      assert(left>=0&&right<=width&&top>=0&&bottom<=height,'Each real part must be inside the fixed camera framebuffer');
      regions.push({ owner:part.localId,representationId:part.representationId,worldCenter:box.getCenter(new THREE.Vector3()).toArray(),left,right,top,bottom });
    }
    regions.sort((a,b)=>a.owner-b.owner||a.worldCenter[0]-b.worldCenter[0]);
    assert(regions.length===3&&regions[0].owner===16&&regions[1].owner===16&&regions[2].owner===27,'Expected two actual owner16 parts and reference27');
    await stage('original-shared-gt-source-verified',{sourceGraph,regions,lod:'PRIVATE_SMALL_FIXTURE_PUBLIC_ALL_VISIBLE'});
    const drawMaterials = async owner => {
      const colors=[];
      for(const chunk of await model.getItemDrawChunks([owner])){
        const mesh=model.tiles.get(chunk.tileId);if(!mesh?.visible)continue;
        const materials=Array.isArray(mesh.material)?mesh.material:[mesh.material];
        for(let i=0;i<chunk.position.length;i++)for(const group of mesh.geometry.groups){
          if(Math.min(chunk.position[i]+chunk.size[i],group.start+group.count)>Math.max(chunk.position[i],group.start)){
            const material=materials[group.materialIndex];colors.push({rgb:material.color.getHexString(),opacity:material.opacity});
          }
        }
      }
      return colors.sort((a,b)=>a.rgb.localeCompare(b.rgb)||a.opacity-b.opacity);
    };
    function regionPixels(raw,region){
      const result=new Uint8Array((region.right-region.left)*(region.bottom-region.top)*4);let next=0;
      for(let y=region.top;y<region.bottom;y++)for(let x=region.left;x<region.right;x++){
        const at=((height-1-y)*width+x)*4;result.set(raw.subarray(at,at+4),next);next+=4;
      }
      return result;
    }
    async function capture(name){
      await flush();renderer.render(scene,camera);
      assert(JSON.stringify(cameraState())===fixedCamera,'The fixed camera matrices changed');assert(gl.getError()===gl.NO_ERROR,'WebGL error after actual framebuffer rendering');
      const raw=new Uint8Array(width*height*4);gl.readPixels(0,0,width,height,gl.RGBA,gl.UNSIGNED_BYTE,raw);
      assert(gl.getError()===gl.NO_ERROR,'WebGL readPixels error');
      const parts=[];
      for(const region of regions){const bytes=regionPixels(raw,region),x=Math.floor((region.left+region.right)/2),y=Math.floor((region.top+region.bottom)/2),at=((height-1-y)*width+x)*4;
        parts.push({...region,rawSha256:await hash(bytes),centerRgba:Array.from(raw.subarray(at,at+4)),raw:bytes});}
      const publicHighlights=await model.getHighlight([16,27]),appearance={owner16:await drawMaterials(16),owner27:await drawMaterials(27)};
      const metadata={name,width,height,rawSha256:await hash(raw),cameraFixed:true,parts:parts.map(({raw,...part})=>part),publicHighlights,appearance};
      await window.recordFrame({...metadata,png:canvas.toDataURL('image/png')});
      return {...metadata,raw,rawParts:parts};
    }
    function difference(a,b){assert(a.length===b.length,'Framebuffer byte lengths differ');let bytesDifferent=0,maxChannelError=0;for(let i=0;i<a.length;i++)if(a[i]!==b[i]){bytesDifferent++;maxChannelError=Math.max(maxChannelError,Math.abs(a[i]-b[i]));}return {bytesDifferent,maxChannelError};}
    async function exact(current,baseline,label){const result=difference(current.raw,baseline.raw);comparisons.push({label,current:current.name,baseline:baseline.name,...result,exact:result.bytesDifferent===0});await stage('exact-framebuffer-comparison',comparisons.at(-1));assert(result.bytesDifferent===0,`${label}: framebuffer must restore exactly; ${result.bytesDifferent} differing bytes`);}
    function referenceUnchanged(current,baseline){const result=difference(current.rawParts[2].raw,baseline.rawParts[2].raw);assert(result.bytesDifferent===0,`${current.name}: independent Product27 pixel ROI changed`);return result;}
    const alpha = async expected => {const highlights=await model.getHighlight([16,27]);assert(highlights.every((value,i)=>value?.opacity===expected[i]),`Public opacity overrides changed: ${JSON.stringify(highlights)}`);return highlights;};
    const sourceColors = frame => {assert(JSON.stringify(frame.appearance.owner16.map(v=>v.rgb))==='["3366e5","ffffff"]','Actual public drawn owner16 materials must retain both source RGB values');assert(frame.appearance.owner27.every(v=>v.rgb==='ffffff'),'Reference27 must retain source white');};
    const baseline=await capture('01-original-source-rgb-alpha1');sourceColors(baseline);
    assert(Math.hypot(...baseline.parts[0].centerRgba.slice(0,3).map((v,i)=>v-baseline.parts[1].centerRgba[i]))>30,'The two source-RGB parts must actually render different framebuffer colors');
    await model.setOpacity([16],.35);await model.setOpacity([27],.06);
    const composite=await capture('02-source-composite-alpha035-006');sourceColors(composite);await alpha([.35,.06]);
    await model.setColor([16],new THREE.Color('#ffd400'));
    const directHighlight=await capture('03-public-setColor-highlight16');referenceUnchanged(directHighlight,composite);assert(difference(directHighlight.raw,composite.raw).bytesDifferent>0,'Highlight must actually change framebuffer pixels');
    await model.resetColor([16]);
    const directReset=await capture('04-public-resetColor16-restores-composite');await exact(directReset,composite,'public-resetColor-preserves-both-source-parts-and-reference');await alpha([.35,.06]);sourceColors(directReset);
    const palette=new NativeSelectionController({model,fragments:core,resolveBaseColor:()=> '#8195a3',createColor:value=>new THREE.Color(value)});
    outcomes.push({operation:'unmodified-category-controller-select16',result:await palette.select({stableId:'actual-owner16',localIds:[16],color:'#ffd400'})});
    await palette.clear();
    const paletteClear=await capture('05-production-controller-palette-clear-counterexample');referenceUnchanged(paletteClear,composite);
    assert(paletteClear.appearance.owner16.every(value=>value.rgb==='8195a3'),'The unmodified category controller must reproduce the current palette counterexample');
    assert(difference(paletteClear.raw,composite.raw).bytesDifferent>0,'The current palette policy counterexample must differ in actual framebuffer pixels');
    await model.resetColor([16,27]);await exact(await capture('06-recover-source-after-palette-counterexample'),composite,'recover-source-after-palette-counterexample');
    class SourcePolicyProbe extends NativeSelectionController {
      async restoreBaseColors(localIds){restoreCalls.push([...localIds]);if(localIds.length)await model.resetColor(localIds);}
    }
    const probe=new SourcePolicyProbe({model,fragments:core,resolveBaseColor:()=>{throw new Error('Private source probe cannot choose one RGB per owner');},createColor:value=>new THREE.Color(value)});
    outcomes.push({operation:'private-source-probe-select16',result:await probe.select({stableId:'actual-owner16',localIds:[16],color:'#ffd400'})});
    const selectedA=await capture('07-private-source-probe-selected16');referenceUnchanged(selectedA,composite);
    outcomes.push({operation:'private-source-probe-clear16',result:await probe.clear()});
    await exact(await capture('08-private-source-probe-clear16'),composite,'private-source-probe-clear-A-restores-exact-composite');await alpha([.35,.06]);
    const first=probe.select({stableId:'actual-owner16',localIds:[16],color:'#ffd400'});await Promise.resolve();
    const second=probe.select({stableId:'actual-owner27',localIds:[27],color:'#ff00aa'});
    const supersession=await Promise.all([first,second]);
    assert(supersession[0].accepted===false&&supersession[1].accepted===true,'Actual queued A-to-B requests must return false/true');
    assert(probe.current?.stableId==='actual-owner27','The actual latest B selection must own stable identity');
    const swapped=await capture('09-private-source-probe-A-to-B');
    for(const index of [0,1])assert(difference(swapped.rawParts[index].raw,composite.rawParts[index].raw).bytesDifferent===0,'A-to-B must exactly restore both actual owner16 source RGB parts');
    assert(difference(swapped.rawParts[2].raw,composite.rawParts[2].raw).bytesDifferent>0,'B must actually highlight in the framebuffer');
    outcomes.push({operation:'actual-A-to-B-supersession',result:supersession});await alpha([.35,.06]);
    outcomes.push({operation:'private-source-probe-clear27',result:await probe.clear()});
    await exact(await capture('10-private-source-probe-clear-B'),composite,'private-source-probe-clear-B-restores-exact-composite');await alpha([.35,.06]);
    ghost=createGhostIsolationController({getModel:()=>model,geometryIds:[16,27],sourceOpacityGroups:[{opacity:1,localIds:[16,27]}],sourceMinimumOpacityGroups:[{opacity:1,localIds:[16,27]}],skippedMixedIds:[],baseCeiling:.72,ghostCeiling:.06});
    assert(await ghost.apply(),'Actual source ghost controller base opacity must apply');
    const common=await capture('11-actual-ghost-controller-common072-source-rgb');sourceColors(common);await alpha([.72,.72]);
    assert(await ghost.setTarget([16]),'Actual ghost target16 must apply');
    const ghostBaseline=await capture('12-ghost16-source-baseline-072-006');sourceColors(ghostBaseline);await alpha([.72,.06]);
    outcomes.push({operation:'source-probe-select16-during-ghost',result:await probe.select({stableId:'actual-owner16',localIds:[16],color:'#ffd400'})});
    const ghostA=await capture('13-ghost16-plus-source-probe-highlight16');referenceUnchanged(ghostA,ghostBaseline);
    outcomes.push({operation:'source-probe-clear16-during-ghost',result:await probe.clear()});
    await exact(await capture('14-clear-source-highlight16-keeps-ghost'),ghostBaseline,'clear-highlight-A-must-not-clear-ghost-or-source-RGB');await alpha([.72,.06]);assert(JSON.stringify(ghost.target())==='[16]','Clearing highlight must not clear ghost target');
    outcomes.push({operation:'source-probe-select27-during-ghost',result:await probe.select({stableId:'actual-owner27',localIds:[27],color:'#ff00aa'})});
    await capture('15-ghost16-plus-source-probe-highlight27');outcomes.push({operation:'source-probe-clear27-during-ghost',result:await probe.clear()});
    await exact(await capture('16-clear-source-highlight27-keeps-ghost'),ghostBaseline,'clear-highlight-B-must-not-clear-ghost-or-source-RGB');await alpha([.72,.06]);
    assert(await ghost.setTarget(null),'Actual ghost close must apply common base opacity');
    const ghostClosed=await capture('17-close-ghost-restores-common072-source-rgb');
    await exact(ghostClosed,common,'closing-ghost-restores-common072-exactly');await alpha([.72,.72]);sourceColors(ghostClosed);assert(ghost.target()===null,'Ghost target must be cleared');
    await model.resetOpacity([16,27]);
    const cleaned=await capture('18-cleanup-source-opacity-and-rgb-restored');await exact(cleaned,baseline,'isolated-cleanup-restores-original-source-framebuffer');sourceColors(cleaned);
    const finalRawMaterials=await model.getMaterials();
    for(const [id,material] of sourceMaterials)assert(JSON.stringify(finalRawMaterials.get(id))===JSON.stringify(material),'Public source material records must remain unchanged');
    await stage('feasibility-complete',{comparisons,restoreCalls,supersession,scope:'ISOLATED_PUBLIC_RESET_COLOR_GPU_FEASIBILITY_NOT_PRODUCT_INTEGRATION'});
    return {scope:'ISOLATED_PUBLIC_RESET_COLOR_GPU_FEASIBILITY_NOT_PRODUCT_INTEGRATION',gpu,camera:cameraState(),sourceGraph,regions,comparisons,restoreCalls,outcomes,supersession,
      productionPaletteCounterexamplePreserved:true,sourcePolicyImplementedInProduction:false,privateSubclassOnly:true,originalFragmentLoadedOnce:true,editorCalled:false,modelSaveCalled:false,
      sourceMixedAlphaProved:false,nativeRebindProved:false,realEngineeringMultiLocalIdMappingProved:false,modelOnlyComplete:false,formalContractComplete:false,physicalDeviceComplete:false};
  } finally {
    ghost?.dispose();await core?.dispose();renderer.dispose();renderer.forceContextLoss();
    await stage('dispose-complete',{ghostDisposed:true,coreDisposed:true,rendererDisposed:true,contextReleased:true});
  }
}

(async()=>{
  const artifacts=await fs.realpath(path.resolve(args.artifacts||defaultArtifacts));
  const output=await fs.realpath(args.output?(await fs.mkdir(path.resolve(args.output),{recursive:false,mode:0o700}),path.resolve(args.output)):await fs.mkdtemp('/Users/vc/.codex/tmp/viewer-source-rgb-gpu-'));
  const sdk=path.join(path.dirname(runtimeRequire.resolve('@thatopen/fragments')),'index.mjs'),worker=path.join(path.dirname(sdk),'Worker/worker.mjs');
  const threeRoot=path.dirname(path.dirname(runtimeRequire.resolve('three'))),webIfc=path.join(path.dirname(runtimeRequire.resolve('web-ifc')),'web-ifc-api.js');
  const sources=new Map([['model.frag',path.join(artifacts,'model.frag')],['source.ifc',path.join(artifacts,'source.ifc')],['manifest.json',path.join(artifacts,'manifest.json')],['component-index.json',path.join(artifacts,'component-index.json')],
    ['selection.mjs',path.join(root,'packages/bim-viewer-runtime/src/native-selection-controller.mjs')],['ghost.mjs',path.join(root,'packages/bim-viewer-runtime/src/viewer-ghost-isolation.mjs')],
    ['sdk.mjs',sdk],['worker.mjs',worker],['three.module.js',path.join(threeRoot,'build/three.module.js')],['three.core.js',path.join(threeRoot,'build/three.core.js')],['web-ifc.js',webIfc],['probe.cjs',__filename]]);
  const report={scope:'ISOLATED_PUBLIC_RESET_COLOR_GPU_FEASIBILITY_NOT_PRODUCT_INTEGRATION',result:'RUNNING',startedAt:new Date().toISOString(),output,artifacts,sourceHashes:{},stages:[],frames:[],errors:[],servedFiles:[],
    parameters:{fixedCamera:'ORTHOGRAPHIC_1400_560',background:'#142234',originalFragmentLoadCount:1,lod:'PRIVATE_SMALL_FIXTURE_ALL_VISIBLE',publicSDKOnly:true,privateSourcePolicySubclass:true,
      editorCalled:false,modelSaveCalled:false,originalIfcConvertedAgain:false,rekeyed:false,newModelFactoryCalled:false,sourceMixedAlphaProved:false,productIntegrationComplete:false,physicalDeviceComplete:false}};
  let servedWorker=worker;
  if(args['worker-compat']==='1'){
    const helper=path.join(root,'packages/bim-viewer-runtime/src/viewer-sdk-worker-compat.mjs');
    const {prepareViewerWorkerBlob}=await import(pathToFileURL(helper).href);
    const blob=new Blob([await fs.readFile(worker)],{type:'text/javascript'}),prepared=await prepareViewerWorkerBlob(blob);
    if(prepared.blob===blob)throw new Error('Expected exact pinned SDK compatibility to be applied');
    servedWorker=path.join(output,'prepared-worker.mjs');await fs.writeFile(servedWorker,Buffer.from(await prepared.blob.arrayBuffer()));
    report.workerCompatibility={status:prepared.status,sourceSha256:prepared.sourceSha256,preparedSha256:sha(await fs.readFile(servedWorker))};
    sources.set('worker-compat-helper.mjs',helper);sources.set('prepared-worker.mjs',servedWorker);
  }
  for(const [name,filename] of sources){const bytes=await fs.readFile(filename);report.sourceHashes[name]={path:filename,sizeBytes:bytes.length,sha256:sha(bytes)};}
  if(report.sourceHashes['model.frag'].sha256!==expectedFrag||report.sourceHashes['model.frag'].sizeBytes!==1060)throw new Error('Wrong original frozen shared-GT fragment');
  report.runtimeGitHead=(await promisify(execFile)('git',['rev-parse','HEAD'],{cwd:root})).stdout.trim();
  const exact=new Map([['/sdk.mjs',sdk],['/worker.mjs',servedWorker],['/model.frag',sources.get('model.frag')],['/selection.mjs',sources.get('selection.mjs')],['/ghost.mjs',sources.get('ghost.mjs')],['/web-ifc.js',webIfc]]);
  const html=`<!doctype html><meta charset="utf-8"><style>html,body{margin:0;background:#142234}canvas{display:block;width:1400px;height:560px}</style><canvas width="1400" height="560"></canvas><script type="importmap">{"imports":{"three":"/three/build/three.module.js","three/":"/three/","@thatopen/fragments":"/sdk.mjs","web-ifc":"/web-ifc.js"}}</script><script type="module">window.probe=(${browserProbe.toString()})();</script>`;
  const server=http.createServer(async(request,response)=>{try{const pathname=new URL(request.url,'http://127.0.0.1').pathname;
    if(pathname==='/'){response.setHeader('content-type','text/html');response.end(html);return;}if(pathname==='/favicon.ico'){response.writeHead(204);response.end();return;}
    let filename=exact.get(pathname);if(!filename&&pathname.startsWith('/three/')){const candidate=path.resolve(threeRoot,pathname.slice(7));if(candidate.startsWith(threeRoot+path.sep))filename=candidate;}
    if(!filename){response.writeHead(404);response.end();return;}const bytes=await fs.readFile(filename);report.servedFiles.push({pathname,path:filename,sizeBytes:bytes.length,sha256:sha(bytes)});
    response.setHeader('content-type',/\.(mjs|js)$/.test(filename)?'text/javascript':'application/octet-stream');response.end(bytes);
  }catch(error){report.errors.push({kind:'HTTP',message:error.message});response.writeHead(500);response.end();}});
  let browser,context,timer;
  try{
    await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));const {chromium}=require('playwright'),executablePath=args['chrome-path']||chromium.executablePath();
    report.browser={executablePath,executableSha256:sha(await fs.readFile(executablePath)),ownership:'OWN_LAUNCHED_CHROME_FOR_TESTING_NO_EXTERNAL_ATTACH',launchArgs:['--use-angle=metal','--renderer-process-limit=1','--js-flags=--max-old-space-size=1536']};
    browser=await chromium.launch({executablePath,headless:true,args:report.browser.launchArgs});report.browser.version=browser.version();
    context=await browser.newContext({viewport:{width:1400,height:560},deviceScaleFactor:1});const url=`http://127.0.0.1:${server.address().port}/`;
    await context.route('**/*',route=>new URL(route.request().url()).origin===new URL(url).origin?route.continue():route.abort());
    const page=await context.newPage();page.on('pageerror',error=>report.errors.push({kind:'PAGE',message:error.message}));page.on('console',message=>{if(message.type()==='error')report.errors.push({kind:'CONSOLE',message:message.text()});});
    await page.exposeFunction('recordStage',async event=>{report.stages.push(event);await fs.writeFile(path.join(output,'progress.json'),JSON.stringify(report,null,2)+'\n');process.stdout.write(JSON.stringify({stage:event.name,label:event.label})+'\n');});
    await page.exposeFunction('recordFrame',async payload=>{const {png,...details}=payload,bytes=Buffer.from(png.split(',')[1],'base64'),filename=details.name+'.png';await fs.writeFile(path.join(output,filename),bytes,{flag:'wx'});report.frames.push({...details,filename,pngSha256:sha(bytes)});});
    report.feasibility=await Promise.race([(async()=>{await page.goto(url,{waitUntil:'domcontentloaded'});return page.evaluate(()=>window.probe);})(),new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error('SOURCE_RGB_GPU_DEADLINE_60000MS')),60000);})]);
    if(report.errors.length)throw new Error('Page/console/HTTP/shader errors present');
    if(!report.stages.some(stage=>stage.name==='dispose-complete'&&stage.coreDisposed&&stage.rendererDisposed))throw new Error('Missing explicit cleanup');
    report.result='PASS_GPU_FEASIBILITY_CURRENT_PRODUCT_PALETTE_GAP_CONFIRMED';
  }catch(error){report.result='FAIL_GPU_FEASIBILITY';report.failure={name:error.name,message:error.message,stack:error.stack};}
  finally{
    clearTimeout(timer);await context?.close();await browser?.close();report.browserClosed=true;await new Promise(resolve=>server.close(resolve));
    report.sourceUnchanged={};for(const [name,filename] of sources)report.sourceUnchanged[name]=sha(await fs.readFile(filename))===report.sourceHashes[name].sha256;
    if(Object.values(report.sourceUnchanged).some(value=>!value))report.result='FAIL_SOURCE_CHANGED';
    report.finishedAt=new Date().toISOString();await fs.writeFile(path.join(output,'report.json'),JSON.stringify(report,null,2)+'\n',{flag:'wx'});
    process.stdout.write(JSON.stringify({output,result:report.result,frames:report.frames.length,errors:report.errors,failure:report.failure})+'\n');
    process.exitCode=report.result.startsWith('PASS_')?0:1;
  }
})().catch(error=>{console.error(error);process.exitCode=1;});
