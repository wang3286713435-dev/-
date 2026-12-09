import test from 'node:test';
import assert from 'node:assert/strict';
import {PerspectiveCamera,TOUCH} from 'three';
import {OrbitControls} from 'three/examples/jsm/controls/OrbitControls.js';
import {createViewerNavigationPreference} from '../src/viewer-navigation-preference.mjs';

// Real installed control math, with a tiny event surface and no WebGL/model.
class Surface extends EventTarget{
 constructor(document){super();this.ownerDocument=document;this.style={};this.clientWidth=640;this.clientHeight=480;this.captures=new Set();}
 getRootNode(){return this.ownerDocument;}
 getBoundingClientRect(){return {left:0,top:0,width:640,height:480};}
 setPointerCapture(id){this.captures.add(id);}releasePointerCapture(id){this.captures.delete(id);}
}
function pointer(target,type,id,x,y,pointerType='mouse'){
 const event=new Event(type,{cancelable:true});Object.assign(event,{pointerId:id,pointerType,clientX:x,clientY:y,pageX:x,pageY:y,button:0,buttons:type==='pointerup'?0:1,ctrlKey:false,metaKey:false,shiftKey:false});target.dispatchEvent(event);
}
const pose=(camera,controls)=>[...camera.position.toArray(),...controls.target.toArray(),camera.zoom];
const difference=(a,b)=>Math.max(...a.map((n,i)=>Math.abs(n-b[i])));
function fixture(){
 const document=new EventTarget(),surface=new Surface(document),camera=new PerspectiveCamera(42,640/480,.01,1000);camera.position.set(0,0,10);
 const controls=new OrbitControls(camera,surface);controls.enableDamping=true;controls.dampingFactor=.075;controls.touches.ONE=TOUCH.ROTATE;controls.touches.TWO=TOUCH.DOLLY_PAN;
 const input=new EventTarget();input.checked=false;
 const preference=createViewerNavigationPreference({controls,camera,input,storage:{getItem:()=>null,setItem(){}},requestRender(){}});
 return {document,surface,camera,controls,preference,dispose(){preference.dispose();controls.dispose();}};
}
function mouseDrag(f){pointer(f.surface,'pointerdown',1,160,160);pointer(f.document,'pointermove',1,240,210);pointer(f.document,'pointerup',1,240,210);}
function settle(f){for(let n=0;n<30;n++)f.controls.update();}

test('real OrbitControls default-off mouse release has no tail, while opt-in damping moves and switching off retains the current pose',()=>{
 const f=fixture();try{
  const initial=pose(f.camera,f.controls);mouseDrag(f);const released=pose(f.camera,f.controls);assert(difference(initial,released)>1e-4);settle(f);assert(difference(released,pose(f.camera,f.controls))<1e-8);
  f.preference.setInertia(true);mouseDrag(f);const moving=pose(f.camera,f.controls);f.controls.update();assert(difference(moving,pose(f.camera,f.controls))>1e-5);
  const stopped=pose(f.camera,f.controls);f.preference.setInertia(false);assert(difference(stopped,pose(f.camera,f.controls))<1e-8);settle(f);assert(difference(stopped,pose(f.camera,f.controls))<1e-8);
 }finally{f.dispose();}
});

test('real OrbitControls single-touch rotation and two-touch dolly-pan stop at their released poses with default inertia off',()=>{
 const f=fixture();try{
  pointer(f.surface,'pointerdown',11,150,150,'touch');pointer(f.document,'pointermove',11,210,180,'touch');pointer(f.document,'pointerup',11,210,180,'touch');
  const rotated=pose(f.camera,f.controls);settle(f);assert(difference(rotated,pose(f.camera,f.controls))<1e-8);
  pointer(f.surface,'pointerdown',21,150,150,'touch');pointer(f.surface,'pointerdown',22,230,150,'touch');pointer(f.document,'pointermove',21,120,180,'touch');pointer(f.document,'pointermove',22,280,180,'touch');pointer(f.document,'pointerup',21,120,180,'touch');pointer(f.document,'pointerup',22,280,180,'touch');
  const released=pose(f.camera,f.controls);assert(difference(rotated,released)>1e-4);settle(f);assert(difference(released,pose(f.camera,f.controls))<1e-8);
 }finally{f.dispose();}
});
