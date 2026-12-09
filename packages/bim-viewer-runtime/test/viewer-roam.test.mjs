import test from 'node:test';
import assert from 'node:assert/strict';
import {PerspectiveCamera,Vector3} from 'three';
import {createViewerRoam} from '../src/viewer-roam.mjs';

class Node extends EventTarget {
  constructor(tag,document){super();this.tagName=tag.toUpperCase();this.ownerDocument=document;this.children=[];this.dataset={};this.attrs=new Map();this.style={setProperty(){}};this.captured=new Set();const c=new Set();this.classList={add:(n)=>c.add(n),remove:n=>c.delete(n),contains:n=>c.has(n)};}
  append(...nodes){for(const n of nodes){n.parentNode=this;this.children.push(n);}}
  remove(){if(this.parentNode)this.parentNode.children=this.parentNode.children.filter(n=>n!==this);}
  setAttribute(k,v){this.attrs.set(k,String(v));}getAttribute(k){return this.attrs.get(k)??null;}
  getBoundingClientRect(){return {left:0,top:0,width:this.tagName==='BUTTON'?120:800,height:this.tagName==='BUTTON'?120:600};}
  setPointerCapture(id){this.captured.add(id);}hasPointerCapture(id){return this.captured.has(id);}releasePointerCapture(id){this.captured.delete(id);}
  focus(){this.ownerDocument.activeElement=this;}
}
function fire(target,type,props={}){const event=new Event(type,{cancelable:true});for(const [k,v]of Object.entries(props))Object.defineProperty(event,k,{value:v});target.dispatchEvent(event);return event;}
function fixture(touch=false,options={}){
  const document=new Node('document');document.ownerDocument=document;document.documentElement=new Node('html',document);document.defaultView=new Node('window',document);document.createElement=t=>new Node(t,document);
  const root=document.createElement('div'),container=document.createElement('div'),canvas=document.createElement('canvas'),button=document.createElement('button');root.append(button,container);container.append(canvas);
  const calls=[],camera=new PerspectiveCamera(),controls={target:new Vector3(0,2,-10),enabled:true};camera.position.set(0,2,0);camera.lookAt(controls.target);
  canvas.requestPointerLock=()=>{calls.push('pointer');document.pointerLockElement=canvas;fire(document,'pointerlockchange');return Promise.resolve();};
  document.exitPointerLock=()=>{document.pointerLockElement=null;fire(document,'pointerlockchange');};
  root.requestFullscreen=()=>{calls.push('fullscreen');document.fullscreenElement=root;fire(document,'fullscreenchange');return Promise.resolve();};
  document.exitFullscreen=()=>{document.fullscreenElement=null;fire(document,'fullscreenchange');return Promise.resolve();};
  const roam=createViewerRoam({root,container,canvas,button,camera,controls,document,isTouch:()=>touch,getMetersPerUnit:()=>1,requestRender(){},onCameraChange(){},onChange(){},...options});
  return {document,root,container,canvas,button,camera,controls,calls,roam};
}
const child=(node,cls)=>node.children.find(n=>n.className===cls);

test('a locked desktop short press picks the view center and exposes the pointer without exiting roaming',()=>{
 const picks=[],f=fixture(false,{onPick:point=>picks.push(point)});fire(f.button,'click');
 fire(f.canvas,'pointerdown',{pointerId:7,button:0,clientX:123,clientY:132});
 fire(f.canvas,'pointerup',{pointerId:7,button:0,clientX:123,clientY:132});
 assert.deepEqual(picks,[{clientX:400,clientY:300}]);
 assert.equal(f.roam.isActive(),true);assert.equal(f.document.pointerLockElement,null);assert.equal(f.roam.getState().cursorVisible,true);f.roam.dispose();
});

