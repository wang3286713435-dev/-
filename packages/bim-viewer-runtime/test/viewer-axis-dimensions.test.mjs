import test from 'node:test';
import assert from 'node:assert/strict';
import * as THREE from 'three';
import { createAxisDimensions } from '../src/viewer-axis-dimensions.mjs';

function element(tag='div') {
  return {tagName:tag,style:{},attributes:{},children:[],parentNode:null,hidden:false,textContent:'',
    get offsetWidth(){const max=parseFloat(this.style.maxWidth);return Math.min(this.intrinsicWidth??150,Number.isFinite(max)?max:Infinity);},
    set offsetWidth(value){this.intrinsicWidth=value;},offsetHeight:24,clientWidth:400,clientHeight:300,
    setAttribute(key,value){this.attributes[key]=String(value);},
    append(...children){for(const child of children){child.remove();child.parentNode=this;this.children.push(child);}},
    remove(){if(this.parentNode){this.parentNode.children.splice(this.parentNode.children.indexOf(this),1);this.parentNode=null;}},
  };
}
function fixture(camera=new THREE.PerspectiveCamera(60,4/3,.01,1e6),{getObstacles}={}) {
  const scene=new THREE.Scene(),container=element();
  camera.position.set(20,25,40);camera.lookAt(0,0,0);camera.updateMatrixWorld(true);
  const document={createElement:tag=>element(tag),defaultView:{getComputedStyle:node=>({position:node.style.position||'static'})}};
  let renders=0;const dimensions=createAxisDimensions({scene,camera,container,document,getObstacles,requestRender:()=>renders++});
  return {scene,camera,container,document,dimensions,get renders(){return renders;}};
}
const groupOf=f=>f.scene.getObjectByName('viewer-axis-dimensions');
const descendants=node=>(node?.children??[]).flatMap(child=>[child,...descendants(child)]);
const labelsOf=f=>descendants(f.container).filter(node=>node.attributes['data-axis']);
function worldEndpoints(line){return [0,1].map(index=>new THREE.Vector3().fromBufferAttribute(line.geometry.getAttribute('position'),index).applyMatrix4(line.matrixWorld));}
function close(actual,expected,tolerance=1e-6){assert.ok(actual.distanceTo(expected)<=tolerance,`${actual.toArray()} != ${expected.toArray()}`);}

test('narrow-screen axis values avoid real projected tool-card obstacles and one another',()=>{
  for(const [width,height]of [[375,812],[390,844]]) {
    const obstacles=[
      {left:48,top:height*.35,right:width-36,bottom:height*.35+84},
      {left:48,top:height*.47,right:width-36,bottom:height*.47+56},
      {left:48,top:height*.56,right:width-36,bottom:height*.56+56},
    ];
    const f=fixture(new THREE.PerspectiveCamera(42,width/height,.01,1000),{getObstacles:()=>obstacles});
    f.container.clientWidth=width;f.container.clientHeight=height;
    f.camera.position.set(4,6,8);f.camera.lookAt(0,0,0);
    f.dimensions.show({bounds:{min:[-1,-1.5,-.5],max:[1,1.5,.5]}});
    const labels=labelsOf(f),rects=[];
    assert.equal(labels.length,3);
    const intersects=(a,b)=>a.left<b.right&&a.right>b.left&&a.top<b.bottom&&a.bottom>b.top;
    for(const label of labels) {
      assert.equal(label.hidden,false);
      const rect={left:parseFloat(label.style.left),top:parseFloat(label.style.top)};
      rect.right=rect.left+label.offsetWidth;rect.bottom=rect.top+label.offsetHeight;
      assert(rect.left>=0&&rect.top>=0&&rect.right<=width&&rect.bottom<=height,'full axis value remains inside the container');
      assert(obstacles.every(obstacle=>!intersects(rect,obstacle)),`${label.textContent} overlaps a real tool card`);
      assert(rects.every(other=>!intersects(rect,other)),`${label.textContent} overlaps another axis`);
      rects.push(rect);
    }
    f.dimensions.dispose();
  }
});

