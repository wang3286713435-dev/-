import {validateViewpointBinding,validateViewpointSnapshot,assertViewpointBinding} from './viewer-viewpoint-state.mjs';
import {validateAnnotationPayload,validateReviewCreateInput,validateReviewAuthorization,validateReviewSummary,validateReviewRecord} from './viewer-review-contract.mjs';

export const VIEWER_REVIEW_BRIDGE_PROTOCOL='zhuoyu-viewer-review-bridge/1';
const methods=Object.freeze(['authorize','load','list','get','create','update','delete','restore','attachImage','readImage']);
const invalid=()=>{throw new TypeError('共享桥接请求无效');};
const shape=(value,allowed,required=[])=>{if(!value||typeof value!=='object'||Array.isArray(value)||![Object.prototype,null].includes(Object.getPrototypeOf(value)))invalid();for(const key of Reflect.ownKeys(value))if(typeof key!=='string'||!allowed.includes(key)||!('value'in Object.getOwnPropertyDescriptor(value,key)))invalid();for(const key of required)if(!Object.hasOwn(value,key))invalid();return value;};
const dense=(value,max)=>{if(!Array.isArray(value)||value.length>max||Reflect.ownKeys(value).length!==value.length+1)invalid();for(let i=0;i<value.length;i++)if(!Object.hasOwn(value,i)||!('value'in Object.getOwnPropertyDescriptor(value,String(i))))invalid();return value;};
const opaque=value=>{if(typeof value!=='string'||!value||value.length>512||/[\s\u0000-\u001f\u007f/?#]/.test(value))invalid();return value;};
const integer=(value,min,max)=>{if(!Number.isSafeInteger(value)||value<min||value>max)invalid();return value;};
const boundedName=value=>{if(typeof value!=='string'||!value.trim()||value.length>256||/[\u0000-\u001f\u007f]/.test(value))invalid();return value.trim();};
const bound=(value,projectId)=>{const result=validateViewpointBinding(value);if(result.projectId!==projectId)invalid();return result;};
const patch=(value,binding)=>{shape(value,['name','payload']);if(!Object.keys(value).length)invalid();const result={};if(Object.hasOwn(value,'name'))result.name=boundedName(value.name);if(Object.hasOwn(value,'payload')){result.payload=value.payload?.schemaVersion==='bim-viewer-annotation/1'?validateAnnotationPayload(value.payload,{binding}):validateViewpointSnapshot(value.payload);if(result.payload.schemaVersion==='bim-viewer-viewpoint/1')assertViewpointBinding(result.payload,binding);}return Object.freeze(result);};
const options=(value,keys,projectId)=>{shape(value??{},keys);const result={};for(const key of keys)if(Object.hasOwn(value??{},key)){
 const item=value[key];if(key==='binding')result[key]=bound(item,projectId);else if(key==='expectedVersion')result[key]=integer(item,1,Number.MAX_SAFE_INTEGER);else if(key==='offset')result[key]=integer(item,0,1_000_000);else if(key==='limit')result[key]=integer(item,1,100);else if(key==='includeDeleted'){if(typeof item!=='boolean')invalid();result[key]=item;}else result[key]=opaque(item);
 }return Object.freeze(result);};

/** A fixed typed store protocol, never a proxy for arbitrary URLs, headers or API paths. */
export function validateViewerReviewBridgeCall(value,{projectId}={}){
 if(typeof projectId!=='string'||!/^\d+$/.test(projectId))invalid();shape(value,['id','method','args'],['id','method','args']);
 const id=integer(value.id,1,Number.MAX_SAFE_INTEGER),method=value.method;if(!methods.includes(method))invalid();const args=dense(value.args,3),result=[];
 if(['authorize','load','list'].includes(method)){if(args.length!==(method==='authorize'?1:2))invalid();result.push(bound(args[0],projectId));if(method!=='authorize')result.push(options(args[1],['includeDeleted','offset','limit'],projectId));}
 else if(['get','readImage'].includes(method)){if(args.length!==2)invalid();result.push(opaque(args[0]),bound(args[1],projectId));}
 else if(method==='create'){if(args.length!==2)invalid();const input=validateReviewCreateInput(args[0]);bound(input.binding,projectId);result.push(input,options(args[1],['idempotencyKey'],projectId));}
 else if(method==='update'){if(args.length!==3)invalid();const opts=options(args[2],['binding','expectedVersion'],projectId);if(!opts.binding||!opts.expectedVersion)invalid();result.push(opaque(args[0]),patch(args[1],opts.binding),opts);}
 else if(method==='attachImage'){if(args.length!==3||!(args[1]instanceof Blob)||args[1].type!=='image/png'||!args[1].size||args[1].size>4*1024*1024)invalid();const opts=options(args[2],['expectedVersion','idempotencyKey'],projectId);if(!opts.expectedVersion)invalid();result.push(opaque(args[0]),args[1],opts);}
 else{if(args.length!==2)invalid();const opts=options(args[1],['expectedVersion'],projectId);if(!opts.expectedVersion)invalid();result.push(opaque(args[0]),opts);}
 return Object.freeze({id,method,args:Object.freeze(result)});
}

const abortError=()=>new DOMException('共享操作已取消','AbortError');
const errorDto=error=>({name:error?.name==='AbortError'?'AbortError':'Error',message:error?.name==='AbortError'?'共享操作已取消':error?.status===401||error?.status===403?'项目访问权限已失效，请重新登录':error?.status===409||error?.status===412?'记录已被其他成员修改，请刷新后重试':'共享服务操作失败，请重试',...(Number.isInteger(error?.status)?{status:error.status}:{})});

/** The authenticated Collab page owns store, cookies and CSRF. Only DTOs and PNGs cross this port. */
export function serveViewerReviewBridge({port,getStore,projectId}){
 const active=new Map();let disposed=false;
 const send=value=>{if(!disposed)port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,...value});};
 const receive=async event=>{const message=event.data;if(message?.protocol!==VIEWER_REVIEW_BRIDGE_PROTOCOL)return;
  if(message.type==='cancel'){active.get(message.id)?.abort();return;}if(message.type!=='call')return;let call;
  try{shape(message,['protocol','type','call'],['protocol','type','call']);call=validateViewerReviewBridgeCall(message.call,{projectId});if(active.has(call.id)||active.size>=8)invalid();}
  catch(error){if(Number.isSafeInteger(message.call?.id))send({type:'error',id:message.call.id,error:errorDto(error)});return;}
  const job=new AbortController();active.set(call.id,job);
  try{const store=await getStore({signal:job.signal});job.signal.throwIfAborted();const args=[...call.args],index={authorize:1,load:1,list:1,get:2,create:1,update:2,delete:1,restore:1,attachImage:2,readImage:2}[call.method];args[index]={...args[index],signal:job.signal};let result;if(call.method==='load'&&typeof store.load!=='function'){const authorization=await store.authorize(args[0],args[1]);const records=await store.list(args[0],args[1]);result={authorization,records};}else result=await store[call.method](...args);job.signal.throwIfAborted();send({type:'result',id:call.id,value:result});}
  catch(error){send({type:'error',id:call.id,error:errorDto(error)});}finally{active.delete(call.id);}
 };
 port.addEventListener('message',receive);port.start?.();return Object.freeze({dispose(){if(disposed)return;disposed=true;for(const job of active.values())job.abort();active.clear();port.removeEventListener('message',receive);port.close();}});
}

/** One same-parent handshake. The port replaces ambient window messaging after connection. */
export function installViewerReviewBridge({windowObject=window,parentOrigin,projectId,getStore,onConnected=()=>{}}){
 const origin=new URL(parentOrigin);if(origin.origin!==parentOrigin||origin.protocol!=='https:')invalid();let accepted=false,server=null,disposed=false;
 const receive=event=>{if(disposed||accepted||windowObject.parent===windowObject||event.origin!==parentOrigin||event.source!==windowObject.parent)return;
  const value=event.data;try{shape(value,['protocol','type','nonce'],['protocol','type','nonce']);if(value.protocol!==VIEWER_REVIEW_BRIDGE_PROTOCOL||value.type!=='connect'||typeof value.nonce!=='string'||! /^[a-f0-9]{64}$/.test(value.nonce)||event.ports?.length!==1)invalid();}catch{return;}
  accepted=true;windowObject.removeEventListener('message',receive);const port=event.ports[0];server=serveViewerReviewBridge({port,getStore,projectId});port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'connected',nonce:value.nonce});onConnected({port});
 };
 windowObject.addEventListener('message',receive);return Object.freeze({dispose(){if(disposed)return;disposed=true;windowObject.removeEventListener('message',receive);server?.dispose();}});
}

