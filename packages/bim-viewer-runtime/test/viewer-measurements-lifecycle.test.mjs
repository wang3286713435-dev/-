import test from 'node:test';
import assert from 'node:assert/strict';
import {Group,Matrix4,PerspectiveCamera,Vector3} from 'three';
import {createViewerMeasurements} from '../src/viewer-measurements.mjs';

// These are UI/protocol fixtures, not real IFC or WebGL acceptance models.
class Element extends EventTarget {
  constructor(tag,document){super();this.tagName=tag.toUpperCase();this.ownerDocument=document;this.children=[];this.parentNode=null;this.style={};this.dataset={};this.attributes=new Map();this.hidden=false;this.disabled=false;this.offsetWidth=100;this.offsetHeight=20;this.textContent='';}
  append(...nodes){for(const node of nodes){node.remove();node.parentNode=this;this.children.push(node);}}
  insertBefore(node,before){node.remove();node.parentNode=this;const index=this.children.indexOf(before);if(index<0)this.children.push(node);else this.children.splice(index,0,node);}
  remove(){if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(node=>node!==this);this.parentNode=null;}
  setAttribute(name,value){this.attributes.set(name,String(value));}
  getAttribute(name){return this.attributes.get(name)??null;}
  querySelector(selector){const match=node=>selector.startsWith('#')?node.id===selector.slice(1):node.tagName.toLowerCase()===selector;for(const child of this.children){if(match(child))return child;const nested=child.querySelector(selector);if(nested)return nested;}return null;}
  contains(node){return node===this||this.children.some(child=>child.contains(node));}
  getBoundingClientRect(){return {left:0,top:0,width:100,height:100};}
  getContext(){return null;}
  focus(){this.ownerDocument.activeElement=this;}
}
const settle=()=>new Promise(setImmediate);
const part=localId=>({localId,positions:new Float32Array([0,0,0,1,0,0,0,1,0]),indices:new Uint16Array([0,1,2]),transform:new Matrix4()});
function fixture({readGeometry=async ids=>ids.map(id=>[part(id)]),raycast}={}){
  const made=[],document=new EventTarget();document.activeElement=null;document.defaultView=new EventTarget();
  document.createElement=tag=>{const node=new Element(tag,document);made.push(node);return node;};
  const container=document.createElement('main'),toolbar=document.createElement('nav'),canvas=document.createElement('canvas');canvas.width=100;canvas.height=100;
  const tools=document.createElement('button');tools.id='tools-toggle';toolbar.append(tools);
  const camera=new PerspectiveCamera(60,1,.1,1000);camera.position.set(0,0,10);camera.lookAt(0,0,0);camera.updateMatrixWorld();
  const model={object:new Group(),raycast:raycast??(async config=>({localId:config.mouse.x<55?1:2,representationClass:1,point:new Vector3(config.mouse.x<55?0:1,0,0)})),getItemsGeometry:ids=>readGeometry(ids)};
  const context={ready:true,revisionKey:'revision-A',model,baseModel:model,geometryIds:new Set([1,2]),hiddenIds:new Set(),planes:[],explosion:0,busy:false,
    unit:{status:'BOUND',unit:{metersPerUnit:1},fragmentSha256:'a'.repeat(64)},
    resolveComponent:id=>({key:`semantic-${id}`,name:`Component ${id}`,localIds:[id]})};
  const scene=new Group(),ui=createViewerMeasurements({container,toolbar,document,scene,camera,canvas,getContext:()=>({...context})});ui.syncContext();
  const escape=()=>{const event=new Event('keydown',{cancelable:true});Object.defineProperty(event,'key',{value:'Escape'});document.dispatchEvent(event);};
  const click=text=>{const button=made.find(node=>node.tagName==='BUTTON'&&node.textContent===text);assert(button&&!button.disabled,`${text} must be enabled`);button.dispatchEvent(new Event('click'));};
  return {ui,context,scene,escape,made,click,tap:x=>ui.handleTap({clientX:x,clientY:50})};
}