test('three real axis lines and endpoint pairs measure only source world bounds; offset moves presentation',()=>{
  const f=fixture(),bounds={min:[-2,-3,-5],max:[4,7,9]};
  const summary=f.dimensions.show({bounds,worldOffset:[10,20,30]});
  assert.deepEqual(summary.lengths,{x:6,y:10,z:14});assert.equal(summary.label,'模型轴包围尺寸');
  const group=groupOf(f),lines=group.children.filter(child=>child.isLine),points=group.children.filter(child=>child.isPoints);
  assert.equal(lines.length,3);assert.equal(points.length,3);
  const colors=[0xe53935,0x16a34a,0x2563eb];
  const before=lines.map((line,index)=>{
    assert.equal(line.material.color.getHex(),colors[index]);assert.equal(points[index].geometry,line.geometry);
    assert.equal(points[index].geometry.getAttribute('position').count,2);
    const endpoints=worldEndpoints(line);const delta=endpoints[1].clone().sub(endpoints[0]);
    close(delta,new THREE.Vector3().setComponent(index,[6,10,14][index]));return endpoints;
  });
  bounds.max[0]=999;f.dimensions.setOffset([-5,2,8]);
  lines.forEach((line,index)=>worldEndpoints(line).forEach((point,end)=>close(point.clone().sub(before[index][end]),new THREE.Vector3(-15,-18,-22))));
  assert.deepEqual(summary.lengths,{x:6,y:10,z:14});assert.ok(f.renders>=2);
  f.dimensions.dispose();
});

test('component-frame dimensions lie on actual component edges and use verified property labels',()=>{
  const f=fixture(),frame=new THREE.Matrix4().makeRotationY(Math.PI/4).setPosition(3,4,5);
  const bounds={min:[0,0,0],max:[.078082,.6,.35],frame:frame.toArray(),
    measurements:{axes:{x:'长度 78.0824 mm',y:'宽度 600 mm',z:'Length 350 mm'},note:'源属性 高度 1000 mm 与当前几何范围不同'}};
  const summary=f.dimensions.show({bounds,unit:{symbol:'m',metersPerUnit:1}});
  const lines=groupOf(f).children.filter(child=>child.isLine);
  assert(lines.every(line=>line.material.transparent&&line.material.opacity===1),'axes must render after the translucent model pass');
  assert(groupOf(f).children.filter(child=>child.isPoints).every(points=>points.material.transparent&&points.material.opacity===1));
  lines.forEach((line,index)=>{
    const endpoints=worldEndpoints(line);close(endpoints[0],new THREE.Vector3(0,0,0).applyMatrix4(frame));
    close(endpoints[1],new THREE.Vector3().setComponent(index,bounds.max[index]).applyMatrix4(frame));
  });
  assert.deepEqual(labelsOf(f).map(label=>label.textContent),['X 长度 78.0824 mm','Y 宽度 600 mm','Z Length 350 mm']);
  assert.equal(summary.label,'构件局部尺寸');
  assert(descendants(f.container).some(node=>node.textContent.includes('高度 1000 mm')));
  f.dimensions.dispose();
});

test('unknown coordinates remain explicitly uncalibrated and trusted coordinate units do not rescale displayed raw lengths',()=>{
  const f=fixture(),bounds={min:[0,0,0],max:[1000,2000,0]};
  const unknown=f.dimensions.show({bounds});
  assert.equal(unknown.calibrated,false);assert.equal(unknown.unit,null);assert.equal(unknown.meters,null);
  assert.equal(unknown.unitLabel,'模型单位（未校准）');
  assert.equal(labelsOf(f).length,3);assert.ok(labelsOf(f).every(label=>label.textContent.includes('模型单位（未校准）')));
  const unit={symbol:'mm',metersPerUnit:.001},known=f.dimensions.show({bounds,unit});
  assert.equal(known.calibrated,true);assert.deepEqual(known.lengths,{x:1000,y:2000,z:0});assert.deepEqual(known.meters,{x:1,y:2,z:0});
  assert.deepEqual(labelsOf(f).map(label=>label.textContent),['X 1000 mm','Y 2000 mm','Z 0 mm']);
  unit.symbol='m';unit.metersPerUnit=1;assert.equal(known.unit.symbol,'mm');assert.equal(known.meters.x,1);
  for(const untrusted of [{symbol:'m'},{symbol:'m',metersPerUnit:0},{symbol:'m',metersPerUnit:Infinity},{symbol:'',metersPerUnit:1}]){
    assert.equal(f.dimensions.show({bounds,unit:untrusted}).calibrated,false);
    assert.ok(labelsOf(f).every(label=>label.textContent.includes('未校准')));
  }
  assert.equal(f.container.children[0].style.pointerEvents,'none');
  assert.ok(labelsOf(f).every(label=>label.style.pointerEvents==='none'));
  f.dimensions.dispose();
});

