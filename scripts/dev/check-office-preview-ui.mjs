// Actual Vue component in Chromium; ALL API responses and PDF bytes are synthetic fixtures.
// No real authentication, Office conversion, NAS, MinIO or backend E2E is exercised.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import net from 'node:net';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { fileURLToPath, pathToFileURL } from 'node:url';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const frontend = path.join(root, 'collaboration-frontend');
const evidence = path.resolve(process.argv[2] ?? path.join(process.env.HOME, '.zhuoyu-delivery/acceptance', `office-preview-ui-${Date.now()}`));
fs.mkdirSync(evidence, { recursive: true, mode: 0o700 });
const write = (name, data) => fs.writeFileSync(path.join(evidence, name), JSON.stringify(data, null, 2));
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
let server, browser, page, ownedLink = false;
const cleanup = {}, calls = [], errors = [], unexpected = [], blocked = [], checks = [];
let state;
async function stop() {
  await browser?.close().catch(() => undefined);
  if (server && server.exitCode === null && server.signalCode === null) {
    const exited = once(server, 'exit'); server.kill('SIGTERM');
    await Promise.race([exited, sleep(5000)]);
    if (server.exitCode === null && server.signalCode === null) { server.kill('SIGKILL'); await exited; }
  }
  cleanup.pid = server?.pid; cleanup.exitCode = server?.exitCode; cleanup.signal = server?.signalCode;
  const link = path.join(frontend, 'node_modules');
  if (ownedLink && fs.existsSync(link) && fs.lstatSync(link).isSymbolicLink()) fs.unlinkSync(link);
  write('cleanup.json', cleanup);
}
process.once('SIGTERM', () => { void stop().finally(() => process.exit(143)); });
process.once('SIGINT', () => { void stop().finally(() => process.exit(130)); });
async function freePort() {
  const listener = net.createServer(); listener.listen(0, '127.0.0.1'); await once(listener, 'listening');
  const port = listener.address().port; await new Promise(resolve => listener.close(resolve)); return port;
}
const fileId = 'lfh_fixture_office';
const mime = 'application/vnd.openxmlformats-officedocument.wordprocessingml.document';
const filename = 'Office界面夹具.docx';
function access(projectId, directory = false) { return {
  projectId: String(projectId), resourceType: directory ? 'DIRECTORY' : 'FILE', lifecycleState: 'ACTIVE',
  storageState: directory ? 'DIRECTORY' : 'OBJECT_STORED', availabilityReason: 'AVAILABLE',
  allowedActions: directory ? ['VIEW'] : ['VIEW', 'PREVIEW'], rowVersion: 1,
  identity: { directoryId: 'ldh_root', parentId: null, fileId: directory ? null : fileId, revisionId: directory ? null : 'lrh_current', trashEntryId: null, copyTaskId: null, zipTaskId: null, uploadSessionId: null }
}; }
function entry(projectId) { const value = { access: access(projectId), name: filename, extension: 'docx', mimeType: mime, sizeBytes: 1024,
  revisionNumber: 2, modifiedAt: '2026-11-05T00:00:00Z', hasChildren: false, locationLabel: '界面夹具根目录',
  fileKind: 'DOCUMENT', versionLabel: 'V2', disciplineCode: null, createdByName: '模拟员工', modifiedByName: '模拟员工', previewState: 'PROCESSING', modelState: null, thumbnail: null };
  if (state?.unsupported) { value.name='fixture.bin'; value.mimeType='application/octet-stream'; value.extension='bin'; }
  if (state?.unauthorized) value.access.allowedActions=['VIEW'];
  if (state?.nasOnly) value.access.storageState='NAS_ONLY';
  if (state?.trashed) value.access.lifecycleState='TRASHED';
  return value; }
function version(revisionId, number) { return { revisionId, revisionNumber: number, versionLabel: `V${number}`, originalName: filename, contentType: mime,
  sizeBytes: 1024, checksum: 'fixture-checksum', status: 'READY', uploadedAt: '2026-11-05T00:00:00Z', processedAt: '2026-11-05T00:00:00Z', current: number === 2 }; }
