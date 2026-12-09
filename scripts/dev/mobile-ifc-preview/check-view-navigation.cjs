#!/usr/bin/env node
// Usage: NODE_PATH=<playwright node_modules> node check-view-navigation.cjs <viewer-url> <new-output-directory> [timeout-ms]
// Own Chrome for Testing only. Mobile checks use touch emulation, not a physical phone.
const fs=require('node:fs/promises'),path=require('node:path'),assert=require('node:assert/strict');
const {chromium}=require('playwright');
const [inputUrl,inputOutput,inputTimeout]=process.argv.slice(2);
if(!inputUrl||!inputOutput)throw Error('Usage: check-view-navigation.cjs <viewer-url> <new-output-directory> [timeout-ms]');
const url=new URL(inputUrl),timeout=Number(inputTimeout??180000);
assert(['http:','https:'].includes(url.protocol)&&!url.username&&!url.password,'An explicit Viewer URL is required');
assert(Number.isSafeInteger(timeout)&&timeout>=10000&&timeout<=900000,'timeout-ms must be 10000..900000');
const output=path.resolve(inputOutput);
const magnitude=value=>Math.hypot(...value),difference=(a,b)=>magnitude(a.map((v,i)=>v-b[i]));
const directionFor=key=>({front:[0,0,1],back:[0,0,-1],right:[1,0,0],left:[-1,0,0],top:[0,1,0],bottom:[0,-1,0]})[key]??[key.startsWith('right')?1:-1,key.includes('-top-')?1:-1,key.endsWith('-front')?1:-1];
const faceKeys=['front','right','back','left','top','bottom'];
const cornerKeys=['right-top-front','left-top-front','left-top-back','right-top-back','right-bottom-back','left-bottom-back','left-bottom-front','right-bottom-front'];
const intersects=(a,b)=>a.x<b.x+b.width-1&&a.x+a.width>b.x+1&&a.y<b.y+b.height-1&&a.y+a.height>b.y+1;
async function snapshot(page){
 return page.evaluate(()=>{const d=document.documentElement.dataset,parse=value=>value?.split(',').map(Number);return{position:parse(d.currentCameraPosition),target:parse(d.currentCameraTarget),distance:Number(d.cameraDistance),orientation:d.viewerOrientation??null,homeViewport:d.homeViewViewport,homePosition:parse(d.homeViewPosition),homeTarget:parse(d.homeViewTarget),cubeQuaternion:document.querySelector('.viewer-view-cube')?.dataset.cameraQuaternion,drawCalls:window.__VIEW_NAVIGATION_PROBE__?.drawCalls,hud:{text:document.querySelector('.viewer-fps')?.textContent,state:document.querySelector('.viewer-fps')?.dataset.state}};});
}
async function frame(page){await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));}
async function cornerHitTargets(page){
 const targets=await page.locator('.viewer-view-cube__corner[aria-hidden="false"]').evaluateAll(nodes=>nodes.map(node=>{const box=node.getBoundingClientRect(),hit=document.elementFromPoint(box.x+box.width/2,box.y+box.height/2);return{key:node.dataset.view,hitKey:hit?.closest('[data-view]')?.dataset.view??null,x:box.x+box.width/2,y:box.y+box.height/2};}));
 assert(targets.length>=4,'At least four visible orientation corners remain reachable');
 assert(targets.every(target=>target.key===target.hitKey),'Every advertised visible corner must be directly clickable; projected rear corners must not overlap/intercept foreground corners: '+JSON.stringify(targets));
 return targets;
}
async function clickKey(page,key,item,{keyboard=false}={}){
 const node=page.locator(`.viewer-view-cube [data-view="${key}"]`);
 await node.waitFor({state:'visible'});
 const before=await snapshot(page);
 if(keyboard){await node.focus();await node.press('Enter');}else if(item.name==='phone')await node.tap();else await node.click();
 await page.waitForFunction(expected=>document.documentElement.dataset.viewerOrientation===expected,key,{timeout:10000});
 await frame(page);
 const after=await snapshot(page),offset=after.position.map((v,i)=>v-after.target[i]),expected=directionFor(key);
 const cosine=offset.reduce((sum,n,i)=>sum+n*expected[i],0)/(magnitude(offset)*magnitude(expected));
 assert(cosine>1-1e-7,`${key}: actual camera direction must match the chosen cube face/corner (${cosine})`);
 assert(difference(after.target,before.target)<1e-5,`${key}: orientation must keep the current observation target`);
 assert(Math.abs(after.distance-before.distance)<Math.max(1e-5,before.distance*1e-7),`${key}: orientation must keep the current zoom distance`);
 assert(after.position.every(Number.isFinite)&&after.target.every(Number.isFinite),`${key}: camera remains finite`);
 const corners=await cornerHitTargets(page);
 item.navigation.push({key,input:keyboard?'keyboard':item.name==='phone'?'touch':'mouse',before,after,cosine,corners});
}
async function usableKeys(page,selector){
 return page.locator(selector).evaluateAll(nodes=>nodes.filter(node=>{const box=node.getBoundingClientRect(),hit=document.elementFromPoint(box.x+box.width/2,box.y+box.height/2);return box.width>=10&&box.height>=10&&node.getAttribute('aria-hidden')==='false'&&hit?.closest('[data-view]')===node;}).map(node=>node.dataset.view));
}
async function revealAndClick(page,key,item,options){
 for(let attempt=0;attempt<4;attempt++){
  if((await usableKeys(page,'.viewer-view-cube [data-view]')).includes(key)){await clickKey(page,key,item,options);return;}
  const visible=await usableKeys(page,'.viewer-view-cube__corner[aria-hidden="false"]');
  const direction=directionFor(key),current=(await snapshot(page)).orientation;
  const candidate=visible.filter(value=>value!==current).sort((a,b)=>{
   const score=value=>directionFor(value).reduce((sum,n,i)=>sum+n*direction[i],0);return score(b)-score(a);
  })[0];
  assert(candidate,`No visible corner can reveal ${key}`);
  await clickKey(page,candidate,item);
 }
 throw Error(`Could not reveal a usable ${key} target`);
}
async function toolbarChecks(page,item,mobile){
 const ids=await page.locator('#viewer-toolbar > button').evaluateAll(nodes=>nodes.map(node=>node.id));
 const expected=['component-tree-toggle','sections-toggle',...(ids.includes('federation-toggle')?['federation-toggle']:[]),'fit','explode-toggle','fullscreen','tools-toggle'];
 assert.deepEqual(ids,expected,'One global toolbar retains tree/sections/optional federation/overview/explosion/fullscreen/settings');
 assert.equal(await page.locator('#reset').count(),0,'The former reset button is removed');
 assert.equal(await page.getByRole('button',{name:'全览',exact:true}).count(),1,'There is only one overview action');
 item.toolbar=[];
 for(const id of ids){const node=page.locator('#'+id),box=await node.boundingBox();assert(box&&box.width>=44&&box.height>=44,`${id}: 44px target`);assert(await node.getAttribute('aria-label'),`${id}: accessible label`);if(mobile)assert.equal(await node.locator('.viewer-toolbar__label').evaluate(el=>getComputedStyle(el).display),'none');item.toolbar.push({id,box});}
 assert.equal(await page.evaluate(()=>Math.max(0,document.documentElement.scrollWidth-innerWidth)),0,'No horizontal page overflow');
 const width=await page.evaluate(()=>innerWidth);assert(item.toolbar.every(({box})=>box.x>=-1&&box.x+box.width<=width+1),'Every toolbar button fits the viewport');
}
async function dragCanvas(page,context,mobile){
 const box=await page.locator('#stage').boundingBox();assert(box&&box.width>100&&box.height>100);
 const from={x:box.x+box.width*.45,y:box.y+box.height*.48},to={x:box.x+box.width*.65,y:box.y+box.height*.58};
 if(mobile){
  const session=await context.newCDPSession(page);
  try{await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{...from,id:1}]});for(let i=1;i<=12;i++){await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x:from.x+(to.x-from.x)*i/12,y:from.y+(to.y-from.y)*i/12,id:1}]});await page.waitForTimeout(25);}await session.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});}finally{await session.detach();}
 }else{await page.mouse.move(from.x,from.y);await page.mouse.down();try{for(let i=1;i<=12;i++){await page.mouse.move(from.x+(to.x-from.x)*i/12,from.y+(to.y-from.y)*i/12);await page.waitForTimeout(25);}}finally{await page.mouse.up();}}
 await page.waitForTimeout(1200);await frame(page);
}
async function checkDevice(browser,options,report){
 const {name,viewport,mobile}=options,item={name,viewport,navigation:[],errors:[],result:'FAIL'};report.devices.push(item);
 const context=await browser.newContext({viewport,deviceScaleFactor:1,hasTouch:mobile,isMobile:mobile}),page=await context.newPage();page.setDefaultTimeout(30000);
 page.on('pageerror',error=>item.errors.push(error.message));
 // Private read-only observation of actual GL draws. No product API or extra render loop.
 await page.addInitScript(()=>{const metrics=window.__VIEW_NAVIGATION_PROBE__={drawCalls:0};for(const name of ['WebGLRenderingContext','WebGL2RenderingContext']){const Type=window[name];if(!Type)continue;for(const method of ['drawArrays','drawElements','drawArraysInstanced','drawElementsInstanced']){const original=Type.prototype[method];if(typeof original==='function')Type.prototype[method]=function(...args){metrics.drawCalls++;return original.apply(this,args);};}}});
 try{
  await page.goto(url.href,{waitUntil:'domcontentloaded'});
  await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout});
  assert.equal(await page.locator('html').getAttribute('data-viewer-ready'),'true',await page.locator('#status').innerText());
  await page.locator('.viewer-view-cube').waitFor({state:'visible'});await frame(page);
  item.initial=await snapshot(page);item.graphics=await page.evaluate(()=>({renderer:document.documentElement.dataset.graphicsRenderer,pixelRatio:document.documentElement.dataset.viewerPixelRatio,budget:document.documentElement.dataset.viewerRenderBudget}));item.initialCorners=await cornerHitTargets(page);item.federationModelCount=Number(await page.locator('html').getAttribute('data-federation-model-count')??1);assert(item.initial.drawCalls>0,'The private GL observation must see actual model draws');
  console.log(JSON.stringify({device:name,phase:'ready',models:item.federationModelCount}));
  await toolbarChecks(page,item,mobile);
  for(const key of faceKeys)await revealAndClick(page,key,item,{keyboard:key==='bottom'&&!mobile});
  console.log(JSON.stringify({device:name,phase:'six-faces-passed'}));
  for(const key of cornerKeys)await revealAndClick(page,key,item);
  console.log(JSON.stringify({device:name,phase:'eight-corners-passed'}));
  const beforeDrag=await snapshot(page);await dragCanvas(page,context,mobile);const afterDrag=await snapshot(page);
  assert.notEqual(afterDrag.cubeQuaternion,beforeDrag.cubeQuaternion,'The orientation cube follows actual mouse/touch orbit');assert(difference(afterDrag.position,beforeDrag.position)>1e-4,'Orbit really moves the model camera');item.orbit={input:mobile?'touch':'mouse',before:beforeDrag,after:afterDrag,corners:await cornerHitTargets(page)};
  await page.screenshot({path:path.join(output,`${name}-orbit.png`)});
  const resized=mobile?{width:844,height:390}:{width:1120,height:760};await page.setViewportSize(resized);await frame(page);await (mobile?page.locator('#fit').tap():page.locator('#fit').click());
  await page.waitForFunction(()=>document.documentElement.dataset.homeViewViewport===`${document.querySelector('.stage-wrap').clientWidth}x${document.querySelector('.stage-wrap').clientHeight}`);
  item.overview=await snapshot(page);assert.notEqual(item.overview.homeViewport,item.initial.homeViewport,'Overview recomputes framing for the current viewport');assert(difference(item.overview.position,item.overview.homePosition)<1e-5&&difference(item.overview.target,item.overview.homeTarget)<1e-5,'Overview restores the standard whole-model view');
  await page.setViewportSize(viewport);await frame(page);await (mobile?page.locator('#fit').tap():page.locator('#fit').click());await frame(page);await toolbarChecks(page,item,mobile);
  await (mobile?page.locator('#sections-toggle').tap():page.locator('#sections-toggle').click());await (mobile?page.locator('#section-x').tap():page.locator('#section-x').click());const range=page.getByLabel('移动X截面',{exact:true});await range.waitFor({state:'visible'});
  const section=page.locator('.viewer-tool-overlay__tool').filter({has:range}),cube=page.locator('.viewer-view-cube');item.section={panel:await section.boundingBox(),cube:await cube.boundingBox()};assert(!intersects(item.section.panel,item.section.cube),'Section controls do not cover the orientation cube');
  await page.screenshot({path:path.join(output,`${name}-section.png`)});
  if(mobile){await page.setViewportSize(resized);await frame(page);item.sectionLandscape={panel:await section.boundingBox(),cube:await cube.boundingBox()};assert(!intersects(item.sectionLandscape.panel,item.sectionLandscape.cube),'Landscape section controls also leave the orientation cube clear');await page.screenshot({path:path.join(output,`${name}-landscape-section.png`)});await page.setViewportSize(viewport);await frame(page);}
  await (mobile?page.getByRole('button',{name:'关闭X截面',exact:true}).tap():page.getByRole('button',{name:'关闭X截面',exact:true}).click());
  await page.waitForFunction(()=>document.querySelector('.viewer-fps')?.dataset.state==='idle',null,{timeout:30000});
  // Source tile drains may arrive after first paint. Require quiet GL draws, then verify another quiet window.
  let stable=false;for(let attempt=0;attempt<12;attempt++){const before=await snapshot(page);await page.waitForTimeout(1500);const after=await snapshot(page);if(before.drawCalls===after.drawCalls&&after.hud.state==='idle'){stable=true;break;}}
  assert(stable,'The Viewer must reach an idle state after interaction');const idleBefore=await snapshot(page);await page.waitForTimeout(1800);const idleAfter=await snapshot(page);assert.equal(idleBefore.drawCalls,idleAfter.drawCalls,'The cube must not keep drawing the stationary model');assert.equal(idleAfter.hud.state,'idle');item.idle={before:idleBefore,after:idleAfter};
  await page.screenshot({path:path.join(output,`${name}-final.png`)});assert.equal(item.errors.length,0,item.errors.join('\n'));item.result='PASS';
 }catch(error){item.failure={message:error.message,stack:error.stack};item.failureState=await snapshot(page).catch(()=>null);await page.screenshot({path:path.join(output,`${name}-failure.png`)}).catch(()=>{});}
 finally{await context.close();console.log(JSON.stringify({device:name,result:item.result,failure:item.failure?.message}));}
}
(async()=>{
 await fs.mkdir(output,{recursive:false});
 const report={schemaVersion:'viewer-navigation-browser-check/1',url:url.href,output,startedAt:new Date().toISOString(),boundary:'Owned Chrome for Testing with Metal; phone is touch emulation, not physical-device acceptance. GL calls are observed only inside this test browser.',devices:[],result:'FAIL',browserClosed:false};let browser;
 try{browser=await chromium.launch({headless:true,args:['--use-angle=metal','--no-proxy-server']});report.browserVersion=browser.version();for(const options of[{name:'desktop',viewport:{width:1280,height:900},mobile:false},{name:'phone',viewport:{width:390,height:844},mobile:true}])await checkDevice(browser,options,report);report.result=report.devices.length===2&&report.devices.every(item=>item.result==='PASS')?'PASS':'FAIL';}
 catch(error){report.failure={message:error.message,stack:error.stack};}
 finally{if(browser){await browser.close();report.browserClosed=true;}report.completedAt=new Date().toISOString();await fs.writeFile(path.join(output,'report.json'),JSON.stringify(report,null,2)+'\n');console.log(JSON.stringify({output,result:report.result,browserClosed:report.browserClosed}));if(report.result!=='PASS')process.exitCode=1;}
})().catch(error=>{console.error(error);process.exitCode=1;});