/** Caller cancellation is local and forwarded; an aborted draft cannot trigger later bridge mutations. */
export function createViewerReviewBridgeStore({connect,projectId}){
 if(typeof connect!=='function')invalid();let connection=null,connecting=null,disposed=false,sequence=0,generation=0;const pending=new Map(),digests=new Map();
 function reset(error=abortError()){generation++;const previous=connection;connection=null;connecting=null;digests.clear();if(previous){previous.port.removeEventListener('message',previous.receive);previous.port.close();previous.dispose?.(error);}for(const job of pending.values()){job.cleanup();job.reject(error);}pending.clear();}
 async function channel(signal){
  if(disposed||signal?.aborted)throw abortError();
  const stamp=generation;
  if(!connection&&!connecting){
   const attempt=Promise.resolve().then(()=>connect({signal})).then(value=>{
    if(disposed||signal?.aborted||stamp!==generation){value.dispose?.();value.port.close();throw abortError();}
    const receive=event=>{const message=event.data;if(message?.protocol!==VIEWER_REVIEW_BRIDGE_PROTOCOL||!['result','error'].includes(message.type))return;const job=pending.get(message.id);if(!job)return;pending.delete(message.id);job.cleanup();if(message.type==='error'){const error=Object.assign(new Error(message.error?.message||'共享操作失败'),{name:message.error?.name==='AbortError'?'AbortError':'Error',status:message.error?.status});job.reject(error);if(error.status===401||error.status===403)reset(error);}else job.resolve(message.value);};
    connection={...value,receive};value.port.addEventListener('message',receive);value.port.start?.();return connection;
   }).catch(error=>{if(connecting===attempt)connecting=null;throw error;});
   connecting=attempt;
  }
  if(connecting)await connecting;
  if(disposed||signal?.aborted||stamp!==generation||!connection)throw abortError();return connection;
 }
 async function call(method,args,signal){if(disposed||signal?.aborted)throw abortError();const input=validateViewerReviewBridgeCall({id:++sequence,method,args},{projectId}),current=await channel(signal);return new Promise((resolve,reject)=>{const abort=()=>{if(!pending.delete(input.id))return;cleanup();current.port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'cancel',id:input.id});reject(abortError());};const timer=setTimeout(abort,10*60*1000),cleanup=()=>{clearTimeout(timer);signal?.removeEventListener('abort',abort);};pending.set(input.id,{resolve,reject,cleanup});signal?.addEventListener('abort',abort,{once:true});if(signal?.aborted){abort();return;}current.port.postMessage({protocol:VIEWER_REVIEW_BRIDGE_PROTOCOL,type:'call',call:input});});}
 const record=async(method,args,signal,binding)=>{const value=validateReviewRecord(await call(method,args,signal),binding?{expectedBinding:binding}:{});if(value.binding.projectId!==projectId)invalid();return value;};
 return Object.freeze({
  async prepare({signal}={}){await channel(signal);},
  async authorize(binding,{signal}={}){const value=validateReviewAuthorization(await call('authorize',[binding],signal),{expectedProjectId:projectId});digests.set(JSON.stringify(bound(binding,projectId)),value.bindingDigest);return value;},
  async load(binding,{signal,includeDeleted=false,offset=0,limit=5}={}){const value=await call('load',[binding,{includeDeleted,offset,limit}],signal);shape(value,['authorization','records'],['authorization','records']);const authorization=validateReviewAuthorization(value.authorization,{expectedProjectId:projectId});dense(value.records,100);const records=Object.freeze(value.records.map(item=>validateReviewSummary(item,{expectedProjectId:projectId,expectedBindingDigest:authorization.bindingDigest})));digests.set(JSON.stringify(bound(binding,projectId)),authorization.bindingDigest);return Object.freeze({authorization,records});},
  async list(binding,{signal,includeDeleted=false,offset=0,limit=5}={}){const values=await call('list',[binding,{includeDeleted,offset,limit}],signal);if(!Array.isArray(values)||values.length>100)invalid();return values.map(value=>validateReviewSummary(value,{expectedProjectId:projectId,expectedBindingDigest:digests.get(JSON.stringify(bound(binding,projectId)))}));},
  get(id,binding,{signal}={}){return record('get',[id,binding],signal,binding);},
  create(input,{signal,idempotencyKey}={}){return record('create',[input,{...(idempotencyKey?{idempotencyKey}:{})}],signal,input.binding);},
  update(id,input,{binding,signal,expectedVersion}={}){return record('update',[id,input,{binding,expectedVersion}],signal,binding);},
  delete(id,{signal,expectedVersion}={}){return record('delete',[id,{expectedVersion}],signal);},
  restore(id,{signal,expectedVersion}={}){return record('restore',[id,{expectedVersion}],signal);},
  attachImage(id,image,{signal,expectedVersion,idempotencyKey}={}){return record('attachImage',[id,image,{expectedVersion,...(idempotencyKey?{idempotencyKey}:{})}],signal);},
  async readImage(id,binding,{signal}={}){const value=await call('readImage',[id,binding],signal);if(!(value instanceof Blob)||value.type!=='image/png'||value.size>4*1024*1024)invalid();return value;},
  disconnect(error){reset(error);},dispose(){if(disposed)return;disposed=true;reset();},
 });
}
