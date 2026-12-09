import {validateReviewAuthorization,validateReviewSummary,validateReviewRecord,validateReviewCreateInput,validateReviewUpdateInput} from './viewer-review-contract.mjs';

/** Host-owned authenticated transport; no bearer, credentials or image URLs enter snapshots. */
export function createViewerReviewStore({baseUrl='',projectId,fetchImpl=globalThis.fetch,headers=()=>({})}={}){
 if(typeof projectId!=='string'||!/^\d+$/.test(projectId)||typeof baseUrl!=='string'||typeof fetchImpl!=='function')throw new TypeError('Project-scoped team store is required');
 const root=`${baseUrl.replace(/\/$/,'')}/api/collaboration/projects/${encodeURIComponent(projectId)}/viewer-records`;
 const records=new Map();
 async function request(path,{method='GET',body,signal,expectedVersion,idempotencyKey,image=false}={}){
  const options={method,credentials:'include',cache:'no-store',signal,headers:{...headers(),...(body&&!image?{'Content-Type':'application/json'}:{}),...(image?{'Content-Type':'image/png'}:{}),...(expectedVersion===undefined?{}:{'If-Match':String(expectedVersion)}),...(idempotencyKey?{'Idempotency-Key':idempotencyKey}:{})}};
  if(body!==undefined)options.body=image?body:JSON.stringify(body);const response=await fetchImpl(root+path,options);
  if(!response.ok){const error=new Error(response.status===401||response.status===403?'项目访问权限已失效，请重新进入项目':response.status===409||response.status===412?'记录已被其他成员修改，请刷新后重试':`共享服务暂不可用（${response.status}）`);error.status=response.status;throw error;}
  return image&&method==='GET'?response.blob():response.status===204?null:response.json().then(value=>{if(value?.code!=='OK'||!Object.hasOwn(value,'data'))throw new Error('共享服务响应格式无效');return value.data;});
 }
 const remember=(value,validation)=>{const record=validateReviewRecord(value,validation);records.clear();records.set(record.id,record);return record;};
 const id=value=>{if(typeof value!=='string'||!value||value.length>512)throw new TypeError('Record identity required');return '/'+encodeURIComponent(value);};
 return Object.freeze({
  async authorize(binding,{signal}={}){return validateReviewAuthorization(await request(':authorize',{method:'POST',body:{binding},signal}),{expectedProjectId:binding.projectId});},
  async load(binding,{signal,includeDeleted=false,offset=0,limit=5}={}){const authorization=await this.authorize(binding,{signal});const value=await request(`?bindingDigest=${encodeURIComponent(authorization.bindingDigest)}&includeDeleted=${includeDeleted}&limit=${Math.min(100,Math.max(1,limit))}&offset=${Math.max(0,offset)}`,{signal});if(!Array.isArray(value)||value.length>100)throw new Error('共享列表格式无效');return Object.freeze({authorization,records:Object.freeze(value.map(item=>validateReviewSummary(item,{expectedProjectId:binding.projectId,expectedBindingDigest:authorization.bindingDigest})))});},
  async list(binding,options={}){return (await this.load(binding,options)).records;},
  async get(recordId,binding,{signal}={}){return remember(await request(id(recordId),{signal}),{expectedBinding:binding});},
  async create(input,{signal,idempotencyKey}={}){return remember(await request('',{method:'POST',body:validateReviewCreateInput(input),signal,idempotencyKey}));},
  async update(recordId,input,{binding,signal,expectedVersion}={}){const current=records.get(recordId)??await this.get(recordId,binding,{signal});return remember(await request(id(recordId),{method:'PATCH',body:validateReviewUpdateInput(input,current),signal,expectedVersion}));},
  async delete(recordId,{signal,expectedVersion}={}){return remember(await request(id(recordId),{method:'DELETE',signal,expectedVersion}));},
  async restore(recordId,{signal,expectedVersion}={}){return remember(await request(id(recordId)+':restore',{method:'POST',signal,expectedVersion}));},
  async attachImage(recordId,blob,{signal,expectedVersion,idempotencyKey}={}){if(!(blob instanceof Blob)||blob.type!=='image/png'||blob.size>4*1024*1024)throw new TypeError('Bounded PNG required');return remember(await request(id(recordId)+'/image',{method:'PUT',body:blob,image:true,signal,expectedVersion,idempotencyKey}));},
  async readImage(recordId,binding,{signal}={}){await this.get(recordId,binding,{signal});return request(id(recordId)+'/image',{image:true,signal});},
 });
}
