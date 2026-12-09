#!/usr/bin/env node
// Targeted standalone sample tree QA, not full Viewer/release acceptance.
// Examples (Playwright must already resolve through NODE_PATH):
//   PREVIEW_URL=http://127.0.0.1:15443/ node check-category-tree.cjs --scope desktop
//   PREVIEW_QA_DIR=/tmp/viewer-qa node check-category-tree.cjs --scope phone-layout
// Every run creates a fresh evidence subdirectory. Existing reports are never rewritten.
// Historical runs retained two tools-state helper failures. Their evidence remains
// unchanged; this entry fixes the already-open-tools helper rather than relabeling
// those reports or declaring a newer/final bundle fully accepted.
const {chromium}=require('playwright');
const fs=require('node:fs/promises'),path=require('node:path'),os=require('node:os'),assert=require('node:assert/strict');
let activePage=null;
const byId=(page,id)=>page.locator('#component-tree-list > li[data-node-id='+JSON.stringify(id)+']');
async function openTree(page){
 if(await page.locator('#component-tree-panel').isHidden()){
  await page.locator('#component-tree-toggle').click();
 }
 await page.locator('#component-tree-search').waitFor({state:'visible'});
 // Desktop may legitimately keep the tools beside its docked directory.
 if(page.viewportSize().width>=900&&await page.locator('#close-tools').isVisible())await page.locator('#close-tools').click();
 assert(await page.locator('#extra-tools').isHidden());
}
async function waitModel(page){
 await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:120000});
 assert.equal(await page.locator('html').getAttribute('data-viewer-ready'),'true');
}
async function roots(page){return page.locator('#component-tree-list > li[data-group-kind="category"]').evaluateAll(rows=>rows.map(row=>({id:row.dataset.nodeId,name:row.querySelector('.component-tree-row__copy').textContent,count:Number(row.dataset.componentCount)})))}
async function visibleFlags(page,ids){return page.evaluate(ids=>window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials(ids),ids)}
async function desktopScope({browser,report,metadata,types,out,base}){
 const name='desktop',viewport={width:1440,height:960},touch=false;
  const ctx=await browser.newContext({viewport,isMobile:touch,hasTouch:touch,deviceScaleFactor:1}),page=await ctx.newPage();activePage=page;page.setDefaultTimeout(15000);
  const item={name,checks:[],pageErrors:[]};report.cases.push(item);page.on('pageerror',e=>item.pageErrors.push(e.message));
  await page.goto(base);await waitModel(page);await openTree(page);
  item.bundle=await page.locator('script[type=module]').getAttribute('src');
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
  item.defaultRoots=await roots(page);assert(item.defaultRoots.length>3);assert(item.defaultRoots.every(r=>r.count>0));
  assert.equal(item.defaultRoots.reduce((n,r)=>n+r.count,0),Number(await page.locator('html').getAttribute('data-semantic-component-count')));
  assert.equal(await page.locator('#component-tree-list > li[data-stable-id]').count(),0);assert.equal(await page.locator('#component-tree-pagination button').count(),0);item.checks.push('default-real-categories-and-counts');
  await page.screenshot({path:path.join(out,name+'-categories.png'),fullPage:true});
  await byId(page,item.defaultRoots[0].id).locator('.component-tree-row__copy').click();
  const typeRow=page.locator('#component-tree-list > li[data-group-kind="type"]').first(),typeNodeId=await typeRow.getAttribute('data-node-id');
  const guid=decodeURIComponent(typeNodeId.split(':type:')[1]).replace(/^global:/,''),sourceType=types.get(guid);assert(sourceType);
  assert((await typeRow.textContent()).includes(sourceType.familyName));assert((await typeRow.textContent()).includes(sourceType.typeName));
  await typeRow.locator('.component-tree-row__copy').click();
  const leaf=page.locator('#component-tree-list > li[data-stable-id]').first(),stable=await leaf.getAttribute('data-stable-id'),fact=metadata.instances.find(r=>r.sourceStableId===stable);assert.equal(fact.typeGlobalId,guid);
  await page.screenshot({path:path.join(out,name+'-type-members.png'),fullPage:true});
  await leaf.locator('.component-tree-row__copy').click();await page.waitForFunction(id=>document.querySelector('#component-details-content').textContent.includes(id),stable);
  assert.equal((await visibleFlags(page,[fact.localId])).selection.stableId,stable);item.checks.push('source-family-type-identity-and-leaf-3d-selection');
  await openTree(page);await page.locator('#component-tree-search').fill(stable);
  await page.waitForFunction(id=>[...document.querySelectorAll('#component-tree-list>li[data-stable-id]')].some(r=>r.dataset.stableId===id),stable);
  assert.deepEqual(await page.locator('#component-tree-list>li').evaluateAll(rows=>rows.map(r=>r.getAttribute('aria-level'))),['1','2','3']);item.checks.push('search-preserves-and-expands-category-type-path');
  await page.screenshot({path:path.join(out,name+'-search-path.png'),fullPage:true});
  await page.locator('#component-tree-search').fill('');await page.locator('#component-tree-collapse').click();
  const floor=await page.locator('#component-floor-filter option').evaluateAll(options=>options.map(o=>({id:o.value,name:o.textContent})).find(o=>o.id&&o.id!=='unassigned'));assert(floor);
  await page.locator('#component-floor-filter').selectOption(floor.id);const floorRoots=await roots(page),floorCount=Number(floor.name.match(/（(\d+)）$/)[1]);assert.equal(floorRoots.reduce((n,r)=>n+r.count,0),floorCount);
  await page.locator('#component-browse-mode').selectOption('spatial');assert(await page.locator('#component-tree-list>li[data-group-kind="spatial"]').count());
  await page.locator('#component-browse-mode').selectOption('category');await page.locator('#component-floor-filter').selectOption('');
  const system=metadata.systems.find(s=>s.instanceCount>=2&&s.instanceCount<=8);assert(system);await page.locator('#component-system-filter').selectOption(String(system.systemId));
  assert.equal((await roots(page)).reduce((n,r)=>n+r.count,0),system.instanceCount);item.checks.push('real-floor-and-system-filter-with-spatial-mode');
  const category=(await roots(page))[0];await byId(page,category.id).locator('.component-tree-row__copy').click();
  const scopedType=page.locator('#component-tree-list>li[data-group-kind="type"]').first(),scopedId=await scopedType.getAttribute('data-node-id'),scopedGuid=decodeURIComponent(scopedId.split(':type:')[1]).replace(/^global:/,'');
  const members=metadata.instances.filter(r=>r.typeGlobalId===scopedGuid&&r.systemIds.includes(system.systemId)).map(r=>r.localId);assert(members.length>0&&members.length<8);
  const outside=metadata.instances.find(r=>r.typeGlobalId===scopedGuid&&!members.includes(r.localId))?.localId??metadata.unresolved[0].localId;
  assert.equal(Number(await scopedType.getAttribute('data-geometry-count')),members.length);
  await scopedType.locator('.component-tree-row__copy').click();await page.locator('#component-tree-list>li[data-stable-id]').first().locator('.component-tree-row__copy').click();
  await page.waitForFunction(()=>!document.querySelector('#component-details-panel').hidden);await openTree(page);
  await byId(page,scopedId).locator('button').filter({hasText:'隐藏'}).click();
  await page.waitForFunction(id=>[...document.querySelectorAll('#component-tree-list>li')].find(r=>r.dataset.nodeId===id)?.dataset.visibility==='hidden',scopedId);
  assert.equal(await page.locator('#component-tree-panel').isHidden(),false,'group management must retain the mobile directory');
  let state=await visibleFlags(page,[...members,outside]);assert(state.items.filter(i=>members.includes(i.localId)).every(i=>i.visible===false));assert.equal(state.items.find(i=>i.localId===outside).visible,true);
  if(name==='desktop'){
   item.animationEvidence=[];if(await page.locator('#explode-panel').isHidden())await page.locator('#explode-toggle').click();
   for(const percent of [50,0]){
    await page.locator('#explode').evaluate((element,percent)=>{element.value=String(percent);element.dispatchEvent(new Event('input',{bubbles:true}));element.dispatchEvent(new Event('change',{bubbles:true}))},percent);
    await page.waitForFunction(percent=>document.documentElement.dataset.explosionPercent===String(percent)&&document.documentElement.dataset.explosionState==='idle',percent,{timeout:90000});
    const check=await visibleFlags(page,[...members,outside]);assert(check.items.filter(i=>members.includes(i.localId)).every(i=>i.visible===false));assert.equal(check.items.find(i=>i.localId===outside).visible,true);
    item.animationEvidence.push(await page.evaluate(()=>Object.fromEntries(['graphicsRenderer','explosionPercent','explosionState','explosionAnimationState','explosionAnimationFrames','explosionAnimationDurationMs','explosionAnimationTimelineMs','explosionAnimationRestored','explosionAnimationPresentation'].map(key=>[key,document.documentElement.dataset[key]??null]))));
   }
   await page.locator('#explode-toggle').click();await openTree(page);item.checks.push('group-hidden-mask-survives-native-50-and-zero');
  }
  await byId(page,scopedId).locator('button').filter({hasText:'显示'}).click();await page.waitForFunction(id=>[...document.querySelectorAll('#component-tree-list>li')].find(r=>r.dataset.nodeId===id)?.dataset.visibility==='visible',scopedId);
  state=await visibleFlags(page,[...members,outside]);assert(state.items.every(i=>i.visible===true));
  await byId(page,scopedId).locator('button[aria-haspopup="menu"]').click();await byId(page,scopedId).getByRole('menuitem',{name:'仅显示此组'}).click();
  await page.waitForFunction(()=>document.querySelector('#status').textContent.startsWith('仅显示'));
  state=await visibleFlags(page,[...members,outside]);assert(state.items.filter(i=>members.includes(i.localId)).every(i=>i.visible===true));assert.equal(state.items.find(i=>i.localId===outside).visible,false);
  item.groupAction={systemId:system.systemId,typeGlobalId:scopedGuid,members,outside,selection:state.selection};item.checks.push('scoped-group-hide-show-isolate-public-visibility');
  await page.screenshot({path:path.join(out,name+'-group-isolated.png'),fullPage:true});
  await page.locator('#tools-toggle').click();await page.locator('#restore').click();await page.waitForFunction(()=>document.querySelector('#status').textContent==='已恢复全部构件',null,{timeout:30000});
  state=await visibleFlags(page,[...members,outside]);assert(state.items.every(i=>i.visible===true));item.checks.push('restore-complete-model');
  await openTree(page);const sizes=await page.locator('#component-tree-panel button').evaluateAll(buttons=>buttons.filter(b=>b.getClientRects().length).map(b=>({text:b.textContent,width:b.getBoundingClientRect().width,height:b.getBoundingClientRect().height})));assert(sizes.every(s=>s.width>=43.5&&s.height>=43.5));
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);assert.deepEqual(item.pageErrors,[]);item.checks.push('44px-controls-no-horizontal-overflow-no-page-errors');item.success=true;
  await ctx.close();activePage=null;
}
async function phoneLayoutScope({browser,report,metadata,out,base}){
 const item={name:'phone-layout',layouts:[],checks:[]};report.cases.push(item);
 const ctx=await browser.newContext({viewport:{width:375,height:812},isMobile:true,hasTouch:true,deviceScaleFactor:1}),p=await ctx.newPage();activePage=p;p.setDefaultTimeout(10000);const errors=[];p.on('pageerror',e=>errors.push(e.message));await p.goto(base);await p.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true',null,{timeout:120000});item.bundle=await p.locator('script[type=module]').getAttribute('src');
 for(const size of [{width:375,height:812},{width:390,height:844},{width:812,height:375}]){await p.setViewportSize(size);if(await p.locator('#component-tree-panel').isHidden())await p.locator('#component-tree-toggle').click();
 assert(await p.locator('#extra-tools').isHidden());await p.locator('#component-tree-search').scrollIntoViewIfNeeded();await p.locator('#component-tree-search').fill(metadata.instances[0].sourceStableId);await p.waitForFunction(()=>document.querySelectorAll('#component-tree-list>li[data-stable-id]').length===1);
 assert.deepEqual(await p.locator('#component-tree-list>li').evaluateAll(rs=>rs.map(e=>e.getAttribute('aria-level'))),['1','2','3']);
 const leaf=p.locator('#component-tree-list>li[data-stable-id]');await leaf.scrollIntoViewIfNeeded();const shot=`${size.width}x${size.height}-path.png`;await p.screenshot({path:path.join(out,shot),fullPage:true});
 const state=await p.evaluate(()=>({overflow:document.documentElement.scrollWidth-innerWidth,treeBox:(()=>{const r=document.querySelector('#component-tree-panel').getBoundingClientRect();return{x:r.x,width:r.width,height:r.height}})(),targets:[...document.querySelectorAll('#component-tree-panel button')].filter(e=>e.getClientRects().length).map(e=>({text:e.textContent,width:e.getBoundingClientRect().width,height:e.getBoundingClientRect().height}))}));assert.equal(state.overflow,0);assert(state.targets.every(t=>t.width>=43.5&&t.height>=43.5));
 await p.locator('#sections-toggle').click();assert(await p.locator('#component-tree-panel').isHidden());assert(await p.locator('#section-menu').isVisible());assert(await p.locator('#extra-tools').isHidden());assert(await p.locator('#explode-panel').isHidden());
 await p.locator('#explode-toggle').click();assert(await p.locator('#section-menu').isHidden());assert(await p.locator('#explode-panel').isVisible());assert(await p.locator('#extra-tools').isHidden());
 await p.locator('#tools-toggle').click();assert(await p.locator('#component-tree-panel').isHidden());assert(await p.locator('#section-menu').isHidden());assert(await p.locator('#explode-panel').isHidden());assert(await p.locator('#extra-tools').isVisible());
 await p.locator('#component-tree-toggle').click();assert(await p.locator('#component-tree-panel').isVisible());assert(await p.locator('#extra-tools').isHidden());assert(await p.locator('#section-menu').isHidden());assert(await p.locator('#explode-panel').isHidden());
 await p.locator('#component-tree-search').scrollIntoViewIfNeeded();await p.locator('#component-tree-search').fill('');await p.locator('#component-tree-collapse').click();
 item.layouts.push({size,shot,state,searchPath:true,toolsMutualExclusion:true,topLevelPanelsMutuallyExclusive:true,success:true});}
 assert.deepEqual(errors,[]);item.success=true;await ctx.close();activePage=null;
}