test('touch roaming accepts only a short single tap and rejects drag, long press, multi-touch and interruptions',()=>{
 for(const gesture of ['tap','drag','long','second','joystick','cancel','capture','blur']){
  let clock=0;const picks=[],f=fixture(true,{now:()=>clock,onPick:p=>picks.push(p)});fire(f.button,'click');
  const p={pointerId:8,button:0,pointerType:'touch',clientX:600,clientY:300};
  fire(f.canvas,'pointerdown',p);
  if(gesture==='drag'){fire(f.canvas,'pointermove',{...p,clientX:630});fire(f.canvas,'pointermove',p);}
  if(gesture==='long')clock=501;
  if(gesture==='second')fire(f.document,'pointerdown',{...p,pointerId:9,isPrimary:false});
  if(gesture==='joystick')fire(child(child(f.container,'viewer-roam-ui'),'viewer-roam-joystick'),'pointerdown',{...p,pointerId:9,clientX:60,clientY:20});
  if(gesture==='cancel')fire(f.canvas,'pointercancel',p);
  if(gesture==='capture')fire(f.canvas,'lostpointercapture',p);
  if(gesture==='blur')fire(f.document.defaultView,'blur');
  fire(f.canvas,'pointerup',p);fire(f.canvas,'click',p);
  assert.equal(picks.length,gesture==='tap'?1:0,gesture);assert(f.roam.isActive());f.roam.dispose();
 }
});

test('locked relative mouse travel cancels a pick even when native client coordinates stay fixed',()=>{
 const picks=[],f=fixture(false,{onPick:p=>picks.push(p)});fire(f.button,'click');
 const p={pointerId:12,button:0,clientX:120,clientY:90};fire(f.canvas,'pointerdown',p);
 fire(f.document,'mousemove',{movementX:20,movementY:0});fire(f.document,'mousemove',{movementX:-20,movementY:0});
 fire(f.canvas,'pointerup',p);assert.equal(picks.length,0);assert(f.roam.isActive());assert.equal(f.roam.getState().cursorVisible,false);
 fire(f.canvas,'pointerdown',{...p,button:1});assert(f.roam.getState().cursorVisible);
 fire(f.canvas,'pointerdown',p);fire(f.canvas,'pointerup',p);assert.deepEqual(picks,[{clientX:120,clientY:90}]);f.roam.dispose();
});

test('desktop entry locks before fullscreen, WASD walks, middle exposes the pointer, and Escape restores Orbit',async()=>{
  const f=fixture();fire(f.button,'click');await Promise.resolve();
  assert.deepEqual(f.calls,['pointer','fullscreen']);assert.equal(f.roam.isActive(),true);assert.equal(f.controls.enabled,false);assert.equal(f.button.getAttribute('aria-pressed'),'true');
  fire(f.document,'keydown',{code:'KeyW',key:'w'});f.roam.update(0);f.roam.update(100);assert(f.camera.position.z<0);assert.equal(f.camera.position.y,2);
  const old=f.camera.quaternion.clone();fire(f.document,'mousemove',{movementX:50,movementY:-20});f.roam.update(120);assert(old.angleTo(f.camera.quaternion)>.01);
  fire(f.canvas,'pointerdown',{pointerType:'mouse',button:1,pointerId:1});assert.equal(f.roam.isActive(),true);assert.equal(f.roam.getState().cursorVisible,true);assert.equal(f.document.pointerLockElement,null);
  const paused=f.camera.position.clone();f.roam.update(300);assert(f.camera.position.equals(paused));
  fire(f.document,'keydown',{key:'Escape',code:'Escape'});assert.equal(f.roam.isActive(),false);assert.equal(f.controls.enabled,true);assert.equal(f.document.fullscreenElement,null);assert.equal(f.button.getAttribute('aria-pressed'),'false');
  const stopped=f.camera.position.clone();fire(f.document,'keydown',{key:'w',code:'KeyW'});f.roam.update(400);assert(f.camera.position.equals(stopped));f.roam.dispose();
});

