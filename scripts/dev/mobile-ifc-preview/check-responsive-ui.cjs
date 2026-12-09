#!/usr/bin/env node
// Real sample UI checks in an owned browser. Touch emulation, not physical-device acceptance.
const {chromium}=require('playwright');
const fs=require('node:fs/promises'),os=require('node:os'),path=require('node:path'),assert=require('node:assert/strict'),crypto=require('node:crypto');
const base=process.env.PREVIEW_URL||'http://127.0.0.1:15454/';
const frame=p=>p.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))));
(async()=>{
 const out=await fs.realpath(await fs.mkdtemp(path.join(process.env.PREVIEW_QA_DIR||os.tmpdir(),'viewer-responsive-ui-')));
 const report={base,out,scope:'REAL_B1_SHARED_RESPONSIVE_UI',boundary:'Owned Chrome for Testing and touch emulation; physical phone acceptance remains with user',cases:[],result:'FAIL'};
 const browser=await chromium.launch({headless:true,args:['--use-angle=metal']});
 try{
  for(const options of [{name:'desktop',viewport:{width:1440,height:900}}, {name:'phone',viewport:{width:390,height:844},hasTouch:true,isMobile:true}, {name:'small-phone',viewport:{width:375,height:667},hasTouch:true,isMobile:true}, {name:'tablet',viewport:{width:820,height:1180},hasTouch:true,isMobile:true}]){
   const ctx=await browser.newContext({...options,deviceScaleFactor:1});const page=await ctx.newPage();page.setDefaultTimeout(20000);
   const item={name:options.name,checks:[],errors:[]};report.cases.push(item);page.on('pageerror',e=>item.errors.push(e.message));
   try{
    await page.goto(base,{waitUntil:'domcontentloaded'});
    await page.waitForFunction(()=>document.documentElement.dataset.viewerReady==='true'||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:180000});
    assert.equal(await page.locator('html').getAttribute('data-viewer-ready'),'true',await page.locator('#status').innerText());
    item.module=await page.locator('script[type=module]').getAttribute('src');
    item.moduleSha256=crypto.createHash('sha256').update(Buffer.from(await (await fetch(new URL(item.module,base))).arrayBuffer())).digest('hex');
    const ids=['component-tree-toggle','sections-toggle','reset','fit','explode-toggle','fullscreen','tools-toggle'];
    assert.deepEqual(await page.locator('.toolbar button').evaluateAll(nodes=>nodes.map(n=>n.id)),ids);
    for(const id of ids){const button=page.locator('#'+id),box=await button.boundingBox();assert(box&&box.width>=44&&box.height>=44,id+' hit target');assert(await button.getAttribute('aria-label'),id+' accessible name');}
    assert.equal(await page.locator('#hide,#isolate,#dimensions,#ghost-isolate').count(),0,'no duplicated component command in global UI');
    assert.equal(await page.evaluate(()=>Math.max(0,document.documentElement.scrollWidth-innerWidth)),0);
    item.checks.push('ordered icon toolbar; 44px accessible targets; no duplicate component actions; no horizontal overflow');
    const beforeTree=await page.locator('.stage-wrap').boundingBox();
    if(await page.locator('#component-tree-panel').isHidden())await page.locator('#component-tree-toggle').click();
    if(options.hasTouch){const afterTree=await page.locator('.stage-wrap').boundingBox();assert(Math.abs(beforeTree.width-afterTree.width)<1,'phone directory overlays without squeezing the canvas');assert.equal(await page.locator('#component-tree-panel').evaluate(el=>getComputedStyle(el).position),'absolute');}
    assert.equal(await page.locator('#component-tree-toggle').getAttribute('aria-expanded'),'true');
    assert(await page.locator('.component-tree-swatch').count());
    await page.locator('#component-tree-search').fill('0afGEJ6Mv9seRVSKLgAzPb');
    const leaf=page.locator('#component-tree-list > li[data-stable-id]').first(); await leaf.waitFor();
    await leaf.locator('.component-tree-row__copy').click();
    await page.waitForFunction(()=>!document.querySelector('#component-details-panel').hidden&&document.querySelector('#component-mobile-actions .viewer-tool-overlay__selection')?.hidden===false||!document.querySelector('#component-details-panel').hidden&&innerWidth>900);
    await frame(page);
    if(options.hasTouch){
     const pane=page.locator('#component-details-panel'),handle=page.locator('#component-details-drag-handle');
     assert.equal(await pane.getAttribute('data-sheet-state'),'summary');
     assert.equal(await page.locator('.stage-wrap .viewer-tool-overlay__selection').count(),0,'mobile component menu must be in bottom summary');
     assert.equal(await page.locator('#component-mobile-actions button').count(),3);
     assert.equal(await handle.getAttribute('aria-expanded'),'false');
     item.summary=await pane.boundingBox(); const scene=await page.locator('#viewer-workspace').boundingBox();
     assert(Math.abs(item.summary.y+item.summary.height-scene.y-scene.height)<=2,'summary docks to bottom');
     assert(item.summary.height<scene.height*.48,'summary should retain model space');
     const touch=await ctx.newCDPSession(page),h=await handle.boundingBox(),x=h.x+h.width/2,y=h.y+h.height/2;
     const drag=async(from,to)=>{await touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y:from,id:1}]});for(let i=1;i<=8;i++)await touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:from+(to-from)*i/8,id:1}]});await touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await frame(page);};
     await drag(y,y-140);assert.equal(await handle.getAttribute('aria-expanded'),'true');
     item.expanded=await pane.boundingBox();assert(item.expanded.height<=scene.height*.705+2&&item.expanded.height>=scene.height*.55,'details occupy about 70%, never all');
     await page.screenshot({path:path.join(out,options.name+'-details.png')});
     const h2=await handle.boundingBox();await drag(h2.y+h2.height/2,h2.y+h2.height/2+140);assert.equal(await handle.getAttribute('aria-expanded'),'false');
     await touch.detach();item.checks.push('actual touch up/down on capsule expands 70% details and collapses summary; one component action menu');
    }
    await page.screenshot({path:path.join(out,options.name+'-summary.png')});
    await page.locator('#sections-toggle').click();assert(await page.locator('#section-menu').isVisible());
    if(options.hasTouch)assert(await page.locator('#component-details-panel').isHidden());
    await page.locator('#section-x').click();const range=page.getByLabel('移动X截面',{exact:true});await range.waitFor({state:'visible'});await range.focus();
    const card=page.locator('.viewer-tool-overlay__tool').filter({has:range}),before=await card.boundingBox();
    await range.press('ArrowRight');await frame(page);const after=await card.boundingBox();
    for(const k of ['x','y','width','height'])assert(Math.abs(before[k]-after[k])<1,'slider panel stays fixed');
    if(options.hasTouch){const stage=await page.locator('.stage-wrap').boundingBox();assert(after.y+after.height<=stage.y+stage.height+1);assert(after.y>stage.y+stage.height*.4,'section controls dock near bottom');}
    await page.locator('#sections-toggle').click();await page.locator('#section-y').click();
    if(options.hasTouch){assert.equal(await page.locator('.viewer-tool-overlay__dock .viewer-tool-overlay__tool:visible').count(),1);await page.getByRole('button',{name:'调整X截面',exact:true}).click();}
    await page.getByRole('button',{name:'关闭X截面',exact:true}).click();
    await page.getByRole('button',{name:'关闭Y截面',exact:true}).click();item.checks.push('bottom section sliders fixed during edit; multiple sections switch instead of stacking; independent X close');
    if(!options.hasTouch){
      await page.locator('#component-focus').click();
      await page.waitForFunction(()=>document.documentElement.dataset.focusedComponent==='0afGEJ6Mv9seRVSKLgAzPb');
    }
    await page.locator('#tools-toggle').click();assert(await page.locator('#extra-tools').isVisible());
    await page.locator('#colors-toggle').click();assert(await page.locator('#extra-tools').isHidden());await page.locator('#color-panel').waitFor({state:'visible'});
    if(!options.hasTouch){
      await leaf.evaluate(el=>{window.__qaSwatchRow=el;});
      const input=page.getByLabel('修改风管与风口颜色',{exact:true});
      await input.evaluate(el=>{el.value='#D74F79';el.dispatchEvent(new Event('input',{bubbles:true}));});
      await page.waitForFunction(()=>document.querySelector('#status').textContent.endsWith('颜色已更新')&&window.__qaSwatchRow.querySelector('.component-tree-swatch').getAttribute('aria-label').includes('#D74F79'));
      assert(await leaf.evaluate(el=>el===window.__qaSwatchRow),'palette refresh retains row DOM and current query');
      assert.equal(await page.locator('#component-tree-search').inputValue(),'0afGEJ6Mv9seRVSKLgAzPb');
      await page.waitForFunction(async()=>{const state=await window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials([1105166]);return state.selection.localIds.includes(1105166)&&state.samples.some(s=>s.localId===1105166&&!s.lodGeometry&&s.color==='#FFD400');},null,{timeout:30000});
      item.appearance=await page.evaluate(()=>window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials([1105166]));
      await input.locator('..').getByRole('button',{name:'恢复风管与风口默认颜色',exact:true}).click();
      await page.waitForFunction(()=>window.__qaSwatchRow.querySelector('.component-tree-swatch').getAttribute('aria-label').includes('#5B8DB8'));
      item.checks.push('committed palette updates tree swatch in place while actual selected draw retains yellow highlight; default reset synchronizes');
    }
    await page.locator('#close-colors').click();await page.locator('#color-panel').waitFor({state:'hidden'});
    assert.equal(await page.evaluate(()=>document.activeElement.id),'tools-toggle','close returns focus to visible settings trigger');
    if(options.hasTouch&&options.name==='phone'){
     await page.setViewportSize({width:844,height:390});await frame(page);
     assert.equal(await page.evaluate(()=>Math.max(0,document.documentElement.scrollWidth-innerWidth)),0);
     await page.locator('#sections-toggle').click();const menu=await page.locator('#section-menu').boundingBox();assert(menu.y>=0&&menu.y+menu.height<=390);await page.screenshot({path:path.join(out,'phone-landscape.png')});
    }
    assert.equal(item.errors.length,0,item.errors.join('\n'));item.result='PASS';
   }catch(error){item.result='FAIL';item.error=error.stack;await page.screenshot({path:path.join(out,options.name+'-failure.png')}).catch(()=>{});item.state=await page.evaluate(()=>({dataset:{...document.documentElement.dataset},status:document.querySelector('#status')?.textContent,body:document.body.innerText.slice(0,1200)})).catch(()=>null);}
   await ctx.close();console.log(JSON.stringify({name:item.name,result:item.result,error:item.error}));
  }
  report.result=report.cases.every(c=>c.result==='PASS')?'PASS':'FAIL';
 }finally{await browser.close();await fs.writeFile(path.join(out,'report.json'),JSON.stringify(report,null,2));console.log(JSON.stringify({out,result:report.result}));if(report.result!=='PASS')process.exitCode=1;}
})().catch(error=>{console.error(error);process.exitCode=1;});