test('DOM values follow real camera projection, clamp to the container, and hide behind the camera',()=>{
  const f=fixture();f.camera.position.set(0,0,20);f.camera.lookAt(0,0,0);
  f.dimensions.show({bounds:{min:[-1,-1,-1],max:[1,1,1]}});
  const labels=labelsOf(f),lines=groupOf(f).children.filter(child=>child.isLine);
  labels.forEach((label,index)=>{
    assert.equal(label.hidden,false);
    const [first,last]=worldEndpoints(lines[index]);const anchor=first.add(last).multiplyScalar(.5).project(f.camera);
    const pixelX=(anchor.x+1)*f.container.clientWidth/2,pixelY=(1-anchor.y)*f.container.clientHeight/2;
    const guide=descendants(f.container).find(node=>node.attributes['data-axis-guide']===label.attributes['data-axis']);
    assert.ok(Math.abs(Number(guide.attributes['data-anchor-x'])-pixelX)<1e-6,'leader starts at the actual projected axis anchor');
    assert.ok(Math.abs(Number(guide.attributes['data-anchor-y'])-pixelY)<1e-6);
    const left=parseFloat(label.style.left),top=parseFloat(label.style.top);
    const endX=Number(guide.attributes['data-label-x']),endY=Number(guide.attributes['data-label-y']);
    assert(endX>=left&&endX<=left+label.offsetWidth&&endY>=top&&endY<=top+label.offsetHeight,'leader terminates on its own label');
    if(Math.abs(left-pixelX)>=20||Math.abs(top-pixelY)>=20)assert.equal(guide.hidden,false,'relocated values retain a visible connection to real geometry');
  });
  const before=labels.map(label=>label.style.left);f.camera.position.x=5;f.camera.lookAt(0,0,0);f.dimensions.update();
  assert.ok(labels.some((label,index)=>label.style.left!==before[index]),'camera movement must update projected positions');
  f.camera.position.set(0,0,20);f.camera.lookAt(0,0,0);
  f.container.clientWidth=160;f.container.clientHeight=70;f.dimensions.setOffset([1000,1000,0]);
  labels.forEach(label=>{
    const left=parseFloat(label.style.left),top=parseFloat(label.style.top),width=Math.min(label.offsetWidth,parseFloat(label.style.maxWidth));
    assert.ok(left>=0&&top>=0&&left+width<=160&&top+label.offsetHeight<=70,'labels stay within a resized container');
  });
  f.camera.position.set(0,0,20);f.camera.lookAt(0,0,40);f.dimensions.update();
  assert.ok(labels.every(label=>label.hidden));assert.equal(f.container.children[0].hidden,true);
  f.camera.lookAt(0,0,0);f.dimensions.update();assert.ok(labels.every(label=>!label.hidden));
  f.container.clientWidth=0;f.dimensions.update();assert.ok(labels.every(label=>label.hidden));
  f.dimensions.dispose();
});

