/** Uploaded SDK attributes have no CPU arrays. Its native tile cache also keeps
 * invisible tiles, so a refresh cannot restore a lost WebGL context. Rebuild
 * native models sequentially from retained, verified fragments in the SAME
 * manager/workers. No fetch, session bootstrap or IFC conversion occurs here. */
export async function rebuildViewerGpuModels({manager,sources,adopt,isCurrent=()=>true,signal}={}) {
 if(!manager?.disposeModel||!manager?.load||!Array.isArray(sources)||typeof adopt!=='function'||typeof isCurrent!=='function')throw new TypeError('Invalid retained graphics recovery host');
 const current=()=>{signal?.throwIfAborted();if(!isCurrent())throw new DOMException('Graphics recovery superseded','AbortError');};
 for(const source of sources){
  current();const old=source.model,bytes=source.bytes;
  if(!old?.object?.isObject3D||manager.models.list.get(old.modelId)!==old||!(bytes instanceof ArrayBuffer||ArrayBuffer.isView(bytes))||!bytes.byteLength)throw new Error('已校验的模型缓存不完整，无法恢复画面');
  const object=old.object,placement={position:object.position.clone(),quaternion:object.quaternion.clone(),scale:object.scale.clone(),matrix:object.matrix.clone(),matrixAutoUpdate:object.matrixAutoUpdate,visible:object.visible};
  const options={modelId:old.modelId,camera:old.camera,threadGroup:old.threadGroup},quality=old.graphicsQuality;
  await manager.disposeModel(old.modelId);current();
  let next,adopted=false;
  try{
   next=await manager.load(bytes.slice(0),options);current();
   next.graphicsQuality=quality;next.object.position.copy(placement.position);next.object.quaternion.copy(placement.quaternion);next.object.scale.copy(placement.scale);
   next.object.matrix.copy(placement.matrix);next.object.matrixAutoUpdate=placement.matrixAutoUpdate;next.object.visible=placement.visible;next.object.updateWorldMatrix(true,false);
   await adopt(source,next);adopted=true;current();
  }finally{
   if(next&&!adopted&&manager.models.list.get(next.modelId)===next)await manager.disposeModel(next.modelId).catch(()=>{});
  }
 }
 return true;
}
