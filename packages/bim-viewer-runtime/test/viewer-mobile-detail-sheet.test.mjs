import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerMobileDetailSheet} from '../src/viewer-mobile-detail-sheet.mjs';

class Target {
 constructor(){this.listeners=new Map();this.captured=new Set();this.disabled=false;}
 addEventListener(type,listener){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(listener);}
 removeEventListener(type,listener){this.listeners.get(type)?.delete(listener);}
 fire(type,values={}){const event={type,target:this,pointerId:1,isPrimary:true,button:0,clientY:500,
  preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.propagationStopped=true;},...values};
  for(const listener of this.listeners.get(type)??[])listener(event);return event;}
 setPointerCapture(id){this.captured.add(id);}
 hasPointerCapture(id){return this.captured.has(id);}
 releasePointerCapture(id){this.captured.delete(id);this.fire('lostpointercapture',{pointerId:id});}
}
function harness(initial={}){
 const window=new Target(),document=new Target(),handle=new Target();window.visualViewport=new Target();document.defaultView=window;handle.ownerDocument=document;
 const state={enabled:true,expanded:false,travel:400,...initial},progress=[],settled=[];let stateReads=0;
 const sheet=createViewerMobileDetailSheet({handle,getState:()=>{stateReads++;return state;},onProgress:(...args)=>progress.push(args),
  onSettle:(expanded,metadata)=>{settled.push([expanded,metadata]);state.expanded=expanded;}});
 return {sheet,handle,document,window,state,progress,settled,stateReads:()=>stateReads};
}

test('a dismissible roaming sheet can drag below its summary and closes only on an intentional downward release',()=>{
 const h=harness({dismissible:true,initialProgress:.3});
 h.handle.fire('pointerdown',{clientY:500});h.handle.fire('pointermove',{clientY:560});
 assert(Math.abs(h.progress.at(-1)[0]-.15)<1e-8);
 h.handle.fire('pointerup',{clientY:560});assert.equal(h.settled.at(-1)[1].dismissed,true);
 h.handle.fire('pointerdown',{clientY:500});h.handle.fire('pointerup',{clientY:500});assert.equal(h.settled.at(-1)[1].dismissed,false);
 h.handle.fire('pointerdown',{clientY:500});h.handle.fire('pointermove',{clientY:600});h.handle.fire('pointercancel',{clientY:600});
 assert.equal(h.settled.at(-1)[1].dismissed,false);h.sheet.dispose();
});

test('a touch tap on the handle cannot expand the sheet or leak a model click',()=>{
 const h=harness();h.handle.fire('pointerdown',{pointerType:'touch'});h.handle.fire('pointerup',{pointerType:'touch'});
 const click=h.handle.fire('click',{pointerType:'touch',detail:1});
 assert.equal(h.state.expanded,false);assert.equal(h.settled.at(-1)[0],false);
 assert(click.defaultPrevented);assert(click.propagationStopped);assert.equal(h.handle.captured.size,0);
 h.sheet.dispose();
});

test('drag progress follows the complete sheet travel and release snaps up or down',()=>{
 const h=harness();h.handle.fire('pointerdown',{clientY:500});
 h.handle.fire('pointermove',{clientY:400});
 assert.deepEqual(h.progress.at(-1),[.25,{dragging:true,fromExpanded:false}]);
 h.handle.fire('pointerup',{clientY:400});assert.equal(h.state.expanded,true);
 assert.deepEqual(h.settled.at(-1),[true,{cancelled:false,reason:'release',progress:.25,fromExpanded:false}]);
 h.handle.fire('pointerdown',{clientY:200,pointerId:2});h.handle.fire('pointermove',{clientY:300,pointerId:2});
 assert.deepEqual(h.progress.at(-1),[.75,{dragging:true,fromExpanded:true}]);
 h.handle.fire('pointerup',{clientY:300,pointerId:2});assert.equal(h.state.expanded,false);h.sheet.dispose();
});

test('cancel, lost capture, a second finger and viewport interruptions restore the original state',()=>{
 for(const expanded of [false,true])for(const cause of ['pointercancel','lostpointercapture','second-finger','resize','visual-resize','blur','hidden']){
  const h=harness({expanded});h.handle.fire('pointerdown',{clientY:500});h.handle.fire('pointermove',{clientY:expanded?650:350});
  if(cause==='second-finger')h.document.fire('pointerdown',{pointerId:2,isPrimary:false});
  else if(cause==='visual-resize')h.window.visualViewport.fire('resize');
  else if(cause==='resize'||cause==='blur')h.window.fire(cause);
  else if(cause==='hidden'){h.document.hidden=true;h.document.fire('visibilitychange');}
  else h.handle.fire(cause);
  assert.equal(h.state.expanded,expanded,cause);assert.equal(h.settled.length,1,cause);
  assert.equal(h.settled[0][1].cancelled,true,cause);assert.equal(h.handle.captured.size,0,cause);
  h.handle.fire('pointerup',{clientY:expanded?650:350});assert.equal(h.settled.length,1,cause);h.sheet.dispose();
 }
});

