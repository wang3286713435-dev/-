import {createViewerReviewStore} from './viewer-review-store.mjs';
import {validateViewerReviewProfile} from './viewer-review-profile.mjs';

const defaultClock=Object.freeze({now:()=>Date.now(),schedule:(callback,delay)=>globalThis.setTimeout(callback,delay),cancel:timer=>globalThis.clearTimeout(timer)});

/** Runs only on Collab. Neither the account status nor its port contains credentials. */
export function createCollaborationViewerReviewAuth({projectId,fetchImpl=fetch,onNeedsLogin=()=>{},onAuthenticated=()=>{},onStateChange=()=>{},onProfileStatusChange=()=>{},clock=defaultClock}){
 if(typeof projectId!=='string'||!/^\d+$/.test(projectId)||typeof fetchImpl!=='function'||!clock||!['now','schedule','cancel'].every(key=>typeof clock[key]==='function'))throw new TypeError('固定协同项目无效');
 const lifetime=new AbortController(),waiters=new Set(),root=`/api/collaboration/projects/${projectId}/viewer-records`;
 let csrf=null,csrfExpiry=0,csrfRenewal=null,store=null,disposed=false,checking=null,rootAuthenticated=false,profile=null,profileStatus='idle',profileAbort=null,profileGeneration=0,expectedUserId=null,authGeneration=0,rootExpiresAt=null,rootExpiryTimer=null,rootExpiryGeneration=0,rootExpired=false,sessionAbort=new AbortController(),state=Object.freeze({status:'unknown',projectId,projectAccess:'unknown'});
 const signalFor=(...signals)=>AbortSignal.any([lifetime.signal,...signals.filter(Boolean)]);
 const cancelled=()=>new DOMException('账号检查已取消','AbortError');
 const ensureCurrent=(stamp,signal)=>{if(disposed||stamp!==authGeneration||signal?.aborted)throw cancelled();};
 const stopChecking=()=>{const previous=checking;checking=null;previous?.controller.abort();};
 // Cancel the caller's wait, not the shared server check needed by other callers.
 function waitFor(job,signal){
  if(!signal)return job;
  return new Promise((resolve,reject)=>{
   const cancel=()=>{cleanup();reject(cancelled());};
   const cleanup=()=>signal.removeEventListener('abort',cancel);
   job.then(value=>{cleanup();resolve(value);},error=>{cleanup();reject(error);});
   signal.addEventListener('abort',cancel,{once:true});if(signal.aborted)cancel();
  });
 }
 const failure=(status,message)=>Object.assign(new Error(message),{status});
 const notify=(status,projectAccess='unknown')=>{const shown=status==='authenticated'?profile:null;if(state.status===status&&state.projectAccess===projectAccess&&(state.profile??null)===shown)return;state=Object.freeze({status,projectId,projectAccess,...(shown?{profile:shown}:{})});onStateChange(state);};
 const profileState=status=>{if(profileStatus===status)return;profileStatus=status;onProfileStatusChange(status);};
 const clearProfile=()=>{profileGeneration++;profileAbort?.abort();profileAbort=null;profile=null;expectedUserId=null;profileState('idle');};
 const clearStore=()=>{sessionAbort.abort();sessionAbort=new AbortController();csrfRenewal=null;store=null;};
 const clearRootExpiry=()=>{rootExpiryGeneration++;if(rootExpiryTimer!==null)clock.cancel(rootExpiryTimer);rootExpiryTimer=null;rootExpiresAt=null;};
 const resetSession=()=>{authGeneration++;stopChecking();clearRootExpiry();clearStore();csrf=null;csrfExpiry=0;rootAuthenticated=false;clearProfile();};
 const rejectWaiters=error=>{for(const waiter of waiters){waiter.cleanup();waiter.reject(error);}waiters.clear();};
 // The actual root deadline is a display/lifecycle bound, never a grant or a refresh request.
 function expireRootIfDue(){
  if(disposed||!rootAuthenticated||rootExpiresAt===null||clock.now()<rootExpiresAt)return false;
  const error=Object.assign(failure(401,'公司账号登录已过期，请重新登录'),{code:'ROOT_SESSION_EXPIRED'});
  resetSession();rootExpired=true;notify('guest');rejectWaiters(error);onNeedsLogin(error);return true;
 }
 function bindRootExpiry(value){
  const deadline=typeof value==='string'?Date.parse(value):NaN;if(!Number.isFinite(deadline))return true;
  clearRootExpiry();rootExpiresAt=deadline;const actor=authGeneration,stamp=rootExpiryGeneration;
  const tick=()=>{if(disposed||actor!==authGeneration||stamp!==rootExpiryGeneration)return;rootExpiryTimer=null;if(expireRootIfDue())return;rootExpiryTimer=clock.schedule(tick,Math.min(2_147_483_647,Math.max(0,deadline-clock.now())));};
  if(expireRootIfDue())return false;rootExpiryTimer=clock.schedule(tick,Math.min(2_147_483_647,Math.max(0,deadline-clock.now())));return true;
 }
 const denied=error=>{
  if(error?.status===403&&rootAuthenticated){clearStore();notify('authenticated','denied');rejectWaiters(error);}
  else{resetSession();notify(error?.status===401?'guest':'unavailable');rejectWaiters(error);}
  onNeedsLogin(error);
 };
 const grant=(token,expiresAt)=>{if(typeof token!=='string'||!token||token.length>8192||/[\u0000-\u0020\u007f]/.test(token)||!Number.isFinite(Date.parse(expiresAt)))throw failure(502,'协同服务未返回有效凭据');csrf=token;csrfExpiry=Date.parse(expiresAt);};
 async function envelope(path,{method='POST',body,signal,withCsrf=false,allowEmpty=false}={}){
  const headers=new Headers(body===undefined?{}:{'Content-Type':'application/json'});if(withCsrf){if(!csrf)throw failure(401,'请先登录协同项目');headers.set('X-CSRF-Token',csrf);}
  const response=await fetchImpl(path,{method,credentials:'include',cache:'no-store',redirect:'error',headers,signal:signalFor(signal),...(body===undefined?{}:{body:JSON.stringify(body)})});
  if(!response.ok)throw failure(response.status,response.status===401?'请登录协同项目':response.status===403?'当前账号没有此项目的访问权限':'协同服务暂不可用，请重试');
  if(allowEmpty&&response.status===204)return null;
  const value=await response.json();if(value?.code!=='OK'||(!allowEmpty&&!Object.hasOwn(value,'data')))throw failure(502,'协同服务响应无效');return value.data;
 }
 async function refresh(signal){const stamp=authGeneration,value=await envelope('/api/collaboration/auth/csrf:bootstrap',{signal});ensureCurrent(stamp,signal);grant(value?.csrfToken,value?.expiresAt);rootAuthenticated=true;}
 const actorId=value=>typeof value==='number'&&Number.isSafeInteger(value)&&value>0?String(value):typeof value==='string'&&/^[1-9][0-9]{0,63}$/.test(value)?value:null;
 async function fetchRootProfile(signal){
  const response=await fetchImpl('/api/collaboration/auth/me',{method:'GET',credentials:'include',cache:'no-store',redirect:'error',signal});
  if(!response.ok)throw failure(response.status,'账号资料暂不可用');
  const raw=await response.text();if(new TextEncoder().encode(raw).length>16*1024)throw failure(502,'账号资料格式无效');
  const result=JSON.parse(raw),value=result?.data;
  if(result?.code!=='OK'||!value||typeof value!=='object'||Array.isArray(value)||Object.keys(value).length!==5||!['userId','username','displayName','accountType','expiresAt'].every(key=>Object.hasOwn(value,key)))throw failure(502,'账号资料格式无效');
  const userId=actorId(value.userId);
  if(!userId||typeof value.username!=='string'||!value.username.trim()||value.accountType!=='COMPANY'||typeof value.expiresAt!=='string'||!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value.expiresAt)||!Number.isFinite(Date.parse(value.expiresAt)))throw failure(502,'账号资料身份不匹配');
  return {userId,expiresAt:value.expiresAt,profile:validateViewerReviewProfile({displayName:value.displayName,username:value.username})};
 }
 function restoreChangedActor(){resetSession();notify('checking');void api.bootstrap().catch(()=>{});}
 const unverifiedActor=()=>Object.assign(failure(503,'暂时无法核对当前公司账号，请重试'),{code:'CSRF_ACTOR_UNVERIFIED'});
 function renewCsrf(signal,expectedActor=expectedUserId){
  if(!expectedActor)return Promise.reject(unverifiedActor());
  if(!csrfRenewal){
   const stamp=authGeneration,renewSignal=signalFor(sessionAbort.signal);
   const job=(async()=>{
    const value=await envelope('/api/collaboration/auth/csrf:bootstrap',{signal:renewSignal});ensureCurrent(stamp,renewSignal);
    // Hold the new grant privately until its Cookie still resolves to the actor that started the action.
    let verified;
    try{verified=await fetchRootProfile(renewSignal);}catch(error){ensureCurrent(stamp,renewSignal);if(error.status===401||error.name==='AbortError')throw error;throw unverifiedActor();}
    ensureCurrent(stamp,renewSignal);if(verified.userId!==expectedActor){restoreChangedActor();throw cancelled();}
    grant(value?.csrfToken,value?.expiresAt);
   })().finally(()=>{if(csrfRenewal===job)csrfRenewal=null;});
   csrfRenewal=job;
  }
  return waitFor(csrfRenewal,signal);
 }
 // Profile failure cannot grant or revoke project access. Only an actual root 401 revokes login.
 function readProfile(signal){
  profileAbort?.abort();const controller=new AbortController(),stamp=++profileGeneration;profileAbort=controller;profileState('loading');
  const combined=signalFor(signal,controller.signal);
  const current=()=>!disposed&&!combined.aborted&&stamp===profileGeneration&&rootAuthenticated;
  void (async()=>{
   const next=await fetchRootProfile(combined);
   if(!current()||state.status!=='authenticated')return;
   if(expectedUserId!==null&&next.userId!==expectedUserId){restoreChangedActor();return;}
   if(!bindRootExpiry(next.expiresAt))return;expectedUserId=next.userId;profile=next.profile;profileState('ready');notify(state.status,state.projectAccess);
  })().catch(error=>{if(!current()||error.name==='AbortError')return;if(error?.status===401){denied(error);return;}profileState('unavailable');}).finally(()=>{if(profileAbort===controller)profileAbort=null;});
 }
 async function authorizedFetch(path,init={},stamp,storeSignal){
  ensureCurrent(stamp,storeSignal);if(expireRootIfDue()||rootExpired)throw failure(401,'公司账号登录已过期，请重新登录');if(typeof path!=='string'||!path.startsWith(root)||!['',':','/','?'].includes(path.slice(root.length,root.length+1)))throw new TypeError('共享资源路径无效');
  const method=(init.method??'GET').toUpperCase(),unsafe=!['GET','HEAD'].includes(method),signal=signalFor(init.signal,storeSignal);signal.throwIfAborted();
  try{
   if(unsafe&&(!csrf||csrfExpiry<=Date.now()))await renewCsrf(signal);
   const send=()=>{const headers=new Headers(init.headers);headers.delete('X-Collaboration-Session');headers.delete('Authorization');if(unsafe)headers.set('X-CSRF-Token',csrf);else headers.delete('X-CSRF-Token');return fetchImpl(path,{...init,method,headers,credentials:'include',cache:'no-store',redirect:'error',signal});};
   const sentCsrf=csrf;
   let response=await send();ensureCurrent(stamp,signal);if(unsafe&&response.status===403){let code;try{code=(await response.clone().json()).code;}catch{/* Unknown denials are not replayed. */}ensureCurrent(stamp,signal);if(code==='COLLABORATION_CSRF_INVALID'){if(csrf===sentCsrf)await renewCsrf(signal);ensureCurrent(stamp,signal);response=await send();ensureCurrent(stamp,signal);}}
   if(response.status===401||response.status===403)denied(failure(response.status,'当前项目权限已失效'));
   return response;
  }catch(error){ensureCurrent(stamp,signal);if(error.name!=='AbortError'&&error.code!=='CSRF_ACTOR_UNVERIFIED')denied(error);throw error;}
 }
 async function enter(signal,stamp=authGeneration){const value=await envelope(`/api/collaboration/projects/${projectId}:enter`,{signal,withCsrf:true});ensureCurrent(stamp,signal);if(!rootAuthenticated)throw cancelled();if(String(value?.projectId)!==projectId)throw failure(502,'协同项目响应不匹配');
  const storeSignal=sessionAbort.signal;
  store=createViewerReviewStore({projectId,fetchImpl:(path,options)=>authorizedFetch(path,options,stamp,storeSignal)});notify('authenticated','allowed');for(const waiter of waiters){waiter.cleanup();waiter.resolve(store);}waiters.clear();onAuthenticated();return true;
 }
 const api={
  getState:()=>{expireRootIfDue();return state;},
  getSessionExpired:()=>rootExpired,
  getProfileStatus:()=>profileStatus,
  async bootstrap({signal,force=false}={}){
   if(disposed||signal?.aborted)throw new DOMException('登录桥已关闭','AbortError');
   if(checking)return waitFor(checking.promise,signal);
   expireRootIfDue();
   if(!force&&rootExpired)return false;
   if(!force&&rootAuthenticated&&state.status==='authenticated'&&state.projectAccess!=='unknown')return state.projectAccess==='allowed';
   resetSession();rootExpired=false;const stamp=authGeneration;notify('checking');
   const attempt={controller:new AbortController(),promise:null};checking=attempt;
   const attemptSignal=attempt.controller.signal;
   attempt.promise=(async()=>{
    try{await refresh(attemptSignal);ensureCurrent(stamp,attemptSignal);notify('authenticated');const entering=enter(attemptSignal,stamp);readProfile(attemptSignal);return await entering;}
    catch(error){ensureCurrent(stamp,attemptSignal);if(error.name==='AbortError')throw error;denied(error);return false;}
    finally{if(checking===attempt)checking=null;}
   })();
   return waitFor(attempt.promise,signal);
  },
  async login({loginName,password},{signal}={}){if(disposed||signal?.aborted)throw new DOMException('登录桥已关闭','AbortError');if(typeof loginName!=='string'||!loginName.trim()||loginName.length>256||typeof password!=='string'||!password||password.length>4096)throw failure(400,'请输入账号和密码');
   resetSession();rootExpired=false;const stamp=authGeneration;notify('checking');try{const value=await envelope('/api/collaboration/auth/password-login',{body:{loginName:loginName.trim(),password},signal});ensureCurrent(stamp,signal);grant(value?.csrfToken,value?.csrfExpiresAt);rootAuthenticated=true;if(!bindRootExpiry(value.expiresAt))throw Object.assign(failure(401,'公司账号登录已过期，请重新登录'),{code:'ROOT_SESSION_EXPIRED'});expectedUserId=actorId(value.userId);try{const fallback=validateViewerReviewProfile({displayName:value.displayName??null,username:null});if(fallback.displayName)profile=fallback;}catch{/* Invalid display metadata never changes authentication. */}notify('authenticated');const entering=enter(signal,stamp);readProfile(signal);return await entering;}catch(error){if(error.code==='ROOT_SESSION_EXPIRED')throw error;ensureCurrent(stamp,signal);if(error.name!=='AbortError')denied(error);throw error;}
  },
  async logout({signal}={}){if(disposed||signal?.aborted)throw new DOMException('登录桥已关闭','AbortError');const stamp=++authGeneration,actor=expectedUserId;stopChecking();clearRootExpiry();clearStore();clearProfile();notify('checking');try{if(!csrf||csrfExpiry<=Date.now())await renewCsrf(signal,actor);ensureCurrent(stamp,signal);await envelope('/api/collaboration/auth/logout',{signal,withCsrf:true,allowEmpty:true});ensureCurrent(stamp,signal);resetSession();notify('guest');rejectWaiters(failure(401,'已退出登录'));return true;}catch(error){ensureCurrent(stamp,signal);if(error.name!=='AbortError')denied(error);throw error;}},
  getStore({signal}={}){if(disposed||signal?.aborted)return Promise.reject(new DOMException('登录桥已关闭','AbortError'));if(expireRootIfDue()||rootExpired)return Promise.reject(failure(401,'公司账号登录已过期，请重新登录'));if(state.status==='authenticated'&&state.projectAccess==='denied')return Promise.reject(failure(403,'当前账号没有此项目权限'));if(store&&state.status==='authenticated'&&state.projectAccess==='allowed')return Promise.resolve(store);return new Promise((resolve,reject)=>{const abort=()=>{waiters.delete(waiter);cleanup();reject(new DOMException('登录已取消','AbortError'));},cleanup=()=>signal?.removeEventListener('abort',abort),waiter={resolve,reject,cleanup};waiters.add(waiter);signal?.addEventListener('abort',abort,{once:true});onNeedsLogin();});},
  dispose(){if(disposed)return;disposed=true;lifetime.abort();resetSession();rootExpired=false;state=Object.freeze({status:'unavailable',projectId,projectAccess:'unknown'});rejectWaiters(new DOMException('登录桥已关闭','AbortError'));},
 };
 return Object.freeze(api);
}