function requestedScope(){
 const args=process.argv.slice(2);let scope=process.env.PREVIEW_QA_SCOPE||'desktop';
 for(let index=0;index<args.length;index++){
  if(args[index]==='--scope'){assert(args[index+1],'--scope requires desktop or phone-layout');scope=args[++index];}
  else if(args[index].startsWith('--scope='))scope=args[index].slice(8);
  else throw new Error('Only --scope desktop|phone-layout is supported');
 }
 assert(['desktop','phone-layout'].includes(scope),'scope must be desktop or phone-layout');return scope;
}
(async()=>{
 const scope=requestedScope(),url=new URL(process.env.PREVIEW_URL||'http://127.0.0.1:15443/');
 assert(['http:','https:'].includes(url.protocol)&&!url.username&&!url.password&&!url.search&&!url.hash,'PREVIEW_URL must be a plain preview URL');
 const base=url.href,root=path.resolve(process.env.PREVIEW_QA_DIR||path.join(os.tmpdir(),'mobile-ifc-preview-qa'));
 await fs.mkdir(root,{recursive:true});
 const out=await fs.mkdtemp(path.join(root,'category-tree-'+scope+'-'+new Date().toISOString().replace(/[-:.]/g,'')+'-'));
 const report={scope,previewUrl:base,startedAt:new Date().toISOString(),cases:[],success:false,
  acceptanceBoundary:'Targeted checks only, applies to the bundle recorded by this run. No full release or physical-device/fluidity acceptance.',
  historicalNote:'Original tools-helper failure receipts remain unchanged; this script corrects their helper state assumption.'};
 let browser;
 try{
  const response=await fetch(new URL('/assets/engineering-classification-v2.json',base));assert(response.ok,'Requires the fixed v2 sample metadata route');
  const metadata=await response.json();assert(metadata.schemaVersion==='bim-lw-engineering-classification-evidence/2'&&metadata.instances?.length,'Requires real enriched sample metadata');
  const types=new Map(metadata.types.map(type=>[type.typeGlobalId,type]));
  // Use the browser/GPU selected by the environment. Never force SwiftShader,
  // ignore GPU blocklists, or claim smooth animation from frame counts.
  browser=await chromium.launch({channel:process.env.PREVIEW_QA_BROWSER_CHANNEL||'chrome',headless:process.env.PREVIEW_QA_HEADLESS!=='false'});
  if(scope==='desktop')await desktopScope({browser,report,metadata,types,out,base});
  else await phoneLayoutScope({browser,report,metadata,out,base});
  report.success=report.cases.length===1&&report.cases.every(item=>item.success);
 }catch(error){
  report.error=error.stack||String(error);process.exitCode=1;
  if(activePage)try{await activePage.screenshot({path:path.join(out,'failure.png'),fullPage:true});report.failure=await activePage.evaluate(()=>({status:document.querySelector('#status')?.textContent,tree:document.querySelector('#component-tree-panel')?.textContent,bundle:document.querySelector('script[type=module]')?.src}));}catch{}
 }finally{
  await browser?.close();report.completedAt=new Date().toISOString();
  await fs.writeFile(path.join(out,'report.json'),JSON.stringify(report,null,2)+'\n',{flag:'wx'});
  console.log(JSON.stringify({out,scope,success:report.success,cases:report.cases.map(item=>({name:item.name,bundle:item.bundle,checks:item.checks,layouts:item.layouts?.map(entry=>({size:entry.size,success:entry.success})),success:item.success})),error:report.error}));
 }
})().catch(error=>{console.error(error);process.exitCode=1});
