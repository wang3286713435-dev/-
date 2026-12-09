const key=ref=>JSON.stringify([ref.modelId,ref.revisionId,ref.sourceStableId]);
/** Fixed bindings and existing semantic indexes avoid a full-model rebuild per open. */
export function createViewerReviewIdentity({sources,semanticIndex,componentData,federated=false}){
 const bySource=new Map(),byModelKey=new Map(),refs=new Map();
 for(const source of sources){
  const identity=JSON.stringify([source.binding.modelId,source.binding.revisionId]);
  if(bySource.has(identity)||byModelKey.has(source.key))throw new Error('构件来源不唯一，无法可靠恢复视点');
  bySource.set(identity,source);byModelKey.set(source.key,source);
 }
 const reference=stableId=>{
  if(refs.has(stableId))return refs.get(stableId);
  const component=componentData.getComponent(stableId);if(!component)return;
  const source=federated?byModelKey.get(component.source?.modelKey):sources[0];if(!source)return;
  const ref=Object.freeze({modelId:source.binding.modelId,revisionId:source.binding.revisionId,
   sourceStableId:component.source?.sourceStableId??component.stableId});refs.set(stableId,ref);return ref;
 };
 return Object.freeze({
  refForId(id){const stableId=semanticIndex.localIdToStableId.get(id);return stableId===undefined?undefined:reference(stableId);},
  idsForRef(ref){
   const source=bySource.get(JSON.stringify([ref.modelId,ref.revisionId]));if(!source)return;
   const stableId=federated?JSON.stringify([source.key,ref.sourceStableId]):ref.sourceStableId;
   const ids=semanticIndex.stableIdToLocalIds.get(stableId);if(!ids?.length)return;
   const actual=reference(stableId);if(!actual||key(actual)!==key(ref))return;
   return ids;
  },
 });
}
export function captureViewerVisibility({manualHiddenIds,tools,models,refForId,idsForRef}){
 const references=ids=>{
  const selected=new Set(ids),result=new Map();
  for(const id of selected){const ref=refForId(id);if(!ref)throw new Error('构件稳定身份不可用，不能保存该视点');const all=idsForRef(ref);if(!all?.length||all.some(value=>!selected.has(value)))throw new Error('构件显示状态不完整，不能保存该视点');result.set(key(ref),ref);}
  return [...result.values()];
 };
 return {models,manualHidden:references(manualHiddenIds),tools:tools.filter(tool=>tool.kind!=='dimensions').map(tool=>({kind:tool.kind,scope:tool.target.scope==='similar'?'similar':'component',targets:references(tool.target.localIds)}))};
}
export function compileViewerVisibility(value,{idsForRef}){
 const resolve=refs=>{const result=new Set();for(const ref of refs){const ids=idsForRef(ref);if(!ids?.length)throw new Error('视点中的构件在当前固定修订不可用');for(const id of ids)result.add(id);}return [...result];};
 return {models:value.models,manualHiddenIds:resolve(value.manualHidden),tools:value.tools.map(tool=>({...tool,localIds:resolve(tool.targets)}))};
}