test('keyboard users can expand and fold without a click, while key repeats and disabled handles do nothing',()=>{
 const h=harness();
 for(const [key,expanded]of [['ArrowUp',true],['ArrowDown',false],['Enter',true],[' ',false]]){
  const event=h.handle.fire('keydown',{key});assert.equal(h.state.expanded,expanded,key);
  assert(event.defaultPrevented);assert(event.propagationStopped);assert.equal(h.settled.at(-1)[1].reason,'keyboard');
 }
 const before=h.settled.length;h.handle.fire('keydown',{key:'Enter',repeat:true});assert.equal(h.settled.length,before);
 h.state.enabled=false;h.handle.fire('keydown',{key:'ArrowUp'});assert.equal(h.settled.length,before);
 h.state.enabled=true;h.handle.disabled=true;h.handle.fire('keydown',{key:'Enter'});assert.equal(h.settled.length,before);h.sheet.dispose();
});

test('one pointerdown snapshots travel once, clamps progress and never rereads layout while moving',()=>{
 const h=harness();h.handle.fire('pointerdown',{clientY:500});
 for(const clientY of [450,350,200,-100])h.handle.fire('pointermove',{clientY});
 assert.equal(h.progress.at(-1)[0],1);assert.equal(h.stateReads(),1);
 h.handle.fire('pointermove',{clientY:1000});assert.equal(h.progress.at(-1)[0],0);assert.equal(h.stateReads(),1);
 h.handle.disabled=true;h.handle.fire('pointermove',{clientY:300});
 assert.equal(h.settled.at(-1)[1].reason,'disabled');assert.equal(h.state.expanded,false);h.sheet.dispose();
});

test('a short drag snaps back in both states and tiny travel still requires 24 physical pixels',()=>{
 for(const expanded of [false,true]){
  const h=harness({expanded});h.handle.fire('pointerdown',{clientY:500});
  h.handle.fire('pointermove',{clientY:expanded?540:460});h.handle.fire('pointerup',{clientY:expanded?540:460});
  assert.equal(h.state.expanded,expanded);h.sheet.dispose();
 }
 const h=harness({travel:40});h.handle.fire('pointerdown',{clientY:500});h.handle.fire('pointerup',{clientY:480});
 assert.equal(h.state.expanded,false);h.sheet.dispose();
});

test('invalid pointer inputs and failed capture cannot create partial drags',()=>{
 for(const values of [{isPrimary:false},{button:2},{pointerId:NaN},{clientY:NaN}]){
  const h=harness();h.handle.fire('pointerdown',values);assert.equal(h.progress.length,0);
  assert.equal(h.sheet.cancel(),false);assert.equal(h.settled.length,0);h.sheet.dispose();
 }
 const h=harness();h.handle.setPointerCapture=()=>{throw new Error('capture lost');};h.handle.fire('pointerdown');
 assert.equal(h.progress.length,0);assert.equal(h.sheet.cancel(),false);h.sheet.dispose();
});

test('external cancellation and disposal release capture and all listeners without late state changes',()=>{
 const h=harness();h.handle.fire('pointerdown');h.handle.fire('pointermove',{clientY:300});
 assert.equal(h.sheet.cancel('selection-change'),true);assert.equal(h.state.expanded,false);
 assert.equal(h.settled.at(-1)[1].reason,'selection-change');assert.equal(h.sheet.cancel(),false);
 h.handle.fire('pointerdown');h.handle.fire('pointermove',{clientY:300});h.sheet.dispose();h.sheet.dispose();
 assert.equal(h.handle.captured.size,0);assert.equal(h.state.expanded,false);
 for(const target of [h.handle,h.document,h.window,h.window.visualViewport])for(const listeners of target.listeners.values())assert.equal(listeners.size,0);
 const before=h.settled.length;h.handle.fire('pointerup',{clientY:300});h.handle.fire('keydown',{key:'Enter'});h.window.fire('resize');
 assert.equal(h.settled.length,before);assert.equal(h.sheet.cancel(),false);
});
