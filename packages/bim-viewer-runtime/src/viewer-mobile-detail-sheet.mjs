/** Owns only handle input. The host owns sheet layout, rendering and permissions. */
export function createViewerMobileDetailSheet({handle,getState,onProgress,onSettle,document=handle?.ownerDocument}={}){
 if(!handle?.addEventListener||!handle?.removeEventListener||typeof getState!=='function'||typeof onProgress!=='function'||typeof onSettle!=='function')throw new TypeError('Invalid mobile detail sheet dependencies');
 let disposed=false,drag=null;const removers=[];
 const listen=(target,type,listener,options)=>{if(!target?.addEventListener)return;target.addEventListener(type,listener,options);removers.push(()=>target.removeEventListener(type,listener,options));};
 const own=event=>{event.preventDefault();event.stopPropagation();};
 const finish=(cancelled=true,reason='external')=>{
  if(!drag)return false;
  const current=drag;drag=null;
  try{if(handle.hasPointerCapture?.(current.pointerId))handle.releasePointerCapture(current.pointerId);}catch{/* Capture may already be lost. */}
  const moved=Math.abs(current.lastY-current.startY)>=24;
  let expanded=cancelled||!moved?current.expanded:current.expanded?current.progress>.75:current.progress>=.25;
  const dismissed=current.dismissible&&!cancelled&&moved&&current.lastY>current.startY&&(!current.expanded||!expanded);
  if(dismissed)expanded=false;
  else if(current.dismissible&&!cancelled&&moved&&current.lastY<current.startY)expanded=true;
  onSettle(expanded,{cancelled,reason,progress:current.progress,fromExpanded:current.expanded,...(current.dismissible?{dismissed}:{})});return true;
 };
 const move=event=>{
  if(!drag||drag.pointerId!==event.pointerId||!Number.isFinite(event.clientY))return false;
  if(handle.disabled){finish(true,'disabled');return false;}
  drag.lastY=event.clientY;
  const progress=Math.max(0,Math.min(1,drag.initialProgress+(drag.startY-event.clientY)/drag.travel));
  own(event);
  if(progress!==drag.progress){drag.progress=progress;onProgress(progress,{dragging:true,fromExpanded:drag.expanded});}
  return true;
 };
 listen(handle,'click',own);
 listen(handle,'keydown',event=>{
  if(!['ArrowUp','ArrowDown','Enter',' '].includes(event.key))return;
  const state=getState();if(disposed||!state?.enabled||handle.disabled)return;
  own(event);if(event.repeat)return;
  finish(true,'keyboard');
  const expanded=event.key==='ArrowUp'?true:event.key==='ArrowDown'?false:!state.expanded;
  onSettle(expanded,{cancelled:false,reason:'keyboard',progress:state.expanded?1:0,fromExpanded:Boolean(state.expanded),...(state.dismissible?{dismissed:!expanded}:{})});
 });
 listen(handle,'pointerdown',event=>{
  if(drag){if(drag.pointerId!==event.pointerId)finish(true,'second-pointer');return;}
  const state=getState();
  if(disposed||!state?.enabled||handle.disabled||event.isPrimary===false||(event.button!==undefined&&event.button!==0)
   ||!Number.isInteger(event.pointerId)||!Number.isFinite(event.clientY)||!Number.isFinite(state.travel)||state.travel<=0||typeof handle.setPointerCapture!=='function')return;
  try{handle.setPointerCapture(event.pointerId);}catch{return;}
  const initialProgress=Number.isFinite(state.initialProgress)?Math.max(0,Math.min(1,state.initialProgress)):state.expanded?1:0;
  drag={pointerId:event.pointerId,expanded:Boolean(state.expanded),dismissible:Boolean(state.dismissible),startY:event.clientY,lastY:event.clientY,travel:state.travel,progress:initialProgress,initialProgress};own(event);
  onProgress(drag.progress,{dragging:true,fromExpanded:drag.expanded});
 });
 listen(handle,'pointermove',move);
 listen(handle,'pointerup',event=>{if(drag?.pointerId!==event.pointerId)return;move(event);finish(false,'release');});
 for(const type of ['pointercancel','lostpointercapture'])listen(handle,type,event=>{
  if(drag?.pointerId!==event.pointerId)return;own(event);finish(true,type);
 });
 listen(document,'pointerdown',event=>{if(drag&&event.pointerId!==drag.pointerId)finish(true,'second-pointer');},{capture:true});
 for(const type of ['blur','resize'])listen(document?.defaultView,type,()=>finish(true,type));
 listen(document?.defaultView?.visualViewport,'resize',()=>finish(true,'resize'));
 listen(document,'visibilitychange',()=>{if(document.hidden)finish(true,'hidden');});
 return Object.freeze({cancel(reason='external'){return finish(true,reason);},
  dispose(){if(disposed)return;finish(true,'dispose');disposed=true;for(const remove of removers)remove();removers.length=0;},
 });
}
