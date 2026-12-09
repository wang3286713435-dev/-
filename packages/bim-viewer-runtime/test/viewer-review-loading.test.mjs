import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerReviewLoading} from '../src/viewer-review-loading.mjs';

class Element{
 constructor(tag,document){this.tagName=tag;this.ownerDocument=document;this.children=[];this.parentNode=null;this.listeners=new Map();this.attributes=new Map();this.hidden=false;this.open=false;this.showModalCalls=0;this._text='';}
 append(...nodes){for(const node of nodes){node.parentNode=this;this.children.push(node);}}
 remove(){if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(node=>node!==this);this.parentNode=null;}
 set textContent(value){this._text=String(value);}get textContent(){return this._text+this.children.map(node=>node.textContent).join('');}
 setAttribute(name,value){this.attributes.set(name,String(value));}getAttribute(name){return this.attributes.get(name);}
 addEventListener(type,listener){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(listener);}removeEventListener(type,listener){this.listeners.get(type)?.delete(listener);}
 fire(type){const event={type,target:this,preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.stopped=true;}};for(const listener of this.listeners.get(type)??[])listener(event);return event;}
 showModal(){this.open=true;this.showModalCalls++;this.ownerDocument.topLayer.add(this);this.children.at(-1)?.focus();}
 close(){this.open=false;this.ownerDocument.topLayer.delete(this);this.fire('close');}
 focus(){this.ownerDocument.activeElement=this;}
 closest(){for(let node=this;node;node=node.parentNode)if(node.inert||node.hidden)return node;return null;}
}
const flush=()=>new Promise(setImmediate);
function fixture(){
 let sequence=0;const frames=new Map(),timers=new Map(),listeners=new Map();
 const document={visibilityState:'visible',topLayer:new Set(),createElement:tag=>new Element(tag,document),addEventListener(type,fn){if(!listeners.has(type))listeners.set(type,new Set());listeners.get(type).add(fn);},removeEventListener(type,fn){listeners.get(type)?.delete(fn);},defaultView:{requestAnimationFrame(fn){const id=++sequence;frames.set(id,fn);return id;},cancelAnimationFrame:id=>frames.delete(id),setTimeout(fn,ms){const id=++sequence;timers.set(id,{fn,ms});return id;},clearTimeout:id=>timers.delete(id)}};
 document.body=document.createElement('body');const inertApp=document.createElement('main');inertApp.inert=true;document.body.append(inertApp);
 const loading=createViewerReviewLoading({container:document.body,document}),hud=document.body.children[1];
 return {loading,document,hud,inertApp,frames,timers,listeners,
  frame(){const[id,callback]=frames.entries().next().value;frames.delete(id);callback(16);},
  timeout(){const[id,{fn}]=timers.entries().next().value;timers.delete(id);fn();},
  hide(){document.visibilityState='hidden';for(const fn of listeners.get('visibilitychange')??[])fn();},
 };
}

test('independent viewpoint HUD is visible immediately and resolves paint only after two browser frames',async()=>{
 const f=fixture(),ticket=f.loading.start();let painted=false;ticket.painted.then(()=>painted=true);
 try{
  assert.equal(f.hud.hidden,false);assert.match(f.hud.textContent,/正在加载视点/);assert.equal(f.hud.parentNode,f.document.body);assert.equal(f.inertApp.inert,true);assert.equal(f.hud.getAttribute('aria-busy'),'true');assert.equal(painted,false);
  f.frame();await flush();assert.equal(painted,false);assert.equal(f.frames.size,1);
  f.frame();await ticket.painted;assert.equal(painted,true);assert.equal(f.frames.size,0);assert.equal(f.timers.size,0);
  ticket.setPhase('正在恢复视点…');assert.match(f.hud.textContent,/正在加载视点.*正在恢复视点/);assert.equal(f.hud.hidden,false);
  ticket.finish();assert.equal(f.hud.hidden,true);assert.equal(f.hud.getAttribute('aria-busy'),'false');
 }finally{f.loading.dispose();}
});

