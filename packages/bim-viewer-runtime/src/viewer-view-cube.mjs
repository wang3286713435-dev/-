const FACE_VIEWS=[
 ['front','前',[0,0,1]],['back','后',[0,0,-1]],
 ['right','右',[1,0,0]],['left','左',[-1,0,0]],
 ['top','顶',[0,1,0]],['bottom','底',[0,-1,0]],
];
const CORNER_VIEWS=[];
for(const x of [-1,1])for(const y of [-1,1])for(const z of [-1,1]){
 CORNER_VIEWS.push([`${x>0?'right':'left'}-${y>0?'top':'bottom'}-${z>0?'front':'back'}`,
  `${x>0?'右':'左'}${y>0?'上':'下'}${z>0?'前':'后'}方`,[x,y,z]]);
}
const VIEWS=new Map([...FACE_VIEWS,...CORNER_VIEWS].map(([key,label,direction])=>[key,{key,label,direction}]));

/** Camera directions are in the same Y-up space as the rendered Viewer geometry. */
export function getViewerCubeView(key){
 const view=VIEWS.get(key);if(!view)return null;
 const length=Math.hypot(...view.direction);
 return {key,direction:view.direction.map(n=>n/length),up:key==='top'?[0,0,-1]:key==='bottom'?[0,0,1]:[0,1,0]};
}

function normalizedQuaternion(value){
 const components=Array.isArray(value)?value:value&&[value.x,value.y,value.z,value.w];
 if(!components||components.length!==4||!components.every(Number.isFinite))return null;
 const length=Math.hypot(...components);return length>1e-12?components.map(n=>n/length):null;
}

function rotateInverse([x,y,z],[qx,qy,qz,qw]){
 // q^-1 * v * q, without importing a second math or 3D runtime.
 const tx=2*(-qy*z+qz*y),ty=2*(-qz*x+qx*z),tz=2*(-qx*y+qy*x);
 return [x+qw*tx-qy*tz+qz*ty,y+qw*ty-qz*tx+qx*tz,z+qw*tz-qx*ty+qy*tx];
}
const FACE_CORNERS={
 front:[[-1,-1,1],[1,-1,1],[1,1,1],[-1,1,1]],
 back:[[-1,-1,-1],[-1,1,-1],[1,1,-1],[1,-1,-1]],
 right:[[1,-1,1],[1,-1,-1],[1,1,-1],[1,1,1]],
 left:[[-1,-1,-1],[-1,-1,1],[-1,1,1],[-1,1,-1]],
 top:[[-1,1,1],[1,1,1],[1,1,-1],[-1,1,-1]],
 bottom:[[-1,-1,-1],[1,-1,-1],[1,-1,1],[-1,-1,1]],
};
const screen=([x,y])=>[64+x*24,58-y*24];
// A nearly edge-on face cannot provide a usable hit region. In particular,
// OrbitControls keeps a tiny polar epsilon which must not expose the far corners.
const MIN_VISIBLE_FACE_DEPTH=.08;
// Mobile corner circles have the largest hit radius (15 SVG units). Leave
// one extra unit so a visible corner's center is never inside another target.
const MIN_CORNER_HIT_DISTANCE=16;

/** Orthographic orientation glyph only. It never reads or changes model geometry. */
export function projectViewerCube(value){
 const quaternion=normalizedQuaternion(value);if(!quaternion)return null;
 const faces=FACE_VIEWS.map(([key,label,normal])=>{
  const local=rotateInverse(normal,quaternion);
  return {key,label,visible:local[2]>MIN_VISIBLE_FACE_DEPTH,depth:local[2],center:screen(local),
   points:FACE_CORNERS[key].map(point=>screen(rotateInverse(point,quaternion)))};
 });
 const visibleAxes=faces.filter(face=>face.visible).map(face=>VIEWS.get(face.key).direction);
 const corners=CORNER_VIEWS.map(([key,label,point])=>{
  const local=rotateInverse(point,quaternion);
  return {key,label,depth:local[2],center:screen(local),
   visible:visibleAxes.some(axis=>axis.some((n,i)=>n!==0&&n===point[i]))};
 });
 // Retain the foreground target when two corners nearly share a screen point.
 // DOM creation order must never let a rear target steal a front-corner tap.
 const foreground=[];
 for(const corner of [...corners].sort((a,b)=>b.depth-a.depth)){
  if(!corner.visible)continue;
  if(foreground.some(other=>Math.hypot(...corner.center.map((n,i)=>n-other.center[i]))<MIN_CORNER_HIT_DISTANCE))corner.visible=false;
  else foreground.push(corner);
 }
 return {faces,corners};
}

const SVG_NAMESPACE='http://www.w3.org/2000/svg';

