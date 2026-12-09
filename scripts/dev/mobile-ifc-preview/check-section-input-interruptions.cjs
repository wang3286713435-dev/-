// Opt-in QA module for an existing private window.qa thin host. It never mounts
// a Viewer, changes a camera, invokes section.move, or synthesizes DOM events.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const zlib = require('node:zlib');

function exactBackgroundPatch(bytes, expected = [232, 238, 245]) {
  assert.equal(bytes.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
  let width, height, channels; const chunks = [];
  for (let offset = 8; offset < bytes.length;) {
    const length = bytes.readUInt32BE(offset), type = bytes.toString('ascii', offset + 4, offset + 8), data = bytes.subarray(offset + 8, offset + 8 + length);
    if (type === 'IHDR') { width = data.readUInt32BE(0); height = data.readUInt32BE(4); channels = ({ 2: 3, 6: 4 })[data[9]]; assert.equal(data[8], 8); assert.equal(data[12], 0); assert(channels, 'RGB/RGBA PNG required'); }
    else if (type === 'IDAT') chunks.push(data);
    offset += length + 12;
  }
  const packed = zlib.inflateSync(Buffer.concat(chunks)), stride = width * channels, pixels = Buffer.alloc(height * stride);
  const paeth = (a,b,c) => { const p=a+b-c,x=Math.abs(p-a),y=Math.abs(p-b),z=Math.abs(p-c);return x<=y&&x<=z?a:y<=z?b:c; };
  let matching = 0;
  for (let y=0;y<height;y++) {
    const filter=packed[y*(stride+1)]; assert(filter<=4);
    for(let x=0;x<stride;x++) { const a=x>=channels?pixels[y*stride+x-channels]:0,b=y?pixels[(y-1)*stride+x]:0,c=y&&x>=channels?pixels[(y-1)*stride+x-channels]:0;
      pixels[y*stride+x]=(packed[y*(stride+1)+x+1]+[0,a,b,Math.floor((a+b)/2),paeth(a,b,c)][filter])&255; }
    for(let x=0;x<width;x++)if(expected.every((value,c)=>pixels[y*stride+x*channels+c]===value))matching++;
  }
  return { width,height,expectedRgb:expected,matchingPixels:matching,allPixelsMatch:matching===width*height,sha256:crypto.createHash('sha256').update(pixels).digest('hex') };
}

/**
 * Call immediately before the caller's normal host-abort verification, with no
 * existing sections. evidence should be a new dedicated mutable object.
 *
 * Actual assertion failures throw and retain cases/events/snapshots. A browser
 * unable to emit a trusted background event returns PARTIAL_UNVERIFIED_ENVIRONMENT.
 * The caller must preserve that status instead of promoting it to PASS.
 */
async function runSectionInputInterruptions({ page, context, three, isTouch, targetWorld, expectedLocalIds, evidence, screenshot }) {
  assert(page && context && three?.PerspectiveCamera && three?.Vector3, 'A running private thin host, its browser context and Three are required');
  assert(evidence && typeof evidence === 'object' && typeof screenshot === 'function', 'A dedicated evidence object and screenshot(label) callback are required');
  assert(Array.isArray(targetWorld) && targetWorld.length===3 && targetWorld.every(Number.isFinite), 'targetWorld must be a measured occupied world point');
  assert(Array.isArray(expectedLocalIds) && expectedLocalIds.length && expectedLocalIds.every(id=>Number.isSafeInteger(id)&&id>0) && new Set(expectedLocalIds).size===expectedLocalIds.length, 'Actual expected local IDs are required');
  assert(!evidence.cases?.length, 'Use a new evidence object; previous cases must not be overwritten');
  Object.assign(evidence, { schemaVersion:'section-input-interruptions-browser-qa/1',result:'RUNNING',scope:'REAL_PRIVATE_BROWSER_INPUT_NOT_PHYSICAL_DEVICE_ACCEPTANCE',
    isTouch:!!isTouch,targetWorld:[...targetWorld],expectedLocalIds:[...expectedLocalIds],cases:[],syntheticDomEventsUsed:false,cameraAssigned:false,sectionMoveCalled:false });
  const root=path.resolve(__dirname,'../../..'), sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
  const sourcePaths=[__filename,...['main.js','viewer-section-tools.mjs','viewer-orbit-inertia.mjs'].map(name=>path.join(root,'packages/bim-viewer-runtime/src',name))];
  evidence.currentCheckoutReferences=await Promise.all(sourcePaths.map(async file=>({path:file,sha256:sha(await fs.readFile(file))})));
  evidence.sourceBinding='CURRENT_CHECKOUT_REFERENCE_HASHES; CALLER_BINDS_ACTUAL_BUILT_AND_SERVED_BUNDLE';
  const key='__sectionInterruptionQA_'+crypto.randomBytes(8).toString('hex');
  let input, auxiliary;
  const frames=()=>page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
  const read=()=>page.evaluate(()=>window.qa.state());
  const events=()=>page.evaluate(key=>window[key].events.slice(),key);
  const layout=()=>page.evaluate(()=>{const rect=document.querySelector('#stage').getBoundingClientRect();return {canvas:{x:rect.x,y:rect.y,width:rect.width,height:rect.height},aspect:rect.width/rect.height,view:window.qa.state().view};});
  const domAt=point=>page.evaluate(point=>{const e=document.elementFromPoint(point.x,point.y);return {id:e?.id,tag:e?.tagName,className:String(e?.className)};},point);
  const command=async value=>assert.notEqual(await page.evaluate(value=>window.qa.command(value),value),false,JSON.stringify(value));
  const image=async (item,phase)=>{const label='section-interruption-'+item.kind+'-'+phase;(item.screenshots??=[]).push(label);await screenshot(label);};
  const sorted=ids=>[...ids].sort((a,b)=>a-b);
  function projection(view,canvas) {
    const camera=new three.PerspectiveCamera(42,canvas.width/canvas.height,.01,1e6);
    camera.position.fromArray(view.position);camera.up.fromArray(view.up);camera.lookAt(new three.Vector3().fromArray(view.target));camera.updateMatrixWorld(true);
    return world=>{const p=new three.Vector3().fromArray(world).project(camera);return {x:canvas.x+(p.x+1)*canvas.width/2,y:canvas.y+(1-p.y)*canvas.height/2,z:p.z};};
  }
  function compareReleasedView(before,after,section,frame) {
    assert.deepEqual(after.target,before.target,'Cancellation/release preserves the exact Orbit target');assert.deepEqual(after.up,before.up,'Cancellation/release preserves camera up');
    const delta=after.position.map((value,i)=>value-before.position[i]),radius=Math.hypot(...before.position.map((value,i)=>value-before.target[i]));
    const scale=Math.max(1,radius,...before.position.map(Math.abs)),tolerance=1e-12*scale,span=Math.max(.001,section.controls.max-section.controls.min);
    const points=[section.position,targetWorld,...[0,1,2].flatMap(axis=>[-1,1].map(sign=>section.position.map((value,i)=>value+(i===axis?sign*span*.25:0))))];
    const projectBefore=projection(before,frame.canvas),projectAfter=projection(after,frame.canvas);
    const samples=points.map(world=>{const a=projectBefore(world),b=projectAfter(world);return {world,before:a,after:b,errorPx:Math.hypot(a.x-b.x,a.y-b.y)};});
    const result={classification:delta.every(value=>value===0)?'EXACT':'NUMERICAL_ROUNDING_ONLY',positionDelta:delta,positionTolerance:tolerance,orbitRadius:radius,
      projectionTolerancePx:1e-8,maxProjectionErrorPx:Math.max(...samples.map(sample=>sample.errorPx)),samples};
    assert(delta.every(value=>Math.abs(value)<=tolerance),`Cancellation camera movement exceeds numerical rounding: ${JSON.stringify(result)}`);
    assert(result.maxProjectionErrorPx<=1e-8,`Cancellation projection changed beyond numerical rounding: ${JSON.stringify(result)}`);
    return result;
  }
  async function closePanels() {
    for(const [panel,button] of [['#component-details-panel','#component-details-close'],['#component-tree-panel','#component-tree-close'],['#extra-tools','#close-tools'],['#section-menu','#sections-toggle'],['#explode-panel','#explode-toggle']]) {
      if(await page.locator(panel).isVisible())await page.locator(button).click();
    }
    await page.locator('#stage').focus();await page.keyboard.press('Escape');await frames();
  }
  async function closeX(id) {
    const close=page.locator(`[data-tool-id="${id}"] .viewer-tool-overlay__close`);
    if(isTouch)await close.tap();else await close.click();
    await page.waitForFunction(id=>!window.qa.state().sections.some(section=>section.id===id),id);await page.waitForTimeout(550);
  }
  async function flushEvents(item) { item.events=(await events()).slice(item.eventOffset); }
  async function snapshot(item,name) { const state=await read();(item.snapshots??=[]).push({name,state});await flushEvents(item);return state; }
  function touchPoint(point,id=1) { return {x:point.x,y:point.y,id,radiusX:3,radiusY:3,force:1}; }
  async function releasePhysical() {
    if(!input)return;
    if(input.touch&&input.contacts.length){await input.touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});input.contacts=[];}
    else if(input.mouseDown){await page.mouse.up();input.mouseDown=false;}
  }
  async function disposeInput() { await releasePhysical();await input?.touch?.detach();input=null; }

  await page.evaluate(key=>{
    const record={events:[],listeners:[],stagePointers:new Set()};
    const state=()=>{const value=window.qa.state();return {view:value.view,selectedLocalIds:value.selectedLocalIds,sections:value.sections};};
    const pointer=event=>{
      if(event.type==='pointerdown'&&event.target?.id==='stage')record.stagePointers.add(event.pointerId);
      if(event.target?.id!=='stage'&&!record.stagePointers.has(event.pointerId))return;
      record.events.push({type:event.type,isTrusted:event.isTrusted,pointerId:event.pointerId,pointerType:event.pointerType,button:event.button,x:event.clientX,y:event.clientY,targetId:event.target?.id,
        atMs:performance.now(),hidden:document.hidden,hasFocus:document.hasFocus(),state:state()});
    };
    const visibility=event=>record.events.push({type:event.type,isTrusted:event.isTrusted,atMs:performance.now(),hidden:document.hidden,visibilityState:document.visibilityState,hasFocus:document.hasFocus(),state:state()});
    for(const type of ['pointerdown','pointermove','pointerup','pointercancel','gotpointercapture','lostpointercapture']){document.addEventListener(type,pointer,{capture:true});record.listeners.push([document,type,pointer]);}
    for(const [target,type] of [[window,'blur'],[window,'focus'],[document,'visibilitychange']]){target.addEventListener(type,visibility,{capture:true});record.listeners.push([target,type,visibility]);}
    window[key]=record;
  },key);

  async function prepare(item) {
    await closePanels();const before=await snapshot(item,'before-section');assert.equal(before.sections.length,0,'Interruption QA requires no existing section tools');
    for(const axis of ['x','y','z']) {
      await command({type:'section.add',kind:axis});await page.waitForTimeout(450);const current=await read(),section=current.sections[0],frame=await layout(),project=projection(frame.view,frame.canvas);
      assert(section?.kind==='plane','A new single plane must exist');const start=project(section.position),span=Math.max(.001,section.controls.max-section.controls.min);
      const along=project(section.position.map((value,i)=>value+section.normal[i]*span*.25)),length=Math.hypot(along.x-start.x,along.y-start.y),dom=await domAt(start);
      const margin=Math.min(start.x-frame.canvas.x,frame.canvas.x+frame.canvas.width-start.x,start.y-frame.canvas.y,frame.canvas.y+frame.canvas.height-start.y);
      (item.targetCandidates??=[]).push({axis,section,frame,start,along,normalLengthPx:length,marginPx:margin,dom});
      if(dom.id==='stage'&&length>2&&margin>28&&start.z>-1&&start.z<1){item.axis=axis;item.section=section;return section;}
      await closeX(section.id); // No pointerdown occurred; choosing another axis is allowed.
    }
    throw new Error('No new X/Y/Z single-plane handle is reachable on the canvas with a measurable projected normal');
  }
  async function beginAndDrag(item) {
    await image(item,'before-down');
    const current=await snapshot(item,'before-down'),section=current.sections.find(section=>section.id===item.section.id),frame=await layout(),project=projection(frame.view,frame.canvas);
    const start=project(section.position),span=Math.max(.001,section.controls.max-section.controls.min),along=project(section.position.map((value,i)=>value+section.normal[i]*span*.25));
    const length=Math.hypot(along.x-start.x,along.y-start.y);assert(length>2);assert.equal((await domAt(start)).id,'stage','Actual plane handle center must reach the canvas');
    const end={x:start.x+(along.x-start.x)/length*40,y:start.y+(along.y-start.y)/length*40};
    item.planned={frame,start,end,section};const offset=(await events()).length;
    input={touch:isTouch?await context.newCDPSession(page):null,contacts:[],mouseDown:false,point:{x:start.x,y:start.y}};
    if(isTouch){input.contacts=[touchPoint(start)];await input.touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:input.contacts});}
    else{await page.mouse.move(start.x,start.y);await page.mouse.down();input.mouseDown=true;}
    await flushEvents(item);const down=(await events()).slice(offset).find(event=>event.type==='pointerdown'&&event.targetId==='stage');
    assert(down&&down.isTrusted,'A trusted real pointerdown must reach the stage');assert.equal(down.pointerType,isTouch?'touch':'mouse');
    item.down=down;item.pointerId=down.pointerId;
    assert.equal(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing','The new handle must own input before interruption');
    item.claimed=await snapshot(item,'confirmed-grabbing');assert.deepEqual(item.claimed.view,down.state.view,'Claiming the handle preserves capture-down camera pose');
    assert.deepEqual(item.claimed.selectedLocalIds,down.state.selectedLocalIds);
    item.captureHeldAtClaim=await page.locator('#stage').evaluate((e,id)=>e.hasPointerCapture(id),down.pointerId);assert(item.captureHeldAtClaim,'The real pointer must be captured by the stage');
    const downCenter=projection(down.state.view,frame.canvas)(section.position);item.downProjection={actualCenter:downCenter,plannedCenter:start,pointer:{x:down.x,y:down.y},errorPx:Math.hypot(down.x-downCenter.x,down.y-downCenter.y)};
    item.dragSteps=[];
    for(let step=1;step<=4;step++) {
      const point={x:start.x+(end.x-start.x)*step/4,y:start.y+(end.y-start.y)*step/4};input.point=point;
      if(isTouch){input.contacts=[touchPoint(point)];await input.touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:input.contacts});}else await page.mouse.move(point.x,point.y);
      await frames();const value=await snapshot(item,'drag-step-'+step),actual=value.sections.find(value=>value.id===section.id);
      item.dragSteps.push({step,point,state:value});assert.deepEqual(value.view,down.state.view,'Every active drag step must preserve the exact capture-down camera');
      assert.deepEqual(value.selectedLocalIds,down.state.selectedLocalIds,'A section drag must not change selection');
      for(let axis=0;axis<3;axis++)if(Math.abs(section.normal[axis])<.5)assert(Math.abs(actual.position[axis]-section.position[axis])<1e-6,'A single plane moves only along its own normal');
    }
    item.dragged=await snapshot(item,'dragged-before-interruption');const moved=item.dragged.sections.find(value=>value.id===section.id);
    assert(Math.hypot(...moved.position.map((value,i)=>value-section.position[i]))>1e-5,'Actual input must move the real section before cancellation');
    await image(item,'dragged-before-interruption');return item.down;
  }
  async function assertRollback(item,name,{hidden=false}={}) {
    if(hidden)await page.waitForTimeout(150);else await frames();
    const value=await snapshot(item,name),section=value.sections.find(section=>section.id===item.section.id);assert(section,'Cancellation preserves the section tool');
    assert.deepEqual(section.position,item.section.position,'Cancellation rolls the section back to its original world position');assert.deepEqual(section.normal,item.section.normal);
    assert.deepEqual(value.selectedLocalIds,item.down.state.selectedLocalIds,'Cancellation preserves selected local IDs');
    const comparison=compareReleasedView(item.down.state.view,value.view,item.section,item.planned.frame);(item.releaseCameraChecks??=[]).push({name,...comparison});
    assert.notEqual(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing','Cancelled handle relinquishes ownership');
    const released=await page.locator('#stage').evaluate((e,id)=>!e.hasPointerCapture(id),item.pointerId);assert(released,'Cancelled real pointer capture is released');
    item.afterCancellation=value;item.captureReleased=true;
  }
  async function actualTap(point,item,label) {
    assert.equal((await domAt(point)).id,'stage',`${label}: real short tap must reach canvas`);const offset=(await events()).length;
    if(isTouch)await page.touchscreen.tap(point.x,point.y);else await page.mouse.click(point.x,point.y);
    await page.waitForTimeout(450);const recorded=(await events()).slice(offset),down=recorded.find(event=>event.type==='pointerdown'),up=recorded.find(event=>event.type==='pointerup'&&event.pointerId===down?.pointerId);
    assert(down&&up&&down.isTrusted&&up.isTrusted,`${label}: trusted real down/up must be observed`);assert.equal(down.pointerType,isTouch?'touch':'mouse');assert(up.atMs-down.atMs<350,'Recovery uses an actual short press');
    (item.recoveryTaps??=[]).push({label,point,down,up});await flushEvents(item);
  }
  async function blankRecoveryPath() {
    const frame=await layout(),c=frame.canvas;
    for(const fy of [.92,.08,.82,.18,.65,.35])for(const fx of [.08,.92,.2,.8,.5])for(const [dx,dy] of [[20,0],[-20,0],[0,20],[0,-20]]){
      const start={x:c.x+c.width*fx,y:c.y+c.height*fy},end={x:start.x+dx,y:start.y+dy};let safe=true;const patches=[];
      for(const point of [start,{x:start.x+dx/2,y:start.y+dy/2},end]){
        if(point.x<c.x+5||point.x>c.x+c.width-5||point.y<c.y+5||point.y>c.y+c.height-5||(await domAt(point)).id!=='stage'){safe=false;break;}
        const bytes=await page.screenshot({clip:{x:Math.round(point.x)-2,y:Math.round(point.y)-2,width:5,height:5}}),patch=exactBackgroundPatch(bytes);patches.push({point,patch});
        if(!patch.allPixelsMatch){safe=false;break;}
      }
      if(safe)return {frame,start,end,patches};
    }
    throw new Error('No measured blank canvas path is available for real post-cancellation input recovery');
  }
  async function recover(item) {
    await disposeInput();await closeX(item.section.id);await closePanels();assert.equal((await read()).sections.length,0);
    const path=await blankRecoveryPath();item.recovery={path};await actualTap(path.start,item,'blank-clear');
    assert.deepEqual((await read()).selectedLocalIds,[],'A real blank-canvas tap must clear selection after cancellation');
    const before=await read();input={touch:isTouch?await context.newCDPSession(page):null,contacts:[],mouseDown:false};
    if(isTouch){input.contacts=[touchPoint(path.start)];await input.touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:input.contacts});}
    else{await page.mouse.move(path.start.x,path.start.y);await page.mouse.down();input.mouseDown=true;}
    try{for(let step=1;step<=6;step++){const point={x:path.start.x+(path.end.x-path.start.x)*step/6,y:path.start.y+(path.end.y-path.start.y)*step/6};
      if(isTouch){input.contacts=[touchPoint(point)];await input.touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:input.contacts});}else await page.mouse.move(point.x,point.y);await frames();}}
    finally{await disposeInput();}
    await page.waitForTimeout(550);const after=await read(),radius=Math.hypot(...before.view.position.map((value,i)=>value-before.view.target[i]));
    const cameraDelta=Math.hypot(...after.view.position.map((value,i)=>value-before.view.position[i]));assert(cameraDelta>1e-6*Math.max(1,radius),'Actual Orbit must move the camera after cancellation');
    item.recovery.orbit={pointerType:isTouch?'touch':'mouse',before:before.view,after:after.view,cameraDelta};
    const current=await layout(),target=projection(current.view,current.canvas)(targetWorld);await actualTap(target,item,'measured-world-target');
    await page.waitForFunction(ids=>JSON.stringify([...window.qa.state().selectedLocalIds].sort((a,b)=>a-b))===JSON.stringify(ids),sorted(expectedLocalIds));
    item.recovery.selected=await snapshot(item,'recovery-selected');assert.deepEqual(sorted(item.recovery.selected.selectedLocalIds),sorted(expectedLocalIds));
    await image(item,'recovery');
  }

  try {
    evidence.initial=await read();assert(evidence.initial.ready&&!evidence.initial.busy&&!evidence.initial.disposed,'The host must be ready and idle');assert.equal(evidence.initial.sections.length,0,'Call interruption QA after previous sections close');
    evidence.capabilities=await page.evaluate(()=>typeof window.qa.capabilities==='function'?window.qa.capabilities():null);
    const kinds=['lost-capture',...(isTouch?['touch-cancel','second-touch-cancel']:[]),'trusted-background'];
    for(const kind of kinds) {
      const item={kind,result:'RUNNING',eventOffset:(await events()).length,snapshots:[],events:[]};evidence.cases.push(item);
      try {
        if(kind==='trusted-background') {auxiliary=await context.newPage();await auxiliary.setContent('<!doctype html><title>Private interruption trigger</title><p>Private background trigger</p>');await page.bringToFront();await page.waitForTimeout(100);}
        await prepare(item);await beginAndDrag(item);
        if(kind==='lost-capture') {
          item.trigger={method:'PUBLIC_CANVAS_RELEASE_POINTER_CAPTURE',pointerId:item.pointerId};
          const releaseEventOffset=(await events()).length;
          item.trigger.releaseRequest=await page.locator('#stage').evaluate((canvas,id)=>{
            const atMs=performance.now(),captureHeldBefore=canvas.hasPointerCapture(id);canvas.releasePointerCapture(id);
            return {atMs,captureHeldBefore,captureHeldImmediatelyAfter:canvas.hasPointerCapture(id)};
          },item.pointerId);
          // releasePointerCapture changes the pending override. The browser
          // dispatches lostpointercapture when it processes the next real
          // pointer event; physical pointerup is deliberately withheld here.
          const point={x:input.point.x+.25,y:input.point.y+.25};input.point=point;
          item.trigger.pendingCaptureFlush={transport:isTouch?'REAL_CDP_TOUCH_MOVE':'REAL_MOUSE_MOVE',point,physicalPointerStillDown:true};
          if(isTouch){input.contacts=[touchPoint(point)];await input.touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:input.contacts});}
          else await page.mouse.move(point.x,point.y);
          await page.waitForFunction(({key,id,offset})=>window[key].events.slice(offset).some(event=>event.type==='lostpointercapture'&&event.pointerId===id&&event.isTrusted),
            {key,id:item.pointerId,offset:releaseEventOffset},{timeout:5000});
          item.trigger.dispatchedLostCapture=(await events()).slice(releaseEventOffset).find(event=>event.type==='lostpointercapture'&&event.pointerId===item.pointerId&&event.isTrusted);
          await assertRollback(item,'after-real-lost-capture');
          assert(item.events.some(event=>event.type==='lostpointercapture'&&event.pointerId===item.pointerId&&event.isTrusted),'The browser must emit a trusted real lostpointercapture');
        } else if(kind==='touch-cancel') {
          item.trigger={method:'CDP_INPUT_TOUCH_CANCEL',pointerId:item.pointerId};await input.touch.send('Input.dispatchTouchEvent',{type:'touchCancel',touchPoints:[]});input.contacts=[];
          await assertRollback(item,'after-real-pointer-cancel');assert(item.events.some(event=>event.type==='pointercancel'&&event.pointerId===item.pointerId&&event.isTrusted),'touchCancel must generate a trusted pointercancel');
        } else if(kind==='second-touch-cancel') {
          let second;const c=item.planned.frame.canvas;
          for(const [dx,dy] of [[70,0],[-70,0],[0,70],[0,-70]]){const point={x:input.point.x+dx,y:input.point.y+dy};if(point.x>c.x+8&&point.x<c.x+c.width-8&&point.y>c.y+8&&point.y<c.y+c.height-8&&(await domAt(point)).id==='stage'){second=point;break;}}
          assert(second,'A second real touch must reach this canvas');item.trigger={method:'REAL_SECOND_TOUCH',first:input.point,second};
          input.contacts=[touchPoint(input.point),touchPoint(second,2)];await input.touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:input.contacts});
          await assertRollback(item,'after-second-touch-cancel');
          const secondDown=item.events.find(event=>event.type==='pointerdown'&&event.pointerId!==item.pointerId&&event.pointerType==='touch');assert(secondDown?.isTrusted,'The second actual touch must have a trusted distinct pointerId');item.secondPointerId=secondDown.pointerId;
          item.suppression=[];
          for(let step=1;step<=3;step++){input.contacts=[touchPoint({x:input.point.x+step*2,y:input.point.y+step}),touchPoint({x:second.x+step*2,y:second.y+step},2)];
            await input.touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:input.contacts});await assertRollback(item,'both-held-move-'+step);item.suppression.push({activeContacts:2,state:await read()});}
          item.verifiedPhases=['SECOND_TOUCH_TRIGGERS_ROLLBACK','BOTH_CONTACTS_HELD_THREE_MOVES_REMAIN_SUPPRESSED'];
          // Do not infer a physical release from an omitted touchMove point.
          // Actual Chrome receipts show touchEnd's point list identifies the
          // contact being released. Retain the first contact for its real move.
          // Keep verified transport separate from Viewer cancellation results.
          const remaining={...input.contacts[0]},releasedSecond={...input.contacts[1]},partialOffset=(await events()).length;
          const transport=item.partialReleaseObservation={method:'CDP_TOUCH_END_SECOND_CURRENT_CONTACT',requestedTouchPoints:[releasedSecond],retainedFirstContact:remaining,
            expectedReleasedPointerId:item.secondPointerId,expectedRetainedPointerId:item.pointerId,result:'UNVERIFIED_ENVIRONMENT'};
          try {
            await input.touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[releasedSecond]});transport.protocolAccepted=true;
          } catch(error) {transport.protocolAccepted=false;transport.protocolError={name:error.name,message:error.message};}
          if(transport.protocolAccepted){
            try{await page.waitForFunction(({key,id,offset})=>window[key].events.slice(offset).some(event=>event.type==='pointerup'&&event.pointerId===id&&event.isTrusted),
              {key,id:item.secondPointerId,offset:partialOffset},{timeout:750});}
            catch(error){transport.eventWaitError={name:error.name,message:error.message};}
          }
          await flushEvents(item);transport.events=(await events()).slice(partialOffset);
          transport.trustedSecondPointerUp=transport.events.find(event=>event.type==='pointerup'&&event.pointerId===item.secondPointerId&&event.isTrusted)??null;
          transport.firstContactEnded=transport.events.some(event=>['pointerup','pointercancel'].includes(event.type)&&event.pointerId===item.pointerId&&event.isTrusted);
          if(transport.protocolAccepted&&transport.trustedSecondPointerUp&&!transport.firstContactEnded){
            input.contacts=[remaining];await assertRollback(item,'one-contact-remains');
            const moveOffset=(await events()).length,moved={...remaining,x:remaining.x+4,y:remaining.y+2};input.contacts=[moved];
            await input.touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:input.contacts});await flushEvents(item);
            transport.trustedRemainingPointerMove=(await events()).slice(moveOffset).find(event=>event.type==='pointermove'&&event.pointerId===item.pointerId&&event.isTrusted)??null;
            if(transport.trustedRemainingPointerMove){
              await assertRollback(item,'last-contact-move-still-suppressed');item.suppression.push({activeContacts:1,state:await read()});
              transport.result='PASS_REAL_PARTIAL_RELEASE';item.verifiedPhases.push('ONE_CONTACT_REMAINS_AND_MOVES_WITHOUT_RECLAIMING_INPUT');
            }
          }
          if(transport.result!=='PASS_REAL_PARTIAL_RELEASE'){
            item.result='UNVERIFIED_ENVIRONMENT';item.unverifiedPhases=['SINGLE_CONTACT_INTERMEDIATE_RELEASE_AND_SUPPRESSION'];
            item.unverifiedReason='Chrome/CDP did not prove a trusted second-pointer release while the original first contact remained held; no DOM release event was synthesized';
          }
          await assertRollback(item,'after-partial-release-transport-observation');
          item.allContactsRelease={method:'REAL_CDP_TOUCH_END_EMPTY_VECTOR'};await releasePhysical();await assertRollback(item,'all-contacts-released');
          item.allContactsRelease.trustedPointerUps=[item.pointerId,item.secondPointerId].map(id=>item.events.find(event=>event.type==='pointerup'&&event.pointerId===id&&event.isTrusted)??null);
          assert(item.allContactsRelease.trustedPointerUps.every(Boolean),'A real empty-vector touchEnd must leave both actual contacts released');
          item.allContactsRelease.captureReleased=await page.locator('#stage').evaluate((canvas,ids)=>ids.every(id=>!canvas.hasPointerCapture(id)),[item.pointerId,item.secondPointerId]);
          assert(item.allContactsRelease.captureReleased,'All touch captures must be released after the real all-contact lift');
          item.verifiedPhases.push('ALL_CONTACTS_RELEASED_ROLLBACK_CAMERA_SELECTION_AND_CAPTURE');
        } else {
          item.trigger={method:'SAME_CONTEXT_BLANK_TAB_BRING_TO_FRONT',atMs:await page.evaluate(()=>performance.now())};
          await auxiliary.bringToFront();await page.waitForTimeout(200);await flushEvents(item);
          item.backgroundObservation={events:item.events.filter(event=>event.atMs>=item.trigger.atMs&&['blur','visibilitychange'].includes(event.type)),
            document:await page.evaluate(()=>({hidden:document.hidden,visibilityState:document.visibilityState,hasFocus:document.hasFocus()}))};
          const trusted=item.backgroundObservation.events.some(event=>event.isTrusted&&(event.type==='blur'||event.hidden));
          if(trusted){await assertRollback(item,'after-trusted-background-cancel',{hidden:true});item.backgroundCancellationVerified=true;}
          else{item.result='UNVERIFIED_ENVIRONMENT';item.unverifiedReason='No trusted blur or hidden visibilitychange occurred after same-context bringToFront; no synthetic event was dispatched';item.afterBackgroundAttempt=await snapshot(item,'background-event-not-observed');}
          await page.bringToFront();await auxiliary.close();auxiliary=null;await page.waitForTimeout(100);
        }
        await image(item,'after-interruption');await recover(item);if(item.result==='RUNNING')item.result='PASS';await flushEvents(item);
      } catch(error) {
        item.result='FAIL';item.failure=error.stack;item.failureState=await read().catch(()=>null);await flushEvents(item).catch(()=>{});await image(item,'failure').catch(()=>{});throw error;
      } finally {
        if(auxiliary){await page.bringToFront().catch(()=>{});await auxiliary.close().catch(()=>{});auxiliary=null;}
        await disposeInput().catch(()=>{});await flushEvents(item).catch(()=>{});
      }
    }
    evidence.result=evidence.cases.some(item=>item.result==='UNVERIFIED_ENVIRONMENT')?'PARTIAL_UNVERIFIED_ENVIRONMENT':'PASS';
    evidence.final=await read();return evidence;
  } catch(error) {evidence.result='FAIL';evidence.failure=error.stack;throw error;}
  finally {
    await page.evaluate(key=>{const record=window[key];if(record){for(const [target,type,listener] of record.listeners)target.removeEventListener(type,listener,{capture:true});delete window[key];}},key).catch(()=>{});
    evidence.referenceSourcesUnchanged=await Promise.all(evidence.currentCheckoutReferences.map(async row=>({...row,unchanged:sha(await fs.readFile(row.path))===row.sha256})));
    evidence.allReferenceSourcesUnchanged=evidence.referenceSourcesUnchanged.every(row=>row.unchanged);
  }
}

module.exports = { runSectionInputInterruptions };