const ok = data => ({ code: 'OK', message: 'MOCKED UI FIXTURE', data, traceId: 'ui-fixture' });
function pdfBytes() {
  const content = 'BT /F1 18 Tf 40 120 Td (MOCK PDF - UI FIXTURE ONLY) Tj ET';
  const objects = ['<< /Type /Catalog /Pages 2 0 R >>','<< /Type /Pages /Kids [3 0 R] /Count 1 >>','<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 200] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>',`<< /Length ${content.length} >>\nstream\n${content}\nendstream`,'<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>'];
  let result = '%PDF-1.4\n'; const offsets = [0];
  for (let i=0;i<objects.length;i++) { offsets.push(Buffer.byteLength(result)); result += `${i+1} 0 obj\n${objects[i]}\nendobj\n`; }
  const start = Buffer.byteLength(result); result += `xref\n0 6\n0000000000 65535 f \n${offsets.slice(1).map(offset => String(offset).padStart(10,'0')+' 00000 n ').join('\n')}\ntrailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${start}\n%%EOF\n`;
  return Buffer.from(result);
}
try {
  if (!fs.existsSync(path.join(frontend, 'node_modules'))) {
    assert(path.isAbsolute(process.env.UI_FIXTURE_NODE_MODULES ?? '') && fs.existsSync(process.env.UI_FIXTURE_NODE_MODULES), 'Install collaboration-frontend dependencies or set UI_FIXTURE_NODE_MODULES');
    fs.symlinkSync(process.env.UI_FIXTURE_NODE_MODULES, path.join(frontend, 'node_modules'), 'dir'); ownedLink = true;
  }
  const port = await freePort(), base = `http://127.0.0.1:${port}`;
  const entrySource = `import {createApp,h,ref} from 'vue';
import Candidate from '/src/components/files/UnifiedProjectFilesCandidate.vue';
import '/src/styles/main.css';
createApp({ setup(){ const workspace=ref({projectId:503,projectName:'模拟项目503',roleCode:'DELIVERY_MEMBER',roleName:'模拟员工',targetPath:'/p/503/files',expiresAt:'2099-01-01T00:00:00Z'}); return ()=>h('main',{style:'padding:20px'},[
h('header',{style:'padding:12px;background:#172338;color:white;margin-bottom:16px'},[h('strong','Office UI夹具 · API全部模拟 · 非后端E2E'),h('button',{id:'fixture-switch',style:'margin-left:20px',onClick:()=>workspace.value={...workspace.value,projectId:504,projectName:'模拟项目504'}},'夹具：切换项目'),h('span',{id:'fixture-project'},' 当前 '+workspace.value.projectId)]),
h(Candidate,{workspace:workspace.value,onSessionInvalid:message=>{document.body.dataset.sessionInvalid=message}})]); }}).mount('#app');`;
  const config = path.join(evidence, 'vite.fixture.config.mjs');
  fs.writeFileSync(config, `import base from ${JSON.stringify(path.join(frontend,'vite.config.ts'))};
export default env=>{ const config=base(env); return {...config, cacheDir:${JSON.stringify(path.join(evidence,'vite-cache'))},plugins:[...config.plugins,{name:'office-ui-fixture',configureServer(server){server.middlewares.use((req,res,next)=>{if(req.url==='/__office-fixture.html'){res.setHeader('Content-Type','text/html');res.end('<!doctype html><html><head><meta charset="utf-8"><title>MOCK Office UI fixture</title></head><body><div id="app"></div><script type="module" src="/__office-fixture.mjs"></script></body></html>');}else next();});},resolveId(id){if(id==='/__office-fixture.mjs')return '\\0office-fixture';},load(id){if(id==='\\0office-fixture')return ${JSON.stringify(entrySource)};}}],server:{...config.server,host:'127.0.0.1',port:${port},strictPort:true,hmr:false,proxy:{'/api':{target:'http://127.0.0.1:9'}}}};};`);
  const log=fs.openSync(path.join(evidence,'vite.log'),'a');
  server=spawn(process.execPath,[path.join(frontend,'node_modules/vite/bin/vite.js'),'--config',config],{cwd:frontend,env:{...process.env,VITE_API_PROXY_TARGET:'http://127.0.0.1:9',VITE_ENABLE_BIM_LW_V2_VIEWER:'false',BROWSER:'none'},stdio:['ignore',log,log]});fs.closeSync(log);
  write('owned-process.json',{pid:server.pid,port,base,root,proxyTarget:'http://127.0.0.1:9',mockedApi:true});
  for(let i=0;i<100;i++){if(server.exitCode!==null)throw new Error('Owned Vite exited');try{if((await fetch(base+'/__office-fixture.html')).ok)break;}catch{}if(i===99)throw new Error('Vite readiness timeout');await sleep(200);}
  const {chromium}=await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE_PATH ?? '/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright/index.mjs').href);
  browser=await chromium.launch({channel:'chromium',headless:true});
  const context=await browser.newContext({viewport:{width:1440,height:1000},serviceWorkers:'block',reducedMotion:'reduce'});
  await context.route('**/*',async route=>{
    const request=route.request(), url=new URL(request.url());
    if(url.origin!==base){blocked.push(url.origin);return route.abort();}
    if(!url.pathname.startsWith('/api'))return route.continue();
    const p=url.pathname, method=request.method(), current=state;
    calls.push({scenario:current.name,path:p,method});
    const respond=(status,data)=>route.fulfill({status,json:data});
    const projectId=Number(p.match(/projects\/(\d+)/)?.[1] ?? 503);
    if(p.endsWith('/root'))return respond(200,ok({projectId:String(projectId),directoryId:'ldh_root',identityMode:'LEGACY_HYBRID',currentDirectoryAccess:access(projectId,true),breadcrumbs:[{directoryId:'ldh_root',name:'模拟项目文件'}],items:[entry(projectId)],nextCursor:null,hasMore:false,total:1}));
    if(p.endsWith('/changes'))return respond(200,ok({projectId:String(projectId),items:[],nextCursor:'fixture-cursor',hasMore:false,requiresFullRefresh:false}));
    if(p.endsWith('/versions'))return respond(200,ok({projectId:String(projectId),fileId,currentRevisionId:'lrh_current',fileRowVersion:1,items:[version('lrh_current',2),version('lrh_history',1)]}));
    if(p.endsWith('/files/'+fileId))return respond(200,ok(entry(projectId)));
    if(p.endsWith('/preview-tasks:retry')){
      current.retryCalls.push(p);
      if(current.retryForbidden)return respond(403,{code:'COLLAB_PERMISSION_DENIED',message:'模拟：当前无权重新生成',data:null});
      current.retried=true;
      return respond(202,ok(null));
    }
    if(p.endsWith('/preview-tickets')){
      current.ticketCalls.push(p);
      const revision=p.match(/revisions\/([^/]+)\//)?.[1];
      assert(revision,'must never use current-only ticket endpoint');
      if(current.forbidden)return respond(403,{code:'COLLAB_PERMISSION_DENIED',message:'模拟：当前无权预览',data:null});
      if(current.failed&&!current.retried)return respond(409,{code:'OFFICE_PREVIEW_FAILED',message:'模拟 Office 转换失败',data:null});
      const ticket={projectId:String(projectId),fileId,revisionId:revision,action:'PREVIEW',contentPath:'/api/collaboration/asset-content/ui-fixture-'+revision,expiresAt:'2099-01-01T00:00:00Z',rangeSupported:true,contentType:'application/pdf'};
      if(current.holdReady){current.release=()=>respond(200,ok(ticket));return new Promise(resolve=>{current.release=async()=>{await respond(200,ok(ticket));resolve();};});}
      current.readyAttempts++;
      if(current.pendingForever||current.readyAttempts===1)return respond(202,{code:'OFFICE_PREVIEW_PROCESSING',message:'模拟预览生成中',data:null});
      return respond(200,ok(ticket));
    }
    if(p.startsWith('/api/collaboration/asset-content/')){current.contentCalls.push(p);return route.fulfill({status:200,contentType:'application/pdf',body:pdfBytes()});}
    unexpected.push(p);return respond(503,{code:'UI_FIXTURE_UNHANDLED',message:'Unmocked API',data:null});
  });
  page=await context.newPage();page.setDefaultTimeout(15000);page.on('pageerror',error=>errors.push(error.message));
  function newPopup(){const promise=context.waitForEvent('page');void promise.catch(()=>undefined);return promise;}
  const screenshot=name=>page.screenshot({path:path.join(evidence,name+'.png'),fullPage:true,animations:'disabled'});
  async function begin(name,options={}){
    for(const other of context.pages())if(other!==page)await other.close();
    state={name,ticketCalls:[],retryCalls:[],contentCalls:[],readyAttempts:0,retried:false,...options};
    await page.goto(base+'/__office-fixture.html',{waitUntil:'domcontentloaded'});
    await page.getByRole('button',{name:'查看文件详情 '+(options.unsupported?'fixture.bin':filename),exact:true}).waitFor();
  }
  async function preview(history=false){
    if(history){await page.getByRole('button',{name:'查看文件详情 '+filename,exact:true}).click();await page.locator('.version-list li').filter({hasText:'V1'}).waitFor();}
    const popup=newPopup();
    await (history?page.locator('.version-list li').filter({hasText:'V1'}).getByRole('button',{name:'预览',exact:true}):page.locator('.file-browser-row').getByRole('button',{name:'预览',exact:true})).click();
    return popup;
  }
  async function until(condition,label){for(let i=0;i<100;i++){if(condition())return;await sleep(50);}throw new Error('Timeout: '+label);}
  async function assertQuiet(snapshot,label){await sleep(2400);assert.equal(state.ticketCalls.length,snapshot,label);assert.deepEqual(state.contentCalls,[],label+' must not open old content');}
  for(const history of (process.env.OFFICE_UI_HISTORY_ONLY === '1' ? [true] : [false,true])){
    const kind=history?'history':'current', revision=history?'lrh_history':'lrh_current';
    await begin(kind+'-pending-ready');const popup=await preview(history);
    await until(()=>state.ticketCalls.length===1,'first ticket');
    await page.getByText(history?'正在生成该版本的预览，完成后将自动打开。':'正在生成预览，完成后将自动打开。',{exact:true}).waitFor();
    await screenshot(kind+'-pending');
    await until(()=>state.contentCalls.length>0,'controlled PDF navigation');
    assert(state.ticketCalls.length>=2);assert(state.ticketCalls.every(p=>p.includes('/revisions/'+revision+'/')));
    await popup.waitForURL(base+'/api/collaboration/asset-content/ui-fixture-'+revision,{waitUntil:'commit'});
    assert.equal(popup.url(),base+'/api/collaboration/asset-content/ui-fixture-'+revision);
    checks.push(kind+': 202 -> same revision ready -> controlled PDF URL');
    await begin(kind+'-failed-retry',{failed:true});await preview(history);
    await page.getByRole('button',{name:'重新生成预览',exact:true}).waitFor();await screenshot(kind+'-failed');
    const retryPopup=newPopup();await page.getByRole('button',{name:'重新生成预览',exact:true}).click();const retriedPopup=await retryPopup;
    await until(()=>state.contentCalls.length>0,'retry PDF navigation');
    assert.deepEqual(state.retryCalls,[`/api/collaboration/projects/503/files-v2/files/${fileId}/revisions/${revision}/preview-tasks:retry`]);
    assert(state.ticketCalls.every(p=>p.includes('/revisions/'+revision+'/')));await retriedPopup.waitForURL(base+'/api/collaboration/asset-content/ui-fixture-'+revision,{waitUntil:'commit'});assert(retriedPopup.url().endsWith('ui-fixture-'+revision));
    if(history)assert.equal(await page.locator('.version-list li').count(),2,'successful retry must clear the stale version error and restore the version list');
    checks.push(kind+': failure button -> exact revision retry POST -> same revision PDF');
    await begin(kind+'-close-popup',{pendingForever:true});const closing=await preview(history);await until(()=>state.ticketCalls.length===1,'pending before close');await closing.close();await assertQuiet(1,kind+' closed popup');
    checks.push(kind+': closing popup stops further tickets and content');
    await begin(kind+'-switch-project',{holdReady:true});const switching=await preview(history);await until(()=>Boolean(state.release),'held ticket');await page.locator('#fixture-switch').click();await page.locator('#fixture-project').filter({hasText:'504'}).waitFor();await state.release();await assertQuiet(1,kind+' switched project');assert(switching.isClosed());
    checks.push(kind+': project switch rejects late READY and closes old popup');
    await begin(kind+'-403',{forbidden:true});const denied=await preview(history);await until(()=>denied.isClosed(),'403 closes popup');await assertQuiet(1,kind+' forbidden');assert.equal(await page.getByRole('button',{name:'重新生成预览',exact:true}).count(),0);
    checks.push(kind+': 403 is terminal without retries or content');
  }
  await begin('retry-403',{failed:true,retryForbidden:true});await preview();await page.getByRole('button',{name:'重新生成预览',exact:true}).waitFor();
  const deniedRetry=newPopup();await page.getByRole('button',{name:'重新生成预览',exact:true}).click();const deniedPopup=await deniedRetry;
  await until(()=>deniedPopup.isClosed(),'retry 403 closes');await assertQuiet(1,'retry 403');assert.equal(state.retryCalls.length,1);
  await screenshot('retry-forbidden');checks.push('retry POST 403 never requests another ticket or opens content');
  await begin('retry-close-popup',{failed:true,pendingForever:true});await preview();await page.getByRole('button',{name:'重新生成预览',exact:true}).waitFor();
  const retryClosing=newPopup();await page.getByRole('button',{name:'重新生成预览',exact:true}).click();const retryClosingPopup=await retryClosing;
  await until(()=>state.ticketCalls.length===2,'retry pending ticket');await retryClosingPopup.close();await assertQuiet(2,'closed retry popup');checks.push('closing retry popup stops polling');
  await begin('retry-switch-project',{failed:true,holdReady:true});await preview();await page.getByRole('button',{name:'重新生成预览',exact:true}).waitFor();
  const changingRetry=newPopup();await page.getByRole('button',{name:'重新生成预览',exact:true}).click();const changingPopup=await changingRetry;
  await until(()=>Boolean(state.release),'held retry ticket');await page.locator('#fixture-switch').click();await page.locator('#fixture-project').filter({hasText:'504'}).waitFor();await state.release();await assertQuiet(2,'switched retry project');assert(changingPopup.isClosed());checks.push('project switch rejects late retry READY and closes popup');
  for(const negative of ['unsupported','unauthorized','nasOnly','trashed']){
    await begin('negative-'+negative,{[negative]:true});
    assert.equal(await page.locator('.file-browser-row').getByRole('button',{name:'预览',exact:true}).count(),0);
    const name=negative==='unsupported'?'fixture.bin':filename;
    await page.getByRole('button',{name:'查看文件详情 '+name,exact:true}).click();
    await page.locator('.version-list li').first().waitFor();
    assert.equal(await page.getByRole('button',{name:'预览文件',exact:true}).count(),0);
    if(negative!=='unsupported')for(const button of await page.locator('.version-list').getByRole('button',{name:'预览',exact:true}).all())assert(await button.isDisabled());
    await page.locator('.file-browser-row').click({button:'right'});
    assert.equal(await page.getByRole('menuitem',{name:'预览',exact:true}).count(),0);
    assert.deepEqual(state.ticketCalls,[]);checks.push(negative+': no unauthorized current/inline/context preview entry');
  }
  assert.deepEqual(errors,[]);assert.deepEqual(unexpected,[]);
  write('result.json',{status:'PASS',checks,calls,errors,unexpected,blocked,mockedApi:true,realBackendE2E:false,realEmployeeAcceptance:false,historyOnly:process.env.OFFICE_UI_HISTORY_ONLY === '1',formalWrites:0,component:'UnifiedProjectFilesCandidate.vue',base});
  console.log(`PASS ${checks.length} actual component browser fixture checks; ${evidence}`);
}catch(error){if(page&&!page.isClosed())await page.screenshot({path:path.join(evidence,'failure.png'),fullPage:true}).catch(()=>undefined);write('failure.json',{error:String(error),checks,calls,errors,unexpected,scenario:state?.name,mockedApi:true});throw error;}
finally{await stop();}
