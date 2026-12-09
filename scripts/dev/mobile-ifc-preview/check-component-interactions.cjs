#!/usr/bin/env node
// Usage: NODE_PATH=<playwright node_modules> node check-component-interactions.cjs <viewer-url> <new-output-directory> [timeout-ms]
// Uses its own Chrome for Testing with Metal. Phone checks are touch emulation.
const fs=require('node:fs/promises'),path=require('node:path'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const {chromium}=require('playwright');
const [inputUrl,inputOutput,inputTimeout]=process.argv.slice(2);
if(!inputUrl||!inputOutput)throw Error('Usage: check-component-interactions.cjs <viewer-url> <new-output-directory> [timeout-ms]');
const url=new URL(inputUrl),output=path.resolve(inputOutput),timeout=Number(inputTimeout??180000);
assert(['http:','https:'].includes(url.protocol)&&!url.username&&!url.password,'An explicit read-only Viewer URL is required');
assert(Number.isSafeInteger(timeout)&&timeout>=10000&&timeout<=900000,'timeout-ms must be 10000..900000');
const distance=(a,b)=>Math.hypot(...a.map((n,i)=>n-b[i]));
async function frame(page){await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));}
async function snapshot(page){
 return page.evaluate(()=>{
  const rect=node=>{if(!node)return null;const r=node.getBoundingClientRect();return{x:r.x,y:r.y,width:r.width,height:r.height,top:r.top,right:r.right,bottom:r.bottom,left:r.left};};
  const panel=document.querySelector('#component-details-panel'),workspace=document.querySelector('.viewer-workspace'),content=document.querySelector('#component-details-content');
  const p=rect(panel),w=rect(workspace),style=getComputedStyle(panel),d=document.documentElement.dataset;
  const parse=value=>value?.split(',').map(Number),transform=style.transform==='none'?new DOMMatrixReadOnly():new DOMMatrixReadOnly(style.transform);
  return{at:performance.now(),viewport:{width:innerWidth,height:innerHeight},stage:rect(document.querySelector('#stage')),workspace:w,panel:p,
   visibleHeight:Math.max(0,Math.min(p.bottom,w.bottom)-Math.max(p.top,w.top)),hidden:panel.hidden,
   sheetState:panel.dataset.sheetState,mobileSheet:panel.dataset.mobileSheet,dragging:panel.dataset.sheetDragging??null,
   transformY:transform.m42,transitionDuration:style.transitionDuration,paddingBottom:parseFloat(style.paddingBottom),
   handle:rect(document.querySelector('#component-details-drag-handle')),handleExpanded:document.querySelector('#component-details-drag-handle')?.getAttribute('aria-expanded'),
   actions:[...document.querySelectorAll('#component-mobile-actions button')].filter(node=>node.getClientRects().length).map(node=>({label:node.getAttribute('aria-label')??node.textContent,...rect(node)})),
   content:{...rect(content),hidden:content.hidden,scrollTop:content.scrollTop,scrollHeight:content.scrollHeight,clientHeight:content.clientHeight},
   tree:{hidden:document.querySelector('#component-tree-panel').hidden,
    expanded:document.querySelector('#component-tree-toggle').getAttribute('aria-expanded'),pressed:document.querySelector('#component-tree-toggle').getAttribute('aria-pressed')},
   focusedComponent:d.focusedComponent??null,selectionMode:d.selectionMode??null,position:parse(d.currentCameraPosition),target:parse(d.currentCameraTarget),
   detailsStatus:document.querySelector('#component-details-status')?.textContent,overflow:Math.max(0,document.documentElement.scrollWidth-innerWidth)};
 });
}
function sameStage(before,after,label){
 for(const key of ['x','y','width','height'])assert(Math.abs(before.stage[key]-after.stage[key])<1.1,`${label}: sheet gestures must keep canvas ${key} stable`);
 assert(distance(before.position,after.position)<1e-6,`${label}: gesture must not rotate or move the camera`);
 assert(distance(before.target,after.target)<1e-6,`${label}: gesture must not move the camera target`);
}
function summaryFits(state,label){
 assert.equal(state.hidden,false,`${label}: selected component summary is visible`);
 assert.equal(state.mobileSheet,'true');assert.equal(state.sheetState,'summary');assert.equal(state.handleExpanded,'false');
 assert(state.visibleHeight>70&&state.visibleHeight<=state.workspace.height*.48+2,`${label}: summary occupies less than half the workspace`);
 assert(state.handle.width>=44&&state.handle.height>=43.5,`${label}: handle is a 44px touch target`);
 assert.equal(state.actions.length,3,`${label}: hide, dimensions and ghost-isolation actions are present`);
 for(const action of state.actions){
  assert(action.top>=Math.max(state.workspace.top,state.panel.top)-1,`${label}: ${action.label} is inside the visible summary`);
  assert(action.bottom<=state.workspace.bottom-state.paddingBottom+2,`${label}: ${action.label} is not clipped at the bottom`);
  assert(action.width>=43.5&&action.height>=43.5,`${label}: ${action.label} has a 44px touch target`);
 }
 assert.equal(state.overflow,0,`${label}: no horizontal page overflow`);
}
function expandedFits(state,label){
 assert.equal(state.sheetState,'expanded');assert.equal(state.handleExpanded,'true');assert.equal(state.content.hidden,false);
 assert(Math.abs(state.visibleHeight/state.workspace.height-.7)<.025,`${label}: visible details use 70% of the workspace (${state.visibleHeight/state.workspace.height})`);
 assert(state.panel.left>=state.workspace.left-1&&state.panel.right<=state.workspace.right+1,`${label}: sheet fits horizontally`);
 assert(state.panel.bottom<=state.workspace.bottom+1,`${label}: expanded sheet respects the bottom boundary`);
 assert.equal(state.overflow,0);
}
async function stableCamera(page){
 let previous=await snapshot(page),stable=0;
 for(let i=0;i<60;i++){
  await page.waitForTimeout(100);const next=await snapshot(page);
  if(previous.position?.length===3&&next.position?.length===3&&distance(previous.position,next.position)<1e-8&&distance(previous.target,next.target)<1e-8)stable++;else stable=0;
  if(stable>=5)return next;previous=next;
 }
 throw Error('Automatic component focus did not settle within six seconds');
}
async function openTree(page,mobile){
 if(await page.locator('#component-tree-panel').isHidden())await (mobile?page.locator('#component-tree-toggle').tap():page.locator('#component-tree-toggle').click());
 await page.locator('#component-tree-search').waitFor({state:'visible'});
}
async function treeState(page,open,label){
 const state=await page.evaluate(()=>({hidden:document.querySelector('#component-tree-panel').hidden,
  expanded:document.querySelector('#component-tree-toggle').getAttribute('aria-expanded'),pressed:document.querySelector('#component-tree-toggle').getAttribute('aria-pressed')}));
 assert.equal(state.hidden,!open,`${label}: directory visibility is controlled by the user`);
 assert.equal(state.expanded,String(open),`${label}: directory expanded state stays synchronized`);
 assert.equal(state.pressed,String(open),`${label}: directory button stays highlighted while open`);
 assert.equal(await page.locator('#component-tree-panel').isVisible(),open,`${label}: actual directory visibility matches its state`);
 return state;
}
async function clickLeafAndWaitForFocus(page,mobile,stableId,item,label){
 const entry={label,stableId,beforeTree:await treeState(page,true,label+' before click')};item.treeSelection.focusCases.push(entry);
 const leaf=page.locator('#component-tree-list > li[data-stable-id='+JSON.stringify(stableId)+']');
 assert.equal(await leaf.count(),1,'The same real component leaf remains present');await leaf.scrollIntoViewIfNeeded();
 // Observe an actual focus write so clicking the same leaf cannot pass against
 // its previous focusedComponent value. The observer never changes the Viewer.
 await page.evaluate(()=>{
  window.__COMPONENT_TREE_FOCUS_OBSERVER__?.observer.disconnect();
  const probe=window.__COMPONENT_TREE_FOCUS_OBSERVER__={writes:0,observer:null};
  probe.observer=new MutationObserver(records=>{probe.writes+=records.length;});
  probe.observer.observe(document.documentElement,{attributes:true,attributeFilter:['data-focused-component']});
 });
 try{
  const copy=leaf.locator('.component-tree-row__copy');await (mobile?copy.tap():copy.click());
  entry.immediateTree=await treeState(page,true,label+' immediately after click');
  await page.waitForFunction(id=>document.documentElement.dataset.focusedComponent===id&&window.__COMPONENT_TREE_FOCUS_OBSERVER__?.writes>0,stableId,{timeout:45000});
  await stableCamera(page);
  await page.waitForFunction(()=>document.querySelector('#component-details-panel')?.getAttribute('aria-busy')==='false',null,{timeout:45000});
  entry.afterTree=await treeState(page,true,label+' after automatic focus');
  entry.focusWrites=await page.evaluate(()=>window.__COMPONENT_TREE_FOCUS_OBSERVER__.writes);
  entry.after=await snapshot(page);
  assert.equal(entry.after.focusedComponent,stableId);assert.equal(entry.after.hidden,false,'The component details open without hiding the directory');
  assert(!(await page.locator('#component-details-status').innerText()).includes('失败'),'The real component properties must finish loading');
  return entry;
 }finally{await page.evaluate(()=>window.__COMPONENT_TREE_FOCUS_OBSERVER__?.observer.disconnect()).catch(()=>{});}
}
async function selectRealLeaf(page,mobile,item){
 await openTree(page,mobile);const search=page.locator('#component-tree-search'),leaves=page.locator('#component-tree-list > li[data-stable-id]');
 await search.fill('IfcWall');
 const hasWall=await page.waitForFunction(()=>document.querySelectorAll('#component-tree-list > li[data-stable-id]').length>0,null,{timeout:10000}).then(()=>true,()=>false);
 item.treeDiscovery={strategy:hasWall?'IFC-type-search':'category-tree-traversal',query:hasWall?'IfcWall':null,expanded:[]};
 if(!hasWall){
  await search.fill('');await page.waitForTimeout(350);
  for(let depth=0;depth<24&&await leaves.count()===0;depth++){
   const group=page.locator('#component-tree-list > li[aria-expanded="false"]').first();
   assert(await group.count(),'No geometric component leaf is available in the real model tree');
   item.treeDiscovery.expanded.push({id:await group.getAttribute('data-node-id'),name:await group.innerText()});
   await group.scrollIntoViewIfNeeded();const copy=group.locator('.component-tree-row__copy');
   await (mobile?copy.tap():copy.click());await frame(page);
  }
 }
 const leaf=leaves.first();await leaf.waitFor({state:'visible'});await leaf.scrollIntoViewIfNeeded();
 const stableId=await leaf.getAttribute('data-stable-id');assert(stableId,'The clicked tree leaf must have a source-aware component identity');
 item.treeSelection={stableId,text:await leaf.innerText(),focusCases:[]};
 await clickLeafAndWaitForFocus(page,mobile,stableId,item,'initial selection');
 assert.equal(await page.locator('#component-focus,#tree-focus,#component-tree-focus').count(),0,'Removed redundant locate actions must not reappear after selection');
 return stableId;
}
async function clearByCanvasClick(page,item){
 await page.locator('#fit').click();await stableCamera(page);
 const stage=await page.locator('#stage').boundingBox();item.clearAttempts=[];
 for(const [u,v]of [[.02,.02],[.02,.94],[.94,.94],[.35,.02],[.02,.5]]){
  const point={x:stage.x+stage.width*u,y:stage.y+stage.height*v};
  const available=await page.evaluate(point=>document.elementFromPoint(point.x,point.y)?.id==='stage',point);
  if(!available)continue;
  await page.mouse.click(point.x,point.y);
  const cleared=await page.waitForFunction(()=>document.documentElement.dataset.selectionMode==='none'&&document.querySelector('#component-details-status')?.textContent==='未选中构件',null,{timeout:1800}).then(()=>true,()=>false);
  item.clearAttempts.push({point,cleared});if(cleared)return;
 }
 throw Error('A real blank-canvas click could not clear the selected component');
}
async function installAnimationCapture(page){
 await page.evaluate(()=>{
  const panel=document.querySelector('#component-details-panel'),handle=document.querySelector('#component-details-drag-handle');
  const capture=window.__COMPONENT_SHEET_ANIMATION__={startedAt:performance.now(),releasedAt:null,samples:[],complete:false};
  const released=()=>{capture.releasedAt=performance.now();};
  handle.addEventListener('pointerup',released);handle.addEventListener('pointercancel',released);
  const tick=()=>{
   const at=performance.now(),r=panel.getBoundingClientRect(),s=getComputedStyle(panel);
   capture.samples.push({at,released:capture.releasedAt!==null,top:r.top,transformY:s.transform==='none'?0:new DOMMatrixReadOnly(s.transform).m42,state:panel.dataset.sheetState});
   if(at-capture.startedAt<650)requestAnimationFrame(tick);
   else{capture.complete=true;handle.removeEventListener('pointerup',released);handle.removeEventListener('pointercancel',released);}
  };requestAnimationFrame(tick);
 });
}
async function dragSheet(context,page,dy,{cancel=false,reducedMotion=false}={}){
 const before=await snapshot(page),h=before.handle,x=h.x+h.width/2,y=h.y+h.height/2;
 assert(await page.evaluate(({x,y})=>Boolean(document.elementFromPoint(x,y)?.closest('#component-details-drag-handle')),{x,y}),'The handle center must be directly touchable');
 const session=await context.newCDPSession(page),moves=[];let active=false;
 try{
  await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y,id:1}]});active=true;
  for(let step=1;step<=12;step++){
   await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:y+dy*step/12,id:1}]});
   await page.waitForTimeout(18);if(step%3===0)moves.push(await snapshot(page));
  }
  const beforeRelease=await snapshot(page);await installAnimationCapture(page);
  await session.send('Input.dispatchTouchEvent',{type:cancel?'touchCancel':'touchEnd',touchPoints:[]});active=false;
  await page.waitForFunction(()=>window.__COMPONENT_SHEET_ANIMATION__?.complete===true,null,{timeout:5000});
  const animation=await page.evaluate(()=>window.__COMPONENT_SHEET_ANIMATION__),after=await snapshot(page);
  assert(moves.some(value=>Math.abs(value.panel.top-before.panel.top)>20),'The complete sheet, rather than only its handle, follows the finger');
  for(const state of moves){assert.equal(state.dragging,'true');sameStage(before,state,'during drag');}
  const expectedMoved=Math.min(Math.abs(dy),dy<0?before.transformY:before.panel.height-before.visibleHeight);
  if(dy<0)assert(Math.abs((before.panel.top-beforeRelease.panel.top)-expectedMoved)<3,'Upward panel movement follows finger displacement until the expansion limit');
  assert.equal(after.dragging,null);sameStage(before,after,'after drag');
  const expected=cancel?before.sheetState:dy<0?'expanded':'summary';assert.equal(after.sheetState,expected);
  const released=animation.samples.filter(sample=>sample.released);assert(released.length>=2,'Read-only frame sampling saw the actual release');
  if(reducedMotion){
   // The shared global reduce rule uses a 0.01ms floor to finish transition
   // events. Verify its effect and actual paint positions, not the string "0s".
   assert(after.transitionDuration.split(',').every(value=>parseFloat(value)<=.001),'Reduced motion has at most a 1ms transition');
   assert(released.every(sample=>Math.abs(sample.top-after.panel.top)<1),'Reduced motion snaps without intermediate animation');
  }else if(Math.abs(beforeRelease.panel.top-after.panel.top)>4){
   const min=Math.min(beforeRelease.panel.top,after.panel.top),max=Math.max(beforeRelease.panel.top,after.panel.top);
   assert(released.some(sample=>sample.top>min+.5&&sample.top<max-.5),'Release paints a genuine intermediate CSS position before snapping');
  }
  if(cancel)assert(Math.abs(before.panel.top-after.panel.top)<2,'Pointer cancellation restores the original snap position');
  return{dy,cancel,reducedMotion,before,moves,beforeRelease,after,animation};
 }finally{
  if(active)await session.send('Input.dispatchTouchEvent',{type:'touchCancel',touchPoints:[]}).catch(()=>{});
  await session.detach();
 }
}
async function scrollDetails(context,page){
 const before=await snapshot(page),r=before.content;
 assert(r.scrollHeight>r.clientHeight+20,'The real component must have enough properties to exercise inner scrolling');
 const x=r.x+r.width*.5,y=Math.min(r.bottom-20,r.y+r.height*.8),dy=-Math.min(150,r.height*.5),session=await context.newCDPSession(page);let active=false;
 try{
  await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y,id:1}]});active=true;
  for(let step=1;step<=10;step++){await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:y+dy*step/10,id:1}]});await page.waitForTimeout(20);}
  await session.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});active=false;await page.waitForTimeout(350);
  const after=await snapshot(page);assert(after.content.scrollTop>before.content.scrollTop+1,'Actual touch scroll advances the property list');
  assert.equal(after.sheetState,'expanded');assert.equal(after.dragging,null);assert(Math.abs(after.panel.top-before.panel.top)<1,'Scrolling properties does not drag the sheet');sameStage(before,after,'property scroll');
  return{before,after,input:{x,y,dy}};
 }finally{if(active)await session.send('Input.dispatchTouchEvent',{type:'touchCancel',touchPoints:[]}).catch(()=>{});await session.detach();}
}
async function checkDesktop(browser,item){
 const context=await browser.newContext({viewport:{width:1280,height:900},deviceScaleFactor:1}),page=await context.newPage();
 try{
  await preparePage(page,item);
  await page.locator('#component-details-panel').waitFor({state:'visible'});
  assert.equal((await page.locator('#component-details-status').innerText()).trim(),'未选中构件','Authorized desktop details reserve their own area before selection');
  assert(await page.locator('#component-details-close').isHidden(),'Desktop details have no close control');
  assert.equal(await page.locator('#component-focus,#tree-focus,#component-tree-focus').count(),0,'No redundant locate buttons exist');
  item.empty=await snapshot(page);await page.screenshot({path:path.join(output,'desktop-empty.png')});
  const stableId=await selectRealLeaf(page,false,item);item.selected=await snapshot(page);
  await clickLeafAndWaitForFocus(page,false,stableId,item,'same leaf');
  assert.equal(item.selected.focusedComponent,stableId);assert.equal(item.selected.hidden,false);
  assert(Math.abs(item.selected.stage.width-item.empty.stage.width)<1,'Selecting a component does not resize the desktop canvas');
  assert(await page.locator('#component-details-close').isHidden());await page.screenshot({path:path.join(output,'desktop-selected.png')});
  await clearByCanvasClick(page,item);item.cleared=await snapshot(page);
  assert.equal(item.cleared.hidden,false);assert.equal(item.cleared.detailsStatus,'未选中构件');
  assert(Math.abs(item.cleared.stage.width-item.empty.stage.width)<1,'Clearing selection does not resize the desktop canvas');
  assert(Math.abs(item.cleared.panel.width-item.empty.panel.width)<1,'Desktop details retain the same reserved width');
  item.clearedTree=await treeState(page,true,'desktop after clearing selection');
  assert.equal(item.errors.length,0,item.errors.join('\n'));assert.equal(item.consoleErrors.length,0,item.consoleErrors.join('\n'));
  await page.screenshot({path:path.join(output,'desktop-cleared.png')});item.result='PASS';
 }catch(error){await recordFailure(page,item,error);}
 finally{await context.close();console.log(JSON.stringify({device:item.name,result:item.result,failure:item.failure?.message}));}
}
async function checkPhone(browser,item){
 const context=await browser.newContext({viewport:{width:390,height:844},deviceScaleFactor:1,isMobile:true,hasTouch:true}),page=await context.newPage();
 try{
  await preparePage(page,item);const stableId=await selectRealLeaf(page,true,item);
  await clickLeafAndWaitForFocus(page,true,stableId,item,'same leaf');
  await page.screenshot({path:path.join(output,'phone-tree-preserved.png')});
  // Close only the details through its real visible close target, then select
  // the same leaf to cover the product's reopenDetails path with the tree open.
  await page.locator('#component-details-close').tap();await page.locator('#component-details-panel').waitFor({state:'hidden'});
  item.detailsClosedTree=await treeState(page,true,'after user closes details');
  await clickLeafAndWaitForFocus(page,true,stableId,item,'same leaf reopens details');
  assert.equal((await snapshot(page)).sheetState,'summary','Reopening the same component preserves the summary presentation');
  // The user, rather than automatic focus, chooses when to expose the whole
  // model. Record this explicit action before testing the sheet's touch input.
  const action={control:'#component-tree-close',input:'touch tap',reason:'user explicitly closes the directory',before:await treeState(page,true,'before user closes directory')};
  item.userActions=[action];await page.locator('#component-tree-close').tap();await frame(page);
  action.after=await treeState(page,false,'after user closes directory');item.summary=await snapshot(page);
  summaryFits(item.summary,'portrait');
  await page.locator('#component-details-drag-handle').tap();await page.waitForTimeout(320);item.afterTap=await snapshot(page);
  summaryFits(item.afterTap,'after touch tap');assert(Math.abs(item.afterTap.panel.top-item.summary.panel.top)<1,'A tap leaves the summary at its original position');
  await page.screenshot({path:path.join(output,'phone-summary.png')});
  console.log(JSON.stringify({device:item.name,phase:'summary-tap-passed'}));
  item.expand=await dragSheet(context,page,-240);expandedFits(item.expand.after,'portrait expanded');
  await page.screenshot({path:path.join(output,'phone-expanded.png')});item.propertyScroll=await scrollDetails(context,page);
  item.expandedCancel=await dragSheet(context,page,90,{cancel:true});expandedFits(item.expandedCancel.after,'expanded pointer cancel');
  item.fold=await dragSheet(context,page,240);summaryFits(item.fold.after,'folded portrait');
  await page.locator('#component-details-drag-handle').tap();await page.waitForTimeout(320);summaryFits(await snapshot(page),'folded then tapped');
  item.summaryCancel=await dragSheet(context,page,-90,{cancel:true});summaryFits(item.summaryCancel.after,'summary pointer cancel');
  console.log(JSON.stringify({device:item.name,phase:'drag-animation-scroll-cancel-passed'}));
  await page.setViewportSize({width:844,height:390});await frame(page);await page.waitForTimeout(350);item.landscape=await snapshot(page);summaryFits(item.landscape,'landscape');
  const available=Math.min(160,item.landscape.handle.y-8);assert(available>=40,'Landscape has enough handle travel');
  item.landscapeExpand=await dragSheet(context,page,-available);expandedFits(item.landscapeExpand.after,'landscape expanded');
  await page.screenshot({path:path.join(output,'phone-landscape-expanded.png')});
  await page.setViewportSize({width:390,height:844});await frame(page);await page.waitForTimeout(350);item.returnedPortrait=await snapshot(page);expandedFits(item.returnedPortrait,'portrait after rotation');
  await dragSheet(context,page,240);await page.emulateMedia({reducedMotion:'reduce'});await frame(page);
  item.reducedMotion=await dragSheet(context,page,-240,{reducedMotion:true});expandedFits(item.reducedMotion.after,'reduced motion');
  await page.screenshot({path:path.join(output,'phone-reduced-motion.png')});
  assert.equal(item.errors.length,0,item.errors.join('\n'));assert.equal(item.consoleErrors.length,0,item.consoleErrors.join('\n'));item.result='PASS';
 }catch(error){await recordFailure(page,item,error);}
 finally{await context.close();console.log(JSON.stringify({device:item.name,result:item.result,failure:item.failure?.message}));}
}
async function preparePage(page,item){
 page.setDefaultTimeout(20000);page.on('pageerror',error=>item.errors.push(error.message));
 page.on('console',message=>{if(message.type()==='error')item.consoleErrors.push(message.text());if(message.type()==='warning')item.consoleWarnings.push(message.text());});
 await page.goto(url.href,{waitUntil:'domcontentloaded'});
 await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout});
 assert.equal(await page.locator('html').getAttribute('data-viewer-ready'),'true',await page.locator('#status').innerText());
 await stableCamera(page);item.bundle=await page.locator('script[type="module"]').getAttribute('src');
 item.graphics=await page.evaluate(()=>({renderer:document.documentElement.dataset.graphicsRenderer,pixelRatio:document.documentElement.dataset.viewerPixelRatio,modelCount:document.documentElement.dataset.federationModelCount}));
 console.log(JSON.stringify({device:item.name,phase:'ready',bundle:item.bundle,graphics:item.graphics}));
}
async function recordFailure(page,item,error){
 item.failure={message:error.message,stack:error.stack};item.failureState=await snapshot(page).catch(()=>null);
 await page.screenshot({path:path.join(output,`${item.name}-failure.png`)}).catch(()=>{});
}
(async()=>{
 await fs.mkdir(path.dirname(output),{recursive:true});await fs.mkdir(output,{recursive:false});
 const source=await fs.readFile(__filename);await fs.writeFile(path.join(output,path.basename(__filename)),source,{flag:'wx'});
 const report={schemaVersion:'viewer-component-interactions-browser-check/1',url:url.href,output,startedAt:new Date().toISOString(),
  scriptSha256:crypto.createHash('sha256').update(source).digest('hex'),result:'FAIL',devices:[],browserClosed:false,
  boundary:'Owned Chrome for Testing Metal only; no user browser attachment. Actual tree clicks and CDP touch events, with read-only geometry/camera observations. Phone is emulation, not physical-device acceptance. Temporary animation RAF only samples DOM; it does not render the model.'};
 let browserServer,browser;
 try{
  browserServer=await chromium.launchServer({headless:true,args:['--use-angle=metal','--no-proxy-server']});report.browserPid=browserServer.process().pid;
  browser=await chromium.connect(browserServer.wsEndpoint());report.browserVersion=browser.version();
  for(const name of ['desktop','phone']){
   const item={name,result:'FAIL',errors:[],consoleErrors:[],consoleWarnings:[]};report.devices.push(item);
   await (name==='desktop'?checkDesktop(browser,item):checkPhone(browser,item));
  }
  report.result=report.devices.length===2&&report.devices.every(item=>item.result==='PASS')?'PASS':'FAIL';
 }catch(error){report.failure={message:error.message,stack:error.stack};}
 finally{
  if(browser)await browser.close().catch(error=>{report.browserCloseError=error.message;});
  if(browserServer){await browserServer.close();report.browserClosed=true;}
  if(report.browserPid){let alive=true;for(let i=0;i<10&&alive;i++){try{process.kill(report.browserPid,0);await new Promise(resolve=>setTimeout(resolve,50));}catch(error){if(error.code==='ESRCH')alive=false;else throw error;}}report.browserProcessAlive=alive;if(alive)report.result='FAIL';}
  report.completedAt=new Date().toISOString();await fs.writeFile(path.join(output,'report.json'),JSON.stringify(report,null,2)+'\n',{flag:'wx'});
  console.log(JSON.stringify({output,result:report.result,browserClosed:report.browserClosed,browserProcessAlive:report.browserProcessAlive}));if(report.result!=='PASS')process.exitCode=1;
 }
})().catch(error=>{console.error(error);process.exitCode=1;});