test('degenerate axes, negative large coordinates, tiny extents and overflowing double lengths retain truthful values and finite geometry',()=>{
  const f=fixture();
  assert.deepEqual(f.dimensions.show({bounds:{min:[0,0,0],max:[0,0,5]}}).lengths,{x:0,y:0,z:5});
  const large=f.dimensions.show({bounds:{min:[-1e12,-2e12,-3e12],max:[-1e12+2,-2e12+4,-3e12+8]}});
  assert.deepEqual(large.lengths,{x:2,y:4,z:8});
  const tiny=f.dimensions.show({bounds:{min:[-1e-100,-2e-100,-3e-100],max:[0,0,-2e-100]}});
  assert.ok(tiny.lengths.x>0);assert.match(tiny.formatted.x,/^1e-100 /);
  const smallest=f.dimensions.show({bounds:{min:[0,0,0],max:[Number.MIN_VALUE,0,0]}});
  assert.equal(smallest.lengths.x,Number.MIN_VALUE);assert.doesNotMatch(smallest.formatted.x,/^0 /);
  const overflow=f.dimensions.show({bounds:{min:[-Number.MAX_VALUE,-1,0],max:[Number.MAX_VALUE,1,0]}});
  assert.equal(overflow.lengths.x,null,'an unrepresentable numeric result must never masquerade as a finite number');
  assert.match(overflow.formatted.x,/^3\.59539e\+308 /);assert.doesNotMatch(overflow.formatted.x,/Infinity|NaN/);
  for(const line of groupOf(f).children.filter(child=>child.isLine)){
    assert.ok([...line.geometry.getAttribute('position').array].every(Number.isFinite));
    assert.ok(worldEndpoints(line).every(point=>point.toArray().every(Number.isFinite)));
  }
  const current=groupOf(f);
  for(const bounds of [{min:[0,0,0],max:[0,0,0]},{min:[1,0,0],max:[0,1,1]},{min:[NaN,0,0],max:[1,1,1]},{min:[0,0,0],max:[Infinity,1,1]}]){
    assert.throws(()=>f.dimensions.show({bounds}));assert.equal(groupOf(f),current,'invalid replacement keeps the previous valid dimensions');
  }
  f.dimensions.dispose();
});

test('orthographic projection and a transformed scene retain world-aligned axes without a render-request loop',()=>{
  const f=fixture(new THREE.OrthographicCamera(-10,10,7.5,-7.5,.1,1000));
  f.scene.position.set(10,-3,7);f.scene.rotation.set(.2,.3,.4);f.scene.scale.set(.5,2,1.5);
  f.camera.position.set(0,0,20);f.camera.lookAt(0,0,0);
  f.dimensions.show({bounds:{min:[-2,-2,-2],max:[2,2,2]},worldOffset:[1,2,3]});
  const lines=groupOf(f).children.filter(child=>child.isLine),before=lines.map(worldEndpoints);
  lines.forEach((line,index)=>{const [first,last]=worldEndpoints(line);close(last.sub(first),new THREE.Vector3().setComponent(index,4));});
  assert.ok(labelsOf(f).every(label=>!label.hidden&&Number.isFinite(parseFloat(label.style.left))));
  const renders=f.renders;f.scene.rotation.y+=.5;f.dimensions.update();
  lines.forEach((line,index)=>worldEndpoints(line).forEach((point,end)=>close(point,before[index][end])));
  assert.equal(f.renders,renders,'camera/DOM update must not perpetually schedule more render frames');
  f.dimensions.dispose();
});

test('replacement, clear and dispose release owned geometry/material/DOM exactly once and preserve unrelated container state',()=>{
  const f=fixture(),control=element('button');f.container.style.position='';f.container.append(control);
  f.dimensions.show({bounds:{min:[0,0,0],max:[1,2,3]}});
  const original=groupOf(f),root=f.container.children.find(node=>node.attributes.role==='group');
  const guides=descendants(root).filter(node=>node.attributes['data-axis-guide']);assert.equal(guides.length,3);
  const resources=new Set(original.children.flatMap(child=>[child.geometry,child.material]));
  assert.equal(resources.size,9);const disposed=new Map([...resources].map(resource=>[resource,0]));
  for(const resource of resources)resource.addEventListener('dispose',()=>disposed.set(resource,disposed.get(resource)+1));
  assert.equal(f.container.style.position,'relative');
  f.dimensions.show({bounds:{min:[0,0,0],max:[4,5,6]}});
  assert.ok([...disposed.values()].every(count=>count===1));assert.equal(original.parent,null);assert.equal(root.parentNode,null);
  assert.ok(guides.every(guide=>guide.parentNode===null),'replacement releases every owned leader DOM node');
  assert.equal(f.container.children.length,2,'one control and one replacement overlay only');
  assert.equal(f.dimensions.clear(),true);assert.equal(f.container.style.position,'');assert.deepEqual(f.container.children,[control]);
  assert.equal(f.dimensions.clear(),false);assert.equal(f.dimensions.update(),false);
  assert.ok([...disposed.values()].every(count=>count===1));
  f.dimensions.show({bounds:{min:[0,0,0],max:[1,1,1]}});f.container.style.position='absolute';f.dimensions.dispose();
  assert.equal(f.container.style.position,'absolute','a later caller style change must survive disposal');
  assert.deepEqual(f.container.children,[control]);assert.equal(groupOf(f),undefined);
  assert.throws(()=>f.dimensions.show({bounds:{min:[0,0,0],max:[1,1,1]}}),/disposed/);
  assert.throws(()=>f.dimensions.setOffset([0,0,0]),/disposed/);assert.equal(f.dimensions.update(),false);f.dimensions.dispose();
});

