#!/usr/bin/env node
// Only new-build startup/integrity. Frozen gesture/Editor QA is not repeated.
const assert=require('node:assert/strict'),fs=require('node:fs/promises'),path=require('node:path'),crypto=require('node:crypto');
const {chromium}=require('playwright');
const sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
function alter(bytes,json){
 const changed=Buffer.from(bytes);
 if(!json)changed[changed.length-1]^=1;
 else{
  let quoted=false,escaped=false,done=false;
  for(let i=0;i<changed.length;i++){
   const c=changed[i];
   if(quoted){if(escaped)escaped=false;else if(c===92)escaped=true;else if(c===34)quoted=false}
   else if(c===34)quoted=true;
   else if([9,10,13,32].includes(c)){changed[i]=c===32?10:32;done=true;break}
  }
  assert(done,'JSON fixture requires insignificant whitespace');
  assert.deepEqual(JSON.parse(changed),JSON.parse(bytes),'JSON semantics must remain identical');
 }
 assert.equal(changed.length,bytes.length);assert.notEqual(sha(changed),sha(bytes));return changed;
}
(async()=>{
 const base=new URL(process.argv[2]||'http://192.168.1.68:15443/');
 assert(['http:','https:'].includes(base.protocol)&&!base.username&&!base.password&&!base.search&&!base.hash);
 const output=path.resolve(process.argv[3]||'/tmp/mobile-viewer-integrity-'+Date.now());await fs.mkdir(output,{recursive:true});
 const html=await(await fetch(base)).text(),bundlePath=html.match(/<script\b[^>]*\bsrc="([^"]+\.js)"/)?.[1];assert(bundlePath);
 const report={scope:'NEW_BUILD_INTEGRITY_SMOKE',baseUrl:base.href,bundlePath,startedAt:new Date().toISOString(),fullGestureOrEditorSuiteRepeated:false,cases:[],success:false};
 let browser;
 try{
  browser=await chromium.launch({channel:'chrome',headless:true,args:['--use-angle=swiftshader','--enable-webgl','--ignore-gpu-blocklist']});
  for(const artifact of [null,'model.frag','component-index.json','relations.json']){
   const item={name:artifact?'same-size-'+artifact+'-tamper':'initial-load',artifact,pageErrors:[]};report.cases.push(item);
   const context=await browser.newContext({viewport:{width:375,height:812},isMobile:true,hasTouch:true,deviceScaleFactor:1}),page=await context.newPage();
   page.on('pageerror',error=>item.pageErrors.push(error.message));
   try{
    if(artifact)await page.route(new URL('/assets/'+artifact,base).href,async route=>{
     const response=await route.fetch();assert(response.ok());const original=await response.body(),changed=alter(original,artifact.endsWith('.json'));
     item.tamper={bytes:original.length,originalSha256:sha(original),alteredSha256:sha(changed),jsonSemanticsPreserved:artifact.endsWith('.json')};
     await route.fulfill({response,body:changed});
    });
    await page.goto(base.href);
    await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:120000});
    item.state=await page.evaluate(()=>({secureContext:window.isSecureContext,bundlePath:document.querySelector('script[type="module"]')?.getAttribute('src'),dataset:{...document.documentElement.dataset},loadingError:document.querySelector('#loading')?.classList.contains('is-error'),progress:document.querySelector('#progress')?.textContent,status:document.querySelector('#status')?.textContent,treeStatus:document.querySelector('#component-tree-status')?.textContent}));
    assert.equal(item.state.bundlePath,bundlePath);assert.equal(item.pageErrors.length,0);
    if(!artifact){assert.equal(item.state.dataset.viewerReady,'true');assert.equal(item.state.loadingError,false);assert(Number(item.state.dataset.componentCount)>0);await page.evaluate(()=>new Promise(done=>requestAnimationFrame(()=>requestAnimationFrame(done))))}
    else{
     assert(item.tamper);
     if(artifact!=='relations.json'){assert.equal(item.state.loadingError,true);assert.notEqual(item.state.dataset.viewerReady,'true')}
     else assert(item.state.loadingError||/校验|失败|错误/.test(item.state.treeStatus||''));
    }
    await page.screenshot({path:path.join(output,item.name+'.png'),fullPage:true});item.success=true;
   }finally{await context.close()}
  }
  report.success=true;
 }catch(error){report.error=error.stack||String(error);process.exitCode=1}
 finally{await browser?.close();report.completedAt=new Date().toISOString();await fs.writeFile(path.join(output,'integrity-smoke.json'),JSON.stringify(report,null,2)+'\n');console.log(JSON.stringify({output,bundlePath,success:report.success,cases:report.cases.map(c=>({name:c.name,success:c.success,status:c.state?.status,progress:c.state?.progress}))}))}
})().catch(error=>{console.error(error);process.exitCode=1});
