const cancelled=message=>new DOMException(message??'视点加载已取消','AbortError');

/** Independent, bounded paint feedback. This module owns no model, credentials or restore state. */
export function createViewerReviewLoading({container,document=container?.ownerDocument??globalThis.document}={}){
 container??=document?.body;
 if(!container?.append||!document?.createElement)throw new TypeError('视点加载提示需要页面容器');
 const windowObject=document.defaultView??globalThis;
 const setTimer=(windowObject.setTimeout??globalThis.setTimeout).bind(windowObject),clearTimer=(windowObject.clearTimeout??globalThis.clearTimeout).bind(windowObject);
 const frame=typeof windowObject.requestAnimationFrame==='function'?{
  request:windowObject.requestAnimationFrame.bind(windowObject),cancel:(windowObject.cancelAnimationFrame??(()=>{})).bind(windowObject),
 }:{request:callback=>setTimer(()=>callback(0),0),cancel:clearTimer};
 // A modal dialog stays in the top layer above native fullscreen and escapes ancestor inertness.
 const hud=document.createElement('dialog');hud.className='viewer-review-loading';hud.hidden=true;hud.setAttribute('aria-label','正在加载视点');hud.setAttribute('aria-modal','true');
 const ring=document.createElement('span');ring.className='viewer-review-loading__ring';ring.setAttribute('aria-hidden','true');
 const copy=document.createElement('div'),title=document.createElement('strong'),phase=document.createElement('span');copy.className='viewer-review-loading__copy';copy.setAttribute('role','status');copy.setAttribute('aria-live','polite');title.textContent='正在加载视点';phase.className='viewer-review-loading__phase';copy.append(title,phase);
 const cancel=document.createElement('button');cancel.type='button';cancel.textContent='取消';cancel.setAttribute('aria-label','取消加载视点');cancel.setAttribute('autofocus','');hud.append(ring,copy,cancel);container.append(hud);
 let disposed=false,active=null,latest=null;
 const hidden=()=>document.visibilityState==='hidden'||document.hidden===true;
 function restoreFocus(ticket){
  if(disposed||active||ticket!==latest||ticket.focusRestored)return;
  const target=ticket.returnFocus;
  if(!target||typeof target.focus!=='function'||target.isConnected===false||target.disabled||target.closest?.('[inert], [hidden]'))return;
  try{target.focus({preventScroll:true});ticket.focusRestored=document.activeElement===target;}catch{/* A removed or newly inert trigger cannot receive focus. */}
 }
 function queueFocusRestore(ticket){
  restoreFocus(ticket);if(disposed||active||ticket!==latest||ticket.focusRestored||ticket.focusQueued)return;ticket.focusQueued=true;
  queueMicrotask(()=>{ticket.focusQueued=false;restoreFocus(ticket);});
 }
 function end(ticket,error=cancelled()){
  if(ticket.ended){queueFocusRestore(ticket);return;}ticket.ended=true;
  if(ticket.frame!==null)frame.cancel(ticket.frame);ticket.frame=null;
  if(ticket.timer!==null)clearTimer(ticket.timer);ticket.timer=null;
  document.removeEventListener?.('visibilitychange',ticket.visibility);ticket.signal?.removeEventListener('abort',ticket.abort);
  if(!ticket.painted){ticket.painted=true;ticket.reject(error);}
  if(active===ticket){active=null;if(hud.open)try{hud.close();}catch{/* Closing a detached dialog is best effort. */}hud.hidden=true;hud.setAttribute('aria-busy','false');phase.textContent='';}
  queueFocusRestore(ticket);
 }
 function stop(ticket,error=cancelled()){
  if(ticket.ended)return;
  try{ticket.onCancel?.(error);}finally{end(ticket,error);}
 }
 const click=event=>{event?.preventDefault?.();event?.stopPropagation?.();if(active)stop(active);};
 const escape=event=>{event.preventDefault();event.stopPropagation?.();if(active)stop(active);};
 const closed=()=>{if(active&&!hud.open)stop(active);};
 cancel.addEventListener('click',click);hud.addEventListener('cancel',escape);hud.addEventListener('close',closed);
 return Object.freeze({
  start({signal,onCancel}={}){
   if(active)stop(active);
   const ticket={signal,onCancel,ended:false,painted:false,frame:null,timer:null,resolve:null,reject:null,abort:null,visibility:null,returnFocus:document.activeElement,focusRestored:false,focusQueued:false};
   const painted=new Promise((resolve,reject)=>{ticket.resolve=resolve;ticket.reject=reject;});
   ticket.abort=()=>end(ticket);ticket.visibility=()=>{if(hidden())stop(ticket,cancelled('页面已隐藏，本次视点加载已取消'));};
   active=ticket;latest=ticket;
   const handle=Object.freeze({painted,setPhase(value){if(active===ticket&&!ticket.ended)phase.textContent=String(value);},finish(){end(ticket);}});
   if(disposed||signal?.aborted){end(ticket);return handle;}
   hud.hidden=false;hud.setAttribute('aria-busy','true');phase.textContent='正在准备视点…';
   signal?.addEventListener('abort',ticket.abort,{once:true});document.addEventListener?.('visibilitychange',ticket.visibility);
   if(hidden()){stop(ticket,cancelled('页面已隐藏，本次视点加载已取消'));return handle;}
   try{if(typeof hud.showModal!=='function')throw new Error();hud.showModal();}
   catch{end(ticket,new Error('当前浏览器无法显示视点加载窗口，请重试'));return handle;}
   ticket.timer=setTimer(()=>stop(ticket,cancelled('加载已取消，请重试')),2_000);
   ticket.frame=frame.request(()=>{
    ticket.frame=null;if(ticket.ended||active!==ticket)return;
    if(hidden()){ticket.visibility();return;}
    ticket.frame=frame.request(()=>{
     ticket.frame=null;if(ticket.ended||active!==ticket)return;
     if(hidden()){ticket.visibility();return;}
     clearTimer(ticket.timer);ticket.timer=null;document.removeEventListener?.('visibilitychange',ticket.visibility);
     ticket.painted=true;ticket.resolve();
    });
   });
   return handle;
  },
  dispose(){if(disposed)return;disposed=true;if(active)end(active);cancel.removeEventListener('click',click);hud.removeEventListener('cancel',escape);hud.removeEventListener('close',closed);hud.remove();},
 });
}
