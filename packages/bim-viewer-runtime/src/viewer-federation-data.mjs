import {createViewerComponentData} from './viewer-component-data.mjs';
import {buildSemanticComponentIndex} from './viewer-selection.mjs';
import {buildViewerRelationIndex} from './viewer-relations.mjs';
import {createViewerSimilarGroupResolver} from './viewer-similar-components.mjs';

const scoped=(kind,key,id)=>`${kind}:${JSON.stringify([key,id])}`;
const stable=(key,id)=>JSON.stringify([key,id]);
const validKey=value=>typeof value==='string'&&value.length>0&&value.length<=128&&!/[\u0000-\u001f\u007f]/.test(value);

const page=(items,{offset=0,limit=100}={})=>{
  const start=Number.isSafeInteger(offset)&&offset>=0?offset:0,count=Number.isSafeInteger(limit)?Math.max(1,Math.min(200,limit)):100;
  const end=Math.min(items.length,start+count);
  return Object.freeze({items:Object.freeze(items.slice(start,end)),total:items.length,hasMore:end<items.length,nextOffset:end<items.length?end:null});
};
const decode=(kind,id)=>{
  if(typeof id!=='string'||id.length>20000||!id.startsWith(`${kind}:`))return null;
  try{const pair=JSON.parse(id.slice(kind.length+1));return Array.isArray(pair)&&pair.length===2&&validKey(pair[0])?pair:null;}catch{return null;}
};

function filterFor(kind,value,key) {
  if(value===undefined||value===null||value==='')return {applies:true,value:''};
  if(value==='unassigned')return {applies:true,value:'unassigned'};
  const pair=decode(kind,value);return pair&&pair[0]===key?{applies:true,value:pair[1]}:{applies:false};
}

const hasVerifiedSystemEvidence=member=>Boolean(member.engineeringClassification?.systemMembership || member.engineeringClassification?.systemsById?.size);

