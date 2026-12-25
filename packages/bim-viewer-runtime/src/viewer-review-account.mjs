import {validateReviewAuthorization} from './viewer-review-contract.mjs';
import {validateViewerReviewProfile} from './viewer-review-profile.mjs';

const accountStates=new Set(['unknown','checking','guest','authenticated','unavailable']);
const abortError=()=>new DOMException('账号检查已取消','AbortError');
const loginRequired='登录并获得项目授权后使用';

/** The host owns login. Only fresh server authorization unlocks this fixed model's team tools. */
export function createViewerReviewAccount({container,document=container.ownerDocument,store,account,getBinding,onAccessChange=()=>{}}){
 if(!account||!['getState','subscribe','check','open'].every(key=>typeof account[key]==='function')||typeof store?.authorize!=='function'||typeof getBinding!=='function')throw new TypeError('需要可信项目登录入口');
 const lifetime=new AbortController(),clock=document.defaultView??globalThis;
 const button=document.createElement('button');button.type='button';button.id='viewer-account';button.className='viewer-account-button';
 // Lucide UserRound, ISC; local source and license are retained by this package.
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
 for(const [name,value]of Object.entries({viewBox:'0 0 24 24',width:'24',height:'24',fill:'none',stroke:'currentColor','stroke-width':'1.8','stroke-linecap':'round','stroke-linejoin':'round','aria-hidden':'true'}))svg.setAttribute(name,value);
 for(const [tag,attributes]of [['circle',{cx:'12',cy:'8',r:'5'}],['path',{d:'M20 21a8 8 0 0 0-16 0'}]]){const node=document.createElementNS('http://www.w3.org/2000/svg',tag);for(const[name,value]of Object.entries(attributes))node.setAttribute(name,value);svg.append(node);}
 const avatar=document.createElement('span');avatar.className='viewer-account-avatar';avatar.setAttribute('aria-hidden','true');
 const avatarIcon=document.createElement('span');avatarIcon.className='viewer-account-avatar-icon';avatarIcon.append(svg);
 const initial=document.createElement('span');initial.className='viewer-account-initial';initial.hidden=true;avatar.append(avatarIcon,initial);
 const text=document.createElement('span');text.className='viewer-account-label';
 const name=document.createElement('span');name.className='viewer-account-name';const username=document.createElement('small');username.className='viewer-account-username';username.hidden=true;text.append(name,username);button.append(avatar,text);
 const notice=document.createElement('span');notice.className='viewer-account-notice';notice.setAttribute('role','status');notice.setAttribute('aria-live','polite');container.append(button,notice);
 let disposed=false,binding=null,bindingKey=null,generation=0,hostEpoch=0,attemptedKey=null,authorization=null,authorizationJob=null,expiryTimer=null,allowed=false,accessReason=loginRequired,problem='',renderedKey=null,retryAuthorization=false;
 const state=()=>{const value=account.getState();return value&&accountStates.has(value.status)&&typeof value.projectId==='string'?value:{status:'unavailable',projectId:'',projectAccess:'unknown'};};
 const authorityKey=value=>JSON.stringify([value.status,value.projectId,value.projectAccess]);
 let previousAuthority=authorityKey(state());
 let offersLogin=state().status!=='authenticated';
 const clearExpiry=()=>{if(expiryTimer!==null){clock.clearTimeout(expiryTimer);expiryTimer=null;}};
 function access(next,reason=loginRequired){
  reason=next?'':reason;
  const nextOffersLogin=!next&&state().status!=='authenticated';
  if(allowed===next&&accessReason===reason&&offersLogin===nextOffersLogin)return;
  allowed=next;accessReason=reason;offersLogin=nextOffersLogin;
  onAccessChange(next,reason,{loginRequired:offersLogin});
 }
 function render(){
  const value=state(),checking=value.status==='checking'||authorizationJob!==null;
  const label=checking?'检查中':value.status==='authenticated'?'已登录':value.status==='guest'?'游客':'登录';
  let profile=null;if(value.status==='authenticated'&&value.profile)try{profile=validateViewerReviewProfile(value.profile);}catch{/* Malformed optional display data never grants or changes access. */}
  const realName=profile?.displayName||profile?.username||'',realUsername=profile?.username||'';
  const detail=value.status==='authenticated'&&!allowed?'当前模型尚未获得项目授权':'';
  const description=problem||(checking?'正在检查项目登录与模型权限':detail);
  const hint=`${label}${realName?'，'+realName:''}${realUsername&&realUsername!==realName?'，账号 '+realUsername:''}，${description?description+'；':''}打开账号面板`;
  const key=JSON.stringify([label,hint,checking,value.status,realName,realUsername]);if(renderedKey===key)return;renderedKey=key;
  name.textContent=realName||label;username.textContent=realUsername;username.hidden=!realUsername||realUsername===realName;
  initial.textContent=realName?Array.from(realName)[0].toLocaleUpperCase():'';initial.hidden=!realName;avatarIcon.hidden=!!realName;
  button.dataset.accountState=checking?'checking':value.status;
  button.setAttribute('aria-label',hint);button.title=hint;button.setAttribute('aria-busy',String(checking));notice.textContent=description;
 }
 function revoke(reason){generation++;authorizationJob?.abort();authorizationJob=null;authorization=null;retryAuthorization=false;clearExpiry();access(false,reason);}
 function expire(stamp){
  if(disposed||stamp!==generation)return;
  if(authorization&&Date.parse(authorization.expiresAt)>Date.now()){scheduleExpiry(stamp);return;}
  problem='项目授权已过期，可打开账号面板重试';revoke(problem);retryAuthorization=true;render();
 }
 function scheduleExpiry(stamp){clearExpiry();const delay=Math.min(2_147_483_647,Math.max(0,Date.parse(authorization.expiresAt)-Date.now()));expiryTimer=clock.setTimeout(()=>expire(stamp),delay);}
 function authorize(){
  const value=state();
  const hasProjectAccess=(value.status==='authenticated'||value.status==='guest')&&value.projectAccess==='allowed'&&Boolean(binding)&&value.projectId===String(binding.projectId);
  if(!hasProjectAccess){
   if(value.status==='authenticated'&&value.projectAccess==='denied')problem='当前账号没有此项目权限';
   const reason=value.status==='authenticated'&&value.projectAccess==='denied'?problem:loginRequired;
   if(authorization||authorizationJob||allowed)revoke(reason);else access(false,reason);render();return;
  }
  if(authorization&&Date.parse(authorization.expiresAt)>Date.now()){access(true);render();return;}
  const key=`${hostEpoch}:${bindingKey}`;if(authorizationJob||attemptedKey===key){render();return;}
  attemptedKey=key;problem='';retryAuthorization=false;const job=new AbortController(),stamp=++generation,fixedBinding=binding,fixedKey=bindingKey;
  authorizationJob=job;access(false);render();
  const signal=AbortSignal.any([job.signal,lifetime.signal]);
  void Promise.resolve().then(()=>{signal.throwIfAborted();return store.authorize(fixedBinding,{signal});}).then(raw=>{
   if(disposed||signal.aborted||stamp!==generation||fixedKey!==bindingKey)throw abortError();
   const current=state();if((current.status!=='authenticated'&&current.status!=='guest')||current.projectAccess!=='allowed'||current.projectId!==String(fixedBinding.projectId))throw abortError();
   const verified=validateReviewAuthorization(raw,{expectedProjectId:String(fixedBinding.projectId)});
   if(!verified.capabilities.read||Date.parse(verified.expiresAt)<=Date.now())throw new Error('当前账号未获此模型的有效项目授权');
   authorization=verified;authorizationJob=null;problem='';access(true);scheduleExpiry(stamp);render();
  }).catch(error=>{
   if(disposed||signal.aborted||stamp!==generation)return;
   authorizationJob=null;authorization=null;clearExpiry();retryAuthorization=error?.status!==401&&error?.status!==403&&error?.name!=='AbortError';problem=error?.status===401?'登录已失效，请重新登录':error?.status===403?'当前账号没有此模型的项目权限':error?.name==='AbortError'?'':error?.message||'项目权限检查暂未完成，请重试';access(false,problem||loginRequired);render();
  });
 }
 function syncContext(){
  if(disposed)return;
  let next=null,key=null;try{next=getBinding();if(next&&typeof next.projectId==='string')key=JSON.stringify(next);else next=null;}catch{next=null;key=null;/* A model still loading has no complete source binding. */}
  if(key!==bindingKey){revoke();binding=next;bindingKey=key;attemptedKey=null;problem='';}
  authorize();
 }
 const unsubscribe=account.subscribe(()=>{if(disposed)return;const currentAuthority=authorityKey(state());if(currentAuthority===previousAuthority){render();return;}previousAuthority=currentAuthority;hostEpoch++;problem='';attemptedKey=null;revoke();syncContext();});
 async function open(){
  if(disposed)return;
  try{
   await account.open({signal:lifetime.signal});
   if(disposed)return;
   if(retryAuthorization){attemptedKey=null;retryAuthorization=false;}
   syncContext();
  }catch(error){if(disposed||error?.name==='AbortError')return;problem='账号面板暂未打开，请重试';render();}
 }
 button.addEventListener('click',open);onAccessChange(false,loginRequired,{loginRequired:offersLogin});render();
 // Restore the trusted account in parallel with model loading. A complete
 // model binding is still required before any scoped authorization call.
 const initialEpoch=hostEpoch;
 void Promise.resolve().then(()=>{lifetime.signal.throwIfAborted();return account.check({signal:lifetime.signal});}).then(syncContext).catch(error=>{
  if(disposed||error?.name==='AbortError'||hostEpoch!==initialEpoch)return;
  revoke();problem='登录状态暂不可用，可点头像重试';render();
 });
 return Object.freeze({open,syncContext,dispose(){if(disposed)return;disposed=true;revoke();lifetime.abort();unsubscribe?.();button.removeEventListener('click',open);button.remove();notice.remove();}});
}
