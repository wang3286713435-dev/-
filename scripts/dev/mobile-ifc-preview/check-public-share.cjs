#!/usr/bin/env node
// Usage: NODE_PATH=<playwright node_modules> node check-public-share.cjs <private-share-config.json> <new-output-dir>
// The private configuration and credentials are never copied to the evidence.
const fs=require('node:fs/promises'),path=require('node:path'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const {chromium}=require('playwright');
const [configPath,outputPath]=process.argv.slice(2);
if(!configPath||!outputPath)throw Error('Usage: check-public-share.cjs <private-share-config.json> <new-output-dir>');
let privateToken='',privateUrl='';const privateSessionValues=new Set();
function sanitize(value){
 let text=String(value??'');
 for(const secret of [privateUrl,privateToken,...privateSessionValues].filter(Boolean))text=text.split(secret).join('[REDACTED]');
 return text.replace(/https?:\/\/[^\s"'<>]+/g,value=>{try{const u=new URL(value);return u.search||u.hash?u.origin+u.pathname+'?[REDACTED_QUERY]':value;}catch{return '[REDACTED_URL]';}});
}
function redact(value){
 if(typeof value==='string')return sanitize(value);
 if(Array.isArray(value))return value.map(redact);
 if(value&&typeof value==='object')return Object.fromEntries(Object.entries(value).map(([key,item])=>[key,redact(item)]));
 return value;
}
const sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
function scopedPath(config,pathname){const base=new URL(config.shareUrl).pathname;assert(/^\/(?:p\/[-_A-Za-z0-9]{1,64}\/)?$/.test(base),'An admitted independent entry path is required');return base==='/'||pathname.startsWith(base)?pathname:base.slice(0,-1)+pathname;}
const resourceUrl=(config,pathname)=>config.origin+scopedPath(config,pathname);
const route=url=>{const parsed=new URL(url);return{origin:parsed.origin,path:parsed.pathname};};
// Diagnostics must never retain a browser indefinitely. This observes the same
// operation without cancelling its request or changing the application's stream.
async function boundedObservation(operation,{timeoutMs=10000,onLate=()=>{}}={}){
 let timer,timedOut=false;
 const observed=Promise.resolve(operation).then(
  value=>{if(timedOut)onLate({state:'AVAILABLE',value});return{state:'AVAILABLE',value};},
  error=>{if(timedOut)onLate({state:'ERROR',error});return{state:'ERROR',error};});
 const deadline=new Promise(resolve=>{timer=setTimeout(()=>{timedOut=true;resolve({state:'TIMEOUT'});},timeoutMs);});
 try{return await Promise.race([observed,deadline]);}finally{clearTimeout(timer);}
}
async function nextFrames(page){await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));}
async function withoutCookie(origin,pathname){
 const response=await fetch(origin+pathname,{redirect:'manual',signal:AbortSignal.timeout(30000)}),status=response.status;
 await response.body?.cancel();
 if(![401,403,404,410].includes(status))throw Object.assign(new Error(`Unauthenticated ${pathname} returned HTTP ${status}; a denial is required`),{publicRoute:{path:pathname,status}});
 return{path:pathname,status};
}
function failureDetails(error){
 return{message:sanitize(error.message),stack:sanitize(error.stack),...(error.publicRoute?{publicRoute:error.publicRoute}:{}),
  ...(error.cause?{cause:{code:error.cause.code??null,message:sanitize(error.cause.message),
   ...(Array.isArray(error.cause.errors)?{errors:error.cause.errors.map(item=>({code:item.code??null,message:sanitize(item.message)}))}:{})}}:{})};
}
function cleanLocation(location,origin){
 assert.equal(location.origin,origin);assert.equal(location.hash,'');
 assert(!location.searchParams.has('share')&&!location.href.includes(privateToken),'The credential is removed from the landing URL');
 assert([...location.searchParams.keys()].every(key=>key==='v'),'Only the non-sensitive Viewer version query may remain');
 return{origin:location.origin,path:location.pathname,credentialQueryCleared:true,viewerVersion:location.searchParams.get('v')??null};
}
async function screenshot(page,file,item){
 const containsCredential=await page.evaluate(secrets=>secrets.some(secret=>document.documentElement.outerHTML.includes(secret)),[privateToken,...privateSessionValues]).catch(()=>true);
 if(containsCredential){item.screenshotWithheldToAvoidCredentials=true;return;}
 await page.screenshot({path:file});
}
async function modelState(page){
 return page.evaluate(()=>{
  const d=document.documentElement.dataset,p=document.querySelector('#component-details-panel'),w=document.querySelector('.viewer-workspace');
  const box=node=>{const r=node.getBoundingClientRect();return{x:r.x,y:r.y,width:r.width,height:r.height,bottom:r.bottom};};
  const panel=box(p),workspace=box(w),h=document.querySelector('#component-details-drag-handle');
  return{ready:d.viewerReady==='true',modelCount:Number(d.federationModelCount),geometryCount:Number(d.componentCount),
   graphicsRenderer:d.graphicsRenderer??null,detailsVisible:!p.hidden,detailsStatus:document.querySelector('#component-details-status').textContent,
   treeOpen:!document.querySelector('#component-tree-panel').hidden,
   treeExpanded:document.querySelector('#component-tree-toggle').getAttribute('aria-expanded'),treePressed:document.querySelector('#component-tree-toggle').getAttribute('aria-pressed'),
   sheetState:p.dataset.sheetState,handleExpanded:h.getAttribute('aria-expanded'),panel,workspace,
   visibleHeight:Math.max(0,Math.min(panel.bottom,workspace.bottom)-Math.max(panel.y,workspace.y)),
   stage:box(document.querySelector('#stage')),focused:Boolean(d.focusedComponent),componentDetailRows:document.querySelectorAll('#component-details-content dt').length};
 });
}
async function touchExpand(context,page){
 const handle=page.locator('#component-details-drag-handle'),rect=await handle.boundingBox();assert(rect&&rect.height>=43.5,'Mobile handle is a 44px touch target');
 const before=await modelState(page),x=rect.x+rect.width/2,y=rect.y+rect.height/2,session=await context.newCDPSession(page);let active=false;
 try{
  await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y,id:1}]});active=true;
  for(let i=1;i<=12;i++){await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:y-220*i/12,id:1}]});await page.waitForTimeout(20);}
  const during=await modelState(page);assert(before.panel.y-during.panel.y>100,'The whole sheet follows the real touch movement');
  await session.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});active=false;await page.waitForTimeout(350);
  const after=await modelState(page);assert.equal(after.sheetState,'expanded');assert.equal(after.handleExpanded,'true');
  assert(Math.abs(after.visibleHeight/after.workspace.height-.7)<.025,'Public mobile details expand to 70% of the workspace');
  assert(Math.abs(before.stage.width-after.stage.width)<1,'Touch expansion preserves canvas width');
  return{followedFinger:true,visibleWorkspaceFraction:after.visibleHeight/after.workspace.height,expanded:true};
 }finally{if(active)await session.send('Input.dispatchTouchEvent',{type:'touchCancel',touchPoints:[]}).catch(()=>{});await session.detach();}
}
async function selectLeaf(page,mobile,item){
 if(await page.locator('#component-tree-panel').isHidden())await (mobile?page.locator('#component-tree-toggle').tap():page.locator('#component-tree-toggle').click());
 await page.locator('#component-tree-search').fill('IfcWall');
 const leaf=page.locator('#component-tree-list > li[data-stable-id]').first();await leaf.waitFor({state:'visible',timeout:30000});
 await leaf.scrollIntoViewIfNeeded();const id=await leaf.getAttribute('data-stable-id');assert(id);
 await (mobile?leaf.locator('.component-tree-row__copy').tap():leaf.locator('.component-tree-row__copy').click());
 await page.waitForFunction(id=>document.documentElement.dataset.focusedComponent===id,id,{timeout:60000});
 await page.waitForTimeout(450);
 await page.waitForFunction(()=>document.querySelector('#component-details-panel')?.getAttribute('aria-busy')==='false',null,{timeout:60000});
 const selected=await modelState(page);assert.equal(selected.treeOpen,true,'Automatic focus must preserve the open directory');
 assert.equal(selected.treeExpanded,'true');assert.equal(selected.treePressed,'true');assert(selected.componentDetailRows>0,'Public properties load for the real selected component');
 assert(!selected.detailsStatus.includes('失败'),'Public component properties load without an application error');
 item.componentSelection={focusedMatchesClickedLeaf:true,treeRemainsOpen:true,propertiesLoaded:true};
 await (mobile?page.locator('#component-tree-close').tap():page.locator('#component-tree-close').click());await nextFrames(page);
 assert.equal((await modelState(page)).treeOpen,false,'A real user action closes the directory');item.componentSelection.userClosedTree=true;
}
async function checkDevice(browser,name,config,report,output){
 const mobile=name==='phone',item={name,result:'FAIL',pageErrors:[],consoleErrors:[],failedRequests:[],bodyObservationErrors:[],closingBodyObservationErrors:[],observationTimeouts:[],closingRequests:[],httpErrors:[],publicAssets:[],optionalBrowserAssets:[],requestLifecycle:[],cdpNetwork:[],phaseHistory:[]};report.devices.push(item);
 const context=await browser.newContext({viewport:mobile?{width:390,height:844}:{width:1280,height:900},deviceScaleFactor:1,isMobile:mobile,hasTouch:mobile});
 const page=await context.newPage();page.setDefaultTimeout(30000);const pending=new Set(),requests=new WeakMap(),started=Date.now();let sequence=0,phase='setup',network;
 const stamp=()=>({at:new Date().toISOString(),elapsedMs:Date.now()-started,phase});
 const setPhase=value=>{phase=value;item.phaseHistory.push(stamp());};setPhase('setup');
 const track=promise=>{pending.add(promise);promise.then(()=>pending.delete(promise),()=>pending.delete(promise));};
 const settle=async()=>{while(pending.size)await Promise.all([...pending]);};
 const requestRecord=request=>{
  let record=requests.get(request);if(record)return record;
  record={id:++sequence,...route(request.url()),method:request.method(),resourceType:request.resourceType(),navigation:request.isNavigationRequest(),started:stamp(),responseStatus:null,requestFinished:false};
  requests.set(request,record);item.requestLifecycle.push(record);return record;
 };
 page.on('request',request=>requestRecord(request));
 page.on('requestfinished',request=>{const record=requestRecord(request);record.requestFinished=true;record.finished=stamp();});
 page.on('pageerror',error=>item.pageErrors.push(sanitize(error.message)));
 page.on('console',message=>{
  if(message.type()!=='error')return;
  let source;try{source=route(message.location().url);}catch{}
  if(source?.origin===config.origin&&source.path==='/favicon.ico'&&/404/.test(message.text()))return;
  item.consoleErrors.push(sanitize(message.text()));
 });
 page.on('requestfailed',request=>{
  const record=requestRecord(request),failure={requestId:record.id,...route(request.url()),...stamp(),responseStatus:record.responseStatus,resourceType:record.resourceType,error:sanitize(request.failure()?.errorText)};
  record.failure=failure;
  (phase==='closing-context'||phase==='closed'?item.closingRequests:item.failedRequests).push(failure);
 });
 page.on('response',response=>{
  const resource=route(response.url()),record=requestRecord(response.request());record.responseStatus=response.status();record.responseReceived=stamp();
  if(resource.origin!==config.origin)return;
  track((async()=>{
   const result=await boundedObservation(response.finished(),{onLate:outcome=>{
    const error=outcome.state==='ERROR'?outcome.error:outcome.value;
    record.lateResponseFinished={...stamp(),state:outcome.state,error:error?sanitize(error.message):null};
   }});
   if(result.state==='TIMEOUT'){
    record.responseFinished={...stamp(),observation:'UNAVAILABLE',reason:'TIMEOUT',timeoutMs:10000};
    item.observationTimeouts.push({requestId:record.id,...resource,...stamp(),observation:'response.finished',timeoutMs:10000});
   }else{
    const error=result.state==='ERROR'?result.error:result.value;
    record.responseFinished={...stamp(),observation:result.state,error:error?sanitize(error.message):null};
   }
  })());
  if(resource.path==='/favicon.ico'&&response.status()===404){item.optionalBrowserAssets.push({...resource,status:404,requiredForViewer:false});return;}
  if(response.status()>=400)item.httpErrors.push({...resource,status:response.status()});
  if(!/\.(?:m?js|wasm)$/.test(resource.path)||response.status()!==200)return;
  const promise=(async()=>{try{
   const result=await boundedObservation(response.body(),{onLate:outcome=>{
    record.lateBodyObservation={...stamp(),state:outcome.state,...(outcome.state==='ERROR'?{error:sanitize(outcome.error.message)}:{sizeBytes:outcome.value.length})};
    const error=outcome.state==='ERROR'?outcome.error.message:outcome.value.toString('utf8').includes(privateToken)?'The public JavaScript contains the share credential':null;
    if(error){const failure={requestId:record.id,...resource,...stamp(),status:response.status(),error:sanitize(error),afterObservationTimeout:true};
     (phase==='closing-context'||phase==='closed'?item.closingBodyObservationErrors:item.bodyObservationErrors).push(failure);}
   }});
   if(result.state==='TIMEOUT'){
    item.observationTimeouts.push({requestId:record.id,...resource,...stamp(),observation:'response.body',timeoutMs:10000});
    item.publicAssets.push({...resource,status:response.status(),bodyObservation:'UNAVAILABLE',sizeBytes:null,sha256:null,reason:'TIMEOUT',timeoutMs:10000});return;
   }
   if(result.state==='ERROR')throw result.error;
   const bytes=result.value;assert(!bytes.toString('utf8').includes(privateToken),'The public JavaScript must not contain the share credential');
   if(bytes.length===0&&/fragments-worker\.mjs$/.test(resource.path)){
    item.publicAssets.push({...resource,status:response.status(),bodyObservation:'UNAVAILABLE',sizeBytes:null,sha256:null,reason:'Worker response body unavailable to the page observer; independent HTTP byte verification is required'});
   }else item.publicAssets.push({...resource,status:response.status(),bodyObservation:'AVAILABLE',sizeBytes:bytes.length,sha256:sha(bytes),representation:'decoded-response-body',temporaryGatewayBootstrap:resource.path==='/share-bootstrap.js'});
  }catch(error){item.bodyObservationErrors.push({requestId:record.id,...resource,...stamp(),status:response.status(),error:sanitize(error.message)});}})();
  track(promise);
 });
 try{
  // Passive CDP metadata only: no interception, cache changes or fetch wrappers.
  network=await context.newCDPSession(page);const cdpRequests=new Map();
  network.on('Network.requestWillBeSent',event=>{
   const resource=route(event.request.url);if(resource.origin!==config.origin)return;
   const record={cdpRequestId:event.requestId,...resource,method:event.request.method,type:event.type??null,initiatorType:event.initiator?.type??null,started:stamp(),monotonicTimestamp:event.timestamp,finished:false};
   cdpRequests.set(event.requestId,record);item.cdpNetwork.push(record);
  });
  network.on('Network.responseReceived',event=>{const record=cdpRequests.get(event.requestId);if(record)record.response={...stamp(),status:event.response.status,protocol:event.response.protocol,fromDiskCache:Boolean(event.response.fromDiskCache),fromServiceWorker:Boolean(event.response.fromServiceWorker)};});
  network.on('Network.loadingFinished',event=>{const record=cdpRequests.get(event.requestId);if(record){record.finished=true;record.completed={...stamp(),encodedDataLength:event.encodedDataLength};}});
  network.on('Network.loadingFailed',event=>{const record=cdpRequests.get(event.requestId);if(record)record.failure={...stamp(),error:sanitize(event.errorText),canceled:Boolean(event.canceled),blockedReason:event.blockedReason??null};});
  await network.send('Network.enable');
  setPhase('entry-navigation');
  assert.equal((await context.cookies(config.origin)).length,0,'Each browser starts without a share session');
  const navigation=await page.goto(privateUrl,{waitUntil:'domcontentloaded',timeout:120000});assert.equal(navigation.status(),200,'The public session serves the Viewer entry HTML');
  const html=await navigation.body(),htmlText=html.toString('utf8'),bootstrapPosition=htmlText.indexOf('/share-bootstrap.js');
  const modulePosition=htmlText.search(/<script\b[^>]*type\s*=\s*["']module["']/i);
  assert(!htmlText.includes(privateToken),'The share credential must not enter the transformed HTML');
  assert(bootstrapPosition>=0&&modulePosition>bootstrapPosition,'The temporary same-origin credential bootstrap loads before the Viewer module');
  item.entryHtml={status:200,sha256:sha(html),sizeBytes:html.length,transformed:true,bootstrapBeforeViewerModule:true,shareCredentialEmbedded:false};
  const landing=new URL(page.url());item.cleanLanding=cleanLocation(landing,config.origin);
  const cookies=await context.cookies(config.origin),sessionCookies=cookies.filter(cookie=>cookie.secure&&cookie.httpOnly&&cookie.sameSite==='Lax');
  for(const cookie of sessionCookies)privateSessionValues.add(cookie.value);
  assert(sessionCookies.length>0,'Browser accepted a Secure HttpOnly SameSite=Lax session cookie');
  item.sessionCookie={secure:true,httpOnly:true,sameSite:'Lax',accepted:true};
  setPhase('model-loading');
  await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:240000});
  const initial=await modelState(page);assert.equal(initial.ready,true,'The real Viewer reaches READY over the public HTTPS tunnel');
  assert.equal(initial.modelCount,config.expectedModelCount??5,'All admitted models load from the public origin');assert.equal(initial.geometryCount,config.expectedGeometryCount??50472,'The public Viewer reports the admitted geometry count');
  item.loaded={ready:true,modelCount:initial.modelCount,geometryCount:initial.geometryCount,graphicsRenderer:initial.graphicsRenderer};
  setPhase('public-ready');
  console.log(JSON.stringify({device:name,phase:'public-ready',models:initial.modelCount,geometry:initial.geometryCount}));
  const catalogResponse=await context.request.get(resourceUrl(config,'/assets/federation.json'));assert.equal(catalogResponse.status(),200,'The authenticated JSON catalog is accessible');
  const catalogBytes=await catalogResponse.body(),catalog=JSON.parse(catalogBytes);assert.equal(catalog.members.length,config.expectedModelCount??5);
  item.catalog={status:200,sha256:sha(catalogBytes),sizeBytes:catalogBytes.length};
  if(!report.unauthorized.fragment){
   const member=catalog.members[0],manifestResponse=await context.request.get(resourceUrl(config,member.resourcePrefix+'/assets/manifest.json'));assert.equal(manifestResponse.status(),200);
   const manifest=await manifestResponse.json(),geometry=manifest.artifacts.find(artifact=>artifact.slot==='FRAGMENTS_MODEL');assert(geometry);
   const fragmentPath=member.resourcePrefix+'/assets/'+geometry.path;
   report.unauthorized.fragment=await withoutCookie(config.origin,scopedPath(config,fragmentPath));
   const modulePath=new URL(await page.locator('script[type="module"]').getAttribute('src'),page.url()).pathname;
   report.unauthorized.viewerJavaScript=await withoutCookie(config.origin,modulePath);
   // Test again after authenticated delivery so a cache cannot accidentally
   // turn the protected entry/catalog into an unauthenticated public response.
   report.unauthorized.rootAfterSession=await withoutCookie(config.origin,scopedPath(config,'/'));
   report.unauthorized.catalogAfterSession=await withoutCookie(config.origin,scopedPath(config,'/assets/federation.json'));
  }
  if(!mobile){
   assert.equal(initial.detailsVisible,true);assert.equal(initial.detailsStatus.trim(),'未选中构件');assert(await page.locator('#component-details-close').isHidden());
   item.desktopEmptyDetails={visible:true,reservedWidth:initial.panel.width};
  }
  setPhase('component-selection');await selectLeaf(page,mobile,item);
  if(mobile){
   setPhase('mobile-details-gesture');
   const summary=await modelState(page);assert.equal(summary.sheetState,'summary');assert.equal(summary.handleExpanded,'false');
   await page.locator('#component-details-drag-handle').tap();await page.waitForTimeout(300);
   assert.equal((await modelState(page)).sheetState,'summary','A touch tap must not expand the details');item.mobileSummaryTapPreserved=true;
   item.mobileExpansion=await touchExpand(context,page);
  }
  setPhase('verification');await screenshot(page,path.join(output,name+'-public-model.png'),item);await settle();
  assert.equal(item.pageErrors.length,0,'No public Viewer JavaScript error');assert.equal(item.consoleErrors.length,0,'No public Viewer console error');
  assert.equal(item.httpErrors.length,0,'Authenticated model, worker and binary assets have no HTTP error');
  assert.equal(item.failedRequests.length,0,'Authenticated public assets have no failed request');
  assert.equal(item.bodyObservationErrors.length,0,'Public response-body observations have no error');
  assert(item.publicAssets.some(asset=>asset.path===scopedPath(config,'/share-bootstrap.js')&&asset.status===200),'The temporary gateway bootstrap actually loads over HTTPS');
  assert(item.publicAssets.some(asset=>/fragments-worker\.mjs$/.test(asset.path)),'The worker actually loads over the authenticated public route');
  item.result='PASS';
 }catch(error){
  setPhase('failure-evidence');
  item.failure=failureDetails(error);
  // Page screenshots contain no browser address bar or request headers.
  await screenshot(page,path.join(output,name+'-public-failure.png'),item).catch(()=>{});
 }finally{
  setPhase('finalizing');await settle();
  // A late failure before explicit closure remains a failed acceptance run.
  if(item.result==='PASS'&&(item.failedRequests.length||item.bodyObservationErrors.length)){
   item.result='FAIL';item.failure={message:'A network or response-body observation failed before context closure'};
  }
  setPhase('closing-context');await context.close();if(network)await network.detach().catch(()=>{});setPhase('closed');
  console.log(JSON.stringify({device:name,result:item.result,failure:item.failure?.message}));
 }
}
(async()=>{
 const config=JSON.parse(await fs.readFile(path.resolve(configPath),'utf8'));
 assert(typeof config.token==='string'&&config.token.length>=20,'A private share credential is required');privateToken=config.token;
 assert(typeof config.shareUrl==='string','A private share URL is required');privateUrl=config.shareUrl;
 const entrance=new URL(privateUrl);assert.equal(entrance.protocol,'https:');
 assert(!entrance.username&&!entrance.password,'The public entry must not contain browser basic-auth credentials');
 assert.equal(entrance.origin,config.origin);assert(entrance.searchParams.get('share')===privateToken,'The private entry configuration must be consistent');
 assert(Number.isSafeInteger(config.expiresAtUnix)&&config.expiresAtUnix>Date.now()/1000,'The private share has not expired');
 const output=path.resolve(outputPath);await fs.mkdir(path.dirname(output),{recursive:true});await fs.mkdir(output,{recursive:false});
 const source=await fs.readFile(__filename);await fs.writeFile(path.join(output,path.basename(__filename)),source,{flag:'wx'});
 const report={schemaVersion:'viewer-public-share-browser-check/1',origin:entrance.origin,expiresAtUnix:config.expiresAtUnix,startedAt:new Date().toISOString(),
  result:'FAIL',devices:[],unauthorized:{},entry:{},scriptSha256:sha(source),browserClosed:false,
  boundary:'Actual public HTTPS tunnel fetched from the source Mac with its own Chrome for Testing Metal; this does not prove reachability from a different network. Mobile is touch emulation. A physical phone using mobile data still requires user acceptance. Credentials, complete entry URL and cookie values are excluded from this evidence.'};
 report.assetDelivery={entryHtml:'TRANSFORMED_BY_TEMPORARY_GATEWAY',addedAsset:'/share-bootstrap.js',viewerAssets:'PUBLIC_RESPONSE_SHA_RECORDED',localByteComparison:'Independent HTTP verification is required; this browser script does not infer local equality from READY.'};
 let browserServer,browser;
 try{
  for(const [name,pathname]of [['root','/'],['assetsDirectory','/assets/'],['catalog','/assets/federation.json']])report.unauthorized[name]=await withoutCookie(config.origin,scopedPath(config,pathname));
  const entry=await fetch(privateUrl,{redirect:'manual',signal:AbortSignal.timeout(30000)});assert.equal(entry.status,303,'The valid entrance must exchange the credential for a session');
  const location=new URL(entry.headers.get('location'),config.origin),cookie=entry.headers.get('set-cookie')??'';
  for(const line of entry.headers.getSetCookie?.()??[cookie]){const value=line.split(';',1)[0].split('=').slice(1).join('=');if(value)privateSessionValues.add(value);}
  const cleanEntry=cleanLocation(location,config.origin);
  assert(/(?:^|;)\s*Secure(?:;|$)/i.test(cookie));assert(/(?:^|;)\s*HttpOnly(?:;|$)/i.test(cookie));assert(/(?:^|;)\s*SameSite=Lax(?:;|$)/i.test(cookie));
  report.entry={status:303,cleanLocation:cleanEntry,cookie:{secure:true,httpOnly:true,sameSite:'Lax'}};await entry.body?.cancel();
  browserServer=await chromium.launchServer({headless:true,args:['--use-angle=metal','--no-proxy-server']});report.browserPid=browserServer.process().pid;
  // Persist ownership immediately, before connect/navigation can stall. No
  // endpoint, session cookie or secret-bearing entrance URL enters this file.
  await fs.writeFile(path.join(output,'startup.json'),JSON.stringify({schemaVersion:'viewer-public-share-startup/1',startedAt:new Date().toISOString(),nodePid:process.pid,browserPid:report.browserPid,origin:entrance.origin,state:'BROWSER_STARTED'},null,2)+'\n',{flag:'wx'});
  browser=await chromium.connect(browserServer.wsEndpoint());report.browserVersion=browser.version();
  for(const name of ['desktop','phone'])await checkDevice(browser,name,config,report,output);
  if(config.previousShareConfigPath){
   const previous=JSON.parse(await fs.readFile(config.previousShareConfigPath,'utf8'));assert.equal(previous.origin,config.origin);
   privateSessionValues.add(previous.token);privateSessionValues.add(previous.shareUrl);
   const context=await browser.newContext();
   try{
    for(const candidate of [previous,config])assert.equal((await context.request.get(candidate.shareUrl)).status(),200);
    const snapshots=[];
    for(let round=0;round<2;round++)for(const candidate of [previous,config]){
     const response=await context.request.get(resourceUrl(candidate,'/assets/federation.json'));assert.equal(response.status(),200);const catalog=await response.json();assert.equal(catalog.members.length,candidate.expectedModelCount??5);
     snapshots.push({round,path:new URL(candidate.shareUrl).pathname,modelCount:catalog.members.length,sourceShas:catalog.members.map(m=>m.sourceSha256).sort()});
    }
    assert.deepEqual(snapshots[0].sourceShas,snapshots[2].sourceShas);assert.deepEqual(snapshots[1].sourceShas,snapshots[3].sourceShas);assert.notDeepEqual(snapshots[0].sourceShas,snapshots[1].sourceShas);
    const cookies=(await context.cookies(config.origin)).filter(c=>c.secure&&c.httpOnly&&c.name.startsWith('__Host-viewer-preview'));assert.equal(new Set(cookies.map(c=>c.name)).size,2);for(const c of cookies)privateSessionValues.add(c.value);
    report.coexistence={result:'PASS',distinctSecureCookieNames:2,snapshots,boundary:'Same real browser context alternates authenticated old/new catalogs; full new Viewer desktop and touch scenarios are separate.'};
   }finally{await context.close();}
  }
  report.result=report.devices.length===2&&report.devices.every(item=>item.result==='PASS')?'PASS':'FAIL';
 }catch(error){report.failure=failureDetails(error);}
 finally{
  if(browser)await browser.close().catch(()=>{});if(browserServer){await browserServer.close();report.browserClosed=true;}
  if(report.browserPid){let alive=true;for(let i=0;i<10&&alive;i++){try{process.kill(report.browserPid,0);await new Promise(resolve=>setTimeout(resolve,50));}catch(error){if(error.code==='ESRCH')alive=false;else throw error;}}report.browserProcessAlive=alive;if(alive)report.result='FAIL';}
  report.completedAt=new Date().toISOString();const safe=JSON.stringify(redact(report),null,2)+'\n';
  assert(![privateToken,privateUrl,...privateSessionValues].some(secret=>secret&&safe.includes(secret)),'Evidence redaction guard failed');
  await fs.writeFile(path.join(output,'report.json'),safe,{flag:'wx'});
  console.log(JSON.stringify({output,result:report.result,browserClosed:report.browserClosed,browserProcessAlive:report.browserProcessAlive}));if(report.result!=='PASS')process.exitCode=1;
 }
})().catch(error=>{console.error(sanitize(error.stack??error.message));process.exitCode=1;});