function createBrowseView(entries,model,filters={},floorSelections=new Map()) {
  const sources=new Map(),roots=[],nodeCache=new Map(),groupCache=new Map();
  const mapIds=(key,ids)=>Object.freeze([...new Set(ids.map(id=>model.toRuntimeId(key,id)))].sort((a,b)=>a-b));
  for(const entry of entries){
    const {member,rawData}=entry,key=member.key;
    if(filters.sourceKey&&filters.sourceKey!==key)continue;
    if(filters.systemId==='unassigned'&&!hasVerifiedSystemEvidence(member))continue;
    const selectedFloors=floorSelections.get(filters.floorId);
    const floor=selectedFloors?(selectedFloors.has(key)?{applies:true,value:selectedFloors.get(key)}:{applies:false}):filterFor('floor',filters.floorId,key);
    const system=filterFor('system',filters.systemId,key);
    if(!floor.applies||!system.applies)continue;
    const view=rawData.getBrowseView({mode:filters.mode,floorId:floor.value,systemId:system.value});
    if(!view.componentCount)continue;
    const allIds=[];let offset=0;
    while(true){const reply=view.getRoots({offset,limit:200});for(const root of reply.items){
      const ids=root.stableId?rawData.getComponent(root.stableId)?.localIds??[]:view.groupLocalIds(root.nodeId);
      for(const id of ids)allIds.push(id);
    }
      if(!reply.hasMore)break;offset=reply.nextOffset;}
    const ids=mapIds(key,allIds),root=Object.freeze({nodeId:scoped('model',key,'root'),kind:'group',groupKind:'model',
      name:member.name??key,source:'FEDERATION_MODEL_GROUP',modelKey:key,hasChildren:view.componentCount>0,
      childCount:view.getRoots().total,componentCount:view.componentCount,geometryCount:ids.length,stableId:null});
    roots.push(root);sources.set(key,{...entry,view,root});groupCache.set(root.nodeId,ids);
  }
  const wrap=(key,node)=>{
    if(!node)return null;
    const nodeId=scoped('node',key,node.nodeId);
    if(nodeCache.has(nodeId)&&node.matchCount===undefined)return nodeCache.get(nodeId);
    const wrapped=Object.freeze({...node,nodeId,modelKey:key,...(node.stableId?{stableId:stable(key,node.stableId),sourceStableId:node.stableId}:{})});
    if(node.matchCount===undefined)nodeCache.set(nodeId,wrapped);return wrapped;
  };
  const nodeSource=id=>{
    const pair=decode('node',id);return pair&&sources.has(pair[0])?{entry:sources.get(pair[0]),id:pair[1]}:null;
  };
  const mapPage=(key,reply)=>Object.freeze({...reply,items:Object.freeze(reply.items.map(node=>wrap(key,node)))});
  const hasComponent=id=>{try{const [key,raw]=JSON.parse(id);return sources.get(key)?.view.hasComponent(raw)??false;}catch{return false;}};
  let searchGeneration=0,searchCache=null;
  const termOf=query=>typeof query==='string'?query.trim().slice(0,256).toLocaleLowerCase():'';
  const clearSearch=()=>{searchGeneration++;searchCache=null;for(const entry of sources.values())entry.view.clearSearch();};
  const resultPage=(term,totals,options={})=>{
    const start=Number.isSafeInteger(options.offset)&&options.offset>=0?options.offset:0;
    const limit=Number.isSafeInteger(options.limit)?Math.max(1,Math.min(200,options.limit)):100;
    const total=[...totals.values()].reduce((sum,value)=>sum+value,0),end=Math.min(total,start+limit),items=[];
    let before=0;
    for(const [key,entry]of sources){
      const count=totals.get(key)??0,from=Math.max(0,start-before),to=Math.min(count,end-before);
      if(to>from)items.push(...entry.view.search(term,{offset:from,limit:to-from}).items.map(node=>wrap(key,node)));
      before+=count;
    }
    return Object.freeze({items:Object.freeze(items),total,hasMore:end<total,nextOffset:end<total?end:null});
  };
  const search=(query,options={})=>{
    const term=termOf(query);
    if(searchCache?.term!==term){clearSearch();const totals=new Map();
      for(const [key,entry]of sources)totals.set(key,entry.view.search(term,{limit:1}).total);
      searchCache={term,totals};
    }
    return resultPage(term,searchCache.totals,options);
  };
  const searchAsync=async(query,options={})=>{
    if(options.signal?.aborted)return null;
    const term=termOf(query);if(searchCache?.term===term)return resultPage(term,searchCache.totals,options);
    clearSearch();const generation=searchGeneration,totals=new Map(),stale=()=>options.signal?.aborted||generation!==searchGeneration;
    for(const [key,entry]of sources){
      if(stale())return null;const reply=await entry.view.searchAsync(term,{limit:1,signal:options.signal});
      if(stale()||!reply)return null;totals.set(key,reply.total);
    }
    if(stale())return null;searchCache={term,totals};return resultPage(term,totals,options);
  };
  let matchingLocalIds;
  const getMatchingLocalIds=()=>matchingLocalIds??=Object.freeze(
    roots.flatMap(root=>groupCache.get(root.nodeId)).sort((a,b)=>a-b));
  return Object.freeze({state:'federated',hierarchicalSearch:true,getMatchingLocalIds,componentCount:roots.reduce((sum,root)=>sum+root.componentCount,0),hasComponent,search,searchAsync,clearSearch,
    getRoots:options=>page(roots,options),
    getChildren(id,options){const root=decode('model',id);if(root?.[1]==='root'&&sources.has(root[0]))return mapPage(root[0],sources.get(root[0]).view.getRoots(options));
      const source=nodeSource(id);return source?mapPage(source.entry.member.key,source.entry.view.getChildren(source.id,options)):page([],options);},
    getNode(id){const root=decode('model',id);if(root?.[1]==='root')return sources.get(root[0])?.root??null;
      const source=nodeSource(id);return source?wrap(source.entry.member.key,source.entry.view.getNode(source.id)):null;},
    groupLocalIds(id){if(groupCache.has(id))return groupCache.get(id);const source=nodeSource(id);if(!source)return Object.freeze([]);
      const node=source.entry.view.getNode(source.id),ids=node?.stableId?source.entry.rawData.getComponent(node.stableId)?.localIds??[]:source.entry.view.groupLocalIds(source.id);
      const mapped=mapIds(source.entry.member.key,ids);groupCache.set(id,mapped);return mapped;},
    ancestors(id,options){try{const [key,raw]=JSON.parse(id),entry=sources.get(key);return entry&&entry.view.hasComponent(raw)?[options?.query&&searchCache?.term===termOf(options.query)?Object.freeze({...entry.root,matchCount:searchCache.totals.get(key)??0}):entry.root,...entry.view.ancestors(raw,options).map(node=>wrap(key,node))]:[];}catch{return[];}},
  });
}

