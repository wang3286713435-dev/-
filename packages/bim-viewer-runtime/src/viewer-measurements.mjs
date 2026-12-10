import {viewerMeasurementCoordinates} from './viewer-measurement-coordinates.mjs';
import {Group,BufferGeometry,Float32BufferAttribute,Line,LineBasicMaterial,Points,PointsMaterial,Vector3} from 'three';
import {createViewerInteractionMode} from './viewer-interaction-mode.mjs';
import {createViewerPointMeasurement,formatViewerDistance} from './viewer-point-measurement.mjs';
import {viewerAngleDegrees,formatViewerAngle} from './viewer-angle-measurement.mjs';
import {computeViewerPolygonArea,MAX_VIEWER_AREA_POINTS} from './viewer-polygon-area.mjs';
import {pickViewerSurface} from './viewer-surface-pick.mjs';
import {readViewerSurfaceGeometry} from './viewer-surface-geometry.mjs';
import {createViewerClearanceClient} from './viewer-clearance-client.mjs';
import {createViewerMobileFloatingDock} from './viewer-mobile-floating-dock.mjs';

const statusText={CONTACT:'接触：0.000 m',INTERSECTION:'构件相交',CONTAINMENT:'构件包含，净距不可用',UNRELIABLE:'几何不完整或不可靠，净距不可用',BUDGET_EXCEEDED:'构件过于复杂，超出本设备计算范围'};
const angleHint=['轻点模型表面，选择第 1 点（第一条边的端点）','轻点模型表面，选择第 2 点（角的顶点）','轻点模型表面，选择第 3 点（另一条边的端点）'];
const areaFailure={
 TOO_FEW_POINTS:'至少选择 3 个边界点',
 TOO_MANY_POINTS:`最多选择 ${MAX_VIEWER_AREA_POINTS} 个边界点`,
 INVALID_UNIT:'模型单位未校准，无法计算平方米',
 INVALID_POINT:'边界点不可用，请撤销后重新取点',
 DUPLICATE_POINT:'边界点重合，请撤销后重新取点',
 DEGENERATE:'边界没有围成有效区域，请撤销后重新取点',
 NON_PLANAR:'边界点不在同一平面，请撤销不在该平面的点',
 SELF_INTERSECTING:'边界交叉或重叠，请沿轮廓顺序取点',
};
const formatViewerArea=squareMeters=>squareMeters<.001?'＜0.001 m²':`${squareMeters.toFixed(3)} m²`;
function clearanceFailureComponent(result){
 const diagnostic=result?.diagnostics,flags=['watertight','consistent','nonzeroVolume','manifoldVertices'];
 if(diagnostic?.reason!=='OPEN_OR_INVALID_SOLID')return null;
 if(flags.some(flag=>diagnostic.topologyA?.[flag]===false))return 0;
 if(flags.every(flag=>diagnostic.topologyA?.[flag]===true)&&flags.some(flag=>diagnostic.topologyB?.[flag]===false))return 1;
 return null;
}
export function createViewerMeasurements({container,toolbar,document=container.ownerDocument,scene,camera,canvas,getContext,onMode=()=>{},requestRender=()=>{},renderFrame=()=>{},onChange=()=>{}}){
 const listeners=[],listen=(node,event,callback)=>{node.addEventListener(event,callback);listeners.push(()=>node.removeEventListener(event,callback));};
 const el=(tag,text)=>{const node=document.createElement(tag);if(text)node.textContent=text;return node;};
 const button=(text,callback)=>{const b=el('button',text);b.type='button';listen(b,'click',callback);return b;};
 const trigger=button('测量',()=>togglePanel());trigger.id='measurement-toggle';trigger.className='viewer-toolbar__button';trigger.textContent='';const icon=el('span');icon.className='viewer-toolbar__icon';icon.dataset.icon='measure';icon.setAttribute('aria-hidden','true');const triggerLabel=el('span','测量');triggerLabel.className='viewer-toolbar__label';trigger.append(icon,triggerLabel);trigger.title='测量';trigger.setAttribute('aria-label','测量');trigger.disabled=true;toolbar.insertBefore(trigger,toolbar.querySelector('#tools-toggle'));
 const panel=el('section');panel.className='viewer-measure-panel';panel.hidden=true;panel.setAttribute('aria-label','测量控制');
 panel.setAttribute('tabindex','-1');
 const header=el('header');header.className='viewer-measure-header';const title=el('strong','测量');title.className='viewer-measure-title';header.append(title,button('收起',()=>dock.collapse()),button('退出',()=>setMode('browse')));
 const tabs=el('div');tabs.className='viewer-measure-mode-tabs';
 const pointButton=button('两点测距',()=>setMode('point-measure')),clearanceButton=button('构件净距',()=>setMode('clearance-measure'));
 const angleButton=button('三点角度',()=>setMode('angle-measure')),areaButton=button('围合面积',()=>setMode('area-measure'));
 tabs.append(pointButton,clearanceButton,angleButton,areaButton);
 const message=el('p');message.setAttribute('role','status');const resultText=el('p');const actions=el('div');actions.className='viewer-review-row';
 const undo=button('撤销',()=>undoPick()),clear=button('重置',()=>resetCurrent()),cancel=button('取消计算',()=>cancelCalculation());
 const closeArea=button('闭合计算',completeArea);
 const resultActions=el('div');resultActions.className='viewer-measure-result-actions';
 const keep=button('✓',()=>finishResult(true)),discard=button('×',()=>finishResult(false));
 keep.className='viewer-measure-keep';keep.setAttribute('aria-label','保留本次结果');keep.title='保留本次结果';discard.className='viewer-measure-discard';discard.setAttribute('aria-label','取消本次');discard.title='取消本次';resultActions.append(keep,discard);
 const body=el('div');body.className='viewer-measure-body';
 const edge=button('',()=>{});edge.className='viewer-measure-edge';edge.setAttribute('aria-label','展开测量浮窗');edge.title='展开测量浮窗';edge.hidden=true;
 const edgeIcon=el('span');edgeIcon.className='viewer-toolbar__icon';edgeIcon.dataset.icon='measure';edgeIcon.setAttribute('aria-hidden','true');edge.append(edgeIcon);
 const edgeCount=el('span');edgeCount.className='viewer-measure-edge-count';edgeCount.setAttribute('aria-hidden','true');edge.append(edgeCount);
 const lens=el('canvas');lens.className='viewer-measure-lens';lens.width=120;lens.height=120;lens.hidden=true;
 const notice=el('div');notice.className='viewer-measure-notice';notice.hidden=true;notice.setAttribute('role','status');notice.setAttribute('aria-live','polite');
 actions.append(undo,clear,closeArea,cancel);body.append(tabs,message,resultText,actions,resultActions);panel.append(header,body,edge);container.append(panel,lens,notice);
 const graphics=new Group();graphics.name='viewer-review-measurements';scene.add(graphics);const labels=new Map();
 let mode='browse',disposed=false,busy=false,pending=null,components=[],clearanceResult=null,retainedPointResults=[],revision=null,epoch=0,pickEpoch=0,panelOpen=false,feedback='',lensTimer=null;
 let anglePoints=[],angleResult=null,retainedAngleResults=[];
 let areaPoints=[],areaResult=null,retainedAreaResults=[];
 const dock=createViewerMobileFloatingDock({dock:panel,viewport:container,toggle:edge,document,isBusy:()=>false});dock.bindHandle(title);
 const ownership=createViewerInteractionMode({onChange:()=>{}});
 const point=createViewerPointMeasurement({getUnit:()=>getContext().unit,onChange:()=>sync()});
 const clearance=createViewerClearanceClient({isCurrent:binding=>!disposed&&binding===getContext().revisionKey});
 const cleanupGraphics=()=>{graphics.traverse(child=>{child.geometry?.dispose();child.material?.dispose();});graphics.clear();for(const label of labels.values())label.element.remove();labels.clear();};
 const draw=(key,points,text,color,labelAnchor,closed=false)=>{
  if(!points.length)return;const coordinates=viewerMeasurementCoordinates(points),drawGroup=new Group();drawGroup.position.fromArray(coordinates.origin);graphics.add(drawGroup);const geometry=new BufferGeometry().setAttribute('position',new Float32BufferAttribute(coordinates.relative,3));
  const dots=new Points(geometry,new PointsMaterial({color,size:9,sizeAttenuation:false,depthTest:false}));dots.renderOrder=10000;drawGroup.add(dots);
  if(points.length>=2){
   const lineGeometry=closed?new BufferGeometry().setAttribute('position',new Float32BufferAttribute([...coordinates.relative,...coordinates.relative.slice(0,3)],3)):geometry.clone();
   const line=new Line(lineGeometry,new LineBasicMaterial({color,depthTest:false}));line.renderOrder=9999;drawGroup.add(line);
  }
  if(text){const label=el('div',text);label.className='viewer-measure-label';label.dataset.measurementLabel='true';container.append(label);const anchor=labelAnchor??(points.length===2?points[0].map((v,i)=>(v+points[1][i])/2):points[0]);labels.set(key,{element:label,point:new Vector3().fromArray(anchor)});}
 };
 function sync(){
  if(disposed)return;cleanupGraphics();const state=point.getState();
  const points=state.points.map(value=>value.point);if(state.candidate)points.push(state.candidate.point);
  const text=state.result?.status==='READY'?`两点 ${formatViewerDistance(state.result.meters)}`:state.result?'两点距离：模型单位未校准':null;draw('point',points,text,0x2563eb);
  for(const [index,result]of retainedPointResults.entries())draw(`retained-point-${index}`,result.points,`两点 ${formatViewerDistance(result.meters)}`,0x2563eb);
  const angleText=angleResult?`角度 ${formatViewerAngle(angleResult.degrees)}`:null;
  draw('angle',anglePoints,angleText,0x7c3aed,anglePoints[1]);
  for(const [index,result]of retainedAngleResults.entries())draw(`retained-angle-${index}`,result.points,`角度 ${formatViewerAngle(result.degrees)}`,0x7c3aed,result.points[1]);
  const areaText=areaResult?`面积 ${formatViewerArea(areaResult.squareMeters)}`:null;
  draw('area',areaPoints,areaText,0xb45309,areaPoints[0],!!areaResult);
  for(const [index,result]of retainedAreaResults.entries())draw(`retained-area-${index}`,result.points,`面积 ${formatViewerArea(result.squareMeters)}`,0xb45309,result.points[0],true);
  if(!validClearance())for(const [index,component]of components.entries())if(component.pickPoint)draw(`component-${index}`,[component.pickPoint],`构件 ${index+1}`,0x16a34a);
  if(['CLEAR','CONTACT','INTERSECTION'].includes(clearanceResult?.status)&&clearanceResult?.points)draw('clearance',clearanceResult.points,clearanceResult.label,0x16a34a);
  const choosing=mode==='point-measure',angling=mode==='angle-measure',outlining=mode==='area-measure',completed=hasResult();
  const selected=choosing?state.points.length:angling?anglePoints.length:outlining?areaPoints.length:components.length;
  const required=angling?3:2;
  const areaHint=selected>=3?`已选 ${selected} 点，可继续沿轮廓取点或闭合计算`:'在同一平面上沿轮廓取点，至少选择 3 点';
  message.textContent=busy?'正在计算完整构件表面净距…':feedback||(mode==='browse'?'请选择测量方式':completed?'本次结果已计算，可保留或取消':choosing?`轻点模型表面，选择第 ${selected+1} 点`:angling?angleHint[selected]:outlining?areaHint:`轻点选择第 ${selected+1} 个完整构件`);
  resultText.textContent=mode==='browse'?(text??angleText??areaText??clearanceResult?.label??''):choosing?(text??''):angling?(angleText??''):outlining?(areaText??''):clearanceResult?.label??'';
  cancel.hidden=!busy;resultActions.hidden=!completed||mode==='browse';undo.disabled=mode==='browse'||!selected;clear.disabled=!getState().hasMeasurements&&!busy;
  closeArea.hidden=!outlining||completed;closeArea.disabled=!outlining||completed||selected<3;
  pointButton.setAttribute('aria-pressed',String(choosing));clearanceButton.setAttribute('aria-pressed',String(mode==='clearance-measure'));angleButton.setAttribute('aria-pressed',String(angling));
  areaButton.setAttribute('aria-pressed',String(outlining));
  trigger.setAttribute('aria-pressed',String(panelOpen||mode!=='browse'));panel.hidden=!panelOpen&&mode==='browse';
  title.textContent=choosing?'两点测距':angling?'三点角度':outlining?'围合面积':mode==='clearance-measure'?'构件净距':'测量';
  const progress=outlining?`${selected} 点`:`${selected}/${required}`;
  edge.setAttribute('aria-label',`展开测量浮窗${mode==='browse'?'':`，${title.textContent}，已选 ${progress}`}`);
  edgeCount.textContent=outlining?String(selected):progress;edgeCount.hidden=mode==='browse';notice.textContent=feedback;notice.hidden=!feedback||mode==='browse';
  dock.update();
  update();requestRender();onChange(getState());
 }
 const validClearance=()=>['CLEAR','CONTACT','INTERSECTION'].includes(clearanceResult?.status);
 function hasResult(){return mode==='point-measure'?point.getState().result?.status==='READY':mode==='angle-measure'?!!angleResult:mode==='area-measure'?!!areaResult:mode==='clearance-measure'?validClearance():false;}
 function hideLens(){if(lensTimer!==null)clearTimeout(lensTimer);lensTimer=null;lens.hidden=true;}
 function cancelPending(){pending?.abort();pending=null;clearance.cancel();busy=false;epoch++;pickEpoch++;ownership.invalidate();hideLens();sync();}
 function togglePanel(){if(disposed)return;if(panel.hidden){panelOpen=true;sync();dock.expand();}else if(panel.dataset.folded==='true')dock.expand();else if(mode==='browse'){panelOpen=false;sync();}else dock.collapse();}
 function setMode(next){
  if(disposed)return;if(!['browse','point-measure','clearance-measure','angle-measure','area-measure'].includes(next))throw new TypeError('Unknown measurement mode');
  cancelPending();feedback='';
  if(next!=='browse'){point.clear();components=[];clearanceResult=null;anglePoints=[];angleResult=null;areaPoints=[];areaResult=null;}
  else{if(point.getState().result?.status!=='READY')point.clear();if(!validClearance()){components=[];clearanceResult=null;}if(!angleResult)anglePoints=[];if(!areaResult)areaPoints=[];}
  mode=next;panelOpen=next!=='browse';ownership.enter(next);onMode(next);sync();if(next!=='browse')dock.collapse();
 }
 function clearCurrent(){cancelPending();feedback='';point.clear();components=[];clearanceResult=null;anglePoints=[];angleResult=null;areaPoints=[];areaResult=null;sync();}
 function clearAll(){retainedPointResults=[];retainedAngleResults=[];retainedAreaResults=[];clearCurrent();}
 function resetCurrent(){clearAll();if(mode!=='browse')dock.collapse();}
 function undoPick(){
  cancelPending();feedback='';
  if(mode==='point-measure')point.undo();
  else if(mode==='angle-measure'){angleResult=null;anglePoints=anglePoints.slice(0,-1);}
  else if(mode==='area-measure'){areaResult=null;areaPoints=areaPoints.slice(0,-1);}
  else{clearanceResult=null;components.pop();}
  sync();
 }
 function cancelCalculation(){cancelPending();components=components.slice(0,1);clearanceResult=null;feedback='已取消计算，可继续选择第二个构件';sync();}
 function finishResult(retain){
  if(!hasResult())return;
  if(mode==='point-measure'){
   const result=point.getState().result;cancelPending();
   if(retain)retainedPointResults=[...retainedPointResults,result];
   feedback='';point.clear();panelOpen=true;sync();return;
  }
  if(mode==='angle-measure'){
   cancelPending();if(retain)retainedAngleResults=[...retainedAngleResults,angleResult];
   feedback='';anglePoints=[];angleResult=null;panelOpen=true;sync();return;
  }
  if(mode==='area-measure'){
   cancelPending();if(retain)retainedAreaResults=[...retainedAreaResults,areaResult];
   feedback='';areaPoints=[];areaResult=null;panelOpen=true;sync();return;
  }
  if(!retain)clearCurrent();setMode('browse');
 }
 function highlightPick(event){
  renderFrame();const source=canvas.getBoundingClientRect(),sx=canvas.width/source.width,sy=canvas.height/source.height,ctx=lens.getContext('2d');
  if(ctx){ctx.clearRect(0,0,120,120);ctx.drawImage(canvas,(event.clientX-source.left-20)*sx,(event.clientY-source.top-20)*sy,40*sx,40*sy,0,0,120,120);ctx.strokeStyle='#e11d48';ctx.beginPath();ctx.moveTo(50,60);ctx.lineTo(70,60);ctx.moveTo(60,50);ctx.lineTo(60,70);ctx.stroke();
   const frame=container.getBoundingClientRect();lens.style.left=`${Math.max(8,Math.min(frame.width-104,event.clientX-frame.left-48))}px`;lens.style.top=`${Math.max(8,Math.min(frame.height-104,event.clientY-frame.top-112))}px`;lens.hidden=false;
   if(lensTimer!==null)clearTimeout(lensTimer);lensTimer=setTimeout(()=>{lens.hidden=true;lensTimer=null;},650);
  }
 }
 function acceptAnglePick(hit,event){
  const next=[...anglePoints,hit.point];
  if(next.length===2){
   const length=Math.hypot(...next[0].map((value,axis)=>value-next[1][axis]));
   if(!(length>0)||!Number.isFinite(length)){feedback='顶点不能与第 1 点重合，请重新选择顶点';sync();return;}
  }
  if(next.length===3){
   const degrees=viewerAngleDegrees(...next);
   if(degrees===null){feedback='第 3 点不能与顶点重合，请重新取点';sync();return;}
   angleResult=Object.freeze({degrees,points:Object.freeze([...next])});
  }
  anglePoints=next;
  feedback=next.length===1?angleHint[1]:next.length===2?angleHint[2]:'';
  if(angleResult)resultReady();else sync();
  highlightPick(event);
 }
 function acceptAreaPick(hit,event){
  if(areaPoints.length>=MAX_VIEWER_AREA_POINTS){feedback=areaFailure.TOO_MANY_POINTS;sync();return;}
  if(areaPoints.some(point=>point.every((value,axis)=>value===hit.point[axis]))){
   feedback='这个边界点已选。选其他点，或点击闭合计算结束';sync();return;
  }
  areaPoints=[...areaPoints,hit.point];
  feedback=areaPoints.length>=3?`已选 ${areaPoints.length} 点，沿轮廓继续取点，或闭合计算`:'请继续沿同一平面的轮廓取点';
  sync();if(areaPoints.length===3)dock.expand();
  highlightPick(event);
 }
 function completeArea(){
  if(disposed||mode!=='area-measure'||areaResult||areaPoints.length<3)return;
  const context=getContext();
  if(!context.ready||context.explosion!==0||context.busy){feedback='请先等模型完成更新，再闭合计算';sync();return;}
  cancelPending();
  const scale=context.unit?.status==='BOUND'?context.unit.unit?.metersPerUnit:null;
  const result=computeViewerPolygonArea(areaPoints,scale);
  if(result.status!=='READY'){feedback=areaFailure[result.status]??'无法计算面积，请检查取点';sync();return;}
  areaResult=Object.freeze({squareMeters:result.squareMeters,points:Object.freeze([...areaPoints])});
  feedback='';resultReady();
 }
 function resultReady(){panelOpen=true;sync();dock.expand();}
 async function computeClearance(){
  if(components.length!==2||busy)return;
  const context=getContext();if(context.explosion!==0||context.busy){feedback='请先还原构件展开，再测量净距';components.pop();sync();return;}
  if(context.unit?.status!=='BOUND'){feedback='模型单位未校准，已保留第一个构件';components.pop();sync();return;}
  const job=new AbortController(),stamp=++epoch;pending=job;busy=true;sync();const binding=context.revisionKey;
  const current=()=>!disposed&&!job.signal.aborted&&epoch===stamp&&getContext().revisionKey===binding;
  let readingComponent=null;
  try{
   const surfaces=[];for(const [index,component]of components.entries()){readingComponent=index;surfaces.push(await readViewerSurfaceGeometry({model:context.baseModel,localIds:component.localIds,geometryLocalIds:context.geometryIds,signal:job.signal,isCurrent:current,maxTriangles:25000,maxBytes:24*1024*1024}));}readingComponent=null;
   const result=await clearance.compute({a:surfaces[0],b:surfaces[1],binding,signal:job.signal});if(!current())return;
   const scale=context.unit.unit.metersPerUnit;
   clearanceResult={...result,label:result.status==='CLEAR'?`净距 ${formatViewerDistance(result.distanceWorld*scale)}`:statusText[result.status]??'净距不可用'};
   if(!validClearance()){
    const failedComponent=clearanceFailureComponent(result),retainFirst=failedComponent===1;
    components=retainFirst?components.slice(0,1):[];
    feedback=`${clearanceResult.label}，${failedComponent===0?'第一个构件几何不可用':retainFirst?'第二个构件几何不可用':'无法确定失败构件'}，${retainFirst?'已保留第一个构件，请直接选择另一个构件':'已重置本组，请重新选择第一个构件'}`;
   }
  }catch(error){if(current()){
    const globalFailure=['GEOMETRY_CHANGED','GEOMETRY_PLACEMENT_CHANGED','INVALID_AFFINE_TRANSFORM','SINGULAR_TRANSFORM'].includes(error.code);
    const retainFirst=readingComponent===1&&!globalFailure;
    clearanceResult={status:'UNAVAILABLE',label:error.name==='AbortError'?'已取消':readingComponent===0?'第一个构件几何不可用':retainFirst?'第二个构件几何不可用':'净距计算失败，无法确定失败构件'};
    components=retainFirst?components.slice(0,1):[];
    feedback=`${clearanceResult.label}，${retainFirst?'已保留第一个构件，请直接选择另一个构件':'已重置本组，请重新选择第一个构件'}`;
  }}
  finally{if(pending===job){busy=false;pending=null;if(getContext().revisionKey!==binding){components=[];clearanceResult=null;}sync();if(validClearance())resultReady();}}
 }
 async function handleTap(event){
  if(mode==='browse')return false;const context=getContext();if(!context.ready||busy)return true;
  if(context.explosion!==0||context.busy){message.textContent='请先还原构件展开，再测量';return true;}
  if(hasResult()){message.textContent='请保留、取消或重置本次结果';return true;}
  cancelPending();const stamp=++pickEpoch,pose=camera.matrixWorld.elements.slice(),projection=camera.projectionMatrix.elements.slice();
  const current=()=>!disposed&&pickEpoch===stamp&&getContext().revisionKey===context.revisionKey&&pose.every((v,i)=>v===camera.matrixWorld.elements[i])&&projection.every((v,i)=>v===camera.projectionMatrix.elements[i]);
  try{
   await context.waitForDisplay?.();if(!current())return true;const visual=getContext();
   const hit=await pickViewerSurface({model:visual.model,camera,canvas,clientX:event.clientX,clientY:event.clientY,hiddenIds:visual.hiddenIds,planes:visual.planes,isCurrent:current});if(!current())return true;
   if(!hit){feedback='未捕捉到可见的真实模型表面，请直接再点';sync();return true;}
   if(mode==='point-measure'){
    feedback='';point.accept(hit);highlightPick(event);
    if(point.getState().result){if(point.getState().result.status==='READY')resultReady();else{point.undo();feedback='模型单位未校准或距离不可用，已保留第一点';sync();}}
   }else if(mode==='angle-measure'){
    acceptAnglePick(hit,event);
   }else if(mode==='area-measure'){
    acceptAreaPick(hit,event);
   }else{
    const component=context.resolveComponent(hit.localId);if(!component?.localIds?.length){feedback='该构件的完整语义几何不可用，请直接再点';sync();return true;}
    if(components.some(value=>value.key===component.key)){feedback='已保留第一个构件，请直接选择另一个构件';sync();return true;}
    feedback='';clearanceResult=null;components.push({...component,pickPoint:hit.point});sync();if(components.length===2)await computeClearance();
   }
  }catch{if(current()){feedback='表面取点失败，请直接再点';sync();}}return true;
 }
 function update(){dock.update();const rect=container.getBoundingClientRect();for(const {element,point:world}of labels.values()){const projected=world.clone().project(camera);element.hidden=projected.z< -1||projected.z>1;const x=Math.max(8,Math.min(rect.width-element.offsetWidth-8,(projected.x+1)*rect.width/2)),y=Math.max(8,Math.min(rect.height-element.offsetHeight-8,(1-projected.y)*rect.height/2));element.style.transform=`translate(${x}px,${y}px)`;}}
 function getState(){return {mode,busy,point:point.getState(),angle:Object.freeze({points:Object.freeze([...anglePoints]),result:angleResult}),area:Object.freeze({points:Object.freeze([...areaPoints]),result:areaResult}),clearance:clearanceResult,components:components.map(value=>({key:value.key,name:value.name})),retainedPointCount:retainedPointResults.length,retainedPointResults:Object.freeze([...retainedPointResults]),retainedAngleResults:Object.freeze([...retainedAngleResults]),retainedAreaResults:Object.freeze([...retainedAreaResults]),hasMeasurements:retainedPointResults.length>0||point.getState().points.length>0||!!point.getState().candidate||components.length>0||validClearance()||anglePoints.length>0||retainedAngleResults.length>0||areaPoints.length>0||retainedAreaResults.length>0};}
 listen(document,'keydown',event=>{if(event.key==='Escape'&&mode!=='browse'){event.preventDefault();event.stopPropagation();setMode('browse');}});
 listen(document,'visibilitychange',()=>{if(document.hidden)setMode('browse');});
 if(document.defaultView)listen(document.defaultView,'blur',()=>setMode('browse'));
 return Object.freeze({handleTap,update,setMode,cancelPending,invalidatePick(){pickEpoch++;hideLens();},clear:clearAll,getState,
  syncContext(){const next=getContext();trigger.disabled=!next.ready;if(revision!==next.revisionKey){revision=next.revisionKey;clearAll();if(revision)ownership.bindRevision(revision);}},
  dispose(){if(disposed)return;cancelPending();disposed=true;retainedPointResults=[];anglePoints=[];angleResult=null;retainedAngleResults=[];areaPoints=[];areaResult=null;retainedAreaResults=[];dock.dispose();point.dispose();clearance.dispose();ownership.dispose();cleanupGraphics();graphics.removeFromParent();panel.remove();lens.remove();notice.remove();trigger.remove();listeners.splice(0).forEach(fn=>fn());},
 });
}
