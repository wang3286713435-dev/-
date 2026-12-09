import { Group, BufferGeometry, Float32BufferAttribute, Line, LineBasicMaterial, Points, PointsMaterial, Matrix4, Vector3 } from 'three';

const AXES = Object.freeze([
  { key:'x', name:'X', color:0xe53935 },
  { key:'y', name:'Y', color:0x16a34a },
  { key:'z', name:'Z', color:0x2563eb },
]);
const vector = value => Array.isArray(value) && value.length === 3 && value.every(Number.isFinite);
const GAP=6;
const overlaps=(a,b)=>a.left<b.right&&a.right>b.left&&a.top<b.bottom&&a.bottom>b.top;
const inflate=(rect,padding)=>({left:rect.left-padding,top:rect.top-padding,right:rect.right+padding,bottom:rect.bottom+padding});
const area=rect=>Math.max(0,rect.right-rect.left)*Math.max(0,rect.bottom-rect.top);
const contains=(outer,inner)=>outer.left<=inner.left&&outer.top<=inner.top&&outer.right>=inner.right&&outer.bottom>=inner.bottom;
function writeStyles(node,values) {for(const [key,value]of Object.entries(values))if(node.style[key]!==value)node.style[key]=value;}
function writeAttribute(node,name,value) {
  const previous=node.getAttribute?.(name)??node.attributes?.[name];
  if(previous!==String(value))node.setAttribute(name,value);
}
function showNode(node,visible) {if(node.hidden!==!visible)node.hidden=!visible;}
function freeRectangles(viewport,obstacles) {
  let free=[viewport];
  for(const obstacle of obstacles) {
    const next=[];
    for(const rect of free) {
      if(!overlaps(rect,obstacle)){next.push(rect);continue;}
      next.push({left:rect.left,top:rect.top,right:Math.min(rect.right,obstacle.left),bottom:rect.bottom},
        {left:Math.max(rect.left,obstacle.right),top:rect.top,right:rect.right,bottom:rect.bottom},
        {left:rect.left,top:rect.top,right:rect.right,bottom:Math.min(rect.bottom,obstacle.top)},
        {left:rect.left,top:Math.max(rect.top,obstacle.bottom),right:rect.right,bottom:rect.bottom});
    }
    const valid=next.filter(rect=>area(rect)>0);
    free=valid.filter((rect,index)=>!valid.some((other,otherIndex)=>otherIndex!==index&&contains(other,rect)
      &&(!contains(rect,other)||otherIndex<index)));
  }
  return free.sort((a,b)=>area(b)-area(a));
}
function arrangeLabels(labels,viewport,obstacles) {
  const localPositions=labels.map(({width,height,point})=>[[point.x+8,point.y-height/2],[point.x-width/2,point.y-height-8],
    [point.x-width/2,point.y+8],[point.x-width-8,point.y-height/2],
    [point.x+8,point.y-height-8],[point.x+8,point.y+8],[point.x-width-8,point.y-height-8],[point.x-width-8,point.y+8]]);
  // The original search's first path is overwhelmingly the common case. Try
  // that same path before constructing/sorting all distant screen candidates.
  const near=[];
  for(const [index,{width,height}]of labels.entries()){
    const rect=localPositions[index].map(([left,top])=>({left,top,right:left+width,bottom:top+height}))
      .find(rect=>contains(viewport,rect)&&obstacles.every(obstacle=>!overlaps(rect,obstacle))
        &&near.every(other=>!overlaps(rect,inflate(other,GAP))));
    if(!rect)break;near.push(rect);
  }
  if(near.length===labels.length)return {placements:near,free:[]};
  const free=freeRectangles(viewport,obstacles);
  const candidates=labels.map(({width,height,point},index)=>{
    const local=localPositions[index];
    const screen=free.flatMap(rect=>{
      if(rect.right-rect.left<width||rect.bottom-rect.top<height)return [];
      const positions=[];
      for(let i=0;i<labels.length;i++) {
        for(const x of [rect.left,rect.right-width])for(const y of [rect.top+i*(height+GAP),rect.bottom-height-i*(height+GAP)])positions.push([x,y]);
        for(const y of [rect.top,rect.bottom-height])for(const x of [rect.left+i*(width+GAP),rect.right-width-i*(width+GAP)])positions.push([x,y]);
      }
      return positions.filter(([x,y])=>x>=rect.left&&y>=rect.top&&x+width<=rect.right&&y+height<=rect.bottom);
    }).sort((a,b)=>Math.hypot(a[0]+width/2-point.x,a[1]+height/2-point.y)-Math.hypot(b[0]+width/2-point.x,b[1]+height/2-point.y));
    const seen=new Set();
    return [...local,...screen].map(([left,top])=>({left,top,right:left+width,bottom:top+height}))
      .filter(rect=>contains(viewport,rect)&&obstacles.every(obstacle=>!overlaps(rect,obstacle)))
      .filter(rect=>{const key=`${rect.left}/${rect.top}`;if(seen.has(key))return false;seen.add(key);return true;}).slice(0,40);
  });
  let attempts=0;
  const find=(index,placed)=>{
    if(index===labels.length)return placed;
    if(++attempts>4096)return null;
    for(const rect of candidates[index])if(placed.every(other=>!overlaps(rect,inflate(other,GAP)))) {
      const result=find(index+1,[...placed,rect]);if(result)return result;
    }
    return null;
  };
  return {placements:find(0,[]),free};
}
function checkedBounds(bounds) {
  if (!vector(bounds?.min) || !vector(bounds?.max) || bounds.min.some((value,index)=>value>bounds.max[index])
    || bounds.min.every((value,index)=>value===bounds.max[index])) throw new RangeError('A finite nonempty world bounding box is required');
  return { min:bounds.min.slice(), max:bounds.max.slice() };
}
function checkedOffset(value) { if(!vector(value))throw new TypeError('World offset must have three finite coordinates');return value.slice(); }
function trustedUnit(unit) {
  const symbol=typeof unit?.symbol==='string'?unit.symbol.trim():'';
  return symbol && symbol.length<=24 && !/[\u0000-\u001f\u007f]/.test(symbol)
    && Number.isFinite(unit.metersPerUnit) && unit.metersPerUnit>0
    ? Object.freeze({symbol,metersPerUnit:unit.metersPerUnit}):null;
}
function numberText(value) {
  if(value===0)return '0';
  return Number(value.toPrecision(6)).toString();
}


