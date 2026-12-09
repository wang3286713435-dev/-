import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';

const moduleUrl=new URL('../src/viewer-mobile-floating-dock.mjs',import.meta.url);
const {createViewerMobileFloatingDock}=existsSync(moduleUrl)?await import(moduleUrl):{};

class Target {
  constructor(){this.listeners=new Map();}
  addEventListener(type,listener){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(listener);}
  removeEventListener(type,listener){this.listeners.get(type)?.delete(listener);}
  fire(type,props={}){
    const event={type,target:this,currentTarget:this,pointerId:1,button:0,clientX:0,clientY:0,detail:1,
      preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.stopped=true;},stopImmediatePropagation(){this.stopped=true;this.immediate=true;},...props};
    for(const listener of [...this.listeners.get(type)??[]]){listener(event);if(event.immediate)break;}
    return event;
  }
}
function fixture(){
  const document=new Target();document.defaultView=new Target();document.defaultView.setTimeout=setTimeout;document.defaultView.clearTimeout=clearTimeout;
  const viewport={clientWidth:400,clientHeight:600,left:100,top:50,getBoundingClientRect(){return {left:this.left,top:this.top,width:this.clientWidth,height:this.clientHeight};}};
  const dock=new Target();dock.ownerDocument=document;dock.dataset={};dock.hidden=false;dock.style={transform:'',removeProperty(name){this[name]='';}};
  dock.getBoundingClientRect=()=>{
    const parts=/translate3d\(([-.\d]+)px, ([-.\d]+)px/.exec(dock.style.transform??'');
    return {left:viewport.left+(dock.visualOffset?.x??Number(parts?.[1]??0)),top:viewport.top+(dock.visualOffset?.y??Number(parts?.[2]??0)),
      width:dock.dataset.folded==='true'?44:240,height:dock.dataset.folded==='true'?44:160};
  };
  dock.focus=()=>{document.activeElement=dock;};
  const handle=new Target(),toggle=new Target();
  for(const element of [handle,toggle]){
    element.captured=new Set();element.setPointerCapture=id=>element.captured.add(id);element.hasPointerCapture=id=>element.captured.has(id);element.releasePointerCapture=id=>element.captured.delete(id);
    element.contains=target=>target===element;
  }
  return {document,viewport,dock,handle,toggle};
}
function down(f,handle,point){
  const captured=f.document.fire('pointerdown',{target:handle,...point});
  return captured.stopped?captured:handle.fire('pointerdown',point);
}
function foldLeft(f,controller){
  controller.update();down(f,f.handle,{clientX:256,clientY:486});
  f.document.fire('pointermove',{target:f.handle,clientX:130,clientY:270});
  f.document.fire('pointerup',{target:f.handle,clientX:130,clientY:270});
}

test('a tool can collapse after choosing a mode and reopen the same dock without changing its controls',()=>{
  const f=fixture(),controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);controller.update();
  const initial=f.dock.style.transform;controller.collapse('right');
  assert.equal(f.dock.dataset.folded,'true');assert.equal(f.dock.dataset.edge,'right');assert.equal(f.toggle.hidden,false);
  const folded=f.dock.style.transform;for(let n=0;n<5;n++)controller.update();assert.equal(f.dock.style.transform,folded);
  controller.expand();assert.equal(f.dock.dataset.folded,'false');assert.equal(f.toggle.hidden,true);assert.equal(f.dock.style.transform,initial);
  controller.dispose();
});

test('a mobile section dock follows its own header and folds at the closest viewport edge on release',()=>{
  assert.equal(typeof createViewerMobileFloatingDock,'function');
  const f=fixture(),controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);controller.update();
  assert.equal(f.dock.dataset.floating,'true');assert.equal(f.dock.style.transform,'translate3d(136px, 416px, 0)');
  const down=f.handle.fire('pointerdown',{clientX:256,clientY:486});assert(down.defaultPrevented);assert(f.handle.captured.has(1));
  f.document.fire('pointermove',{target:f.handle,clientX:130,clientY:270});
  assert.equal(f.dock.dataset.dragging,'true');assert.equal(f.dock.style.transform,'translate3d(10px, 200px, 0)');
  f.document.fire('pointerup',{target:f.handle,clientX:130,clientY:270});
  assert.equal(f.dock.dataset.folded,'true');assert.equal(f.dock.dataset.edge,'left');
  assert.equal(f.dock.style.transform,'translate3d(0px, 258px, 0)');assert.equal(f.handle.captured.size,0);
  controller.dispose();
});