test('two valid surface taps calculate immediately without per-pick confirmation',async()=>{
  const f=fixture();
  try{
    f.ui.setMode('point-measure');await f.tap(50);
    assert.equal(f.ui.getState().point.points.length,1);assert.equal(f.ui.getState().point.candidate,null);
    await f.tap(60);assert.equal(f.ui.getState().point.result.meters,1);
    assert.equal(f.made.some(node=>node.tagName==='BUTTON'&&/^确认(取点|构件)$/.test(node.textContent)),false);
  }finally{f.ui.dispose();}
});

test('point keep continues measuring with two independent retained segments while a third group can be cancelled',async()=>{
  const f=fixture({raycast:async config=>({localId:config.mouse.x<55?1:2,representationClass:1,point:new Vector3((config.mouse.x-50)/10,0,0)})});
  const viewport=f.made.find(node=>node.tagName==='MAIN');viewport.getBoundingClientRect=()=>({left:0,top:0,width:390,height:700});
  const phonePanel=f.made.find(node=>node.className==='viewer-measure-panel');phonePanel.offsetWidth=288;phonePanel.offsetHeight=180;
  const lines=()=>{const found=[];f.scene.traverse(node=>{if(node.isLine&&node.material?.color?.getHex()===0x2563eb)found.push(node);});return found;};
  try{
    f.ui.setMode('point-measure');await f.tap(30);await f.tap(40);f.click('✓');
    assert.equal(f.ui.getState().mode,'point-measure','keeping a point distance must continue the same measurement mode');
    assert.equal(f.ui.getState().point.points.length,0,'the next pair starts without connecting to the previous endpoints');
    assert.equal(f.ui.getState().retainedPointCount,1);
    const panel=f.made.find(node=>node.className==='viewer-measure-panel'),edge=f.made.find(node=>node.className==='viewer-measure-edge');
    assert.equal(panel.hidden,false);assert.equal(panel.dataset.folded,'false','keeping a result leaves the expanded controls in place');assert.equal(edge.hidden,true);
    f.click('收起');assert.equal(edge.hidden,false,'the folded entry stays reachable');
    edge.dispatchEvent(new Event('click'));assert.equal(panel.dataset.folded,'false','the same edge entry still expands the measurement controls');
    f.click('收起');
    await f.tap(60);await f.tap(80);f.click('收起');f.click('✓');
    assert.equal(panel.dataset.folded,'true','confirming while folded preserves the existing edge state');assert.equal(edge.hidden,false);
    const state=f.ui.getState();assert.equal(state.retainedPointCount,2);assert.equal(lines().length,2);
    assert.deepEqual(state.retainedPointResults.map(result=>result.points),[[[-2,0,0],[-1,0,0]],[[1,0,0],[3,0,0]]]);
    assert.deepEqual(state.retainedPointResults.map(result=>result.meters),[1,2]);
    assert(Object.isFrozen(state.retainedPointResults));assert(Object.isFrozen(state.retainedPointResults[0].points));
    await f.tap(50);assert.equal(f.ui.getState().point.points.length,1);assert.equal(lines().length,2,'a new first point cannot remove either retained segment');
    await f.tap(70);assert.equal(lines().length,3,'the unconfirmed third pair is a separate temporary segment');
    f.click('×');assert.equal(f.ui.getState().mode,'point-measure');assert.equal(f.ui.getState().point.points.length,0);
    assert.equal(f.ui.getState().retainedPointCount,2);assert.equal(lines().length,2,'cancelling the third pair preserves both confirmed segments');
    assert.equal(panel.hidden,false);assert.equal(panel.dataset.folded,'false','cancelling a result leaves expanded controls in place');assert.equal(edge.hidden,true);
    await f.tap(50);await f.tap(70);f.click('收起');f.click('×');
    assert.equal(panel.dataset.folded,'true');assert.equal(edge.hidden,false,'cancelling while folded also preserves the edge entry');assert.equal(f.ui.getState().retainedPointCount,2);
  }finally{f.ui.dispose();}
});