test('aborting while awaiting paint removes the HUD and stale frame callbacks cannot revive it',async()=>{
 const f=fixture(),controller=new AbortController(),ticket=f.loading.start({signal:controller.signal}),late=[...f.frames.values()];
 const rejected=assert.rejects(ticket.painted,{name:'AbortError'});controller.abort();await rejected;
 try{assert.equal(f.hud.hidden,true);assert.equal(f.frames.size,0);assert.equal(f.timers.size,0);for(const callback of late)callback(16);assert.equal(f.hud.hidden,true);assert.equal(f.frames.size,0);}
 finally{f.loading.dispose();}
});

test('hidden tabs and a bounded two-second paint failure cancel before restore work can start',async()=>{
 for(const action of ['hide','timeout']){
  const f=fixture();let cancelled=0;const ticket=f.loading.start({onCancel:()=>cancelled++}),rejected=assert.rejects(ticket.painted,{name:'AbortError'});
  try{assert.equal([...f.timers.values()][0].ms,2_000);f[action]();await rejected;assert.equal(cancelled,1);assert.equal(f.hud.hidden,true);assert.equal(f.frames.size,0);assert.equal(f.timers.size,0);}
  finally{f.loading.dispose();}
 }
});

test('the cancel button remains outside the inert viewer and aborts the active operation after paint',async()=>{
 const f=fixture(),controller=new AbortController(),ticket=f.loading.start({signal:controller.signal,onCancel:error=>controller.abort(error)});
 try{f.frame();f.frame();await ticket.painted;const cancel=f.hud.children[2];assert.equal(cancel.getAttribute('aria-label'),'取消加载视点');cancel.fire('click');assert.equal(controller.signal.aborted,true);assert.equal(f.hud.hidden,true);}
 finally{f.loading.dispose();}
});

test('native modal top-layer feedback survives fullscreen plus app inert and click or Escape cancellation restores focus after rollback',async()=>{
 for(const action of ['click','escape']){
  const f=fixture(),controller=new AbortController(),trigger=f.document.createElement('button');f.inertApp.append(trigger);f.inertApp.inert=false;trigger.focus();f.document.fullscreenElement=f.inertApp;
  const ticket=f.loading.start({signal:controller.signal,onCancel:error=>controller.abort(error)});
  try{
   assert.equal(f.hud.tagName,'dialog');assert.equal(f.hud.showModalCalls,1);assert.equal(f.hud.open,true);assert.equal(f.document.topLayer.has(f.hud),true);assert.equal(f.document.activeElement,f.hud.children[2]);
   f.inertApp.inert=true;f.frame();f.frame();await ticket.painted;assert.equal(f.document.fullscreenElement,f.inertApp);assert.equal(f.document.topLayer.has(f.hud),true);
   const event=action==='click'?f.hud.children[2].fire('click'):f.hud.fire('cancel');assert.equal(event.defaultPrevented,true);assert.equal(controller.signal.aborted,true);assert.equal(f.hud.open,false);assert.equal(f.hud.hidden,true);assert.equal(f.document.topLayer.has(f.hud),false);assert.equal(f.document.fullscreenElement,f.inertApp);
   await flush();assert.notEqual(f.document.activeElement,trigger,'An inert trigger must not be force-focused while rollback is running');
   f.inertApp.inert=false;ticket.finish();await flush();assert.equal(f.document.activeElement,trigger);assert.equal(f.frames.size,0);assert.equal(f.timers.size,0);
  }finally{f.loading.dispose();}
  assert.equal([...f.hud.listeners.values()].reduce((sum,set)=>sum+set.size,0),0);
 }
});

test('an old ticket cannot hide newer feedback and disposal cleans pending paint plus DOM listeners',async()=>{
 const f=fixture(),first=f.loading.start(),firstRejected=assert.rejects(first.painted,{name:'AbortError'}),second=f.loading.start();await firstRejected;
 const secondRejected=assert.rejects(second.painted,{name:'AbortError'});first.finish();assert.equal(f.hud.hidden,false);f.loading.dispose();await secondRejected;
 assert.equal(f.document.body.children.length,1);assert.equal(f.frames.size,0);assert.equal(f.timers.size,0);assert.equal([...f.listeners.values()].reduce((sum,set)=>sum+set.size,0),0);assert.equal(f.hud.children[2].listeners.get('click').size,0);
});
