#!/usr/bin/env node
// Own CFT/Metal, read-only real-model QA. Source transforms are observed, not replaced.
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const {chromium}=require('playwright'),{buildHost}=require('./check-federation-actual.cjs');
const [configPath,upstream,output]=process.argv.slice(2),sha=b=>crypto.createHash('sha256').update(b).digest('hex');
(async()=>{
 const config=JSON.parse(await fs.readFile(configPath)),catalogResponse=await fetch(upstream+'/assets/federation.json');assert.equal(catalogResponse.status,200);
 const catalogBytes=Buffer.from(await catalogResponse.arrayBuffer()),catalog=JSON.parse(catalogBytes),models=new Map(),allowed=new Map();
 await fs.mkdir(output,{recursive:false});const input=path.join(output,'host'),dist=path.join(output,'build');await fs.mkdir(input);
 const report={result:'FAIL',boundary:'Actual source bytes and default shared Viewer LOD in own CFT Metal. Touch emulation, not physical phone; no surveying control-point or independent tessellation claim.',devices:[],requests:[],errors:[]};
 for(const member of config.members){
  const descriptor=catalog.members.find(m=>m.key===member.key);assert(descriptor?.sourceFrame);
  const dir=member.artifactsDirectory,bytes=await fs.readFile(path.join(dir,'manifest.json')),manifest=JSON.parse(bytes);assert.equal(sha(bytes),descriptor.manifestSha256);
  const index=JSON.parse(await fs.readFile(path.join(dir,'component-index.json'))),metadata=JSON.parse(await fs.readFile(path.join(dir,'model-metadata.json')));
  const selected=index.components.find(c=>c.ifcClass===(member.key==='A'?'IfcWall':member.key==='S'?'IfcSlab':'IfcPipeSegment'))??index.components[0];
  models.set(member.key,{member,descriptor,metadata,index,selected});
  const prefix='/models/'+member.key+'/assets/';allowed.set(prefix+'manifest.json',{file:path.join(dir,'manifest.json'),sizeBytes:bytes.length,checksum:sha(bytes)});
  for(const row of [...manifest.artifacts,...manifest.localPreview.properties.shards])allowed.set(prefix+row.path,{file:path.join(dir,row.path),...row});
 }
 let browser,server;
 try{
  await buildHost(input,dist,{models});
  server=http.createServer(async(req,res)=>{try{
   assert.equal(req.method,'GET');const name=new URL(req.url,'http://localhost').pathname;let bytes;
   if(name==='/assets/federation.json')bytes=catalogBytes;
   else if(allowed.has(name)){const d=allowed.get(name);bytes=await fs.readFile(d.file);assert.equal(bytes.length,d.sizeBytes);assert.equal(sha(bytes),d.checksum);report.requests.push({path:name,bytes:bytes.length,sha256:sha(bytes)});}
   else{const file=path.resolve(dist,'.'+(name==='/'?'/index.html':name));assert(file.startsWith(dist+path.sep));bytes=await fs.readFile(file);}
   res.setHeader('Content-Length',bytes.length);res.setHeader('Content-Type',name.endsWith('.html')||name==='/'?'text/html':name.endsWith('.json')?'application/json':name.endsWith('.css')?'text/css':'text/javascript');res.end(bytes);
  }catch(e){report.errors.push(e.message);res.statusCode=404;res.end();}});await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const url='http://127.0.0.1:'+server.address().port+'/';browser=await chromium.launch({headless:true,args:['--use-angle=metal']});
  for(const touch of [false,true]){
   const name=touch?'phone':'desktop',folder=path.join(output,name);await fs.mkdir(folder);
   const context=await browser.newContext({viewport:touch?{width:390,height:844}:{width:1440,height:1000},isMobile:touch,hasTouch:touch}),page=await context.newPage();page.setDefaultTimeout(45000);
   const result={name,result:'FAIL',pageErrors:[],propertyChecks:[],visibilityChecks:[]};report.devices.push(result);page.on('pageerror',e=>result.pageErrors.push(e.message));
   try{
    await page.goto(url);await page.waitForFunction(()=>window.viewerQA?.state().ready||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:240000});
    const state=await page.evaluate(()=>window.viewerQA.state());assert(state.ready,await page.locator('#progress').innerText());assert.equal(state.models.length,models.size);assert.equal(state.models.reduce((n,m)=>n+m.geometryCount,0),[...models.values()].reduce((n,m)=>n+m.metadata.geometricComponentCount,0));
    const observed=await page.evaluate(()=>window.actualProbe.snapshot());result.nativeScene=observed;assert.match(observed.gpuRenderer,/Metal/);assert.equal(observed.registeredCount,models.size);assert.equal(observed.managerCount,1);
    for(const source of observed.models){
     const alignment=state.federationAlignment.members.find(m=>m.key===source.key),delta=alignment.buildingFrameTranslation,base=state.federationAlignment.baseCoordinates;
     const expected=base.map((v,i)=>v-source.coordinates[i]+delta[i]);assert(source.objectPosition.every((v,i)=>Math.abs(v-expected[i])<1e-7));assert.deepEqual(source.objectScale,[1,1,1]);assert(source.inScene&&source.visible);
     const metadata=models.get(source.key).metadata.bounds;for(let i=0;i<3;i++){assert(metadata.minimum[i]+expected[i]>=source.box.min[i]-1e-4);assert(metadata.maximum[i]+expected[i]<=source.box.max[i]+1e-4);}
    }
    result.alignment=state.federationAlignment;await page.waitForTimeout(600);await page.screenshot({path:path.join(folder,'all-models.png')});
    for(const [key,model]of models){
     if(await page.locator('#component-tree-panel').isHidden())await page.locator('#component-tree-toggle').click();
     await page.locator('#component-tree-search').fill(model.selected.sourceStableId);await page.waitForFunction(()=>document.querySelectorAll('#component-tree-list>li[data-stable-id]').length===1);
     await page.locator('#component-tree-list>li[data-stable-id] .component-tree-row__copy').click();await page.waitForFunction(key=>window.viewerQA.state().selection?.modelKey===key,key);
     assert(await page.locator('#component-tree-panel').isVisible(),'Selection preserves the open source tree');
     await page.waitForFunction(()=>document.querySelector('#component-details-panel').getAttribute('aria-busy')==='false'&&document.querySelector('#component-details-status').textContent==='');
     assert((await page.locator('#component-details-content').textContent()).includes(model.selected.sourceStableId));result.propertyChecks.push({key,guid:model.selected.sourceStableId,rows:await page.locator('#component-details-content dt').count()});
     if(touch)await page.locator('#component-tree-close').click();
    }
    if(touch){
     const handle=page.locator('#component-details-drag-handle'),rect=await handle.boundingBox();assert(rect);const session=await context.newCDPSession(page),x=rect.x+rect.width/2,y=rect.y+rect.height/2;
     await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y,id:1}]});for(let i=1;i<=10;i++)await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:y-230*i/10,id:1}]});await session.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await session.detach();
     await page.waitForFunction(()=>document.querySelector('#component-details-drag-handle').getAttribute('aria-expanded')==='true');const panel=await page.locator('#component-details-panel').boundingBox(),work=await page.locator('#viewer-workspace').boundingBox();assert(panel.height<=work.height*.705+2);result.mobileDetails70Percent=true;await page.screenshot({path:path.join(folder,'details-expanded.png')});
     await page.locator('#component-details-close').click();
    }else if(await page.locator('#component-tree-panel').isVisible())await page.locator('#component-tree-close').click();
    await page.locator('#federation-toggle').click();
    for(const [key,model]of models){const toggle=page.getByRole('checkbox',{name:'显示'+model.member.name,exact:true});await toggle.click();await page.waitForFunction(key=>window.viewerQA.state().models.find(m=>m.key===key).visible===false,key);await page.waitForFunction(()=>[...document.querySelectorAll('#federation-panel input')].every(n=>!n.disabled));const hidden=await page.evaluate(()=>window.actualProbe.snapshot());assert(!hidden.models.find(m=>m.key===key).visible);for(const m of hidden.models)assert.deepEqual(m.objectPosition,observed.models.find(v=>v.key===m.key).objectPosition);await toggle.click();await page.waitForFunction(key=>window.viewerQA.state().models.find(m=>m.key===key).visible,key);await page.waitForFunction(()=>[...document.querySelectorAll('#federation-panel input')].every(n=>!n.disabled));result.visibilityChecks.push(key);}
    assert.equal(result.pageErrors.length,0);await page.screenshot({path:path.join(folder,'professional-models.png')});await page.evaluate(()=>window.viewerQA.dispose());await page.waitForFunction(()=>window.actualProbe.resources().registeredCount===0&&!document.querySelector('#stage'));result.result='PASS';
   }catch(e){result.failure=e.stack;await page.screenshot({path:path.join(folder,'failure.png')}).catch(()=>{});}
   finally{await context.close();console.log(JSON.stringify({device:name,result:result.result,failure:result.failure?.split('\n')[0]}));}
   if(result.result!=='PASS')break;
  }
  report.result=report.devices.length===2&&report.devices.every(d=>d.result==='PASS')&&report.errors.length===0?'PASS':'FAIL';
 }catch(e){report.failure=e.stack;}finally{await browser?.close();if(server?.listening)await new Promise(resolve=>{server.close(resolve);server.closeAllConnections();});await fs.writeFile(path.join(output,'report.json'),JSON.stringify(report,null,2)+'\n');}
 console.log(JSON.stringify({result:report.result,output}));if(report.result!=='PASS')process.exitCode=1;
})().catch(e=>{console.error(e.stack);process.exitCode=1;});