test('retained point segments survive exit and temporary picks but reset, revision, clear and dispose release them',async()=>{
  const f=fixture();
  const blueLines=()=>{let count=0;f.scene.traverse(node=>{if(node.isLine&&node.material?.color?.getHex()===0x2563eb)count++;});return count;};
  const keepPair=async()=>{await f.tap(50);await f.tap(60);f.click('✓');};
  try{
    f.ui.setMode('point-measure');await keepPair();await f.tap(50);f.escape();
    assert.equal(f.ui.getState().mode,'browse');assert.equal(f.ui.getState().point.points.length,0,'exit still removes an unfinished temporary first point');
    assert.equal(f.ui.getState().retainedPointCount,1);assert.equal(blueLines(),1);assert.equal(f.ui.getState().hasMeasurements,true);
    f.ui.setMode('point-measure');assert.equal(blueLines(),1);await f.tap(50);f.click('重置');
    assert.equal(f.ui.getState().retainedPointCount,0);assert.equal(f.ui.getState().point.points.length,0);assert.equal(blueLines(),0);
    await keepPair();f.context.revisionKey='revision-B';f.ui.syncContext();
    assert.equal(f.ui.getState().retainedPointCount,0);assert.equal(blueLines(),0,'a revision change removes retained model-bound distances');
    await keepPair();f.ui.clear();assert.equal(f.ui.getState().retainedPointCount,0);assert.equal(f.ui.getState().hasMeasurements,false);assert.equal(blueLines(),0);
    await keepPair();f.ui.dispose();assert.equal(f.ui.getState().retainedPointCount,0);assert.equal(blueLines(),0);
  }finally{f.ui.dispose();}
});

test('an uncalibrated second component leaves the first selectable and its edge feedback accurate',async()=>{
  const f=fixture();
  try{
    f.context.unit={status:'MISSING'};f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().components.length,1);
    const edge=f.made.find(node=>node.className==='viewer-measure-edge');assert.match(edge.getAttribute('aria-label'),/已选 1\/2/);
  }finally{f.ui.dispose();}
});

test('a failed pick can be retried directly while retaining the accepted first point',async()=>{
  let calls=0;
  const f=fixture({raycast:async config=>{
    if(++calls===2)throw new Error('temporary pick failure');
    return {localId:config.mouse.x<55?1:2,representationClass:1,point:new Vector3(config.mouse.x<55?0:1,0,0)};
  }});
  try{
    f.ui.setMode('point-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().point.points.length,1);assert.equal(f.ui.getState().busy,false);
    await f.tap(60);assert.equal(f.ui.getState().point.result.meters,1);
  }finally{f.ui.dispose();}
});

test('mode choice folds the dock and completed results expose keep/cancel squares with reset and undo semantics',async()=>{
  const f=fixture();
  try{
    f.made.find(node=>node.id==='measurement-toggle').dispatchEvent(new Event('click'));
    assert.equal(f.ui.getState().mode,'browse','the ruler opens a chooser rather than choosing a mode');
    const panel=f.made.find(node=>node.className==='viewer-measure-panel');assert.equal(panel.hidden,false);
    f.click('两点测距');assert.equal(panel.dataset.folded,'true');
    await f.tap(50);await f.tap(60);assert.equal(panel.dataset.folded,'false','completed results reopen a reachable result card');
    const keep=f.made.find(node=>node.getAttribute('aria-label')==='保留本次结果'),cancel=f.made.find(node=>node.getAttribute('aria-label')==='取消本次');
    assert(keep&&cancel);assert.equal(keep.parentNode.hidden,false);
    f.click('✓');assert.equal(f.ui.getState().mode,'point-measure');assert.equal(f.ui.getState().point.result,null);assert.equal(f.ui.getState().retainedPointCount,1);
    f.ui.setMode('point-measure');assert.equal(f.ui.getState().point.points.length,0);assert.equal(f.ui.getState().retainedPointCount,1,'choosing point mode again preserves the confirmed group');
    await f.tap(50);await f.tap(60);f.click('撤销');assert.equal(f.ui.getState().point.points.length,1);assert.equal(f.ui.getState().point.result,null);
    await f.tap(60);f.click('重置');assert.equal(f.ui.getState().point.points.length,0);assert.equal(f.ui.getState().retainedPointCount,0);assert.equal(f.ui.getState().mode,'point-measure');
    await f.tap(50);await f.tap(60);f.click('×');assert.equal(f.ui.getState().mode,'point-measure');assert.equal(f.ui.getState().hasMeasurements,false);
  }finally{f.ui.dispose();}
});

test('clearance keep and cancel still end in browse while preserving confirmed point segments',async t=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'Worker');
  class ProtocolWorker extends EventTarget {
    postMessage(message,transfer){const request=structuredClone(message,{transfer});queueMicrotask(()=>this.dispatchEvent(new MessageEvent('message',{data:{type:'RESULT',jobId:request.jobId,
      result:{status:'CLEAR',distanceWorld:1,points:[[0,0,0],[1,0,0]],diagnostics:{complete:true}}}})));}
    terminate(){}
  }
  Object.defineProperty(globalThis,'Worker',{value:ProtocolWorker,configurable:true,writable:true});
  t.after(()=>{if(previous)Object.defineProperty(globalThis,'Worker',previous);else delete globalThis.Worker;});
  const f=fixture();
  try{
    f.ui.setMode('point-measure');await f.tap(50);await f.tap(60);f.click('✓');
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);f.click('×');
    assert.equal(f.ui.getState().mode,'browse');assert.equal(f.ui.getState().clearance,null);assert.equal(f.ui.getState().retainedPointCount,1);
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);f.click('✓');
    assert.equal(f.ui.getState().mode,'browse');assert.equal(f.ui.getState().clearance.status,'CLEAR');assert.equal(f.ui.getState().retainedPointCount,1);
  }finally{f.ui.dispose();}
});