test('a constrained free strip uses a bounded scrollable complete summary and reports fully blocked layouts',()=>{
  let obstacles=[{left:0,top:0,right:375,bottom:756}];
  const f=fixture(new THREE.PerspectiveCamera(42,375/812,.01,1000),{getObstacles:()=>obstacles});
  f.container.clientWidth=375;f.container.clientHeight=812;f.camera.position.set(4,6,8);f.camera.lookAt(0,0,0);
  f.dimensions.show({bounds:{min:[-1,-1.5,-.5],max:[1,1.5,.5]}});
  const root=f.container.children[0],summary=descendants(root).find(node=>node.attributes['data-dimension-summary']==='true');
  assert(summary,'all three values need an explicit summary when three independent labels cannot fit');
  assert.equal(root.attributes['data-layout'],'summary');assert.equal(summary.hidden,false);
  assert.equal(summary.style.overflow,'auto');assert.equal(summary.style.pointerEvents,'none');assert.equal(summary.attributes.tabindex,'0');
  assert.match(summary.attributes['aria-label'],/模型轴.*单位/);
  assert.deepEqual(labelsOf(f).map(label=>label.textContent),['X 2 模型单位（未校准）','Y 3 模型单位（未校准）','Z 1 模型单位（未校准）']);
  const top=parseFloat(summary.style.top),left=parseFloat(summary.style.left),width=parseFloat(summary.style.width),height=parseFloat(summary.style.height);
  assert(top>=756&&top+height<=812&&left>=0&&left+width<=375,'scrollable summary uses only unobstructed container pixels');
  assert(labelsOf(f).every(label=>!label.hidden&&label.style.whiteSpace==='normal'),'summary preserves full values rather than ellipsis');
  obstacles=[{left:0,top:0,right:375,bottom:812}];f.dimensions.update();
  assert.equal(root.attributes['data-layout'],'blocked');assert.equal(root.attributes['data-layout-limited'],'true');
  assert.equal(labelsOf(f).length,3,'full obstruction still retains every accessible dimension value');
  obstacles=[];f.dimensions.update();
  assert.equal(root.attributes['data-layout'],'labels');assert.equal(root.attributes['data-layout-limited'],'false');
  assert.equal(summary.hidden,true);assert.equal(labelsOf(f).length,3,'available space restores one floating label per axis without duplicates');
  assert(labelsOf(f).every(label=>label.parentNode===root));
  f.dimensions.clear();assert.equal(summary.parentNode,null);assert.equal(root.parentNode,null);f.dimensions.dispose();
});

test('setOffset render:false follows frame-owned geometry and label movement without requesting another frame',()=>{
  const f=fixture(),summary=f.dimensions.show({bounds:{min:[-1,-1,-1],max:[1,1,1]}});
  const lines=groupOf(f).children.filter(child=>child.isLine),before=lines.map(worldEndpoints),renders=f.renders;
  const guides=descendants(f.container).filter(node=>node.attributes['data-axis-guide']);
  const anchorBefore=guides.map(guide=>[guide.attributes['data-anchor-x'],guide.attributes['data-anchor-y']]);
  f.dimensions.setOffset([2,0,0],{render:false});
  assert.equal(f.renders,renders,'the owning animation loop already has a frame');
  lines.forEach((line,index)=>worldEndpoints(line).forEach((point,end)=>close(point.clone().sub(before[index][end]),new THREE.Vector3(2,0,0))));
  assert(guides.some((guide,index)=>guide.attributes['data-anchor-x']!==anchorBefore[index][0]||guide.attributes['data-anchor-y']!==anchorBefore[index][1]),'DOM leaders follow the same displayed coefficient immediately');
  assert.deepEqual(summary.lengths,{x:2,y:2,z:2});
  f.dimensions.setOffset([3,0,0]);assert.equal(f.renders,renders+1,'legacy setOffset still requests a frame');
  f.dimensions.setOffset([4,0,0],{render:true});assert.equal(f.renders,renders+2);
  f.dimensions.dispose();
});