function lengthText(min,max) {
  const value=max-min;if(Number.isFinite(value))return numberText(value);
  const half=max/2-min/2,exponent=Math.floor(Math.log10(half));
  return `${numberText(half/(10**exponent)*2)}e+${exponent}`;
}
function metersValue(min,max,factor) {
  const direct=(max-min)*factor;
  const value=Number.isFinite(direct)?direct:(max/2-min/2)*factor*2;
  return Number.isFinite(value)&&!(value===0&&max>min)?value:null;
}

/** Bounds are ORIGINAL, un-exploded coordinates. An optional affine component
 * frame places exact local bounds; absent a frame, legacy world bounds work.
 * Offset translates presentation only. This owns no identities or RAF loop. */
export function createAxisDimensions({scene,camera,container,requestRender=()=>{},getObstacles=()=>[],document:domDocument=globalThis.document}) {
  if (!scene?.isObject3D || !camera?.isCamera || !container || !domDocument?.createElement || typeof requestRender!=='function'||typeof getObstacles!=='function') {
    throw new TypeError('Axis dimensions require a scene, camera, container and document');
  }
  let current=null,disposed=false;
  const active = () => { if(disposed)throw new Error('Axis dimensions are disposed'); };
  function place(state) {
    scene.updateWorldMatrix(true,false);
    const world=new Matrix4().makeScale(state.scale,state.scale,state.scale).setPosition(...state.center);
    if(state.frame)world.premultiply(state.frame);
    state.offset.forEach((value,index)=>world.elements[12+index]+=value);
    const position=world.elements.slice(12,15);
    const inverse=scene.matrixWorld.clone().invert();
    state.group.visible=position.every(Number.isFinite)&&inverse.elements.every(Number.isFinite)&&scene.matrixWorld.determinant()!==0;
    if(state.group.visible) {
      state.group.matrix.multiplyMatrices(inverse,world);state.group.matrixWorldNeedsUpdate=true;
      state.group.updateWorldMatrix(true,true);
    }
  }
  function floatLabel(state,label) {
    if(label.element.parentNode!==state.dom)state.dom.append(label.element);
    if(label.presentation==='labels')return;
    writeStyles(label.element,{position:'absolute',width:'max-content',maxWidth:'none',maxHeight:'none',whiteSpace:'nowrap',overflow:'visible',textOverflow:'clip'});
    label.presentation='labels';
  }
  function measureText(state,width,height) {
    const key=JSON.stringify([width,height,state.title.textContent,state.title.style.font,
      ...state.labels.flatMap(({element})=>[element.textContent,element.style.font])]);
    if(state.measurementKey===key)return;
    // Only a new value/font/viewport needs natural text measurement. Batch all
    // preparation writes before the read pass, never per animated camera frame.
    showNode(state.dom,true);showNode(state.title,true);showNode(state.summaryDom,false);
    for(const label of state.labels){floatLabel(state,label);showNode(label.element,true);}
    state.titleSize={width:state.title.offsetWidth||112,height:state.title.offsetHeight||24};
    for(const label of state.labels)label.naturalSize={width:label.element.offsetWidth||label.element.textContent.length*7+14,height:label.element.offsetHeight||24};
    state.measurementKey=key;
  }
  function project(state) {
    place(state);camera.updateWorldMatrix(true,false);
    const width=container.clientWidth,height=container.clientHeight;
    const hasViewport=Number.isFinite(width)&&Number.isFinite(height)&&width>0&&height>0;
    measureText(state,width,height);
    const padding=hasViewport?Math.min(8,width/2,height/2):0;
    const viewport={left:padding,top:padding,right:width-padding,bottom:height-padding};
    const externalObstacles=(getObstacles()??[]).filter(rect=>rect&&[rect.left,rect.top,rect.right,rect.bottom].every(Number.isFinite)
      &&rect.right>rect.left&&rect.bottom>rect.top).map(rect=>inflate(rect,GAP));
    const obstacles=externalObstacles.slice();
    const titleRect={left:padding,top:padding,right:padding+state.titleSize.width,bottom:padding+state.titleSize.height};
    const titleVisible=hasViewport&&contains(viewport,titleRect)&&obstacles.every(rect=>!overlaps(rect,titleRect));
    if(titleVisible)obstacles.push(inflate(titleRect,GAP));
    const labels=[];
    for(const label of state.labels) {
      const {element,anchor,guide}=label;
      let visible=hasViewport&&state.group.visible;
      const world=new Vector3(...anchor).applyMatrix4(state.group.matrixWorld);
      const view=world.clone().applyMatrix4(camera.matrixWorldInverse);
      const projected=world.clone().project(camera);
      visible=visible&&[...world.toArray(),...view.toArray(),...projected.toArray()].every(Number.isFinite)
        &&view.z<0&&projected.z>=-1&&projected.z<=1;
      if(!visible){showNode(element,false);showNode(guide,false);}
      if(!visible)continue;
      labels.push({...label,...label.naturalSize,point:{x:(projected.x+1)*width/2,y:(1-projected.y)*height/2}});
    }
    const {placements}=arrangeLabels(labels,viewport,obstacles);
    if(labels.length&&!placements) {
      // A single complete scrollable region is more honest than dropping an
      // axis, truncating its value, or covering a tool button. It never captures
      // model pointer gestures; tabindex permits deliberate keyboard scrolling.
      const space=freeRectangles(viewport,externalObstacles)[0];
      const blocked=!space;
      writeAttribute(state.dom,'data-layout',blocked?'blocked':'summary');
      writeAttribute(state.dom,'data-layout-limited','true');showNode(state.title,false);
      writeStyles(state.summaryDom,blocked
        ?{left:'0px',top:'0px',width:'1px',height:'1px',clipPath:'inset(50%)',overflow:'hidden'}
        :{left:`${space.left}px`,top:`${space.top}px`,width:`${space.right-space.left}px`,
          height:`${Math.min(space.bottom-space.top,32+state.labels.reduce((sum,label)=>sum+label.naturalSize.height+GAP,0))}px`,clipPath:'none',overflow:'auto'});
      showNode(state.summaryDom,true);
      for(const label of state.labels) {
        const {element,guide}=label;showNode(element,true);showNode(guide,false);
        writeStyles(element,{position:'relative',left:'0px',top:'0px',width:'100%',maxWidth:`${Math.max(0,(space?.right??1)-(space?.left??0))}px`,
          maxHeight:'none',whiteSpace:'normal',overflow:'visible',textOverflow:'clip',overflowWrap:'anywhere',boxSizing:'border-box'});
        if(element.parentNode!==state.summaryDom)state.summaryDom.append(element);
        label.presentation='summary';
      }
      showNode(state.dom,true);return true;
    }
    writeAttribute(state.dom,'data-layout','labels');writeAttribute(state.dom,'data-layout-limited','false');
    showNode(state.title,titleVisible);showNode(state.summaryDom,false);
    for(const [index,label]of labels.entries()) {
      const rect=placements[index];
      const {element,guide,point}=label;
      floatLabel(state,state.labels.find(value=>value.element===element));showNode(element,true);
      writeStyles(element,{left:`${rect.left}px`,top:`${rect.top}px`});
      const end={x:Math.max(rect.left,Math.min(rect.left+label.width,point.x)),y:Math.max(rect.top,Math.min(rect.top+label.height,point.y))};
      const length=Math.hypot(end.x-point.x,end.y-point.y);
      showNode(guide,length>=1);
      writeStyles(guide,{left:`${point.x}px`,top:`${point.y}px`,width:`${length}px`,transform:`rotate(${Math.atan2(end.y-point.y,end.x-point.x)}rad)`});
      for(const [key,value]of Object.entries({anchorX:point.x,anchorY:point.y,labelX:end.x,labelY:end.y}))writeAttribute(guide,`data-${key.replace(/[A-Z]/g,letter=>'-'+letter.toLowerCase())}`,value);
    }
    showNode(state.dom,labels.length>0);return labels.length>0;
  }
  function release(render=true) {
    if(!current)return false;
    current.group.removeFromParent();for(const {guide}of current.labels)guide.remove();current.summaryDom.remove();current.dom.remove();
    if(current.restorePosition!==null && container.style.position==='relative')container.style.position=current.restorePosition;
    const geometries=new Set(),materials=new Set();
    for(const child of current.group.children){geometries.add(child.geometry);materials.add(child.material);}
    geometries.forEach(geometry=>geometry.dispose());materials.forEach(material=>material.dispose());
    current=null;if(render)requestRender();return true;
  }
  return {
    show({bounds,worldOffset=[0,0,0],unit}={}) {
      active();const source=checkedBounds(bounds),offset=checkedOffset(worldOffset);
      const frame=bounds?.frame===undefined?null:new Matrix4().fromArray(bounds.frame);
      if(frame&&(!Array.isArray(bounds.frame)||bounds.frame.length!==16||!frame.elements.every(Number.isFinite)
        ||frame.elements[3]!==0||frame.elements[7]!==0||frame.elements[11]!==0||frame.elements[15]!==1||Math.abs(frame.determinant())<1e-18))throw new TypeError('A finite affine component frame is required');
      const measurements=bounds?.measurements;
      const dimensionLabel=frame?'构件局部尺寸':'模型轴包围尺寸';
      const lengths=source.max.map((value,index)=>value-source.min[index]);
      const center=source.min.map((value,index)=>value/2+source.max[index]/2);
      const half=source.max.map((value,index)=>Number.isFinite(lengths[index])?lengths[index]/2:value/2-source.min[index]/2);
      const scale=Math.max(Number.MIN_VALUE,...half);
      const min=source.min.map((value,index)=>(value-center[index])/scale),max=source.max.map((value,index)=>(value-center[index])/scale);
      const group=new Group();group.name='viewer-axis-dimensions';group.matrixAutoUpdate=false;
      const calibratedUnit=trustedUnit(unit),unitLabel=calibratedUnit?.symbol??'模型单位（未校准）';
      const axisScale=index=>frame?Math.hypot(...frame.elements.slice(index*4,index*4+3)):1;
      const formatted=Object.freeze(Object.fromEntries(AXES.map((axis,index)=>[axis.key,measurements?.axes?.[axis.key]
        ??`${frame?numberText(lengths[index]*axisScale(index)):lengthText(source.min[index],source.max[index])} ${unitLabel}`])));
      const dom=domDocument.createElement('div');dom.setAttribute('aria-label',dimensionLabel);dom.setAttribute('role','group');dom.setAttribute('data-axis-dimensions','true');
      Object.assign(dom.style,{position:'absolute',inset:'0',pointerEvents:'none',overflow:'hidden'});
      const annotation=measurements?.note?.includes('与当前几何')?` · ${measurements.note}`:'';
      const title=domDocument.createElement('div');title.textContent=dimensionLabel;
      Object.assign(title.style,{position:'absolute',left:'8px',top:'8px',maxWidth:'calc(100% - 16px)',whiteSpace:'normal',padding:'4px 6px',font:'12px sans-serif',color:'#334155',background:'rgba(255,255,255,.94)',pointerEvents:'none'});
      dom.append(title);const labels=[];
      const summaryDom=domDocument.createElement('div');summaryDom.setAttribute('data-dimension-summary','true');summaryDom.setAttribute('role','region');summaryDom.setAttribute('tabindex','0');
      summaryDom.setAttribute('aria-label',`${frame?'构件局部':'模型轴'}尺寸摘要 · X/Y/Z · 单位 ${unitLabel} · 可用键盘滚动`);
      Object.assign(summaryDom.style,{position:'absolute',pointerEvents:'none',overflow:'auto',background:'rgba(255,255,255,.96)',borderRadius:'3px',boxSizing:'border-box'});
      const summaryTitle=domDocument.createElement('div');summaryTitle.textContent=`${dimensionLabel} · ${unitLabel}`;
      Object.assign(summaryTitle.style,{padding:'4px 7px',font:'600 12px sans-serif',color:'#334155',overflowWrap:'anywhere'});
      summaryDom.append(summaryTitle);summaryDom.hidden=true;dom.append(summaryDom);

      const padding=source.min.map(value=>!frame&&Number.isFinite(value-scale*.06)?.06:0);
      AXES.forEach((axis,index)=>{
        const first=min.map((value,coordinate)=>coordinate===index?value:value-padding[coordinate]),last=first.slice();last[index]=max[index];
        const geometry=new BufferGeometry().setAttribute('position',new Float32BufferAttribute([...first,...last],3));
        // Three renders its transparent pass after all opaque objects, even
        // with a high renderOrder. Opaque measurement lines would be painted
        // over by the model's translucent surfaces despite depthTest:false.
        const line=new Line(geometry,new LineBasicMaterial({color:axis.color,transparent:true,opacity:1,depthTest:false,depthWrite:false,toneMapped:false}));
        const ends=new Points(geometry,new PointsMaterial({color:axis.color,transparent:true,opacity:1,size:5,sizeAttenuation:false,depthTest:false,depthWrite:false,toneMapped:false}));
        line.name=`axis-dimension-${axis.key}`;ends.name=`axis-dimension-${axis.key}-ends`;
        line.renderOrder=10000;ends.renderOrder=10001;group.add(line,ends);
        const label=domDocument.createElement('div');label.setAttribute('data-axis',axis.key);label.textContent=`${axis.name} ${formatted[axis.key]}`;
        Object.assign(label.style,{position:'absolute',pointerEvents:'none',padding:'4px 7px',font:'600 12px sans-serif',whiteSpace:'nowrap',overflow:'hidden',textOverflow:'ellipsis',background:'rgba(255,255,255,.96)',borderRadius:'3px',color:['#b91c1c','#15803d','#1d4ed8'][index]});
        const guide=domDocument.createElement('div');guide.setAttribute('data-axis-guide',axis.key);guide.setAttribute('aria-hidden','true');
        Object.assign(guide.style,{position:'absolute',height:'1px',pointerEvents:'none',transformOrigin:'0 0',background:['#b91c1c','#15803d','#1d4ed8'][index],opacity:'.8'});
        dom.append(guide,label);labels.push({element:label,guide,anchor:first.map((value,coordinate)=>value/2+last[coordinate]/2)});

      });
      if(annotation){
        // Keep source/segment conflicts visible even when another tool occupies
        // the fixed title corner. The note participates in the same collision
        // layout and complete narrow-screen summary as the three values.
        const element=domDocument.createElement('div');element.setAttribute('data-dimension-note','true');element.textContent=measurements.note;
        Object.assign(element.style,{position:'absolute',pointerEvents:'none',padding:'4px 7px',font:'12px sans-serif',whiteSpace:'nowrap',background:'rgba(255,255,255,.96)',borderRadius:'3px',color:'#475569'});
        const guide=domDocument.createElement('div');guide.setAttribute('aria-hidden','true');
        Object.assign(guide.style,{position:'absolute',height:'1px',pointerEvents:'none',transformOrigin:'0 0',background:'#64748b',opacity:'.8'});
        dom.append(guide,element);labels.push({element,guide,anchor:[0,0,0]});
      }
      const summary=Object.freeze({label:dimensionLabel,calibrated:Boolean(calibratedUnit),unit:calibratedUnit,unitLabel,formatted,
        lengths:Object.freeze(Object.fromEntries(AXES.map((axis,index)=>[axis.key,Number.isFinite(lengths[index]*axisScale(index))?lengths[index]*axisScale(index):null]))),
        meters:calibratedUnit?Object.freeze(Object.fromEntries(AXES.map((axis,index)=>[axis.key,metersValue(source.min[index],source.max[index],calibratedUnit.metersPerUnit*axisScale(index))]))):null});
      release(false);let restorePosition=null;
      if(container.style && domDocument.defaultView?.getComputedStyle(container).position==='static'){
        restorePosition=container.style.position??'';container.style.position='relative';
      }
      current={group,center,scale,frame,offset,summary,dom,title,summaryDom,labels,restorePosition};scene.add(group);container.append(dom);project(current);requestRender();return summary;
    },
    setOffset(offset,{render=true}={}) { active();const next=checkedOffset(offset);if(!current)return false;current.offset=next;project(current);if(render)requestRender();return true; },
    update() { if(disposed||!current)return false;return project(current); },
    clear() { return release(); },
    dispose() { if(disposed)return;release();disposed=true; },
  };
}
