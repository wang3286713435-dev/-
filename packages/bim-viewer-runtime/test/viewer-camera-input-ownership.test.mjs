import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
import {PerspectiveCamera,Vector3} from 'three';
import {captureCameraPose,hasCameraPoseChanged} from '../src/viewer-camera-pose.mjs';

const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
test('the mounted render loop continues orbit damping and freezes it while another input owner is active',()=>{
  const start=source.indexOf('const renderLoop = new ViewerRenderLoop({'),from=source.indexOf('  update:',start),to=source.indexOf('\n  render:',from);
  assert(start>=0&&from>start&&to>from);let calls=0;
  const camera=new PerspectiveCamera(),target=new Vector3();
  const context=vm.createContext({camera,captureCameraPose,hasCameraPoseChanged,roamControls:null,explosionBusy:false,sectionDragging:false,cancelLineSection:null,controls:{target,enabled:true,update(){calls++;camera.position.x+=.1;return true;}}});
  const expression=source.slice(from+'  update:'.length,to).trim().replace(/,$/,'');vm.runInContext('globalThis.update=('+expression+');',context);
  assert.equal(context.update(),true,'the render loop continues when damping actually moves the camera');assert.equal(calls,1);
  for(const key of ['explosionBusy','sectionDragging','cancelLineSection']){context[key]=true;assert.equal(context.update(),false);assert.equal(calls,1);context[key]=key==='cancelLineSection'?null:false;}
  context.controls.enabled=false;assert.equal(context.update(),false);assert.equal(calls,1);
  let walks=0;context.performance={now:()=>100};context.roamControls={isActive:()=>true,update(now){assert.equal(now,100);walks++;return true;}};
  assert.equal(context.update(),true);assert.equal(walks,1);assert.equal(calls,1,'walking must never run Orbit damping in the same frame');
});

test('intermediate orbit reset notifications cannot publish a transient camera while section input is owned',()=>{
  const start=source.indexOf('const controlsChanged = () => {'),end=source.indexOf('\ncontrols.addEventListener(',start);assert(start>=0&&end>start);const events=[];
  const camera=new PerspectiveCamera(),target=new Vector3();
  const context=vm.createContext({camera,controls:{target},captureCameraPose,hasCameraPoseChanged,lastSubmittedCameraPose:null,sectionCameraResetting:false,reviewRestoring:false,explosionBusy:false,sectionDragging:true,cancelLineSection:null,syncDynamicCameraClipping(){events.push('clip');},emitViewerState(){events.push('state');},fragmentsRefresh:{update(){events.push('sdk');}},renderLoop:{request(){events.push('render');}}});
  vm.runInContext(source.slice(start,end)+'\nglobalThis.changed=controlsChanged;',context);context.changed();assert.deepEqual(events,[]);
  context.sectionDragging=false;context.cancelLineSection=()=>{};context.changed();assert.deepEqual(events,[]);
  context.cancelLineSection=null;context.sectionCameraResetting=true;context.changed();assert.deepEqual(events,[]);
  context.sectionCameraResetting=false;context.reviewRestoring=true;context.changed();assert.deepEqual(events,[]);
  context.reviewRestoring=false;context.changed();assert.deepEqual(events,['clip','state','sdk','render']);
});