test('a folded tab supports a real short touch and keyboard click without a click reaching the model',()=>{
  const f=fixture(),controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);foldLeft(f,controller);
  assert.equal(f.toggle.hidden,false);
  down(f,f.toggle,{clientX:122,clientY:330});
  f.document.fire('pointerup',{target:f.toggle,clientX:122,clientY:330});
  assert.equal(f.dock.dataset.folded,'false');assert.equal(f.toggle.hidden,true);
  assert.equal(f.dock.style.transform,'translate3d(24px, 200px, 0)');
  const click=f.document.fire('click',{target:{model:true},detail:1});assert(click.defaultPrevented);
  down(f,f.handle,{clientX:144,clientY:270});
  f.document.fire('pointermove',{target:f.handle,clientX:120,clientY:270});
  f.document.fire('pointerup',{target:f.handle,clientX:120,clientY:270});
  assert.equal(f.dock.dataset.folded,'true');
  f.toggle.fire('click',{detail:0});assert.equal(f.dock.dataset.folded,'false');
  controller.dispose();
});

test('dragging the folded tab back into the viewport restores the panel around its new location',()=>{
  const f=fixture(),controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);foldLeft(f,controller);
  down(f,f.toggle,{clientX:122,clientY:330});
  f.document.fire('pointermove',{target:f.toggle,clientX:250,clientY:350});
  f.document.fire('pointerup',{target:f.toggle,clientX:250,clientY:350});
  assert.equal(f.dock.dataset.folded,'false');assert.equal(f.dock.dataset.edge,undefined);
  assert.equal(f.dock.style.transform,'translate3d(30px, 220px, 0)');
  assert(f.document.fire('click',{target:{canvas:true},detail:1}).defaultPrevented);
  controller.dispose();
});

test('sliders keep native input and repeated camera or parameter updates never reposition the dock',()=>{
  const f=fixture();let transform='',transformWrites=0,hidden,hiddenWrites=0;
  Object.defineProperty(f.dock.style,'transform',{get:()=>transform,set:value=>{transform=value;transformWrites++;},configurable:true});
  Object.defineProperty(f.toggle,'hidden',{get:()=>hidden,set:value=>{hidden=value;hiddenWrites++;},configurable:true});
  const controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);foldLeft(f,controller);
  const slider=new Target();
  const press=f.document.fire('pointerdown',{target:slider,pointerId:2});assert.equal(press.defaultPrevented,undefined);
  assert.equal(f.document.fire('click',{target:slider,detail:1}).defaultPrevented,undefined,'a fresh slider touch clears old drag click suppression');
  const before=f.dock.style.transform,writes=[transformWrites,hiddenWrites];
  for(let n=0;n<10;n++)controller.update();
  f.document.fire('pointermove',{target:slider,pointerId:2,clientX:800,clientY:900});
  f.document.fire('pointerup',{target:slider,pointerId:2,clientX:800,clientY:900});
  assert.equal(f.dock.style.transform,before);assert.deepEqual([transformWrites,hiddenWrites],writes);
  controller.dispose();
});

test('cancel, lost capture, blur and a second finger all roll back without handing a gesture to the model',()=>{
  for(const reason of ['pointercancel','lostpointercapture','blur','second-pointer']){
    const f=fixture(),controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);controller.update();
    down(f,f.handle,{clientX:256,clientY:486});
    f.document.fire('pointermove',{target:f.handle,clientX:180,clientY:350});
    assert.equal(f.dock.dataset.dragging,'true');
    if(reason==='blur')f.document.defaultView.fire('blur');
    else if(reason==='second-pointer')assert(f.document.fire('pointerdown',{target:{canvas:true},pointerId:2}).defaultPrevented);
    else f.document.fire(reason,{target:f.handle});
    assert.equal(f.dock.dataset.dragging,'false',reason);assert.equal(f.dock.dataset.folded,'false',reason);
    assert.equal(f.dock.style.transform,'translate3d(136px, 416px, 0)',reason);assert.equal(f.handle.captured.size,0,reason);
    f.document.fire('pointermove',{target:f.handle,clientX:100,clientY:50});f.document.fire('pointerup',{target:f.handle});
    assert.equal(f.dock.style.transform,'translate3d(136px, 416px, 0)',reason);
    controller.dispose();
  }
});

