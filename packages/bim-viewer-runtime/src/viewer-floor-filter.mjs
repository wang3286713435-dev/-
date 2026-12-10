const EMPTY=Object.freeze([]);
const idsOf=value=>{
 const ids=[...new Set(value??[])];
 if(ids.length>500000||ids.some(id=>!Number.isSafeInteger(id)||id<=0))throw new Error('Invalid floor geometry identities');
 return ids.sort((a,b)=>a-b);
};

/** Filtering owns a visibility mask independent of manual hides, component
 * tools and professional model visibility. The host serializes all SDK writes. */
export function createViewerFloorFilter(){
 let geometry=new Set(),hidden=EMPTY,version=0;
 let state=Object.freeze({active:false,floorId:'',label:null,hiddenCount:0,visibleCount:0,sourceFloorCount:0,matchEvidence:null,version});
 const clear=()=>{
  hidden=EMPTY;state=Object.freeze({active:false,floorId:'',label:null,hiddenCount:0,visibleCount:geometry.size,sourceFloorCount:0,matchEvidence:null,version:++version});return state;
 };
 return Object.freeze({
  setFilter({floorId='',data=null,geometryIds,sourceKey='',systemId='',mode='category'}={}){
   const nextGeometry=geometryIds===undefined?new Set(geometry):new Set(idsOf(geometryIds));
   const activeFloor=Boolean(floorId),combined=Boolean(sourceKey||systemId);
   if(!activeFloor&&!combined){geometry=nextGeometry;return clear();}
   if(typeof floorId!=='string'||activeFloor&&typeof data?.getFloorLocalIds!=='function')throw new Error('Floor membership is unavailable');
   const floor=data?.floorOptions?.find(option=>option.id===floorId);
   if(activeFloor&&!floor&&floorId!=='unassigned')throw new Error('Unknown floor identity');
   if(combined&&typeof data?.getBrowseFilterLocalIds!=='function')throw new Error('当前模型无法核对专业或系统关系');
   if(sourceKey&&!data.sourceOptions?.some(option=>option.id===sourceKey))throw new Error('专业在当前模型不可用');
   if(systemId&&!(systemId==='unassigned'?data.hasUnassignedSystem:data.systemOptions?.some(option=>option.id===systemId)))throw new Error('系统在当前模型不可用');
   const scope={mode,floorId,sourceKey,systemId};
   const componentCount=combined?data.getBrowseView(scope).componentCount:0;
   const allowed=idsOf(combined?data.getBrowseFilterLocalIds(scope):data.getFloorLocalIds(floorId));
   if(allowed.some(id=>!nextGeometry.has(id)))throw new Error('Filtered geometry does not belong to the loaded model');
   const visible=new Set(allowed),nextHidden=Object.freeze([...nextGeometry].filter(id=>!visible.has(id)).sort((a,b)=>a-b));
   geometry=nextGeometry;hidden=nextHidden;
   state=Object.freeze({active:activeFloor,floorId,label:activeFloor?(floor?.name??'未分配楼层'):null,
    hiddenCount:hidden.length,visibleCount:visible.size,sourceFloorCount:floor?.sourceFloors?.length??(floor?1:0),
    matchEvidence:floor?.matchEvidence??floor?.spatialIdentity?.source??null,version:++version,
    ...(combined?{sourceKey,systemId,componentCount}:{})});
   return state;
  },
  hiddenIds:()=>hidden,
  composeHidden(ids=EMPTY){
   const independent=idsOf(ids);
   if(geometry.size&&independent.some(id=>!geometry.has(id)))throw new Error('Unknown independent hidden geometry');
   return Object.freeze([...new Set([...independent,...hidden])].sort((a,b)=>a-b));
  },
  clear,
  getState:()=>state,
 });
}
