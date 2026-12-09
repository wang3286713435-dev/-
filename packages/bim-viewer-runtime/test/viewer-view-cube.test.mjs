import test from 'node:test';
import assert from 'node:assert/strict';
import {PerspectiveCamera,Vector3} from 'three';
import {createViewerViewCube,getViewerCubeView,projectViewerCube} from '../src/viewer-view-cube.mjs';

test('view cube uses the Viewer Y-up world convention and stable top/bottom up vectors',()=>{
 assert.deepEqual(getViewerCubeView('front'),{key:'front',direction:[0,0,1],up:[0,1,0]});
 assert.deepEqual(getViewerCubeView('right'),{key:'right',direction:[1,0,0],up:[0,1,0]});
 assert.deepEqual(getViewerCubeView('top'),{key:'top',direction:[0,1,0],up:[0,0,-1]});
 assert.deepEqual(getViewerCubeView('bottom'),{key:'bottom',direction:[0,-1,0],up:[0,0,1]});
 const corner=getViewerCubeView('right-top-front');
 assert(Math.abs(Math.hypot(...corner.direction)-1)<1e-12);
 assert(corner.direction.every(n=>n>0));
 assert.equal(getViewerCubeView('unknown'),null);
});

class Element {
 constructor(tag,document){this.tagName=tag;this.ownerDocument=document;this.children=[];this.attributes=new Map();this.listeners=new Map();this.style={};this.writes=0;}
 append(...children){for(const child of children){child.parentNode=this;this.children.push(child);}}
 setAttribute(name,value){this.writes++;this.attributes.set(name,String(value));}
 getAttribute(name){return this.attributes.get(name)??null;}
 addEventListener(type,listener){if(!this.listeners.has(type))this.listeners.set(type,new Set());this.listeners.get(type).add(listener);}
 removeEventListener(type,listener){this.listeners.get(type)?.delete(listener);}
 remove(){this.parentNode.children=this.parentNode.children.filter(child=>child!==this);this.parentNode=null;}
 fire(type,values={}){const event={type,target:this,preventDefault(){this.defaultPrevented=true;},stopPropagation(){this.propagationStopped=true;},...values};for(const listener of this.listeners.get(type)??[])listener(event);return event;}
 all(){return [this,...this.children.flatMap(child=>child.all())];}
}
function harness(){
 const document={createElement:tag=>new Element(tag,document),createElementNS:(_,tag)=>new Element(tag,document)};
 const container=new Element('div',document),calls=[];
 const cube=createViewerViewCube({container,onSelect:view=>calls.push(view)});
 const element=container.children[0],view=key=>element.all().find(node=>node.getAttribute('data-view')===key);
 return {cube,container,element,calls,view};
}

test('cube exposes visible faces and corners as keyboard buttons and owns only its own input',()=>{
 const h=harness();assert.equal(h.container.children.length,1);
 h.cube.update({quaternion:{x:0,y:0,z:0,w:1}});
 assert.equal(h.view('front').getAttribute('role'),'button');
 assert.equal(h.view('front').getAttribute('tabindex'),'0');
 assert.equal(h.view('back').getAttribute('tabindex'),'-1');
 const clicked=h.view('front').fire('click');
 assert.deepEqual(h.calls,[getViewerCubeView('front')]);assert(clicked.propagationStopped);assert(clicked.defaultPrevented);
 const pressed=h.view('right-top-front').fire('keydown',{key:'Enter'});
 assert.deepEqual(h.calls[1],getViewerCubeView('right-top-front'));assert(pressed.propagationStopped);
 assert.equal(h.element.fire('pointerdown').propagationStopped,true);
 assert.equal(h.element.fire('wheel').defaultPrevented,true);
 h.cube.dispose();
});

test('cube projection follows the inverse camera rotation and hides rear faces',()=>{
 const front=projectViewerCube([0,0,0,1]);
 assert.deepEqual(front.faces.filter(f=>f.visible).map(f=>f.key),['front']);
 assert.deepEqual(front.faces.find(f=>f.key==='front').center,[64,58]);
 const right=projectViewerCube([0,Math.SQRT1_2,0,Math.SQRT1_2]);
 assert.deepEqual(right.faces.filter(f=>f.visible).map(f=>f.key),['right']);
 assert.equal(right.corners.filter(c=>c.visible).length,4);
 assert.equal(projectViewerCube([NaN,0,0,1]),null);
 assert.equal(projectViewerCube([0,0,0,0]),null);
 for(const item of [...right.faces,...right.corners])assert(item.center.every(Number.isFinite));
});