test('resize preserves normalized position, hidden panels pause, and desktop/reset clean owned presentation',()=>{
  const f=fixture();let enabled=true;
  const controller=createViewerMobileFloatingDock({...f,isEnabled:()=>enabled});controller.bindHandle(f.handle);controller.update();
  f.viewport.clientWidth=700;f.viewport.clientHeight=400;controller.update();
  assert.equal(f.dock.style.transform,'translate3d(391px, 226.909px, 0)');
  f.dock.hidden=true;f.viewport.clientWidth=400;f.viewport.clientHeight=600;controller.update();
  assert.equal(f.dock.style.transform,'translate3d(391px, 226.909px, 0)','hidden means no presentation write');
  f.dock.hidden=false;controller.update();assert.equal(f.dock.style.transform,'translate3d(136px, 416px, 0)');
  foldLeft(f,controller);f.viewport.clientWidth=700;f.viewport.clientHeight=400;controller.update();
  assert.equal(f.dock.style.transform,'translate3d(0px, 165.194px, 0)');assert.equal(f.dock.dataset.edge,'left');
  enabled=false;f.dock.hidden=true;controller.update();
  assert.equal(f.dock.style.transform,'');assert.equal(f.dock.dataset.floating,undefined);assert.equal(f.dock.dataset.folded,undefined);
  enabled=true;f.dock.hidden=false;controller.update();assert.equal(f.dock.dataset.folded,'true');
  controller.reset();controller.update();assert.equal(f.dock.dataset.folded,'false');assert.equal(f.dock.style.transform,'translate3d(436px, 216px, 0)');
  controller.dispose();
});

test('grabbing an unfinished snap starts at its visible location and backgrounding cancels that gesture',()=>{
  const f=fixture(),controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);controller.update();
  f.document.activeElement={type:'range'};f.dock.visualOffset={x:60,y:300};
  down(f,f.handle,{clientX:180,clientY:370});
  assert.equal(f.document.activeElement,f.dock);assert.equal(f.dock.dataset.dragging,'true');
  assert.equal(f.dock.style.transform,'translate3d(60px, 300px, 0)');
  delete f.dock.visualOffset;
  f.document.fire('pointermove',{target:f.handle,clientX:195,clientY:370});assert.equal(f.dock.style.transform,'translate3d(75px, 300px, 0)');
  f.document.hidden=true;f.document.fire('visibilitychange');
  assert.equal(f.dock.style.transform,'translate3d(60px, 300px, 0)');assert.equal(f.dock.dataset.dragging,'false');assert.equal(f.handle.captured.size,0);
  controller.dispose();
  for(const target of [f.document,f.document.defaultView,f.toggle,f.handle])assert.equal([...target.listeners.values()].reduce((sum,list)=>sum+list.size,0),0);
});

test('expansion measures only the real controls so the first slider echo cannot shift the panel',()=>{
  const f=fixture(),readRect=f.dock.getBoundingClientRect;
  f.dock.getBoundingClientRect=()=>{
    const rect=readRect();return {...rect,height:rect.height+(f.dock.dataset.folded!=='true'&&f.toggle.hidden===false?44:0)};
  };
  const controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);foldLeft(f,controller);
  f.toggle.fire('click',{detail:0});
  assert.equal(f.toggle.hidden,true);assert.equal(f.dock.style.transform,'translate3d(24px, 200px, 0)');
  const position=f.dock.style.transform;controller.update();
  assert.equal(f.dock.style.transform,position);assert.equal(f.document.activeElement,f.dock);
  controller.dispose();
});

test('subpixel bounds jitter while translating cannot cancel pointer capture or roll a drag back',()=>{
  const f=fixture(),readRect=f.dock.getBoundingClientRect;let jitter=0;
  f.dock.getBoundingClientRect=()=>{const rect=readRect();return {...rect,height:rect.height+jitter};};
  const controller=createViewerMobileFloatingDock(f);controller.bindHandle(f.handle);controller.update();
  down(f,f.handle,{clientX:256,clientY:486});
  f.document.fire('pointermove',{target:f.handle,clientX:256,clientY:150});
  jitter=.000008;controller.update();
  assert.equal(f.dock.dataset.dragging,'true');assert(f.handle.captured.has(1));
  assert.equal(f.dock.style.transform,'translate3d(136px, 80px, 0)');
  f.document.fire('pointermove',{target:f.handle,clientX:256,clientY:60});
  f.document.fire('pointerup',{target:f.handle,clientX:256,clientY:60});
  assert.equal(f.dock.dataset.folded,'true');assert.equal(f.dock.dataset.edge,'top');
  controller.dispose();
});
