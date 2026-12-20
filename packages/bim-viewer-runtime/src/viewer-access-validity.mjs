const validUnix=value=>Number.isSafeInteger(value)&&value>0;
/** Informational display only; the server remains the permission authority. */
export function presentAccessValidity(metadata,elapsedMs=0){
 if(!validUnix(metadata?.expiresAtUnix)||!validUnix(metadata?.serverNowUnix)||!Number.isFinite(elapsedMs))return null;
 const remainingMs=Math.max(0,(metadata.expiresAtUnix-metadata.serverNowUnix)*1000-Math.max(0,elapsedMs));
 const minutes=Math.ceil(remainingMs/60000),expired=remainingMs===0;
 const days=Math.floor(minutes/1440),hours=Math.floor((minutes%1440)/60),remainingMinutes=minutes%60;
 return {minutes,days,hours,remainingMinutes,expired,
  text:expired?'凭据已过期（0天0小时0分钟）':`凭据剩余有效期：${days}天${hours}小时${remainingMinutes}分钟`,
  nextDelayMs:expired?null:Math.max(1,remainingMs-(minutes-1)*60000)};
}

export function createAccessValidityController({element,metadata,document,now=Date.now,
 setTimer=globalThis.setTimeout,clearTimer=globalThis.clearTimeout}){
 const binding=metadata?Object.freeze({expiresAtUnix:metadata.expiresAtUnix,serverNowUnix:metadata.serverNowUnix}):null;
 const started=now();let disposed=false,timer=null;
 const update=()=>{
  if(disposed)return;
  if(timer!==null){clearTimer(timer);timer=null;}
  const state=presentAccessValidity(binding,now()-started);
  element.hidden=!state;
  if(!state){element.textContent='';return;}
  if(element.textContent!==state.text)element.textContent=state.text;
  if(state.nextDelayMs!==null)timer=setTimer(update,state.nextDelayMs);
 };
 const foreground=()=>{if(document.visibilityState==='visible')update();};
 document.addEventListener('visibilitychange',foreground);update();
 return Object.freeze({dispose(){if(disposed)return;disposed=true;if(timer!==null)clearTimer(timer);timer=null;document.removeEventListener('visibilitychange',foreground);}});
}

/** Thin hosts may read authenticated HTML metadata instead of a platform DTO. */
export function readAccessValidityMetadata(document){
 const metadata={expiresAtUnix:Number(document.querySelector('meta[name="zhuoyu-viewer-access-expires-at"]')?.content),
  serverNowUnix:Number(document.querySelector('meta[name="zhuoyu-viewer-server-now"]')?.content)};
 return presentAccessValidity(metadata)?Object.freeze(metadata):null;
}
