import {createViewerReviewBridgeStore,VIEWER_REVIEW_BRIDGE_PROTOCOL} from '../../../../packages/bim-viewer-runtime/src/viewer-review-bridge.mjs';
import {validateViewerReviewProfile} from '../../../../packages/bim-viewer-runtime/src/viewer-review-profile.mjs';
import './review-bridge-host.css';

const abortError=()=>new DOMException('登录已取消','AbortError');
const statusNames=Object.freeze(['unknown','checking','guest','authenticated','unavailable']);
const exact=(value,keys)=>value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).length===keys.length&&keys.every(key=>Object.hasOwn(value,key));
/** Only the Collab page handles login credentials. Account status never grants source access. */
export function createPublicViewerReviewBridge({projectId,document=globalThis.document,windowObject=window}={}){
 if(typeof projectId!=='string'||!/^\d+$/.test(projectId))throw new TypeError('固定协同项目无效');
 const bridgeUrl='https://collab.zhuoyusmart.top/viewer-review-bridge/',targetOrigin=new URL(bridgeUrl).origin,listeners=new Set(),statusWaiters=new Set();
 let transport,current=null,disposed=false,requestedOpen=false,checkJob=null,state=Object.freeze({status:'unknown',projectId,projectAccess:'unknown'});
 const publish=(status,projectAccess='unknown',profile=null)=>{const shown=status==='authenticated'?profile:null,previous=state.profile??null,sameProfile=shown===previous||shown&&previous&&shown.displayName===previous.displayName&&shown.username===previous.username;if(disposed||(state.status===status&&state.projectAccess===projectAccess&&sameProfile))return;state=Object.freeze({status,projectId,projectAccess,...(shown?{profile:shown}:{})});for(const listener of listeners){try{listener(state);}catch{/* UI listeners cannot own the transport. */}}};
 const connect=({signal}={})=>new Promise((resolve,reject)=>{
  if(disposed||signal?.aborted){reject(abortError());return;}
  const dialog=document.createElement('dialog');dialog.className='viewer-team-login';dialog.setAttribute('aria-label','卓羽账号');
  const header=document.createElement('header'),title=document.createElement('strong');title.textContent='卓羽';const close=document.createElement('button');close.type='button';close.textContent='关闭';close.setAttribute('aria-label','关闭账号面板');header.append(title,close);
  const iframe=document.createElement('iframe');iframe.title='卓羽账号登录';iframe.referrerPolicy='no-referrer';iframe.setAttribute('sandbox','allow-scripts allow-same-origin allow-forms');iframe.src=bridgeUrl;dialog.append(header,iframe);
  const channel=new windowObject.MessageChannel(),bytes=new Uint8Array(32);windowObject.crypto.getRandomValues(bytes);const nonce=Array.from(bytes,value=>value.toString(16).padStart(2,'0')).join('');
  let settled=false,closed=false,returnFocus=null,authenticatedPreviously=false;
  const hide=()=>{if(dialog.open)dialog.close();const node=returnFocus;returnFocus=null;if(node?.isConnected!==false)node?.focus?.({preventScroll:true});};
  const show=()=>{if(closed)return;if(!dialog.open){returnFocus=document.activeElement;dialog.showModal();close.focus?.({preventScroll:true});}};
  const dispose=error=>{if(closed)return;closed=true;clearTimeout(timer);signal?.removeEventListener('abort',abort);iframe.removeEventListener('load',load);channel.port1.removeEventListener('message',receive);close.removeEventListener('click',cancel);dialog.removeEventListener('cancel',cancel);channel.port1.close();channel.port2.close();hide();dialog.remove();if(current?.dialog===dialog)current=null;if(!settled){settled=true;reject(error??abortError());}if(error?.status===403&&authenticatedPreviously)publish('authenticated','denied',state.profile??null);else publish(error?.status===401||error?.name==='AbortError'?'guest':'unavailable');};
  const guest=()=>{hide();dispose(abortError());transport?.disconnect();publish('guest');};
  // Closing the surface must not cancel a valid Cookie restore that is still
  // in progress. Only an explicit guest choice drops the embedded connection.
  const cancel=event=>{event?.preventDefault?.();hide();};
  const abort=()=>{dispose(abortError());transport?.disconnect();};
  const receive=event=>{
   const value=event.data;if(value?.protocol!==VIEWER_REVIEW_BRIDGE_PROTOCOL)return;
   if(exact(value,['protocol','type','nonce'])&&value.type==='connected'&&value.nonce===nonce&&!settled){settled=true;clearTimeout(timer);signal?.removeEventListener('abort',abort);resolve({port:channel.port1,dispose});return;}
   if(!settled)return;
   if(value.type==='account-status'&&exact(value,['protocol','type','state'])&&exact(value.state,Object.hasOwn(value.state??{},'profile')?['status','projectId','projectAccess','profile']:['status','projectId','projectAccess'])&&value.state.projectId===projectId&&statusNames.includes(value.state.status)&&['unknown','allowed','denied'].includes(value.state.projectAccess)&&(value.state.status==='authenticated'||value.state.projectAccess==='unknown')){
    // Legacy status precedes the enriched profile on the same channel. A
    // repeat of the same authorization state doesn't erase a verified name.
    let profile=value.state.status==='authenticated'&&state.status==='authenticated'&&value.state.projectAccess===state.projectAccess?state.profile??null:null;
    if(Object.hasOwn(value.state,'profile')){if(value.state.status!=='authenticated')return;try{profile=validateViewerReviewProfile(value.state.profile);}catch{return;}}
    publish(value.state.status,value.state.projectAccess,profile);if(value.state.status==='authenticated')authenticatedPreviously=true;
    if((value.state.status==='guest'||value.state.status==='unavailable')&&authenticatedPreviously)transport?.disconnect(Object.assign(new Error('当前项目登录已失效'),{status:value.state.status==='guest'?401:503}));
   }else if(value.type==='account-guest'&&exact(value,['protocol','type'])&&state.status==='guest')guest();
   else if(value.type==='account-login-complete'&&exact(value,['protocol','type'])&&state.status==='authenticated'&&state.projectAccess==='allowed')hide();
   // Older public pages still receive `authenticated`; this host trusts only the scoped status DTO.
  };
  const load=()=>{if(closed)return;iframe.contentWindow.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'connect',nonce},targetOrigin,[channel.port2]);iframe.removeEventListener('load',load);};
  const timer=setTimeout(()=>dispose(new Error('公司登录页连接超时，请重试')),20_000);
  signal?.addEventListener('abort',abort,{once:true});close.addEventListener('click',cancel);dialog.addEventListener('cancel',cancel);iframe.addEventListener('load',load);channel.port1.addEventListener('message',receive);channel.port1.start();
  current={dialog,show,hide,dispose,port:channel.port1};document.body.append(dialog);if(requestedOpen)show();
 });
 transport=createViewerReviewBridgeStore({connect,projectId});
 const waitStatus=signal=>new Promise((resolve,reject)=>{
  if(disposed||signal?.aborted){reject(abortError());return;}
  let timer;const cleanup=()=>{clearTimeout(timer);listeners.delete(changed);statusWaiters.delete(abort);signal?.removeEventListener('abort',abort);},abort=()=>{cleanup();reject(abortError());},changed=value=>{if(value.status==='unknown'||value.status==='checking'||(value.status==='authenticated'&&value.projectAccess==='unknown'))return;cleanup();if(value.status==='unavailable')reject(new Error('公司登录服务暂不可用，请重试'));else resolve();};
  listeners.add(changed);statusWaiters.add(abort);signal?.addEventListener('abort',abort,{once:true});timer=setTimeout(()=>{cleanup();const error=new Error('检查登录状态超时，请重试');current?.dispose(error);transport.disconnect(error);publish('unavailable');reject(error);},20_000);changed(state);
 });
 const check=async({signal}={})=>{
  if(disposed||signal?.aborted)throw abortError();
  if(!checkJob){
   const retry=Boolean(current)&&state.status==='unavailable';
   if(current&&!retry&&(state.status==='guest'||state.status==='authenticated'&&state.projectAccess!=='unknown'))return;
   publish('checking');
   checkJob=(async()=>{
    await transport.prepare({signal});
    // On a fresh connection the trusted iframe restores its server session
    // once, after the handshake. Only an explicit retry needs a command.
    if(retry)current?.port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'account-command',command:'check'});
    await waitStatus(signal);
   })().finally(()=>{checkJob=null;});
  }
  await checkJob;
 };
 const account=Object.freeze({
  getState:()=>state,
  subscribe(listener){if(typeof listener!=='function')throw new TypeError('账号状态监听器无效');if(disposed)return()=>{};listeners.add(listener);return()=>listeners.delete(listener);},
  check,
  async open({signal}={}){
   if(disposed||signal?.aborted)throw abortError();
   if(current){current.show();if(state.status==='unavailable')void check({signal}).catch(()=>{});return;}
   requestedOpen=true;
   try{await transport.prepare({signal});}
   finally{requestedOpen=false;}
  },
 });
 return Object.freeze({...transport,account,dispose(){if(disposed)return;disposed=true;for(const abort of [...statusWaiters])abort();current?.dispose(abortError());transport.dispose();state=Object.freeze({status:'unavailable',projectId,projectAccess:'unknown'});listeners.clear();}});
}
