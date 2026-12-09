#!/usr/bin/env node
// Own-browser UI acceptance; no external CDP attach, SDK replacement or product-input mutation.
// Usage: NODE_PATH=<playwright modules> node check-usability-035.cjs <private-share.json> <new-output-dir> [--prepare-only] [--lan <http-url>] [--smoke-only] [--opacity-only] [--validity-only] [--repeat-load] [--device desktop|phone]
const fs=require('node:fs/promises'),path=require('node:path'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const {pathToFileURL}=require('node:url'),{chromium}=require('playwright');
const root=path.resolve(__dirname,'../../..'),[configPath,outputPath,...flags]=process.argv.slice(2);
let lanUrl=null,smokeOnly=false,prepareOnly=false,repeatLoad=false,opacityOnly=false,validityOnly=false;const devices=[];for(let i=0;i<flags.length;i++){if(flags[i]==='--lan'){lanUrl=flags[++i];if(!lanUrl)throw Error('--lan requires an explicit URL');}else if(flags[i]==='--smoke-only')smokeOnly=true;else if(flags[i]==='--repeat-load')repeatLoad=true;else if(flags[i]==='--opacity-only')opacityOnly=true;else if(flags[i]==='--validity-only')validityOnly=true;else if(flags[i]==='--prepare-only')prepareOnly=true;else if(flags[i]==='--device'){const value=flags[++i];if(!['desktop','phone'].includes(value)||devices.includes(value))throw Error('--device must be desktop or phone, without duplicates');devices.push(value);}else throw Error('Unsupported QA option');}if(!configPath||!outputPath)throw Error('Usage: check-usability-035.cjs <private-share.json> <new-output-dir> [--prepare-only] [--lan <http-url>] [--smoke-only] [--opacity-only] [--validity-only] [--repeat-load] [--device desktop|phone]');
const expectedModels=Number(process.env.USABILITY_MODEL_COUNT??5),expectedGeometry=Number(process.env.USABILITY_GEOMETRY_COUNT??50472),expectedFloor=Number(process.env.USABILITY_FLOOR_COUNT??2123);
const targetFloorName=process.env.USABILITY_FLOOR_NAME??'F3（2栋）',timeout=Number(process.env.USABILITY_READY_TIMEOUT_MS??300000);
let privateToken='',privateUrl='';const secrets=new Set();
const sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const route=value=>{const u=new URL(value);return{origin:u.origin,path:u.pathname};};
const normalize=value=>String(value).replace(/\s/g,'').replace(/（/g,'(').replace(/）/g,')').normalize('NFC');
function sanitize(value){let text=String(value??'');for(const secret of [privateToken,privateUrl,...secrets].filter(Boolean))text=text.split(secret).join('[REDACTED]');return text.replace(/https?:\/\/[^\s"'<>]+/g,value=>{try{const u=new URL(value);return u.search||u.hash?u.origin+u.pathname+'?[REDACTED_QUERY]':value;}catch{return'[REDACTED_URL]';}});}
function redact(value){if(typeof value==='string')return sanitize(value);if(Array.isArray(value))return value.map(redact);if(value&&typeof value==='object')return Object.fromEntries(Object.entries(value).map(([k,v])=>[k,redact(v)]));return value;}
const failure=error=>({name:error.name,message:sanitize(error.message),stack:sanitize(error.stack),...(error.lastObservation?{lastObservation:error.lastObservation}:{})});
const attr=value=>'"'+String(value).replace(/\\/g,'\\\\').replace(/"/g,'\\"')+'"';
const leaf=(page,id)=>page.locator('#component-tree-list > li[data-stable-id='+attr(id)+']');
async function readBound(directory,manifest,slot){const row=manifest.artifacts.filter(a=>a.slot===slot);assert.equal(row.length,1,'One bound artifact for '+slot);assert(/^[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+$/.test(row[0].path));const bytes=await fs.readFile(path.join(directory,row[0].path));assert.equal(bytes.length,row[0].sizeBytes);assert.equal(sha(bytes),row[0].checksum);return JSON.parse(bytes);}
async function prepare(config){
 const input=JSON.parse(await fs.readFile(config.artifactConfigPath,'utf8'));assert.equal(input.schemaVersion,'bim-viewer-federation-server/1');assert.equal(input.members.length,expectedModels);
 const {createFederatedComponentData}=await import(pathToFileURL(path.join(root,'packages/bim-viewer-runtime/src/viewer-federation-data.mjs')).href);
 const sourceToVirtual=new Map(),virtualToSource=new Map(),members=[],proof=[];let next=1;
 for(const m of input.members){const bytes=await fs.readFile(path.join(m.artifactsDirectory,'manifest.json')),manifest=JSON.parse(bytes);assert.equal(manifest.source.checksum,m.expectedSourceSha256);
  const componentIndex=await readBound(m.artifactsDirectory,manifest,'COMPONENT_INDEX'),relations=await readBound(m.artifactsDirectory,manifest,'RELATIONS'),metadata=await readBound(m.artifactsDirectory,manifest,'MODEL_METADATA');
  const geometryIds=[...new Set(componentIndex.components.map(row=>row.localId))];assert.equal(geometryIds.length,metadata.geometricComponentCount,'Bound index and metadata geometry coverage must agree');
  for(const id of geometryIds){const value={modelKey:m.key,sourceLocalId:id};sourceToVirtual.set(JSON.stringify([m.key,id]),next);virtualToSource.set(next++,value);}
  members.push({...m,componentIndex,relations,metadata,geometryIds,request:{allowedActions:['VIEW_COMPONENT_LIST','VIEW_MODEL'],revisionId:'bounded-independent-source-proof'}});
  proof.push({modelKey:m.key,geometryCount:geometryIds.length,manifestSha256:sha(bytes)});
 }
 assert.equal(next-1,expectedGeometry);
 // The local adapter only reconstructs source membership. These numbers NEVER
 // become browser runtime IDs: every real ID must come from the bounded getter.
 const model={toRuntimeId:(key,id)=>{const value=sourceToVirtual.get(JSON.stringify([key,id]));assert(value);return value;},resolveId:id=>virtualToSource.get(id)};
 const data=createFederatedComponentData({members,model}),floor=data.floorOptions.find(f=>normalize(f.name)===normalize(targetFloorName));assert(floor,'The explicit real source floor must exist');
 const allowed=new Set(data.getFloorLocalIds(floor.id));assert.equal(allowed.size,expectedFloor,'Independent admitted source floor membership');
 const components=[...data.semanticIndex.stableIdToLocalIds.keys()].map(id=>data.getComponent(id)),inside=components.filter(c=>c.localIds.length&&c.localIds.every(id=>allowed.has(id))),outside=components.filter(c=>c.localIds.length&&c.localIds.every(id=>!allowed.has(id)));
 const primary=inside.find(c=>c.source.modelKey==='A'&&/IFCWALL/i.test(c.ifcClass))??inside.find(c=>c.source.modelKey==='A');assert(primary);
 const professional=inside.find(c=>c.source.modelKey==='E')??inside.find(c=>c.source.modelKey!==primary.source.modelKey);assert(professional);
 const chosen=new Map(),add=(c,role)=>{assert(c);if(!chosen.has(c.stableId))chosen.set(c.stableId,{stableId:c.stableId,ifcClass:c.ifcClass,modelKey:c.source.modelKey,sourceStableId:c.source.sourceStableId,sourceLocalIds:[...c.source.localIds],inFloor:c.localIds.every(id=>allowed.has(id)),roles:[]});chosen.get(c.stableId).roles.push(role);};
 add(primary,'primary');add(professional,'professional');for(const key of ['M','P']){const c=inside.find(c=>c.source.modelKey===key);if(c)add(c,'inside');}
 add(outside.find(c=>c.source.modelKey===primary.source.modelKey),'outside');const structure=outside.find(c=>c.source.modelKey==='S');if(structure)add(structure,'outside');
 for(const c of inside.filter(c=>c.source.modelKey===primary.source.modelKey&&!chosen.has(c.stableId)).slice(0,2))add(c,'nearby-candidate');
 assert(chosen.size<=8);return{floor:{id:floor.id,name:floor.name,count:allowed.size,sourceFloors:floor.sourceFloors,matchEvidence:floor.matchEvidence},alternate:data.floorOptions.find(f=>f.id!==floor.id&&f.count>0),targets:[...chosen.values()],sources:proof};
}
async function state(page){return page.evaluate(()=>window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readState());}
async function draw(page,ids){assert(ids.length>0&&ids.length<=8);return page.evaluate(ids=>window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials(ids),ids);}
async function until(page,operation,predicate,label,maxMs=90000){const end=Date.now()+maxMs;let last,lastError;while(Date.now()<end){let timer;try{last=await Promise.race([Promise.resolve().then(operation),new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('read-only diagnostic deadline exceeded')),Math.max(1,end-Date.now()));})]);if(predicate(last))return last;}catch(error){lastError=sanitize(error.message);}finally{clearTimeout(timer);}if(Date.now()<end)await page.waitForTimeout(250);}throw Object.assign(Error(label+' did not reach the expected actual state'+(lastError?' ('+lastError+')':'')),{lastObservation:last});}
async function tap(page,selector,mobile){const node=typeof selector==='string'?page.locator(selector):selector;await(mobile?node.tap():node.click());}
async function openTree(page,mobile){if(await page.locator('#component-tree-panel').isHidden())await tap(page,'#component-tree-toggle',mobile);await page.locator('#component-floor-filter').waitFor({state:'visible'});}
async function closeTree(page,mobile){if(await page.locator('#component-tree-panel').isVisible())await tap(page,'#component-tree-close',mobile);}
async function screenshot(page,file){const contains=await page.evaluate(values=>values.some(value=>document.documentElement.outerHTML.includes(value)),[privateToken,...secrets].filter(Boolean));assert(!contains,'Do not capture credentials in the page');await page.screenshot({path:file});}
async function visibility(page,targets,expected,label){const ids=targets.map(t=>t.runtimeId);return until(page,()=>draw(page,ids),snap=>snap.items.length===ids.length&&snap.items.every(row=>row.visible===expected.get(row.localId)),label);}
async function setFloor(page,mobile,id,expectedCount){await openTree(page,mobile);await page.locator('#component-tree-search').fill('');await page.locator('#component-floor-filter').selectOption(id);return until(page,()=>state(page),s=>s.floorFilter?.floorId===id&&s.floorFilter.visibleCount===expectedCount,'floor commit '+id);}
async function professionalToggle(page,mobile,key,visible){
 if(await page.locator('#federation-panel').isHidden())await tap(page,'#federation-toggle',mobile);
 const check=page.locator('.viewer-federation-row[data-model-key='+attr(key)+'] input[type=checkbox]');
 // The product owns this asynchronous controlled checkbox: its pending refresh
 // echoes the last committed member state before the SDK action completes.
 // setChecked would assert too early; use one real input action, then require
 // both the public state and the rendered checkbox to commit the requested value.
 if(await check.isChecked()!==visible)await tap(page,check,mobile);
 await until(page,()=>state(page),s=>s.models.find(m=>m.key===key)?.visible===visible,'professional visibility');
 await until(page,async()=>({enabled:await check.isEnabled(),checked:await check.isChecked()}),s=>s.enabled&&s.checked===visible,'professional checkbox committed');
 await tap(page,'#close-federation',mobile);
}
async function choose(page,mobile,target){await openTree(page,mobile);await page.locator('#component-tree-search').fill(target.sourceStableId);const row=leaf(page,target.stableId);await row.waitFor({state:'visible',timeout:45000});await row.scrollIntoViewIfNeeded();await tap(page,row.locator('.component-tree-row__copy'),mobile);await until(page,()=>state(page),s=>s.selection?.sourceStableId===target.sourceStableId&&s.selection.modelKey===target.modelKey,'real selected source identity');assert(await page.locator('#component-tree-panel').isVisible(),'Auto-focus preserves the directory until the user closes it');await page.waitForFunction(()=>document.querySelector('#component-details-panel')?.getAttribute('aria-busy')==='false',null,{timeout:90000});assert(await page.locator('#component-details-content dt').count()>0,'Actual full component properties loaded');assert(!((await page.locator('#component-details-status').innerText()).includes('失败')));await closeTree(page,mobile);await page.waitForTimeout(500);}
async function closeTool(page,mobile,id){const button=page.locator('.viewer-tool-overlay__tool[data-tool-id='+attr(id)+'] .viewer-tool-overlay__close');await tap(page,button,mobile);await until(page,()=>state(page),s=>!s.tools.some(t=>t.id===id)&&!s.sections.some(t=>t.id===id),'close tool '+id);}
async function openColors(page,mobile,{expandModel=true}={}){if(await page.locator('#color-panel').isHidden()){if(await page.locator('#extra-tools').isHidden())await tap(page,'#tools-toggle',mobile);await tap(page,'#colors-toggle',mobile);}const disclosure=page.locator('[data-opacity-control="model-opacity"]');if(expandModel&&await disclosure.count()&&!await disclosure.evaluate(el=>el.open))await tap(page,disclosure.locator('summary'),mobile);await page.locator(expandModel?'#model-opacity':'#color-panel').waitFor({state:'visible'});}
async function changeRange(locator,value){await locator.evaluate((el,value)=>{el.value=String(value);el.dispatchEvent(new Event('input',{bubbles:true}));el.dispatchEvent(new Event('change',{bubbles:true}));},value);}
const actualAlpha=sample=>sample.lodGeometry&&Number.isFinite(sample.uniforms?.lodOpacity)?sample.uniforms.lodOpacity:sample.opacity;
async function opacity(page,ids,expected,label){
 console.log(JSON.stringify({assert:label,ids,expected}));
 return until(page,()=>draw(page,ids),snap=>{
  const samples=snap.samples.filter(s=>ids.includes(s.localId)),near=value=>Number.isFinite(value)&&Math.abs(value-expected)<=1/255+1e-5;
  const drawn=samples.every(s=>near(actualAlpha(s)));
  // LOD legitimately unloads the previous component after auto-focus. In this
  // feature suite, verify its real SDK override separately; never invent a draw.
  return opacityOnly?snap.items.length===ids.length&&snap.items.every(row=>near(row.assignedOpacity))&&drawn:samples.length>0&&drawn;
 },label,30000);
}

async function touchExpand(context,page){
 const handle=page.locator('#component-details-drag-handle'),rect=await handle.boundingBox();assert(rect&&rect.height>=43.5);
 const summary=await page.locator('#component-details-panel').getAttribute('data-sheet-state');assert.equal(summary,'summary');
 await handle.tap();await page.waitForTimeout(300);assert.equal(await page.locator('#component-details-panel').getAttribute('data-sheet-state'),'summary','Tapping the grip preserves summary');
 const cdp=await context.newCDPSession(page),x=rect.x+rect.width/2,y=rect.y+rect.height/2;let active=false;
 try{
  await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y,id:1}]});active=true;
  for(let n=1;n<=12;n++){await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:y-220*n/12,id:1}]});await page.waitForTimeout(20);}
  await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});active=false;await page.waitForTimeout(350);
  const layout=await page.evaluate(()=>{const p=document.querySelector('#component-details-panel'),w=document.querySelector('.viewer-workspace'),a=p.getBoundingClientRect(),b=w.getBoundingClientRect();return{state:p.dataset.sheetState,visibleFraction:(Math.min(a.bottom,b.bottom)-Math.max(a.y,b.y))/b.height};});
  assert.equal(layout.state,'expanded');assert(Math.abs(layout.visibleFraction-.7)<.025);return layout;
 }finally{if(active)await cdp.send('Input.dispatchTouchEvent',{type:'touchCancel',touchPoints:[]}).catch(()=>{});await cdp.detach();}
}
async function checkColorOpacity(page,mobile,targets,item,output,name){
 const byRole=role=>targets.find(t=>t.roles.includes(role)),primary=byRole('primary'),electrical=byRole('professional'),duct=targets.find(t=>t.modelKey==='M'),pipe=targets.find(t=>t.modelKey==='P');
 assert(primary&&electrical&&duct&&pipe);
 const control=id=>page.locator('[data-opacity-control='+attr(id)+']');
 async function expand(id){const d=control(id);if(!await d.evaluate(el=>el.open))await tap(page,d.locator('summary'),mobile);await page.locator('#'+id).waitFor({state:'visible'});return page.locator('#'+id);}
 async function set(id,percent){await changeRange(await expand(id),percent);assert.equal(await page.locator('#'+id+'-value').textContent(),percent+'%');}
 async function colors(){await openColors(page,mobile,{expandModel:false});}
 async function closeColors(){await tap(page,'#close-colors',mobile);await page.locator('#color-panel').waitFor({state:'hidden'});}
 await colors();assert(await page.locator('.color-category').count()>=6);
 assert.equal(await page.locator('.viewer-opacity-control[open]').count(),0,'all opacity disclosures initially collapsed');
 const closeBox=await page.locator('#close-colors').boundingBox();assert(await page.evaluate(({x,y})=>Boolean(document.elementFromPoint(x,y)?.closest('#close-colors')),{x:closeBox.x+closeBox.width/2,y:closeBox.y+closeBox.height/2}),'color panel close control stays above the orientation cube');
 if(!mobile){const summary=control('opacity-ARCHITECTURE').locator('summary');await summary.press('Enter');assert(await control('opacity-ARCHITECTURE').evaluate(el=>el.open));await summary.press('Enter');assert(!await control('opacity-ARCHITECTURE').evaluate(el=>el.open));}
 const arch=await expand('opacity-ARCHITECTURE');
 if(mobile){const box=await arch.boundingBox();assert(box.height>=43.5);await arch.tap({position:{x:box.width*.61,y:box.height/2}});const value=Number(await arch.inputValue());assert(value>45&&value<80,'real phone tap changes the native opacity range');item.mobileRangeTapPercent=value;}
 await set('opacity-ARCHITECTURE',35);await set('opacity-ELECTRICAL',60);await set('opacity-DUCT',25);await set('opacity-PIPE',50);await set('model-opacity',80);await set('selection-opacity',70);
 item.savedOpacity=await page.evaluate(()=>{const s=JSON.parse(localStorage.getItem('zhuoyu.viewer.ifc-style.v2'));return {opacity:s.opacity,selectionOpacity:s.selectionOpacity,categoryOpacity:s.categoryOpacity};});assert.equal(item.savedOpacity.opacity,.8);assert.equal(item.savedOpacity.selectionOpacity,.7);assert.equal(item.savedOpacity.categoryOpacity.PIPE,.5);assert.equal(item.savedOpacity.categoryOpacity.DUCT,.25);
 assert.equal(await page.evaluate(()=>Math.max(0,document.documentElement.scrollWidth-innerWidth)),0);
 await screenshot(page,path.join(output,name+'-color-controls.png'));await closeColors();
 await choose(page,mobile,primary);item.highlightAlpha=await opacity(page,[primary.runtimeId],.7,'highlight has its own alpha');
 await choose(page,mobile,electrical);item.categoryRestored=await opacity(page,[primary.runtimeId],.35,'previous architecture selection restores category alpha');await opacity(page,[electrical.runtimeId],.7,'next electrical highlight alpha');
 await choose(page,mobile,duct);await opacity(page,[electrical.runtimeId],.6,'electrical category remains independent');
 await choose(page,mobile,pipe);await opacity(page,[duct.runtimeId],.25,'duct category remains independent');
 await tap(page,page.getByRole('button',{name:'淡化隔离构件',exact:true}),mobile);const isolated=await until(page,()=>state(page),s=>s.tools.some(t=>t.kind==='isolate'),'isolation activation');
 item.ghostAlpha=await opacity(page,[duct.runtimeId],.06,'isolation caps categorized background alpha');
 await colors();await set('opacity-ARCHITECTURE',30);await set('opacity-PIPE',45);await closeColors();
 await closeTool(page,mobile,isolated.tools.find(t=>t.kind==='isolate').id);
 item.isolationRestored=await opacity(page,[duct.runtimeId],.25,'isolation close restores duct alpha');await opacity(page,[primary.runtimeId],.3,'category edit survives isolation');
 await closeTree(page,mobile);await tap(page,'#fit',mobile);await page.waitForTimeout(500);await tap(page,page.locator('#stage'),mobile);
 // A background corner clears the current selection; the default center tap above
 // may hit geometry, so use the actual canvas corner only if still selected.
 if((await state(page)).selection){const canvas=page.locator('#stage');await(mobile?canvas.tap({position:{x:8,y:8}}):canvas.click({position:{x:8,y:8}}));}
 await until(page,()=>state(page),s=>s.selection===null,'background tap clears highlight');item.clearedAlpha=await opacity(page,[pipe.runtimeId],.45,'clearing highlight restores pipe alpha');
 if(!mobile){
  if(await page.locator('#explode-panel').isHidden())await tap(page,'#explode-toggle',false);
  await changeRange(page.locator('#explode'),12);await until(page,()=>state(page),s=>!s.busy&&Math.abs(s.explosion-.12)<.001,'categorized explosion completes',120000);
  item.explodedAlpha=await opacity(page,[primary.runtimeId],.3,'exploded architecture keeps per-category alpha');
  await changeRange(page.locator('#explode'),0);await until(page,()=>state(page),s=>!s.busy&&s.explosion===0,'explosion restores base');await opacity(page,[primary.runtimeId],.3,'base alpha survives explosion zero');await tap(page,'#close-explode',false);
 }
 await colors();assert.equal(await page.locator('.viewer-opacity-control[open]').count(),0,'reopening color panel starts collapsed');
 await tap(page,page.locator('.color-category[data-color-group="ARCHITECTURE"] .color-row__reset'),mobile);
 assert.equal(await page.locator('#opacity-ARCHITECTURE').inputValue(),'30','resetting a color preserves its independent alpha');
 await expand('opacity-ARCHITECTURE');await tap(page,'#reset-opacity-ARCHITECTURE',mobile);assert.equal(await page.locator('#opacity-ARCHITECTURE').inputValue(),'100');await opacity(page,[primary.runtimeId],.8,'one category reset respects overall ceiling');
 await tap(page,'#reset-colors',mobile);for(const id of ['selection-opacity','opacity-PIPE','opacity-DUCT'])assert.equal(await page.locator('#'+id).inputValue(),'100');assert.equal(await page.locator('#model-opacity').inputValue(),'80');
 await expand('model-opacity');await tap(page,'#reset-model-opacity',mobile);item.finalRestoration=await opacity(page,[primary.runtimeId,pipe.runtimeId],1,'default category and overall alpha restored');
 await screenshot(page,path.join(output,name+'-opacity-restored.png'));await closeColors();
 item.checks.push('native collapsed controls, independent categories, highlight switch/clear, isolation close, per-item reset and overall ceiling verified against public SDK alpha overrides and loaded draw materials when present'+(!mobile?', including explosion and zero':''));
}

