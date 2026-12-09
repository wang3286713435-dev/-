/** Pinned Fragments public connection adapter. The SDK owns tile eviction and
 * regeneration; this changes only its overly generous screen/DPR cache budget.
 * Never dispose geometry behind the SDK or change a visibility/LOD request. */
export function createViewerGpuCacheBudget({models,getBytesPerWorker,refreshViewClass=5,maxWorkers=2,onChange=()=>{}}={}){
 if(!models?.onItemSet?.add||!models?.onItemDeleted?.add||typeof getBytesPerWorker!=='function')throw new TypeError('Native model events are required for a GPU cache budget');
 const connections=new Map(),owners=new Map();let disposed=false,limitedRequests=0,lastNativeBytes=null,lastAppliedBytes=null;
 const budget=()=>{const n=getBytesPerWorker();if(!Number.isSafeInteger(n)||n<1048576||n>1073741824)throw new RangeError('Invalid native GPU cache budget');return n;};
 const state=()=>Object.freeze({status:disposed?'DISPOSED':'BOUNDED_NATIVE_CACHE',models:owners.size,connections:connections.size,bytesPerWorker:budget(),estimatedPoolBytes:budget()*maxWorkers,limitedRequests,lastNativeBytes,lastAppliedBytes});
 const register=model=>{
  if(disposed)return;
  const connection=model?.threads,id=model?.modelId;
  if(typeof id!=='string'||!connection||typeof connection.fetch!=='function')throw new TypeError('Native model connection is unavailable');
  let entry=connections.get(connection);
  if(!entry){
   const original=connection.fetch;
   const wrapper=function(...args){
    const request=args[0];
    if(!disposed&&request?.class===refreshViewClass&&owners.get(request.modelId)===connection){
     const view=request.view,native=view?.graphicThreshold;
     if(!view||!Number.isFinite(native)||native<0)throw new Error('Native view cache budget is unavailable');
     const applied=Math.min(native,budget());
     args[0]={...request,view:{...view,graphicThreshold:applied}};limitedRequests++;
     const changed=native!==lastNativeBytes||applied!==lastAppliedBytes;lastNativeBytes=native;lastAppliedBytes=applied;
     if(changed)onChange(state());
    }
    return Reflect.apply(original,this,args);
   };
   entry={original,wrapper};connections.set(connection,entry);connection.fetch=wrapper;
  }
  owners.set(id,connection);
 };
 const added=({value})=>register(value),removed=id=>owners.delete(id);
 models.onItemSet.add(added);models.onItemDeleted.add(removed);
 try{for(const model of models.values())register(model);}catch(error){models.onItemSet.remove(added);models.onItemDeleted.remove(removed);for(const [connection,entry]of connections)if(connection.fetch===entry.wrapper)connection.fetch=entry.original;throw error;}
 return Object.freeze({getState:state,dispose(){
  if(disposed)return;disposed=true;models.onItemSet.remove(added);models.onItemDeleted.remove(removed);
  for(const [connection,entry]of connections)if(connection.fetch===entry.wrapper)connection.fetch=entry.original;
  owners.clear();connections.clear();
 }});
}