test('repeated camera frames and equivalent quaternion signs create no DOM work or scheduler',()=>{
 const h=harness();h.cube.update({quaternion:[0,Math.SQRT1_2,0,Math.SQRT1_2]});
 const writes=()=>h.element.all().reduce((sum,node)=>sum+node.writes,0),before=writes();
 assert.equal(h.cube.update({quaternion:[0,Math.SQRT1_2,0,Math.SQRT1_2]}),false);
 assert.equal(h.cube.update({quaternion:[0,-Math.SQRT1_2,0,-Math.SQRT1_2]}),false);
 assert.equal(writes(),before);
 assert.equal(h.cube.update({quaternion:[NaN,0,0,1]}),false);
 assert.equal(writes(),before);h.cube.dispose();
});

test('busy state releases canvas input and disposal removes every listener and DOM node',()=>{
 const h=harness(),nodes=h.element.all();
 h.cube.setEnabled(false);
 assert.equal(h.element.style.pointerEvents,'none');assert.equal(h.view('front').getAttribute('aria-disabled'),'true');
 assert.equal(h.view('front').getAttribute('tabindex'),'-1');
 h.view('front').fire('click');assert.equal(h.calls.length,0);
 h.cube.setEnabled(true);assert.equal(h.view('front').getAttribute('tabindex'),'0');
 h.view('front').fire('keydown',{key:' '});assert.equal(h.calls.length,1);
 h.view('back').fire('click');assert.equal(h.calls.length,1,'rear faces cannot activate through a stale event');
 h.cube.dispose();h.cube.dispose();assert.equal(h.container.children.length,0);
 for(const node of nodes)for(const listeners of node.listeners.values())assert.equal(listeners.size,0);
 assert.equal(h.cube.update({quaternion:[0,1,0,0]}),false);
 h.cube.setEnabled(true);h.view('front').fire('click');assert.equal(h.calls.length,1);
});

test('a real Three camera shows exactly the world faces toward its viewing position',()=>{
 const camera=new PerspectiveCamera(42,1,.01,1000);
 for(const [position,keys]of [
  [[10,10,10],['front','right','top']],
  [[-10,-10,-10],['back','left','bottom']],
  [[0,10,.00001],['top']],
 ]){
  camera.position.fromArray(position);camera.lookAt(new Vector3());
  const projection=projectViewerCube(camera.quaternion);
  assert.deepEqual(projection.faces.filter(face=>face.visible&&face.depth>.00001).map(face=>face.key),keys);
 }
 const h=harness();h.cube.update(camera);
 assert.equal(h.view('top').getAttribute('aria-hidden'),'false');
 assert.equal(h.view('bottom').getAttribute('aria-hidden'),'true');h.cube.dispose();
});

test('stable epsilon pole cameras expose only four foreground corners with no hidden rear hit targets',()=>{
 const camera=new PerspectiveCamera(42,1,.01,1000);
 for(const sign of [-1,1]){
  camera.position.set(0,10*sign,.00001);camera.lookAt(new Vector3());
  const projection=projectViewerCube(camera.quaternion),visibleFaces=projection.faces.filter(face=>face.visible),corners=projection.corners.filter(corner=>corner.visible);
  assert.deepEqual(visibleFaces.map(face=>face.key),[sign>0?'top':'bottom']);
  assert.equal(corners.length,4);
  assert(corners.every(corner=>corner.key.includes(sign>0?'-top-':'-bottom-')));
  for(let i=0;i<corners.length;i++)for(let j=i+1;j<corners.length;j++){
   assert(Math.hypot(...corners[i].center.map((n,axis)=>n-corners[j].center[axis]))>=2);
  }
  const h=harness();h.cube.update(camera);
  const hiddenKey=sign>0?'left-bottom-front':'left-top-front';
  assert.equal(h.view(hiddenKey).getAttribute('aria-hidden'),'true');
  h.view(hiddenKey).fire('click');assert.equal(h.calls.length,0);h.cube.dispose();
 }
});

test('free camera angles keep every exposed corner center clear of the largest touch hit radius',()=>{
 const camera=new PerspectiveCamera(42,1,.01,1000);
 for(const position of [[10,10,1.2],[10,10,-1.2],[1.2,10,10],[10,1.2,10],[-10,-10,-1.2]]){
  camera.position.fromArray(position);camera.lookAt(new Vector3());
  const corners=projectViewerCube(camera.quaternion).corners.filter(corner=>corner.visible);
  for(let i=0;i<corners.length;i++)for(let j=i+1;j<corners.length;j++){
   const distance=Math.hypot(...corners[i].center.map((n,axis)=>n-corners[j].center[axis]));
   assert(distance>=16,`${position}: ${corners[i].key} and ${corners[j].key} overlap a corner center (${distance}px)`);
  }
 }
 camera.position.set(10,10,1.2);camera.lookAt(new Vector3());
 const h=harness();h.cube.update(camera);
 assert.equal(h.view('left-bottom-front').getAttribute('aria-hidden'),'true');
 h.view('left-bottom-front').fire('click');assert.equal(h.calls.length,0);
 h.view('right-top-front').fire('click');assert.deepEqual(h.calls,[getViewerCubeView('right-top-front')]);h.cube.dispose();
});