test('an uncomputable second component and duplicate selection both leave the first ready for an automatic retry',async t=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'Worker');let calculations=0;
  class ProtocolWorker extends EventTarget {
    postMessage(message,transfer){const request=structuredClone(message,{transfer}),status=++calculations===1?'UNRELIABLE':'CLEAR';queueMicrotask(()=>this.dispatchEvent(new MessageEvent('message',{data:{type:'RESULT',jobId:request.jobId,
      result:{status,distanceWorld:status==='CLEAR'?1:null,points:[[0,0,0],[1,0,0]],diagnostics:status==='CLEAR'?{complete:true}:{complete:true,reason:'OPEN_OR_INVALID_SOLID',topologyA:{watertight:true,consistent:true,nonzeroVolume:true,manifoldVertices:true},topologyB:{watertight:false,consistent:true,nonzeroVolume:true,manifoldVertices:false}}}}})));}
    terminate(){}
  }
  Object.defineProperty(globalThis,'Worker',{value:ProtocolWorker,configurable:true,writable:true});
  t.after(()=>{if(previous)Object.defineProperty(globalThis,'Worker',previous);else delete globalThis.Worker;});
  const f=fixture();
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().clearance.status,'UNRELIABLE');assert.equal(f.ui.getState().components.length,1);assert.equal(f.ui.getState().busy,false);
    await f.tap(50);assert.equal(calculations,1);assert.equal(f.ui.getState().components.length,1);
    await f.tap(60);assert.equal(calculations,2);assert.equal(f.ui.getState().clearance.status,'CLEAR');assert.equal(f.ui.getState().components.length,2);
    assert.equal(f.ui.getState().clearance.label,'净距 1.000 m');
  }finally{f.ui.dispose();}
});

test('a first component with unreadable geometry is released so the next tap can select a new first component',async()=>{
  const f=fixture({readGeometry:async ids=>ids.map(id=>id===1?[]:[part(id)])});
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().components.length,0,'an invalid first component must not be retained');
    assert(f.made.some(node=>node.className==='viewer-measure-notice'&&/第一.*重新选择第一/.test(node.textContent)));
    await f.tap(60);assert.deepEqual(f.ui.getState().components.map(x=>x.key),['semantic-2']);
  }finally{f.ui.dispose();}
});

test('an unreadable second component retains the readable first and immediately accepts another second pick',async()=>{
  const f=fixture({readGeometry:async ids=>ids.map(id=>id===2?[]:[part(id)])});
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().busy,false);assert.deepEqual(f.ui.getState().components.map(x=>x.key),['semantic-1']);
    assert(f.made.some(node=>node.className==='viewer-measure-notice'&&/第二.*已保留第一个.*直接选择另一个/.test(node.textContent)));
    await f.tap(60);assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().clearance.status,'UNAVAILABLE');
    assert.deepEqual(f.ui.getState().components.map(x=>x.key),['semantic-1'],'a second failed read remains retryable without clearing the first');
  }finally{f.ui.dispose();}
});