test('a value wider than the viewport wraps completely in the summary rather than overflowing a clamped label',()=>{
  const f=fixture(new THREE.PerspectiveCamera(42,390/844,.01,1000));
  f.container.clientWidth=390;f.container.clientHeight=844;
  // The full text already has this natural width when show first measures it.
  const create=f.document.createElement;f.document.createElement=tag=>{const node=create(tag);node.offsetWidth=450;return node;};
  f.dimensions.show({bounds:{min:[-1,-1.5,-.5],max:[1,1.5,.5]},unit:{symbol:'very-long-unit-symbol',metersPerUnit:1}});
  f.dimensions.update();
  assert.equal(f.container.children[0].attributes['data-layout'],'summary','natural text width, before max-width clamping, determines whether full labels fit');
  assert(labelsOf(f).every(label=>label.style.whiteSpace==='normal'&&label.style.overflowWrap==='anywhere'&&label.style.textOverflow==='clip'));
  assert.deepEqual(labelsOf(f).map(label=>label.textContent),['X 2 very-long-unit-symbol','Y 3 very-long-unit-symbol','Z 1 very-long-unit-symbol']);
  f.dimensions.dispose();
});

test('continuous summary updates retain all three values without repeatedly reparenting their DOM',()=>{
  const f=fixture(new THREE.PerspectiveCamera(42,375/812,.01,1000),{getObstacles:()=>[{left:0,top:0,right:375,bottom:756}]});
  f.container.clientWidth=375;f.container.clientHeight=812;
  f.dimensions.show({bounds:{min:[-1,-1.5,-.5],max:[1,1.5,.5]}});
  const root=f.container.children[0],summary=descendants(root).find(node=>node.attributes['data-dimension-summary']==='true');
  assert.equal(root.attributes['data-layout'],'summary');
  const labels=labelsOf(f),texts=labels.map(label=>label.textContent);let moves=0;
  for(const parent of [root,summary]) {
    const append=parent.append.bind(parent);
    parent.append=(...nodes)=>{moves+=nodes.filter(node=>labels.includes(node)).length;append(...nodes);};
  }
  for(let i=0;i<4;i++){f.camera.position.x+=.1;f.camera.lookAt(0,0,0);f.dimensions.update();}
  assert.equal(moves,0,'a stable summary must not detach and reattach the three labels every camera frame');
  assert.deepEqual(labelsOf(f).map(label=>label.textContent),texts);assert(labels.every(label=>label.parentNode===summary&&!label.hidden));
  f.dimensions.dispose();
});

test('floating camera updates reuse natural measurements and remeasure only after viewport or font changes',()=>{
  const f=fixture();f.dimensions.show({bounds:{min:[-1,-1.5,-.5],max:[1,1.5,.5]}});
  const labels=labelsOf(f);let reads=0,preparationWrites=0;
  for(const label of labels) {
    const descriptor=Object.getOwnPropertyDescriptor(label,'offsetWidth');
    Object.defineProperty(label,'offsetWidth',{configurable:true,get(){reads++;return descriptor.get.call(this);},set(value){descriptor.set.call(this,value);}});
    const height=label.offsetHeight;Object.defineProperty(label,'offsetHeight',{configurable:true,get(){reads++;return height;}});
    label.style=new Proxy(label.style,{set(target,key,value){if(['position','width','maxWidth','maxHeight','whiteSpace','overflow','textOverflow'].includes(key))preparationWrites++;target[key]=value;return true;}});
  }
  for(let i=0;i<4;i++){f.camera.position.x+=.1;f.camera.lookAt(0,0,0);f.dimensions.update();}
  assert.equal(reads,0,'unchanged text does not force layout reads on every animated camera frame');
  assert.equal(preparationWrites,0,'floating labels do not reset their measurement styles before every projection');
  f.container.clientWidth=390;f.camera.aspect=390/300;f.camera.updateProjectionMatrix();f.dimensions.update();
  assert.equal(reads,6,'a resized viewport invalidates all three width/height measurements once');
  f.dimensions.update();assert.equal(reads,6);
  labels[0].style.font='600 13px sans-serif';labels[0].offsetWidth=200;f.dimensions.update();
  assert.equal(reads,12,'changed font metrics invalidate the natural text cache');
  assert.equal(labelsOf(f).length,3);f.dimensions.dispose();
});