function transferSnapshot(rows){return{requestCount:rows.length,completedRequestCount:rows.filter(r=>r.completed).length,finishedEncodedDataLength:rows.reduce((n,r)=>n+(r.completed?.encodedDataLength??0),0),dataReceivedEncodedLength:rows.reduce((n,r)=>n+(r.dataReceivedEncodedLength??0),0),dataReceivedDecodedLength:rows.reduce((n,r)=>n+(r.dataReceivedDecodedLength??0),0),boundary:'CDP finished and dataReceived counters are separate overlapping observations; do not add them together. Stream cancellation can lack loadingFinished.'};}
async function checkDevice(browser,name,config,prepared,report,output){
 const mobile=name==='phone',item={name,result:'FAIL',checks:[],httpErrors:[],pageErrors:[],consoleErrors:[],networkFailures:[],closingRequests:[],requests:[],networkEvents:[],phaseHistory:[]};report.devices.push(item);
 const context=await browser.newContext({viewport:mobile?{width:390,height:844}:{width:1280,height:900},deviceScaleFactor:1,isMobile:mobile,hasTouch:mobile}),page=await context.newPage();page.setDefaultTimeout(45000);
 const started=Date.now();let phase='setup',network;const stamp=()=>({at:new Date().toISOString(),elapsedMs:Date.now()-started,phase});const setPhase=value=>{phase=value;item.phaseHistory.push(stamp());console.log(JSON.stringify({device:name,phase,...stamp()}));};
 const requests=new WeakMap();let sequence=0;const record=request=>{if(!requests.has(request)){const row={id:++sequence,...route(request.url()),type:request.resourceType(),method:request.method(),started:stamp(),status:null};requests.set(request,row);item.requests.push(row);}return requests.get(request);};
 page.on('request',record);page.on('response',response=>{const row=record(response.request());row.status=response.status();row.responseAt=stamp();if(row.status>=400&&row.path!=='/favicon.ico')item.httpErrors.push({path:row.path,status:row.status,...stamp()});});
 page.on('requestfailed',request=>{const row=record(request),error={requestId:row.id,path:row.path,status:row.status,error:sanitize(request.failure()?.errorText),...stamp()};(phase==='closing'?item.closingRequests:item.networkFailures).push(error);});
 page.on('pageerror',error=>item.pageErrors.push(sanitize(error.message)));page.on('console',message=>{if(message.type()!=='error')return;try{if(new URL(message.location().url).pathname==='/favicon.ico'&&/404/.test(message.text()))return;}catch{}item.consoleErrors.push(sanitize(message.text()));});
 try{
  network=await context.newCDPSession(page);const byCdp=new Map();network.on('Network.requestWillBeSent',e=>{let u;try{u=route(e.request.url);}catch{return;}if(u.origin!==config.origin)return;const row={cdpRequestId:e.requestId,...u,type:e.type,started:stamp(),dataReceivedEncodedLength:0,dataReceivedDecodedLength:0};byCdp.set(e.requestId,row);item.networkEvents.push(row);});
  network.on('Network.responseReceived',e=>{const row=byCdp.get(e.requestId);if(row)row.response={status:e.response.status,protocol:e.response.protocol,encodedDataLength:e.response.encodedDataLength,fromDiskCache:Boolean(e.response.fromDiskCache),...stamp()};});
  network.on('Network.dataReceived',e=>{const row=byCdp.get(e.requestId);if(row){row.dataReceivedEncodedLength+=e.encodedDataLength;row.dataReceivedDecodedLength+=e.dataLength;}});
  network.on('Network.loadingFinished',e=>{const row=byCdp.get(e.requestId);if(row)row.completed={encodedDataLength:e.encodedDataLength,...stamp()};});network.on('Network.loadingFailed',e=>{const row=byCdp.get(e.requestId);if(row)row.failure={error:sanitize(e.errorText),canceled:Boolean(e.canceled),...stamp()};});await network.send('Network.enable');
  assert.equal((await context.cookies(config.origin)).length,0);setPhase('entry');const navigation=await page.goto(privateUrl,{waitUntil:'domcontentloaded',timeout:120000});assert.equal(navigation.status(),200);
  const landing=new URL(page.url());assert.equal(landing.origin,config.origin);assert(!landing.searchParams.has('share'));assert(!privateToken||!landing.href.includes(privateToken));assert.equal(landing.searchParams.get('v'),'0.3.5');item.cleanLanding={...route(landing.href),version:landing.searchParams.get('v'),credentialRemoved:true};
  const cookies=await context.cookies(config.origin);for(const c of cookies)secrets.add(c.value);if(!config.lan)assert(cookies.some(c=>c.secure&&c.httpOnly&&c.sameSite==='Lax'),'Actual secure session cookie was accepted');else assert.equal(cookies.length,0,'LAN fixture does not need a share cookie');
  setPhase('loading');await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout});
  item.loaded=await page.evaluate(()=>({ready:document.documentElement.dataset.viewerReady==='true',models:Number(document.documentElement.dataset.federationModelCount),geometry:Number(document.documentElement.dataset.componentCount),renderer:document.documentElement.dataset.graphicsRenderer}));
  item.firstReadyMs=Date.now()-started;assert.equal(item.loaded.ready,true);assert.equal(item.loaded.models,expectedModels);assert.equal(item.loaded.geometry,expectedGeometry);item.transferAtReady=transferSnapshot(item.networkEvents);item.checks.push((config.lan?'fresh LAN preview':'fresh public session')+' READY with all admitted model geometry');await page.waitForTimeout(500);await screenshot(page,path.join(output,name+'-ready.png'));
  if(repeatLoad){
   const eventStart=item.networkEvents.length,repeatStart=Date.now();setPhase('repeat-entry');
   await page.goto(privateUrl,{waitUntil:'domcontentloaded',timeout:120000});setPhase('repeat-loading');
   await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout});
   item.repeatReadyMs=Date.now()-repeatStart;
   item.repeatLoaded=await page.evaluate(()=>({ready:document.documentElement.dataset.viewerReady==='true',models:Number(document.documentElement.dataset.federationModelCount),geometry:Number(document.documentElement.dataset.componentCount)}));
   assert.deepEqual(item.repeatLoaded,{ready:true,models:expectedModels,geometry:expectedGeometry});
   item.repeatEvents=item.networkEvents.slice(eventStart);item.repeatTransfer=transferSnapshot(item.repeatEvents);
   item.repeatCachedGeometry=item.repeatEvents.filter(r=>r.path.endsWith('/model.frag')&&r.response?.fromDiskCache).length;
   if(!config.lan)assert.equal(item.repeatCachedGeometry,expectedModels,'every warm geometry package reuses HTTP cache after current gateway authorization');
   item.checks.push('same-context repeat load keeps all source identities and geometry; cached geometry count '+item.repeatCachedGeometry);await page.waitForTimeout(500);await screenshot(page,path.join(output,name+'-repeat-ready.png'));
  }
  const identities=await page.evaluate(ids=>window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readComponentIdentities(ids),prepared.targets.map(t=>t.stableId));assert.equal(identities.length,prepared.targets.length);
  const targets=prepared.targets.map((target,i)=>{const actual=identities[i];assert.equal(actual.stableId,target.stableId);assert.equal(actual.source.modelKey,target.modelKey);assert.equal(actual.source.sourceStableId,target.sourceStableId);assert.deepEqual([...actual.source.localIds].sort((a,b)=>a-b),[...target.sourceLocalIds].sort((a,b)=>a-b));assert(actual.runtimes.length>0);for(const row of actual.runtimes){assert.equal(row.modelKey,target.modelKey);assert(target.sourceLocalIds.includes(row.sourceLocalId));}return{...target,runtimeId:actual.runtimes[0].runtimeId,runtimeIds:actual.localIds};});
  item.identities=targets;const primary=targets.find(t=>t.roles.includes('primary')),professional=targets.find(t=>t.roles.includes('professional'));assert(primary&&professional);const expected=fn=>new Map(targets.map(t=>[t.runtimeId,fn(t)]));
  if(validityOnly){
   setPhase('access-validity');await tap(page,'#tools-toggle',mobile);
   const label=page.locator('#viewer-access-validity');await label.waitFor({state:'visible'});
   const metadata=await page.evaluate(()=>({expiresAtUnix:Number(document.querySelector('meta[name="zhuoyu-viewer-access-expires-at"]')?.content),serverNowUnix:Number(document.querySelector('meta[name="zhuoyu-viewer-server-now"]')?.content)}));
   assert.equal(metadata.expiresAtUnix,config.expiresAtUnix);assert(metadata.serverNowUnix>0&&metadata.serverNowUnix<metadata.expiresAtUnix);
   const parseValidity=value=>{const m=value.match(/^凭据剩余有效期：(?:(\d+)天(\d+)小时)?(\d+)分钟$/);return m?(Number(m[1]||0)*1440+Number(m[2]||0)*60+Number(m[3])):null;};
   const text=await label.textContent(),minutes=parseValidity(text);assert(minutes!==null);
   const expected=Math.ceil((config.expiresAtUnix-Date.now()/1000)/60);assert(Math.abs(minutes-expected)<=1,'minutes match the actual server deadline within one display minute');
   item.accessValidity={metadata,text,minutes,expectedMinutes:expected};
   const box=await label.boundingBox();assert(box.x>=0&&box.y>=0&&box.x+box.width<=(mobile?390:1280)+.5&&box.y+box.height<=(mobile?844:900)+.5,'validity fits the actual settings viewport');
   await screenshot(page,path.join(output,name+'-validity.png'));
   if(!mobile){await page.waitForFunction(before=>document.querySelector('#viewer-access-validity')?.textContent!==before,text,{timeout:65000});const after=await label.textContent();assert.equal(parseValidity(after),minutes-1);item.accessValidity.nextMinuteText=after;}
   item.checks.push('fresh authorized entry, server deadline metadata and settings minutes fit the real viewport'+(!mobile?'; real next-minute countdown observed':''));
   assert.deepEqual(item.httpErrors,[]);assert.deepEqual(item.pageErrors,[]);assert.deepEqual(item.consoleErrors,[]);item.result='PASS';return;
  }
  if(opacityOnly){setPhase('color-opacity');await checkColorOpacity(page,mobile,targets,item,output,name);assert.deepEqual(item.httpErrors,[]);assert.deepEqual(item.pageErrors,[]);assert.deepEqual(item.consoleErrors,[]);item.result='PASS';return;}
  if(smokeOnly){setPhase('property-smoke');await choose(page,mobile,primary);item.propertySmoke=await until(page,()=>draw(page,[primary.runtimeId]),snap=>snap.items[0]?.visible===true&&snap.samples.length>0,'selected component is actually drawn after camera focus');assert.equal(item.propertySmoke.items[0].visible,true);assert(item.propertySmoke.samples.length>0,'The selected real component has loaded draw samples');await screenshot(page,path.join(output,name+'-smoke.png'));item.checks.push('real tree selection, source identity, full properties and displayed component draw verified');assert.deepEqual(item.httpErrors,[]);assert.deepEqual(item.pageErrors,[]);assert.deepEqual(item.consoleErrors,[]);item.result='PASS';return;}
  setPhase('floor');item.initialVisibility=await visibility(page,targets,expected(()=>true),'initial actual geometry visibility');
  await setFloor(page,mobile,prepared.floor.id,expectedFloor);item.floorVisibility=await visibility(page,targets,expected(t=>t.inFloor),'actual selected-floor membership');
  const floorState=(await state(page)).floorFilter;assert.equal(floorState.sourceFloorCount,prepared.floor.sourceFloors.length);assert.equal(floorState.hiddenCount,expectedGeometry-expectedFloor);item.floorState=floorState;
  await screenshot(page,path.join(output,name+'-floor-selected.png'));item.checks.push('selected source floor changes actual SDK visibility of inside/outside geometry across professional models');
  if(prepared.alternate){await page.locator('#component-floor-filter').selectOption(prepared.alternate.id);await page.locator('#component-floor-filter').selectOption(prepared.floor.id);await until(page,()=>state(page),s=>s.floorFilter.floorId===prepared.floor.id&&s.floorFilter.visibleCount===expectedFloor,'rapid final floor commit');item.rapidFloorVisibility=await visibility(page,targets,expected(t=>t.inFloor),'rapid selection final actual visibility');}
  setPhase('independent-visibility');await professionalToggle(page,mobile,professional.modelKey,false);await choose(page,mobile,primary);await tap(page,page.getByRole('button',{name:'隐藏构件',exact:true}),mobile);
  const hidden=await until(page,()=>state(page),s=>s.tools.some(t=>t.kind==='hide'&&t.targetKey===primary.stableId),'manual hidden tool');const hideTool=hidden.tools.find(t=>t.kind==='hide'&&t.targetKey===primary.stableId);
  await setFloor(page,mobile,'',expectedGeometry);item.clearPreservesIndependentVisibility=await visibility(page,targets,expected(t=>t.stableId!==primary.stableId&&t.modelKey!==professional.modelKey),'clearing floor preserves hidden component and closed professional');
  await professionalToggle(page,mobile,professional.modelKey,true);await closeTree(page,mobile);await closeTool(page,mobile,hideTool.id);item.restoredVisibility=await visibility(page,targets,expected(()=>true),'independent owners restore');item.checks.push('clear floor retains manual hide and professional-off; their own controls independently restore visibility');
  setPhase('opacity');await choose(page,mobile,primary);await openColors(page,mobile);assert.equal(await page.locator('#model-opacity').inputValue(),'100','Fresh browser default is fully opaque');
  item.defaultDraw=await opacity(page,[primary.runtimeId],1,'actual default draw opacity');if(mobile){const box=await page.locator('#model-opacity').boundingBox();assert(box.height>=43.5,'Opacity uses a real 44px phone touch target');assert(box.x>=0&&box.y>=0&&box.x+box.width<=390.5&&box.y+box.height<=844.5,'Opacity touch control stays inside the phone viewport');item.mobileOpacityControl=box;}await changeRange(page.locator('#model-opacity'),40);await page.waitForFunction(()=>document.querySelector('#model-opacity-value')?.textContent==='40%');item.opacity40=await opacity(page,[primary.runtimeId],.4,'actual 40 percent draw opacity');await screenshot(page,path.join(output,name+'-opacity-40.png'));
  await tap(page,'#reset-model-opacity',mobile);assert.equal(await page.locator('#model-opacity').inputValue(),'100');item.opacity100=await opacity(page,[primary.runtimeId],1,'actual opacity reset');
  await changeRange(page.locator('#model-opacity'),40);await opacity(page,[primary.runtimeId],.4,'actual opacity before isolate');await tap(page,'#close-colors',mobile);await page.locator('#color-panel').waitFor({state:'hidden'});
  await choose(page,mobile,primary);await tap(page,page.getByRole('button',{name:'淡化隔离构件',exact:true}),mobile);const isolated=await until(page,()=>state(page),s=>s.tools.some(t=>t.kind==='isolate'),'isolation activation');
  item.isolatedTarget=await opacity(page,[primary.runtimeId],.4,'isolated selected component retains chosen opacity');const background=targets.filter(t=>t.runtimeId!==primary.runtimeId).map(t=>t.runtimeId);let backgroundId;
  item.isolatedBackground=await until(page,()=>draw(page,background),snap=>{const sample=snap.samples.find(s=>background.includes(s.localId)&&Number.isFinite(actualAlpha(s))&&Math.abs(actualAlpha(s)-.06)<1e-5);if(sample)backgroundId=sample.localId;return Boolean(sample);},'actual ghost background draw');
  await closeTool(page,mobile,isolated.tools.find(t=>t.kind==='isolate').id);item.isolationClosed=await opacity(page,[backgroundId],.4,'closing isolation restores chosen global opacity');await openColors(page,mobile);await tap(page,'#reset-model-opacity',mobile);item.finalOpaqueDraw=await opacity(page,[primary.runtimeId,backgroundId],1,'final actual opaque draw restoration');await tap(page,'#close-colors',mobile);await page.locator('#color-panel').waitFor({state:'hidden'});item.checks.push('100 default, 40 slider, reset100, isolated target/background and isolation close verified against loaded draw opacity');if(mobile){await choose(page,mobile,primary);item.mobileDetailsGesture=await touchExpand(context,page);await tap(page,'#component-details-close',mobile);item.checks.push('real touch grip preserves tap summary and expands details to 70 percent');}
  setPhase('section');await closeTree(page,mobile);await tap(page,'#fit',mobile);
  await until(page,()=>state(page),s=>!s.busy,'full overview is ready for the section');await page.waitForTimeout(500);
  item.sectionOverview=await state(page);await screenshot(page,path.join(output,name+'-section-overview.png'));
  if(await page.locator('#section-menu').isHidden())await tap(page,'#sections-toggle',mobile);await tap(page,'#section-z',mobile);let sectionState=await until(page,()=>state(page),s=>s.sections.some(t=>t.axis==='Z'),'actual Z clipping plane');const section=sectionState.sections.find(t=>t.axis==='Z'),card=page.locator('.viewer-tool-overlay__tool[data-tool-id='+attr(section.id)+']'),range=card.locator('input[type=range]').first();await range.waitFor({state:'visible'});
  const rangeValue=await range.evaluate(el=>Number(el.min)+(Number(el.max)-Number(el.min))*.41);await changeRange(range,rangeValue);sectionState=await until(page,()=>state(page),s=>Math.abs((s.sections.find(t=>t.id===section.id)?.controls?.value??Infinity)-rangeValue)<1e-5,'actual clipping movement');
  item.sectionImmediate=sectionState;await page.waitForTimeout(800);
  sectionState=await until(page,()=>state(page),s=>s.sections.some(t=>t.id===section.id)&&s.sectionRendering.caps.status!=='CLEARED','actual cut appearance pass settled',45000);item.section=sectionState;
  if(mobile){const layout=await page.evaluate(()=>{const b=el=>{const r=el.getBoundingClientRect();return{x:r.x,y:r.y,width:r.width,height:r.height,bottom:r.bottom,right:r.right};};return{dock:b(document.querySelector('.viewer-tool-overlay__dock')),workspace:b(document.querySelector('.viewer-workspace')),overflow:Math.max(0,document.documentElement.scrollWidth-innerWidth)};});assert(layout.dock.x>=layout.workspace.x-1&&layout.dock.right<=layout.workspace.right+1);assert(layout.dock.y>=layout.workspace.y-1&&layout.dock.bottom<=layout.workspace.bottom+1);assert.equal(layout.overflow,0);assert((await range.boundingBox()).height>=43.5);item.mobileSectionLayout=layout;}
  await screenshot(page,path.join(output,name+'-section-z.png'));await tap(page,card.locator('.viewer-tool-overlay__close'),mobile);await until(page,()=>state(page),s=>s.sections.length===0,'closing section');item.checks.push('real movable Z clipping state and section close; phone bottom touch controls remain within workspace');
  assert.deepEqual(item.httpErrors,[],'Authenticated application assets must have no HTTP failure');assert.deepEqual(item.pageErrors,[],'No page exception');assert.deepEqual(item.consoleErrors,[],'No console error');item.result='PASS';
 }catch(error){item.failure=failure(error);let timer;try{item.failureViewerState=await Promise.race([state(page),new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('failure-state observation timeout')),5000);})]);}catch(observe){item.failureObservation=sanitize(observe.message);}finally{clearTimeout(timer);}if(item.identities?.length){let timer;try{item.failureDraw=await Promise.race([draw(page,item.identities.map(t=>t.runtimeId)),new Promise((_,reject)=>{timer=setTimeout(()=>reject(Error('failure-draw observation timeout')),10000);})]);}catch(observe){item.failureDrawObservation=sanitize(observe.message);}finally{clearTimeout(timer);}}await screenshot(page,path.join(output,name+'-failure.png')).catch(()=>{});}
 finally{item.networkDiagnostic=item.networkFailures.length?'FAILURE_EVENTS_RECORDED_SEPARATELY':'NO_FAILURE_EVENTS';item.transferFinal=transferSnapshot(item.networkEvents);setPhase('closing');await context.close();item.completedAt=new Date().toISOString();console.log(JSON.stringify({device:name,result:item.result,firstReadyMs:item.firstReadyMs,checks:item.checks,networkFailures:item.networkFailures.length,failure:item.failure?.message}));}
}
(async()=>{
 const stored=JSON.parse(await fs.readFile(configPath,'utf8'));let config;
 if(lanUrl){const entry=new URL(lanUrl);assert.equal(entry.protocol,'http:');assert(!entry.username&&!entry.password&&!entry.search&&!entry.hash);assert.equal(entry.pathname,'/');assert(/^(?:localhost|127\.0\.0\.1|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(?:1[6-9]|2\d|3[01])\.\d+\.\d+)$/.test(entry.hostname),'--lan must explicitly name a local/private source');entry.searchParams.set('v','0.3.5');privateUrl=entry.href;config={artifactConfigPath:stored.artifactConfigPath,origin:entry.origin,lan:true};}
 else{config=stored;privateToken=config.token;privateUrl=config.shareUrl;secrets.add(privateUrl);const entry=new URL(privateUrl);entry.searchParams.set('v','0.3.5');privateUrl=entry.href;secrets.add(privateUrl);assert.equal(entry.protocol,'https:');assert.equal(entry.origin,config.origin);assert.equal(entry.searchParams.get('share'),privateToken);assert(config.expiresAtUnix>Date.now()/1000);}
 const output=path.resolve(outputPath);await fs.mkdir(path.dirname(output),{recursive:true});await fs.mkdir(output,{recursive:false});const source=await fs.readFile(__filename);await fs.writeFile(path.join(output,path.basename(__filename)),source,{flag:'wx'});
 const report={schemaVersion:'viewer-usability-035-browser/1',startedAt:new Date().toISOString(),origin:config.origin,expiresAtUnix:config.expiresAtUnix,result:'FAIL',devices:[],scriptSha256:sha(source),browserClosed:false,transport:config.lan?'LAN_HTTP':'PUBLIC_HTTPS',smokeOnly,opacityOnly,validityOnly,boundary:(config.lan?'Own Chrome Metal through an explicit LAN HTTP origin; no public-reachability or public-transfer claim. ':'Own Chrome Metal through the actual public HTTPS origin. ')+'Fresh desktop and touch-emulated phone. Source membership is independently reconstructed from bound artifacts. Runtime identity, visibility and loaded draw opacity use bounded read-only product diagnostics. Network cancellation is recorded separately from functional assertions. No physical external-network phone, FPS or production share release claim.'};let server,browser;
 try{
  const prepared=await prepare(config);report.sourceProof=prepared;await fs.writeFile(path.join(output,'source-floor-proof.json'),JSON.stringify(redact(prepared),null,2)+'\n',{flag:'wx'});
  if(prepareOnly){report.result='PREPARE_ONLY_PASS';report.browserNotStarted=true;}
  else{
   if(!config.lan){const entrance=await fetch(privateUrl,{redirect:'manual',signal:AbortSignal.timeout(30000)});assert.equal(entrance.status,303,'Actual share entrance exchanges a session');const location=new URL(entrance.headers.get('location'),config.origin);assert(!location.searchParams.has('share'));const cookie=entrance.headers.get('set-cookie')??'';assert(/(?:^|;)\s*Secure(?:;|$)/i.test(cookie));assert(/(?:^|;)\s*HttpOnly(?:;|$)/i.test(cookie));assert(/(?:^|;)\s*SameSite=Lax(?:;|$)/i.test(cookie));for(const line of entrance.headers.getSetCookie?.()??[cookie]){const value=line.split(';',1)[0].split('=').slice(1).join('=');if(value)secrets.add(value);}await entrance.body?.cancel();report.entry={status:303,path:location.pathname,credentialRemoved:true,secureCookie:true};}else report.entry={transport:'LAN_HTTP',path:'/',shareCredentialUsed:false,cookieRequired:false};
   server=await chromium.launchServer({headless:true,args:['--use-angle=metal','--no-proxy-server']});report.browserPid=server.process().pid;await fs.writeFile(path.join(output,'startup.json'),JSON.stringify({startedAt:new Date().toISOString(),nodePid:process.pid,browserPid:report.browserPid,origin:config.origin},null,2)+'\n',{flag:'wx'});browser=await chromium.connect(server.wsEndpoint());report.browserVersion=browser.version();const selectedDevices=devices.length?devices:['desktop','phone'];report.selectedDevices=selectedDevices;for(const name of selectedDevices)await checkDevice(browser,name,config,prepared,report,output);report.result=report.devices.length===selectedDevices.length&&report.devices.every(d=>d.result==='PASS')?'PASS':'FAIL';
  }
 }catch(error){report.failure=failure(error);}
 finally{
  if(browser)await browser.close().catch(()=>{});if(server){await server.close();report.browserClosed=true;}
  if(report.browserPid){let alive=true;for(let n=0;n<20&&alive;n++){try{process.kill(report.browserPid,0);await new Promise(r=>setTimeout(r,50));}catch(error){if(error.code==='ESRCH')alive=false;else throw error;}}report.browserProcessAlive=alive;if(alive)report.result='FAIL';}
  report.completedAt=new Date().toISOString();const safe=JSON.stringify(redact(report),null,2)+'\n';assert(![privateToken,privateUrl,...secrets].some(secret=>secret&&safe.includes(secret)),'Credential redaction guard');await fs.writeFile(path.join(output,'report.json'),safe,{flag:'wx'});console.log(JSON.stringify({output,result:report.result,browserClosed:report.browserClosed,browserProcessAlive:report.browserProcessAlive,failure:report.failure?.message}));if(!['PASS','PREPARE_ONLY_PASS'].includes(report.result))process.exitCode=1;
 }
})().catch(error=>{console.error(sanitize(error.stack??error.message));process.exitCode=1;});