test('kernel diagnostics identifying invalid first geometry release it even when the second is valid',async t=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'Worker');
  class ProtocolWorker extends EventTarget {
    postMessage(message,transfer){const request=structuredClone(message,{transfer});queueMicrotask(()=>this.dispatchEvent(new MessageEvent('message',{data:{type:'RESULT',jobId:request.jobId,
      result:{status:'UNRELIABLE',distanceWorld:null,points:null,diagnostics:{complete:true,reason:'OPEN_OR_INVALID_SOLID',topologyA:{watertight:false,consistent:true,nonzeroVolume:true,manifoldVertices:false},topologyB:{watertight:true,consistent:true,nonzeroVolume:true,manifoldVertices:true}}}}})));}
    terminate(){}
  }
  Object.defineProperty(globalThis,'Worker',{value:ProtocolWorker,configurable:true,writable:true});
  t.after(()=>{if(previous)Object.defineProperty(globalThis,'Worker',previous);else delete globalThis.Worker;});
  const f=fixture();
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().components.length,0);
    assert(f.made.some(node=>node.className==='viewer-measure-notice'&&/第一个构件几何不可用.*重新选择第一个/.test(node.textContent)));
    await f.tap(60);assert.deepEqual(f.ui.getState().components.map(x=>x.key),['semantic-2']);
  }finally{f.ui.dispose();}
});

test('a worker result without reliable failure attribution resets the pair rather than retaining a possibly invalid first',async t=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'Worker');
  class ProtocolWorker extends EventTarget {
    postMessage(message,transfer){const request=structuredClone(message,{transfer});queueMicrotask(()=>this.dispatchEvent(new MessageEvent('message',{data:{type:'RESULT',jobId:request.jobId,
      result:{status:'UNRELIABLE',distanceWorld:null,points:null,diagnostics:{complete:false,reason:'SELF_INTERSECTION_OR_UNION_UNVERIFIED'}}}})));}
    terminate(){}
  }
  Object.defineProperty(globalThis,'Worker',{value:ProtocolWorker,configurable:true,writable:true});
  t.after(()=>{if(previous)Object.defineProperty(globalThis,'Worker',previous);else delete globalThis.Worker;});
  const f=fixture();
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);await f.tap(60);
    assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().components.length,0);
    assert.equal(f.ui.getState().hasMeasurements,false,'failure diagnostics alone are not a retained measurement');
    assert(f.made.some(node=>node.className==='viewer-measure-notice'&&/无法确定.*重新选择第一个/.test(node.textContent)));
    await f.tap(60);assert.deepEqual(f.ui.getState().components.map(x=>x.key),['semantic-2']);
  }finally{f.ui.dispose();}
});

test('reset and mode changes cancel an old geometry job without letting its late result overwrite new picks',async()=>{
  let release;
  const f=fixture({readGeometry:()=>new Promise(resolve=>{release=resolve;})});
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);const old=f.tap(60);await settle();assert.equal(f.ui.getState().busy,true);
    f.click('重置');assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().components.length,0);
    f.ui.setMode('point-measure');await f.tap(50);assert.equal(f.ui.getState().point.points.length,1);
    release([[part(1)]]);await old;await settle();
    assert.equal(f.ui.getState().mode,'point-measure');assert.equal(f.ui.getState().busy,false);assert.equal(f.ui.getState().point.points.length,1);assert.equal(f.ui.getState().clearance,null);
  }finally{f.ui.dispose();}
});

test('a stale geometry read clears its own busy state without publishing a stale result',async()=>{
  let release;const f=fixture({readGeometry:()=>new Promise(resolve=>{release=resolve;})});
  try{
    f.ui.setMode('clearance-measure');await f.tap(50);const second=f.tap(60);await settle();
    assert.equal(f.ui.getState().busy,true);assert.equal(typeof release,'function');
    f.context.revisionKey='revision-B';release([[part(1)]]);await second;await settle();
    assert.equal(f.ui.getState().busy,false,'discarding a stale result must also release the job-owned busy state');
    assert.equal(f.ui.getState().clearance,null);
  }finally{f.ui.dispose();}
});

