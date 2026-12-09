#!/usr/bin/env node
// Private thin host exercises the public mount API and actual converted model.
// Launches only its own browser. The bridge is not added to production runtime.
const fs=require('node:fs/promises'),path=require('node:path'),os=require('node:os'),http=require('node:http'),crypto=require('node:crypto'),assert=require('node:assert/strict');
const {createRequire}=require('node:module'),{pathToFileURL}=require('node:url');
const root=path.resolve(__dirname,'../../..'),req=createRequire(path.join(root,'workers/bim-fragments-worker/viewer-preview/package.json'));
const {chromium}=require('playwright');const hash=b=>crypto.createHash('sha256').update(b).digest('hex');
(async()=>{
 const dir=await fs.realpath(await fs.mkdtemp(path.join(process.env.COMPOSITION_QA_DIR||os.tmpdir(),'viewer-composition-')));
 const input=path.join(dir,'host'),output=path.join(dir,'build');await fs.mkdir(input);
 const report={scope:'PRIVATE_THIN_HOST_PUBLIC_API_REAL_MODEL',startedAt:new Date().toISOString(),result:'FAIL',checks:[],states:[],pageErrors:[],consoleErrors:[],assets:[]};
 let browser,context,page,server;const pending=[];
 try{
  const main=path.join(root,'packages/bim-viewer-runtime/src/main.js');report.source={path:main,sha256:hash(await fs.readFile(main))};
  await fs.writeFile(path.join(input,'index.html'),'<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"><link rel="icon" href="data:,"><title>Private shared Viewer tool composition</title></head><body><div id="app"></div><script type="module" src="/entry.mjs"></script></body></html>');
  await fs.writeFile(path.join(input,'entry.mjs'),`import {mountViewer} from ${JSON.stringify(main)};const life=new AbortController();const viewer=mountViewer({mode:'sample',title:'共享 Viewer 工具组合验证',workerPath:'/fragments-worker.mjs',signal:life.signal,sampleSidecars:{classification:{path:'/assets/engineering-classification-v2.json',sizeBytes:5638526,checksum:'6f9bd7e20779f763c8cfbcdd7215390a294473e44af12ec1c53bcc8ba6d9b05b'},material:{path:'/assets/model-appearance.json',sizeBytes:89547,checksum:'8967c72734f6e54ccfdda70a25040739a70667a78b879e7878fba66f00a5da1b'}}});window.toolQA={state:()=>viewer.getState(),command:c=>viewer.execute(c),capabilities:()=>viewer.getCapabilities(),dispose:()=>viewer.dispose(),abort:()=>life.abort()};`);
  const {build}=await import(pathToFileURL(req.resolve('vite')).href);const threeDir=path.dirname(req.resolve('three'));
  await build({configFile:false,root:input,logLevel:'error',resolve:{alias:[{find:/^three$/,replacement:path.join(threeDir,'three.module.js')},{find:/^three\/(.*)$/,replacement:path.resolve(threeDir,'..')+'/$1'},{find:/^@thatopen\/fragments$/,replacement:req.resolve('@thatopen/fragments').replace(/index\.cjs$/,'index.mjs')}]},build:{target:'es2022',outDir:output,emptyOutDir:true}});
  const upstream=process.env.PREVIEW_URL||'http://127.0.0.1:15443/';
  server=http.createServer(async(request,response)=>{try{const relative=decodeURIComponent(new URL(request.url,'http://localhost').pathname).replace(/^\//,'')||'index.html';const file=path.resolve(output,relative);if(!file.startsWith(output+path.sep))throw new Error('Invalid path');let bytes,type;try{bytes=await fs.readFile(file);type=file.endsWith('.html')?'text/html':file.endsWith('.css')?'text/css':'text/javascript';}catch{if(!/^fragments-worker\.mjs$|^assets\/(?:[\w.-]+|properties\/component-\d+\.json)$/.test(relative))throw new Error('Invalid artifact path');const remote=await fetch(new URL(relative,upstream));response.statusCode=remote.status;bytes=Buffer.from(await remote.arrayBuffer());type=remote.headers.get('content-type')||'application/octet-stream';}response.setHeader('Content-Type',type);response.end(bytes);}catch{response.statusCode=404;response.end();}});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));report.url='http://127.0.0.1:'+server.address().port+'/';
  browser=await chromium.launch({headless:true,args:['--use-angle=metal']});context=await browser.newContext({viewport:{width:1280,height:900}});page=await context.newPage();
  page.on('pageerror',e=>report.pageErrors.push(e.message));page.on('console',m=>{if(m.type()==='error')report.consoleErrors.push(m.text());});
  page.on('response',r=>{if(/\.(js|css|mjs)$/.test(new URL(r.url()).pathname))pending.push(r.body().then(b=>report.assets.push({url:r.url(),sha256:hash(b),sizeBytes:b.length})));});
  await page.goto(report.url);await page.waitForFunction(()=>window.toolQA?.state().ready||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:180000});
  assert.equal(await page.evaluate(()=>window.toolQA.state().ready),true,await page.locator('#progress').innerText());report.capabilities=await page.evaluate(()=>window.toolQA.capabilities());
  const state=async label=>{const value=await page.evaluate(()=>window.toolQA.state());report.states.push({label,...value});return value;};
  report.initial=await state('ready');
  await page.evaluate(()=>window.toolQA.command({type:'section.add',kind:'x'}));
  await page.waitForFunction(()=>window.toolQA.state().sectionRendering.contours.status==='READY',null,{timeout:120000});
  report.xSection=await state('X-section');assert(report.xSection.sectionRendering.contours.segmentCount>0,'Real-model X cut must have actual contour segments');
  report.xSectionInitial=report.xSection;report.xCapReadinessSamples=[];
  // Contours and loaded-Shell caps have independent scheduling. Observe both
  // without treating the first completed contour RPC as a cap-ready signal.
  for(let index=0;index<40;index++){
    const value=await page.evaluate(()=>window.toolQA.state());report.xCapReadinessSamples.push({index,view:value.view,sections:value.sections,rendering:value.sectionRendering});
    assert.deepEqual(value.view,report.xSectionInitial.view);assert.deepEqual(value.sections,report.xSectionInitial.sections);
    assert.equal(value.sectionRendering.contours.status,'READY');assert.equal(value.sectionRendering.contours.generation,report.xSectionInitial.sectionRendering.contours.generation);
    assert.notEqual(value.sectionRendering.caps.status,'BUDGET_EXCEEDED','X cap must not exceed the unchanged draw budget while loading');
    if(value.sectionRendering.caps.active)break;await page.waitForTimeout(250);
  }
  report.xSection=await state('X-section-caps-ready');
  assert(report.xSection.sectionRendering.caps.active&&report.xSection.sectionRendering.caps.drawCount<=5000,'Loaded-shell X cap must stay within the unchanged draw budget');
  await page.screenshot({path:path.join(dir,'real-model-x-section.png'),fullPage:true});
  await page.evaluate(async()=>{const s=window.toolQA.state();await window.toolQA.command({type:'tool.close',id:s.sections[0].id});});
  await page.evaluate(()=>window.toolQA.command({type:'section.add',kind:'box'}));
  await page.waitForFunction(()=>window.toolQA.state().sectionRendering.contours.status==='READY',null,{timeout:120000});report.box=await state('box');
  assert.equal(report.box.sections.length,1);assert.equal(report.box.sections[0].kind,'box');
  report.boxCapSamples=[];report.boxStationarySamples=[];for(let i=0;i<15;i++){
    await page.waitForTimeout(350);const value=await page.evaluate(()=>window.toolQA.state()),sample=value.sectionRendering;
    report.boxCapSamples.push(sample);report.boxStationarySamples.push({view:value.view,sections:value.sections,contours:sample.contours});
    assert.deepEqual(value.view,report.box.view,'Stationary contour check requires the same public camera');assert.deepEqual(value.sections,report.box.sections,'Stationary contour check requires unchanged world planes');
    assert.notEqual(sample.caps.status,'BUDGET_EXCEEDED','Stable six-plane cap must not exceed the unchanged draw budget');
    assert.equal(sample.contours.status,'READY','Unrelated SDK view refresh must preserve ready contour lines');
    assert.equal(sample.contours.generation,report.box.sectionRendering.contours.generation,'Stationary world geometry must not restart contour RPCs');
  }
  await page.waitForFunction(()=>window.toolQA.state().sectionRendering.caps.active,null,{timeout:10000});report.boxSteady=await state('box-steady');
  assert(report.boxSteady.sectionRendering.caps.drawCount<=5000);await page.screenshot({path:path.join(dir,'real-model-box-section.png'),fullPage:true});
  report.checks.push('actual X/six-plane loaded-shell caps stay within the unchanged 5000 draw budget, including stable follow-up samples');
  report.checks.push('15 stationary samples preserve identical READY contour generation while SDK view/LOD refreshes continue');
  const boxId=report.box.sections[0].id;
  await page.evaluate(id=>window.toolQA.command({type:'section.helpers',id,visible:false}),boxId);const hiddenBox=await state('box-helpers-hidden');
  assert.equal(hiddenBox.sections[0].helpersVisible,false);assert.equal(hiddenBox.sections.length,1);report.checks.push('box helper visibility preserves six-plane clipping tool');
  await page.evaluate(id=>window.toolQA.command({type:'tool.close',id}),boxId);assert.equal((await state('box-closed')).sections.length,0);
  if(!await page.locator('#component-tree-panel').isVisible())await page.locator('#component-tree-toggle').click();
  for(let n=0;n<8&&!await page.locator('#component-tree-list > li[data-stable-id]').count();n++)await page.locator('#component-tree-list > li[aria-expanded="false"]').first().click();
  await page.locator('#component-tree-list > li[data-stable-id]').first().click();await page.waitForFunction(()=>window.toolQA.state().selectedLocalIds.length>0,null,{timeout:10000});
  report.selection=await state('selected');
  await page.evaluate(()=>window.toolQA.command({type:'tool.activate',kind:'dimensions'}));
  await page.evaluate(()=>window.toolQA.command({type:'tool.activate',kind:'isolate'}));report.combined=await state('dimensions-and-isolation');
  assert.deepEqual(report.combined.tools.map(t=>t.kind).sort(),['dimensions','isolate']);
  const dimensionsBefore=await page.getByRole('group',{name:'构件局部尺寸',exact:true}).innerText();
  await page.evaluate(async()=>{const t=window.toolQA.state().tools.find(t=>t.kind==='isolate');await window.toolQA.command({type:'tool.close',id:t.id});});
  assert.equal((await state('isolation-closed')).tools[0].kind,'dimensions');report.checks.push('dimensions and isolation coexist and close independently');
  await page.evaluate(()=>window.toolQA.command({type:'tool.activate',kind:'hide'}));report.hidden=await state('hidden');assert(report.hidden.hiddenCount>0);assert.equal(report.hidden.tools.length,2);
  await page.evaluate(async()=>{const t=window.toolQA.state().tools.find(t=>t.kind==='hide');await window.toolQA.command({type:'tool.close',id:t.id});});
  assert.equal((await state('hidden-restored')).hiddenCount,0);report.checks.push('independent Hide restores visibility and retains dimensions');
  if(!await page.locator('#explode-panel').isVisible())await page.locator('#explode-toggle').click();
  await page.evaluate(()=>{window.dimensionMotion=[];window.dimensionMotionDone=false;const tick=()=>{const state=window.toolQA.state(),guides=[...document.querySelectorAll('[data-axis-guide]')].map(e=>({axis:e.dataset.axisGuide,x:Number(e.dataset.anchorX),y:Number(e.dataset.anchorY)}));const frame={time:performance.now(),busy:state.busy,explosion:state.explosion,guides};if(window.dimensionMotion.length<20000)window.dimensionMotion.push(frame);if(!window.dimensionMotionDone)requestAnimationFrame(tick);};requestAnimationFrame(tick);});
  await page.locator('#explode').fill('50');await page.locator('#explode').dispatchEvent('change');
  await page.waitForFunction(()=>window.toolQA.state().explosion===.5&&!window.toolQA.state().busy,null,{timeout:120000});
  await page.evaluate(()=>{window.dimensionMotionDone=true;});report.dimensionMotion=await page.evaluate(()=>window.dimensionMotion);
  report.dimensionMotionDistinct=new Set(report.dimensionMotion.filter(f=>f.busy).map(f=>JSON.stringify(f.guides))).size;
  assert(report.dimensionMotionDistinct>=3,'Dimension anchor projections must move through intermediate explosion frames, not teleport only at the end');
  assert.equal(await page.getByRole('group',{name:'构件局部尺寸',exact:true}).innerText(),dimensionsBefore);report.exploded=await state('exploded-50');report.checks.push('explosion moves dimension anchor projections through intermediate frames while retaining original values');
  await page.locator('#explode').fill('0');await page.locator('#explode').dispatchEvent('change');await page.waitForFunction(()=>window.toolQA.state().explosion===0&&!window.toolQA.state().busy,null,{timeout:120000});
  report.restored=await state('exploded-zero');assert.equal(report.restored.tools[0].kind,'dimensions');
  await page.evaluate(()=>window.toolQA.abort());await page.waitForFunction(()=>window.toolQA.state().disposed&&document.querySelector('#stage')===null,null,{timeout:10000});
  report.disposed=await state('disposed');assert.equal(report.disposed.tools.length,0);assert.equal(report.disposed.sections.length,0);report.checks.push('host AbortSignal fully disposes tools and canvas');
  await Promise.all(pending);assert.equal(report.pageErrors.length,0,report.pageErrors.join('\n'));assert.equal(report.consoleErrors.length,0,report.consoleErrors.join('\n'));report.result='PASS';
 }catch(error){report.failure=error.stack;if(page)await page.screenshot({path:path.join(dir,'failure.png'),fullPage:true}).catch(()=>{});}
 finally{await context?.close();await browser?.close();await new Promise(resolve=>server?server.close(resolve):resolve());report.finishedAt=new Date().toISOString();await fs.writeFile(path.join(dir,'report.json'),JSON.stringify(report,null,2));console.log(JSON.stringify({directory:dir,result:report.result,checks:report.checks,capX:report.xSection?.sectionRendering,capBox:report.box?.sectionRendering,failure:report.failure}));if(report.result!=='PASS')process.exitCode=1;}
})().catch(e=>{console.error(e);process.exitCode=1;});
