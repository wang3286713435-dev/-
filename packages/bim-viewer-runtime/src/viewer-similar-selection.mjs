const text=value=>typeof value==='string'&&value.trim().length>0&&!/[\u0000-\u001f\u007f]/.test(value);
const ids=value=>{
 if(!Array.isArray(value)||!value.length||value.length>500000||new Set(value).size!==value.length
  ||value.some(id=>!Number.isSafeInteger(id)||id<=0))throw new Error('多选构件的完整几何标识无效');
 return Object.freeze([...value].sort((a,b)=>a-b));
};

/** The host commits this snapshot only after its normal queued native selection
 * is accepted. The anchor remains an ordinary semantic component for details. */
export function createViewerSimilarSelection({component,group,modelName}={}){
 if(!component||!text(component.stableId)||!group||!text(group.key)||!Array.isArray(group.stableIds)
  ||!group.stableIds.length||new Set(group.stableIds).size!==group.stableIds.length
  ||group.stableIds.some(id=>!text(id))||group.componentCount!==group.stableIds.length
  ||!group.stableIds.includes(component.stableId))throw new Error('同类构件集合与当前构件不匹配');
 const localIds=ids(group.localIds),anchorIds=ids(component.scope==='similar'?component.anchorSelection?.localIds:component.localIds);
 const union=new Set(localIds);
 if(anchorIds.some(id=>!union.has(id)))throw new Error('同类构件集合缺少当前构件的几何部分');
 const original=component.scope==='similar'?component.anchorSelection:component;
 const pickedLocalId=original.pickedLocalId??anchorIds[0];
 if(!anchorIds.includes(pickedLocalId))throw new Error('当前构件的点选标识不匹配');
 const name=modelName??original.source?.modelName??original.source?.discipline??'模型';
 if(!text(name))throw new Error('构件来源专业无效');
 const anchorSelection=Object.freeze({...original,localIds:anchorIds,pickedLocalId});
 return Object.freeze({...anchorSelection,localIds,scope:'similar',groupKey:group.key,
  stableIds:Object.freeze([...group.stableIds].sort()),componentCount:group.componentCount,
  modelName:name,label:`${name} · 已选中 ${group.componentCount} 个构件`,anchorSelection});
}

/** Both actions consume this same full selection; dimensions stay anchor-only. */
export function getViewerSelectionToolTarget(selection,{singleLabel}={}){
 if(!selection)throw new Error('请先选择构件');
 const localIds=ids(selection.localIds),similar=selection.scope==='similar';
 const key=similar?selection.groupKey:selection.stableId??`render:${selection.pickedLocalId}`;
 if(!text(key))throw new Error('构件选择标识无效');
 return Object.freeze({key,label:similar?selection.label:singleLabel??selection.name??'构件',
  localIds,pickedLocalId:selection.pickedLocalId??localIds[0],
  ...(similar?{scope:'similar',stableIds:selection.stableIds,componentCount:selection.componentCount}:{})});
}