test('mode changes cancel unfinished point transactions while preserving a completed measurement',async()=>{
  const f=fixture();
  try{
    f.ui.setMode('point-measure');await f.tap(50);assert.equal(f.ui.getState().point.points.length,1);
    f.ui.setMode('browse');assert.equal(f.ui.getState().point.candidate,null);assert.equal(f.ui.getState().point.points.length,0);
    f.ui.setMode('point-measure');await f.tap(50);assert.equal(f.ui.getState().point.points.length,1);
    f.ui.setMode('clearance-measure');assert.equal(f.ui.getState().point.points.length,0,'one confirmed point is still an unfinished transaction');
    f.ui.setMode('point-measure');for(const x of [50,60])await f.tap(x);
    assert.equal(f.ui.getState().point.result.meters,1);f.ui.setMode('browse');
    assert.equal(f.ui.getState().point.result.meters,1);assert.equal(f.ui.getState().point.points.length,2);
  }finally{f.ui.dispose();}
});

test('Escape cancels unfinished point transactions while preserving a completed measurement',async()=>{
  const f=fixture();
  try{
    f.ui.setMode('point-measure');await f.tap(50);f.escape();assert.equal(f.ui.getState().point.candidate,null);assert.equal(f.ui.getState().point.points.length,0);
    f.ui.setMode('point-measure');await f.tap(50);f.escape();assert.equal(f.ui.getState().point.points.length,0);
    f.ui.setMode('point-measure');for(const x of [50,60])await f.tap(x);
    const completed=f.ui.getState().point.result;f.escape();assert.equal(f.ui.getState().point.result.meters,completed.meters);assert.equal(f.ui.getState().point.points.length,2);
  }finally{f.ui.dispose();}
});

test('containment diagnostics do not render a green closest-point clearance line',async t=>{
  const previous=Object.getOwnPropertyDescriptor(globalThis,'Worker');
  class ProtocolWorker extends EventTarget {
    postMessage(message,transfer){const request=structuredClone(message,{transfer});queueMicrotask(()=>this.dispatchEvent(new MessageEvent('message',{data:{type:'RESULT',jobId:request.jobId,
      result:{status:'CONTAINMENT',distanceWorld:null,points:[[0,0,0],[1,0,0]],diagnostics:{surfaceDistanceWorld:1}}}})));}
    terminate(){}
  }
  Object.defineProperty(globalThis,'Worker',{value:ProtocolWorker,configurable:true,writable:true});
  t.after(()=>{if(previous)Object.defineProperty(globalThis,'Worker',previous);else delete globalThis.Worker;});
  const f=fixture();
  try{
    f.ui.setMode('clearance-measure');for(const x of [50,60])await f.tap(x);await settle();
    assert.equal(f.ui.getState().clearance?.status,'CONTAINMENT','the fixture must reach an unavailable diagnostic result');
    assert.equal(f.ui.getState().busy,false);
    assert.equal(f.ui.getState().components.length,0,'pair-level containment cannot identify a valid first component to retain');
    assert(f.made.some(node=>node.tagName==='P'&&/无法确定.*重新选择第一个构件/.test(node.textContent)),'an unavailable pair must return directly to selecting a first component');
    const green=[];f.scene.traverse(node=>{if(node.isLine&&node.material?.color?.getHex()===0x16a34a)green.push(node);});
    assert.equal(green.length,0,'an unavailable containment distance must not become a clearance graphic');
  }finally{f.ui.dispose();}
});

