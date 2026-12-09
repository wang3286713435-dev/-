import {validateViewpointBinding} from './viewer-viewpoint-state.mjs';

const ACTIONS=Object.freeze(['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']);
const invalid=()=>{const error=new TypeError('模型资源授权信息无效');error.code='VIEWER_SAMPLE_ACCESS_INVALID';throw error;};
const denied=()=>{const error=new Error('该模型修订或产物没有查看授权');error.code='VIEWER_SAMPLE_SOURCE_DENIED';throw error;};
const shape=(value,required,optional=[])=>{
 if(!value||typeof value!=='object'||Array.isArray(value)||![Object.prototype,null].includes(Object.getPrototypeOf(value)))invalid();
 const allowed=new Set([...required,...optional]);for(const key of Reflect.ownKeys(value))if(typeof key!=='string'||!allowed.has(key)||!('value'in Object.getOwnPropertyDescriptor(value,key)))invalid();
 for(const key of required)if(!Object.hasOwn(value,key))invalid();
};
const id=value=>{if(typeof value!=='string'||!value||value.length>512||value!==value.trim()||/\s|:\/\/|[?#\u0000-\u001f\u007f]/.test(value))invalid();return value;};
const digest=value=>{if(typeof value!=='string'||! /^[0-9a-f]{64}$/.test(value))invalid();return value;};
const dense=(value,max)=>{if(!Array.isArray(value)||value.length>max||Reflect.ownKeys(value).length!==value.length+1)invalid();for(let i=0;i<value.length;i++)if(!Object.hasOwn(value,i)||!('value'in Object.getOwnPropertyDescriptor(value,String(i))))invalid();return value;};
const key=value=>JSON.stringify([value.modelId,value.revisionId]);
function grantsFromServer(value){
 shape(value,['projectId','userId','memberId','principalKind','authVersion','expiresAt','bindingDigest','binding','sources']);
 const binding=validateViewpointBinding(value.binding);if(id(value.projectId)!==binding.projectId)invalid();id(value.userId);id(value.memberId);digest(value.bindingDigest);
 if(!['INTERNAL','EXTERNAL'].includes(value.principalKind)||!Number.isSafeInteger(value.authVersion)||value.authVersion<0)invalid();
 if(typeof value.expiresAt!=='string'||!/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z$/.test(value.expiresAt))invalid();
 const time=new Date(value.expiresAt);if(!Number.isFinite(time.getTime())||time.toISOString().slice(0,19)!==value.expiresAt.slice(0,19))invalid();
 const bindings=new Map(binding.sources.map(source=>[key(source),source])),grants=new Map();
 for(const source of dense(value.sources,128)){
  shape(source,['modelId','revisionId','allowedActions']);const identity={modelId:id(source.modelId),revisionId:id(source.revisionId)},sourceKey=key(identity),fixed=bindings.get(sourceKey);
  if(!fixed||grants.has(sourceKey))invalid();const actions=new Set();
  for(const action of dense(source.allowedActions,3)){if(!ACTIONS.includes(action)||actions.has(action))invalid();actions.add(action);}
  const allowedActions=Object.freeze(actions.has('VIEW_MODEL')?ACTIONS.filter(action=>actions.has(action)):[]);
  grants.set(sourceKey,Object.freeze({fragmentSha256:fixed.fragmentSha256,allowedActions}));
 }
 if(grants.size!==bindings.size)invalid();return grants;
}
function checkedOrigin(value){
 if(typeof value!=='string'||!value||value.length>2048||value!==value.trim()||/[\s\\@?#]/.test(value))invalid();let url;try{url=new URL(value);}catch{invalid();}
 if(!['http:','https:'].includes(url.protocol)||url.username||url.password||url.pathname!=='/'||url.search||url.hash)invalid();return url.origin;
}
function resourceUrl(input,base){
 if(typeof input!=='string'&&!(input instanceof URL))invalid();const raw=typeof input==='string'?input:input.href;
 if(!raw||raw.length>4096||/[\s\\@?#]/.test(raw)||/(?:^|\/)(?:\.|%2e){1,2}(?:\/|$)/i.test(raw))invalid();
 let target;try{target=new URL(raw,base);}catch{invalid();}
 if(target.origin!==base||target.username||target.password||target.search||target.hash)invalid();
 if(target.pathname==='/assets/federation.json')return target.href;
 const match=/^\/models\/[-_A-Za-z0-9]{1,64}\/assets\/(manifest\.json|model\.frag|component-index\.json|relations\.json|properties\.json|model-metadata\.json|engineering-classification(?:-v2)?\.json|model-appearance\.json|properties\/component-([1-9][0-9]*)\.json)$/.exec(target.pathname);
 if(!match||match[2]!==undefined&&!Number.isSafeInteger(Number(match[2])))invalid();return target.href;
}
function requestInit(value){
 if(!value||typeof value!=='object'||Array.isArray(value)||![Object.prototype,null].includes(Object.getPrototypeOf(value)))invalid();
 for(const key of Reflect.ownKeys(value))if(typeof key!=='string'||!('value'in Object.getOwnPropertyDescriptor(value,key)))invalid();
 if(Object.hasOwn(value,'body')&&value.body!==undefined)invalid();
 const method=value.method??'GET';if(typeof method!=='string'||! /^(GET|HEAD)$/i.test(method))invalid();return {...value,method:method.toUpperCase()};
}
const accessExpired=status=>{const error=new Error('项目会话或模型查看权限已失效，请重新进入项目');error.code='VIEWER_SAMPLE_ACCESS_INVALIDATED';error.status=status;return error;};
const cancelled=()=>new DOMException('模型资源读取已取消','AbortError');
const release=response=>{try{void Promise.resolve(response?.body?.cancel?.()).catch(()=>{});}catch{/* A rejected response may already be closed. */}};

/** Only the authenticated host owns the session getter; snapshots contain grants and source facts only. */
export function createViewerSampleAccess({origin,capabilities,getSessionHeader,fetchImpl=globalThis.fetch,onInvalidated=()=>{}}={}){
 const base=checkedOrigin(origin),grants=grantsFromServer(capabilities);
 if(typeof getSessionHeader!=='function'||typeof fetchImpl!=='function'||typeof onInvalidated!=='function')invalid();
 let invalidatedStatus=null;
 const invalidate=status=>{
  if(invalidatedStatus!==null)return;invalidatedStatus=status;
  try{void Promise.resolve(onInvalidated()).catch(()=>{});}catch{/* UI cleanup cannot restore resource authority. */}
 };
 return Object.freeze({
  async fetch(input,init={}){
   if(invalidatedStatus!==null)throw accessExpired(invalidatedStatus);
   const target=resourceUrl(input,base),options=requestInit(init);
   if(options.signal?.aborted)throw cancelled();
   let session;try{session=getSessionHeader();}catch{throw new Error('项目会话不可用，请重新进入项目');}
   if(typeof session!=='string'||!session||session.length>8192||/[\u0000-\u0020\u007f]/.test(session))throw new Error('项目会话不可用，请重新进入项目');
   let headers;try{headers=new Headers(options.headers);headers.set('X-Collaboration-Session',session);}catch{throw new TypeError('模型资源请求头无效，请重新进入项目');}
   let response;
   try{response=await fetchImpl(target,{...options,headers,credentials:'omit',cache:'no-store',redirect:'error'});}
   catch(error){if(options.signal?.aborted||error?.name==='AbortError')throw cancelled();throw new Error('模型资源读取失败，请稍后重试');}
   if(options.signal?.aborted){release(response);throw cancelled();}
   if(response?.status===401||response?.status===403)invalidate(response.status);
   if(invalidatedStatus!==null){release(response);throw accessExpired(invalidatedStatus);}
   return response;
  },
  getAllowedActions(source){
   if(invalidatedStatus!==null)throw accessExpired(invalidatedStatus);
   shape(source,['modelId','revisionId'],['fragmentSha256']);const sourceKey=key({modelId:id(source.modelId),revisionId:id(source.revisionId)}),grant=grants.get(sourceKey);
   if(!grant||Object.hasOwn(source,'fragmentSha256')&&digest(source.fragmentSha256)!==grant.fragmentSha256)denied();return grant.allowedActions;
  },
 });
}
