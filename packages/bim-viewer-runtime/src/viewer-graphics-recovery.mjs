/** A graphics reset is not a new model session. The host restores GPU drawing
 * from its existing CPU scene; this controller has no loader or navigation API. */
export function createViewerGraphicsRecovery({canvas,onLost=()=>{},onRestore=async()=>true,onError=()=>{},onChange=()=>{},timeoutMs=30000}={}) {
 if(!canvas?.addEventListener||![onLost,onRestore,onError,onChange].every(f=>typeof f==='function')||!Number.isFinite(timeoutMs)||timeoutMs<=0)throw new TypeError('Invalid graphics recovery host');
 let disposed=false,lost=false,epoch=0,timer=null,error=null;
 let state=Object.freeze({status:'READY',lossCount:0,restorationCount:0});const waiters=new Set();
 const clearTimer=()=>{if(timer!==null)clearTimeout(timer);timer=null;};
 const publish=status=>{state=Object.freeze({...state,status});onChange(state);};
 const settle=(value,failure)=>{for(const w of [...waiters]){waiters.delete(w);w.signal?.removeEventListener('abort',w.abort);failure?w.reject(failure):w.resolve(value);}};
 const fail=(reason,ticket)=>{if(disposed||ticket!==epoch)return;clearTimer();error=reason instanceof Error?reason:new Error(String(reason));publish('ERROR');settle(false,error);onError(error);};
 const onContextLost=event=>{
  event.preventDefault();if(disposed||lost)return;lost=true;const ticket=++epoch;error=null;clearTimer();
  state=Object.freeze({...state,lossCount:state.lossCount+1});publish('LOST');
  try{onLost();}catch(reason){fail(reason,ticket);return;}
  timer=setTimeout(()=>fail(new Error('图形画面恢复超时，请手动重试'),ticket),timeoutMs);
 };
 const onContextRestored=()=>{
  if(disposed||!lost)return;lost=false;clearTimer();const ticket=epoch;publish('RECOVERING');
  const isCurrent=()=>!disposed&&!lost&&epoch===ticket&&state.status==='RECOVERING';
  timer=setTimeout(()=>fail(new Error('图形画面恢复超时，请手动重试'),ticket),timeoutMs);
  Promise.resolve().then(()=>onRestore({isCurrent})).then(result=>{
   if(!isCurrent()||state.status!=='RECOVERING')return;
   if(result===false){fail(new Error('图形画面暂未恢复，请手动重试'),ticket);return;}
   clearTimer();error=null;state=Object.freeze({...state,restorationCount:state.restorationCount+1});publish('READY');settle(true);
  },reason=>fail(reason,ticket));
 };
 canvas.addEventListener('webglcontextlost',onContextLost);canvas.addEventListener('webglcontextrestored',onContextRestored);
 return Object.freeze({getState:()=>state,isUnavailable:()=>disposed||state.status!=='READY',
  waitUntilReady({signal}={}){
   if(signal?.aborted)return Promise.reject(signal.reason??new DOMException('Cancelled','AbortError'));
   if(disposed)return Promise.resolve(false);if(error)return Promise.reject(error);if(state.status==='READY')return Promise.resolve(true);
   return new Promise((resolve,reject)=>{const w={resolve,reject,signal,abort:null};w.abort=()=>{waiters.delete(w);signal.removeEventListener('abort',w.abort);reject(signal.reason??new DOMException('Cancelled','AbortError'));};waiters.add(w);signal?.addEventListener('abort',w.abort,{once:true});});
  },
  reset(){if(disposed||lost)return false;epoch++;clearTimer();error=null;publish('READY');settle(true);return true;},
  dispose(){if(disposed)return;disposed=true;epoch++;clearTimer();canvas.removeEventListener('webglcontextlost',onContextLost);canvas.removeEventListener('webglcontextrestored',onContextRestored);settle(false);},
 });
}