test('touch movement and right-hand look coexist, and rotation releases both captured fingers without changing height',async()=>{
  const f=fixture(true);fire(f.button,'click');await Promise.resolve();assert.deepEqual(f.calls,['fullscreen']);
  const ui=child(f.container,'viewer-roam-ui'),stick=child(ui,'viewer-roam-joystick');
  fire(stick,'pointerdown',{pointerType:'touch',button:0,pointerId:1,clientX:60,clientY:20});
  fire(f.canvas,'pointerdown',{pointerType:'touch',button:0,pointerId:2,clientX:600,clientY:200});
  const before=f.camera.quaternion.clone();fire(f.canvas,'pointermove',{pointerType:'touch',pointerId:2,clientX:650,clientY:220});
  f.roam.update(0);f.roam.update(100);assert(before.angleTo(f.camera.quaternion)>.01);assert(f.camera.position.length()>2);assert.equal(f.camera.position.y,2);
  assert(stick.hasPointerCapture(1)&&f.canvas.hasPointerCapture(2));
  fire(f.document.defaultView,'resize');assert.equal(stick.captured.size,0);assert.equal(f.canvas.captured.size,0);assert.equal(f.roam.getState().moving,false);
  const position=f.camera.position.clone();f.roam.update(500);assert(f.camera.position.equals(position));assert.equal(f.roam.isActive(),true);
  fire(f.button,'click');assert.equal(f.roam.isActive(),false);assert.equal(f.controls.enabled,true);f.roam.dispose();
});

test('denied pointer lock falls back to drag-look without retrying permissions on every drag',async()=>{
  const f=fixture();let requests=0;
  f.canvas.requestPointerLock=()=>{requests++;return Promise.reject(new Error('Denied'));};
  f.root.requestFullscreen=()=>Promise.reject(new Error('Unavailable'));
  fire(f.button,'click');await new Promise(resolve=>setImmediate(resolve));
  assert.equal(f.roam.isActive(),true);assert.equal(f.roam.getState().cursorVisible,true);assert(f.document.documentElement.classList.contains('viewer-expanded'));
  fire(f.canvas,'pointerdown',{pointerType:'mouse',button:0,pointerId:1,clientX:600,clientY:200});await new Promise(resolve=>setImmediate(resolve));
  const before=f.camera.quaternion.clone();fire(f.canvas,'pointermove',{pointerType:'mouse',pointerId:1,clientX:640,clientY:220});assert(before.angleTo(f.camera.quaternion)>.01);
  const position=f.camera.position.clone();fire(f.document,'keydown',{code:'KeyW',key:'w'});f.roam.update(0);f.roam.update(100);assert(!f.camera.position.equals(position));
  assert.equal(requests,1);fire(f.button,'click');assert(!f.document.documentElement.classList.contains('viewer-expanded'));f.roam.dispose();
});

test('late native grants cannot restart a mode that has exited, and existing fullscreen remains user-owned',async()=>{
  const f=fixture();let lock,fullscreen;
  f.canvas.requestPointerLock=()=>new Promise(resolve=>{lock=resolve;});f.root.requestFullscreen=()=>new Promise(resolve=>{fullscreen=resolve;});
  fire(f.button,'click');fire(f.button,'click');
  f.document.pointerLockElement=f.canvas;fire(f.document,'pointerlockchange');
  f.document.fullscreenElement=f.root;fire(f.document,'fullscreenchange');lock();fullscreen();await new Promise(resolve=>setImmediate(resolve));
  assert.equal(f.roam.isActive(),false);assert.equal(f.document.pointerLockElement,null);assert.equal(f.document.fullscreenElement,null);assert.equal(f.controls.enabled,true);
  f.document.fullscreenElement=f.root;fire(f.button,'click');fire(f.button,'click');
  assert.equal(f.document.fullscreenElement,f.root,'the viewer must retain fullscreen that existed before roaming');f.roam.dispose();
});

test('a compact speed window changes metric speed without moving the camera or changing its locked height',()=>{
  const f=fixture(true);fire(f.button,'click');const ui=child(f.container,'viewer-roam-ui'),panel=child(ui,'viewer-roam-speed-panel');
  assert(panel);assert.equal(panel.open,false);const range=child(panel,'viewer-roam-speed-range'),summary=child(panel,'viewer-roam-speed-summary'),output=child(summary,'viewer-roam-speed-value');
  assert.equal(output.textContent,'2.0 m/s');const position=f.camera.position.clone();range.value='3.5';fire(range,'input');
  assert.equal(f.roam.getState().speedMetersPerSecond,3.5);assert.equal(output.textContent,'3.5 m/s');assert(f.camera.position.equals(position));
  f.roam.setSpeed(1.2);assert.equal(output.textContent,'1.2 m/s');assert.throws(()=>f.roam.setSpeed(12),/speed/);
  assert.equal(f.roam.getState().lockedHeight,2);f.roam.dispose();
});
