import {createViewerReviewOperationId} from './viewer-review-ids.mjs';
import {validateViewpointBinding,assertViewpointBinding} from './viewer-viewpoint-state.mjs';
import {validateReviewCreateInput,validateReviewUpdateInput,validateReviewRecord} from './viewer-review-contract.mjs';

const same=(a,b)=>JSON.stringify(a)===JSON.stringify(b);
const sameContent=(a,b)=>a.id===b.id&&a.name===b.name&&same(a.payload,b.payload)&&a.deletedAt===b.deletedAt;
const changed=()=>{const error=new Error('共享记录已被其他成员修改，请关闭后重新打开；当前草稿仍保留');error.code='VIEWER_REVIEW_DRAFT_CONFLICT';error.status=409;throw error;};
const aborted=()=>new DOMException('共享草稿已关闭','AbortError');
const fields=(value,required,optional=[])=>{
 if(!value||typeof value!=='object'||Array.isArray(value)||![Object.prototype,null].includes(Object.getPrototypeOf(value)))throw new TypeError('草稿输入必须是普通对象');
 const allowed=new Set([...required,...optional]);
 for(const key of Reflect.ownKeys(value))if(typeof key!=='string'||!allowed.has(key)||!('value' in Object.getOwnPropertyDescriptor(value,key)))throw new TypeError('草稿包含不支持的字段');
 for(const key of required)if(!Object.hasOwn(value,key))throw new TypeError('草稿缺少必要字段');
};
const operationKey=value=>{const key=value??createViewerReviewOperationId();if(typeof key!=='string'||!/^[A-Za-z0-9_.:-]{8,100}$/.test(key))throw new TypeError('保存请求编号无效');return key;};
const png=value=>{if(!(value instanceof Blob)||value.type!=='image/png'||value.size<=0||value.size>4*1024*1024)throw new TypeError('需要不超过4 MiB的原始PNG截图');return value;};

/** One editing session. Unknown network outcomes are retained, never replaced by local persistence. */
export function createViewerReviewDraft({store,kind,binding,initialInput,initialRecord,idempotencyKey,image,signal}={}){
 if(!store||!['create','get','update','attachImage'].every(key=>typeof store[key]==='function')||!['viewpoint','annotation'].includes(kind))throw new TypeError('需要项目共享保存接口');
 const fixedBinding=validateViewpointBinding(binding),controller=new AbortController(),createKey=operationKey(idempotencyKey),imageKey=operationKey();
 let current=null,firstCreate=null,pendingPatch=null,pendingImage=null,originalImage=image===undefined?null:png(image),busy=false,disposed=false,error=null;
 const ensureAlive=()=>{if(disposed||controller.signal.aborted)throw aborted();};
 const request=async task=>{ensureAlive();const result=await task();ensureAlive();return result;};
 const record=value=>{
  const checked=validateReviewRecord(value,{expectedBinding:fixedBinding});
  if(checked.kind!==kind||current&&checked.id!==current.id)throw new Error('共享记录身份已变化');return checked;
 };
 const input=value=>{
  const checked=validateReviewCreateInput(value);if(checked.kind!==kind)throw new TypeError('草稿类型不一致');assertViewpointBinding(checked,fixedBinding);return checked;
 };
 if(initialInput!==undefined){
  fields(initialInput,['name','payload'],['kind','binding']);
  firstCreate=input({kind:initialInput.kind??kind,name:initialInput.name,binding:initialInput.binding??fixedBinding,payload:initialInput.payload});
 }
 if(initialRecord!==undefined){if(firstCreate)throw new TypeError('既有记录不能再初始化创建请求');current=record(initialRecord);}
 const externalAbort=()=>dispose();
 signal?.addEventListener('abort',externalAbort,{once:true});if(signal?.aborted)dispose();
 function dispose(){if(disposed)return;disposed=true;controller.abort();signal?.removeEventListener('abort',externalAbort);originalImage=null;current=null;firstCreate=null;pendingPatch=null;pendingImage=null;}
 const patchResultMatches=(value,pending)=>sameContent(value,{...pending.base,...pending.input})&&value.imageAvailable===pending.base.imageAvailable&&value.version===pending.base.version+1;
 async function uploadPendingPatch(){
  const pending=pendingPatch;
  const updated=record(await request(()=>store.update(pending.base.id,pending.input,{binding:fixedBinding,expectedVersion:pending.base.version,signal:controller.signal})));
  if(!patchResultMatches(updated,pending))changed();current=updated;pendingPatch=null;
 }
 async function reconcilePatch(){
  const pending=pendingPatch,fresh=record(await request(()=>store.get(pending.base.id,fixedBinding,{signal:controller.signal})));
  if(fresh.deletedAt!==null)changed();
  if(patchResultMatches(fresh,pending)){current=fresh;pendingPatch=null;return;}
  if(fresh.version===pending.base.version&&sameContent(fresh,pending.base)&&fresh.imageAvailable===pending.base.imageAvailable){await uploadPendingPatch();return;}
  changed();
 }
 async function uploadPendingImage(){
  const base=pendingImage.base;
  const updated=record(await request(()=>store.attachImage(base.id,originalImage,{binding:fixedBinding,expectedVersion:base.version,idempotencyKey:imageKey,signal:controller.signal})));
  if(!sameContent(updated,base)||!updated.imageAvailable||updated.version!==base.version+1)changed();
  current=updated;pendingImage=null;
 }
 async function reconcileImage(){
  const base=pendingImage.base,fresh=record(await request(()=>store.get(base.id,fixedBinding,{signal:controller.signal})));
  if(!sameContent(fresh,base)||fresh.deletedAt!==null)changed();
  if(fresh.imageAvailable&&fresh.version===base.version+1){current=fresh;pendingImage=null;return;}
  if(!fresh.imageAvailable&&fresh.version===base.version){await uploadPendingImage();return;}
  changed();
 }
 return Object.freeze({
  async save(value){
   ensureAlive();if(busy)throw new Error('共享草稿正在保存');fields(value,['name','payload'],['image']);
   const latest=input({kind,name:value.name,binding:fixedBinding,payload:value.payload});
   if(value.image!==undefined){const next=png(value.image);if(originalImage!==null&&originalImage!==next||initialRecord?.imageAvailable)throw new Error('原始截图不可替换');originalImage=next;}
   if(kind==='annotation'&&!current?.imageAvailable&&!originalImage)throw new Error('缺少原始PNG截图');
   busy=true;error=null;
   try{
    if(!current){firstCreate??=latest;current=record(await request(()=>store.create(firstCreate,{idempotencyKey:createKey,signal:controller.signal})));}
    if(pendingPatch)await reconcilePatch();
    if(pendingImage)await reconcileImage();
    if(current.name!==latest.name||!same(current.payload,latest.payload)){
     const patch=validateReviewUpdateInput({name:latest.name,payload:latest.payload},current);pendingPatch={base:current,input:patch};
     await uploadPendingPatch();
    }
    if(kind==='annotation'&&!current.imageAvailable){
     pendingImage={base:current};await uploadPendingImage();
    }
    return current;
   }catch(cause){error=cause instanceof Error?cause.message:'共享保存失败';throw cause;}
   finally{busy=false;}
  },
  getState:()=>Object.freeze({record:current,busy,disposed,error,pendingCreate:!current&&firstCreate!==null,pendingPatch:pendingPatch!==null,pendingImage:pendingImage!==null}),
  dispose,
 });
}