test('three-point angle uses the second model point, preserves finished measurements and clears on revision changes',async()=>{
 const vertex=[1_000_000,1_000_000,0];
 const picks=new Map([[20,[vertex[0]+2,vertex[1],0]],[40,vertex],[50,vertex],[60,[vertex[0],vertex[1]+3,0]],[80,[vertex[0]-4,vertex[1],0]]]);
 const f=fixture({raycast:async({mouse})=>({localId:1,representationClass:1,point:new Vector3(...picks.get(mouse.x))})});
 const angleLabel=()=>f.made.find(node=>node.parentNode&&node.className==='viewer-measure-label'&&node.textContent==='角度 90.00°');
 try{
  f.click('两点测距');await f.tap(20);await f.tap(40);f.click('✓');
  f.context.unit={status:'MISSING'};
  f.click('三点角度');await f.tap(20);
  assert(f.made.some(node=>/第 2 点.*顶点/.test(node.textContent)));
  await f.tap(20);assert.equal(f.ui.getState().angle.points.length,1,'a coincident vertex must not advance the tool');
  await f.tap(40);await f.tap(50);assert.equal(f.ui.getState().angle.points.length,2,'a coincident third point must be retryable');
  await f.tap(60);assert.equal(f.ui.getState().angle.result.degrees,90);assert(angleLabel());
  f.click('撤销');assert.equal(f.ui.getState().angle.result,null);assert.equal(f.ui.getState().angle.points.length,2);
  await f.tap(80);assert.equal(f.ui.getState().angle.result.degrees,180);
  f.click('✓');assert.equal(f.ui.getState().mode,'angle-measure');assert.equal(f.ui.getState().retainedAngleResults.length,1);
  await f.tap(20);await f.tap(40);await f.tap(60);f.click('×');
  assert.equal(f.ui.getState().retainedAngleResults.length,1,'cancel must leave the confirmed angle in place');
  assert.equal(f.ui.getState().retainedPointCount,1,'angle mode must preserve a confirmed two-point distance');
  await f.tap(20);f.escape();assert.equal(f.ui.getState().angle.points.length,0);
  assert.equal(f.ui.getState().retainedAngleResults.length,1);
  f.context.revisionKey='revision-B';f.ui.syncContext();assert.equal(f.ui.getState().hasMeasurements,false);
  f.click('三点角度');await f.tap(20);f.click('重置');assert.equal(f.ui.getState().hasMeasurements,false);
 }finally{f.ui.dispose();}
});

test('outline area closes an ordered real-model selection, rejects crossed edges and retains only accepted results',async()=>{
 const origin=[1_000_000,2_000_000,0];
 const offsets=new Map([[20,[0,0,0]],[40,[3000,0,0]],[50,[0,4000,0]],[60,[3000,4000,0]],[80,[0,4000,0]]]);
 const f=fixture({raycast:async({mouse})=>({localId:1,representationClass:1,point:new Vector3(...offsets.get(mouse.x).map((v,i)=>v+origin[i]))})});
 const close=()=>f.made.find(node=>node.tagName==='BUTTON'&&node.textContent==='闭合计算');
 const lines=()=>{const found=[];f.scene.traverse(node=>{if(node.isLine&&node.material?.color?.getHex()===0xb45309)found.push(node);});return found;};
 try{
  f.context.unit={status:'BOUND',unit:{metersPerUnit:0.001}};
  f.click('围合面积');await f.tap(20);await f.tap(40);
  assert(close().disabled,'a two-point contour cannot be closed');
  await f.tap(80);await f.tap(60);f.click('闭合计算');
  assert.equal(f.ui.getState().area.result,null);
  assert(f.made.some(node=>/边界交叉/.test(node.textContent)));
  f.click('撤销');f.click('撤销');await f.tap(60);await f.tap(80);
  f.context.unit={status:'MISSING'};f.click('闭合计算');
  assert.equal(f.ui.getState().area.result,null);assert(f.made.some(node=>/模型单位未校准/.test(node.textContent)));
  f.context.unit={status:'BOUND',unit:{metersPerUnit:0.001}};f.click('闭合计算');
  assert.ok(Math.abs(f.ui.getState().area.result.squareMeters-12)<1e-10);
  assert(f.made.some(node=>node.parentNode&&node.className==='viewer-measure-label'&&node.textContent==='面积 12.000 m²'));
  assert.equal(lines()[0].geometry.attributes.position.count,5,'the fourth edge must close the visible outline');
  f.click('✓');assert.equal(f.ui.getState().mode,'area-measure');assert.equal(f.ui.getState().area.points.length,0);
  await f.tap(20);await f.tap(40);await f.tap(60);f.click('闭合计算');f.click('×');
  assert.equal(f.ui.getState().retainedAreaResults.length,1);assert.equal(lines().length,1);
  f.context.revisionKey='revision-B';f.ui.syncContext();assert.equal(lines().length,0);assert.equal(f.ui.getState().hasMeasurements,false);
 }finally{f.ui.dispose();}
});