/** View-only identities supplement source IFC identities; the source payloads remain untouched. */
export function createFederatedComponentData({members,model}={}) {
  if(!Array.isArray(members)||members.length>32||typeof model?.toRuntimeId!=='function')throw new TypeError('Federation data requires at most 32 members and a model ID adapter');
  const keys=new Set(),entries=[],components=new Map(),sourceComponents=new Map(),byRuntime=new Map();
  const localIdToStableId=new Map(),stableIdToLocalIds=new Map(),diagnostics=[];
  for(const member of members){
    if(!validKey(member?.key)||keys.has(member.key))throw new TypeError('Federation member keys must be unique nonempty strings');
    keys.add(member.key);
    if(!Array.isArray(member.request?.allowedActions)||!member.request.allowedActions.includes('VIEW_COMPONENT_LIST'))continue;
    const geometryIds=new Set(member.geometryIds??[]);
    const rawData=createViewerComponentData({componentIndex:member.componentIndex,relations:member.relations,
      modelMetadata:member.metadata,geometryLocalIds:geometryIds,engineeringClassification:member.engineeringClassification});
    const semantic=buildSemanticComponentIndex(member.componentIndex,geometryIds);
    const entry={member,rawData,semantic};entries.push(entry);
    diagnostics.push(...rawData.diagnostics.map(code=>`${member.key}: ${code}`));
    for(const rawGuid of semantic.stableIdToLocalIds.keys()){
      const raw=rawData.getComponent(rawGuid);if(!raw)continue;
      const id=stable(member.key,rawGuid),withinComponent=new Set(),runtimeIds=raw.localIds.map(sourceId=>{
        const runtimeId=model.toRuntimeId(member.key,sourceId);
        const reference=typeof model.resolveId==='function'?model.resolveId(runtimeId):null;
        if(!Number.isSafeInteger(runtimeId)||runtimeId<=0||byRuntime.has(runtimeId)||withinComponent.has(runtimeId)
          ||(typeof model.resolveId==='function'&&(!reference||reference.modelKey!==member.key||reference.sourceLocalId!==sourceId)))throw new Error('Federation geometry identity mapping is missing or ambiguous');
        withinComponent.add(runtimeId);return runtimeId;
      });
      runtimeIds.sort((a,b)=>a-b);
      if(byRuntime.size+runtimeIds.length>500_000)throw new RangeError('Federation geometry identity budget exceeded');
      const source=Object.freeze({modelKey:member.key,modelName:member.name??member.key,discipline:member.discipline??null,
        fileName:member.fileName??null,revisionId:member.request.revisionId??null,sourceStableId:rawGuid,localIds:Object.freeze([...raw.localIds])});
      const wrapped=Object.freeze({...raw,stableId:id,localIds:Object.freeze(runtimeIds),source,
        floorIds:Object.freeze(raw.floorIds.map(value=>scoped('floor',member.key,value))),
        systemIds:Object.freeze(raw.systemIds.map(value=>scoped('system',member.key,value))),
        identifiers:Object.freeze({...raw.identifiers,modelKey:member.key,sourceStableId:rawGuid,
          geometryLocalIds:Object.freeze([...raw.localIds]),runtimeLocalIds:Object.freeze([...runtimeIds])})});
      components.set(id,wrapped);sourceComponents.set(id,Object.freeze({modelKey:member.key,request:member.request,metadata:member.metadata,component:raw}));
      stableIdToLocalIds.set(id,wrapped.localIds);
      for(const runtimeId of runtimeIds){byRuntime.set(runtimeId,wrapped);localIdToStableId.set(runtimeId,id);}
    }
  }
  const prioritizedCoveringIds=new Set(),coveredByCovering=new Map(),relationDiagnostics=[];
  for(const {member}of entries){
    const relation=buildViewerRelationIndex(member.relations,member.componentIndex,new Set(member.geometryIds??[]));
    relationDiagnostics.push(...relation.diagnostics.map(message=>`${member.key}: ${message}`));
    for(const id of relation.prioritizedCoveringIds){
      const runtime=model.toRuntimeId(member.key,id);prioritizedCoveringIds.add(runtime);
      coveredByCovering.set(runtime,Object.freeze(relation.coveredByCovering.get(id).map(target=>model.toRuntimeId(member.key,target))));
    }
  }
  const relationIndex=Object.freeze({state:prioritizedCoveringIds.size?'READY':'FALLBACK',prioritizedCoveringIds,coveredByCovering,diagnostics:Object.freeze(relationDiagnostics)});
  const semanticIndex=Object.freeze({state:localIdToStableId.size?'READY':'FALLBACK',localIdToStableId,stableIdToLocalIds,diagnostics:Object.freeze([...diagnostics])});
  // A professional export may retain the same real IFC storey identity. Merge
  // only that explicit building+storey relation with an agreeing source label;
  // floor names, elevations and similarly numbered floors alone are not proof.
  const sourceFloors=entries.flatMap(({member,rawData})=>rawData.floorOptions.map(option=>({member,option})));
  const sharedFloors=new Map(),floorSelections=new Map(),floorOptions=[];
  const floorKey=option=>option.spatialIdentity?.buildingGuid&&option.spatialIdentity?.storeyGuid
    ?JSON.stringify([option.spatialIdentity.buildingGuid,option.spatialIdentity.storeyGuid,option.name.normalize('NFC').trim()]):null;
  for(const source of sourceFloors){const key=floorKey(source.option);if(key){if(!sharedFloors.has(key))sharedFloors.set(key,[]);sharedFloors.get(key).push(source);}}
  const emitted=new Set();
  for(const source of sourceFloors){
    const {member,option}=source,key=floorKey(option),matches=key?sharedFloors.get(key):null;
    const shared=matches?.length>1&&new Set(matches.map(item=>item.member.key)).size===matches.length;
    if(shared&&emitted.has(key))continue;
    if(shared)emitted.add(key);
    const sources=shared?matches:[source],id=shared?`floor-group:${key}`:scoped('floor',member.key,option.id);
    floorSelections.set(id,new Map(sources.map(item=>[item.member.key,item.option.id])));
    floorOptions.push(Object.freeze({...option,id,name:shared?option.name:`${member.name??member.key} · ${option.name}`,
      count:sources.reduce((sum,item)=>sum+item.option.count,0),
      matchEvidence:shared?'IFC_BUILDING_AND_STOREY_GUID':'SOURCE_SCOPED_IFC_STOREY',
      sourceFloors:Object.freeze(sources.map(item=>Object.freeze({modelKey:item.member.key,modelName:item.member.name??item.member.key,
        sourceFloorId:item.option.id,name:item.option.name,spatialIdentity:item.option.spatialIdentity})))}));
  }
  Object.freeze(floorOptions);
  const floorGeometry=new Map();
  const getFloorLocalIds=id=>{
    if(id!==undefined&&id!==null&&typeof id!=='string')return Object.freeze([]);
    const selected=id===''||id===undefined||id===null?null:id==='unassigned'?'unassigned':floorSelections.get(id);
    if(id&&selected===undefined)return Object.freeze([]);
    const cacheKey=id??'';if(floorGeometry.has(cacheKey))return floorGeometry.get(cacheKey);
    const ids=[];
    for(const {member,rawData}of entries){
      if(selected instanceof Map&&!selected.has(member.key))continue;
      const rawIds=rawData.getFloorLocalIds(selected instanceof Map?selected.get(member.key):selected??'');
      for(const sourceId of rawIds)ids.push(model.toRuntimeId(member.key,sourceId));
    }
    const result=Object.freeze([...new Set(ids)].sort((a,b)=>a-b));floorGeometry.set(cacheKey,result);return result;
  };
  const systemOptions=Object.freeze(entries.flatMap(({member,rawData})=>rawData.systemOptions.map(option=>Object.freeze({...option,id:scoped('system',member.key,option.id),name:`${member.name??member.key} · ${option.name}`}))));
  const sourceOptions=Object.freeze(entries.map(({member})=>Object.freeze({id:member.key,
    name:member.name??member.key,hasSystemEvidence:hasVerifiedSystemEvidence(member)})));
  let currentView=null,currentKey=null;
  const getBrowseView=(options={})=>{
    const key=JSON.stringify([options.mode??'category',options.floorId??'',options.systemId??'',options.sourceKey??'']);
    if(currentView&&currentKey===key)return currentView;
    currentView?.clearSearch();
    currentKey=key;currentView=createBrowseView(entries,model,options,floorSelections);return currentView;
  };
  const browseView=getBrowseView();
  const getSimilarGroup=createViewerSimilarGroupResolver({components,getBrowseView});
  return Object.freeze({semanticIndex,relationIndex,diagnostics:Object.freeze(diagnostics),state:entries.some(entry=>entry.rawData.state==='spatial')?'spatial':'type-groups',
    sourceOptions,floorOptions,systemOptions,hasUnassignedFloor:entries.some(entry=>entry.rawData.hasUnassignedFloor),
    hasUnassignedSystem:entries.some(({member,rawData})=>hasVerifiedSystemEvidence(member)&&rawData.hasUnassignedSystem),
    getBrowseView,getBrowseFilterLocalIds:options=>getBrowseView(options).getMatchingLocalIds(),getSimilarGroup,getFloorLocalIds,roots:browseView.getRoots().items,getRoots:options=>getBrowseView().getRoots(options),
    getChildren:(id,options)=>getBrowseView().getChildren(id,options),ancestors:(id,options)=>getBrowseView().ancestors(id,options),
    search:(query,options)=>getBrowseView().search(query,options),searchAsync:(query,options)=>getBrowseView().searchAsync(query,options),
    clearSearch:()=>currentView?.clearSearch(),
    getComponent:id=>components.get(id)??null,resolveLocalId:id=>byRuntime.get(id)??null,
    getSourceComponent:id=>sourceComponents.get(id)??null});
}

/** The property worker retains original IFC identities; only the UI guard key
 * is projected after the owning source and original geometry IDs are checked. */
export function projectFederatedDetail(detail,component) {
 if(detail===null)return null;
 const source=component?.source;
 if(!source||detail?.stableId!==source.sourceStableId||component.stableId!==stable(source.modelKey,source.sourceStableId))throw new Error('构件属性来源与当前选择不匹配');
 const ids=detail.identifiers?.geometryLocalIds;
 if(ids!==undefined&&(!Array.isArray(ids)||ids.some(id=>!source.localIds.includes(id))))throw new Error('构件属性几何来源不匹配');
 return Object.freeze({...detail,stableId:component.stableId,source,
   identifiers:Object.freeze({...detail.identifiers,sourceStableId:source.sourceStableId,geometryLocalIds:Object.freeze([...(ids??source.localIds)])})});
}