/** A passive SVG compass: the host supplies real camera changes, never a second draw loop. */
export function createViewerViewCube({container,onSelect,document=container?.ownerDocument}={}){
 if(!container?.append||!document?.createElement||!document?.createElementNS||typeof onSelect!=='function')throw new TypeError('Invalid Viewer view cube dependencies');
 const element=document.createElement('div');element.className='viewer-view-cube';
 element.setAttribute('data-camera-quaternion','0 0 0 1');
 const svg=document.createElementNS(SVG_NAMESPACE,'svg');
 svg.setAttribute('viewBox','0 0 128 116');svg.setAttribute('role','group');svg.setAttribute('aria-label','视图方向');
 element.append(svg);container.append(element);
 const nodes=new Map(),removers=[];let disposed=false,enabled=true,previousQuaternion=[0,0,0,1];
 const listen=(node,type,listener,options)=>{node.addEventListener(type,listener,options);removers.push(()=>node.removeEventListener(type,listener,options));};
 const stop=event=>event.stopPropagation();
 for(const type of ['pointerdown','pointerup','pointermove','mousedown','mouseup','touchstart','touchmove','touchend'])listen(element,type,stop);
 for(const type of ['wheel','dblclick','contextmenu'])listen(element,type,event=>{event.stopPropagation();event.preventDefault();},{passive:false});
 const make=(tag,attributes={})=>{
  const node=document.createElementNS(SVG_NAMESPACE,tag);
  for(const [key,value]of Object.entries(attributes))node.setAttribute(key,value);
  return node;
 };
 for(const [key,label]of [...FACE_VIEWS,...CORNER_VIEWS]){
  const corner=!FACE_CORNERS[key];
  const group=make('g',{'data-view':key,role:'button',tabindex:'-1','aria-label':`切换${label}${corner?'':'视图'}`,'aria-hidden':'true'});
  group.setAttribute('class',corner?'viewer-view-cube__corner':'viewer-view-cube__face');
  const title=make('title');title.textContent=`切换${label}${corner?'':'视图'}`;group.append(title);
  const surface=make(corner?'circle':'polygon',corner?{r:14,class:'viewer-view-cube__hit'}:{class:'viewer-view-cube__surface'});
  const mark=make(corner?'circle':'text',corner?{r:3,class:'viewer-view-cube__point'}:{class:'viewer-view-cube__label','text-anchor':'middle','dominant-baseline':'central'});
  if(!corner)mark.textContent=label;
  group.append(surface,mark);svg.append(group);nodes.set(key,{group,surface,mark,visible:false,corner});
  const activate=event=>{event.stopPropagation();event.preventDefault();if(!disposed&&enabled&&nodes.get(key).visible)onSelect(getViewerCubeView(key));};
  listen(group,'click',activate);
  listen(group,'keydown',event=>{if(event.key==='Enter'||event.key===' '){activate(event);}});
 }
 const display=projection=>{
  for(const projected of [...projection.faces,...projection.corners]){
   const node=nodes.get(projected.key),[x,y]=projected.center;node.visible=projected.visible;
   node.group.style.display=projected.visible?'':'none';node.group.setAttribute('aria-hidden',String(!projected.visible));
   node.group.setAttribute('tabindex',projected.visible&&enabled?'0':'-1');
   if(node.corner){
    for(const item of [node.surface,node.mark]){item.setAttribute('cx',x);item.setAttribute('cy',y);}
   }else{
    node.surface.setAttribute('points',projected.points.map(point=>point.join(',')).join(' '));
    node.mark.setAttribute('x',x);node.mark.setAttribute('y',y);
    // Edge-on face captions would overlap neighbouring face captions.
    node.mark.style.visibility=projected.depth>.28?'':'hidden';
   }
  }
 };
 display(projectViewerCube([0,0,0,1]));
 return Object.freeze({
  update(camera){
   if(disposed)return false;const quaternion=normalizedQuaternion(camera?.quaternion??camera);if(!quaternion)return false;
   if(1-Math.min(1,Math.abs(previousQuaternion.reduce((sum,n,i)=>sum+n*quaternion[i],0)))<1e-12)return false;
   previousQuaternion=quaternion;element.setAttribute('data-camera-quaternion',quaternion.map(n=>Number(n.toFixed(9))).join(' '));
   display(projectViewerCube(quaternion));return true;
  },
  setEnabled(value){if(disposed)return;enabled=Boolean(value);element.setAttribute('aria-disabled',String(!enabled));element.style.pointerEvents=enabled?'':'none';
   for(const node of nodes.values()){node.group.setAttribute('aria-disabled',String(!enabled));node.group.setAttribute('tabindex',enabled&&node.visible?'0':'-1');}},
  dispose(){if(disposed)return;disposed=true;for(const remove of removers)remove();removers.length=0;element.remove();},
 });
}
