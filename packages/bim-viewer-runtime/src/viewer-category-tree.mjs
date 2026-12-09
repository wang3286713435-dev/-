const clean=value=>typeof value==='string'&&value.trim()?value.trim().slice(0,4096):null;
const UNKNOWN_TYPE='未知类型（模型未提供类型名）';
const typeLabel=type=>[clean(type.familyName),clean(type.name)??UNKNOWN_TYPE].filter(Boolean).join(' · ');
const CATEGORY_DEFINITIONS=[
 ['CABLE_CARRIER','电缆桥架',['IFCCABLECARRIERSEGMENT']],['CABLE_CARRIER_FITTING','电缆桥架配件',['IFCCABLECARRIERFITTING']],
 ['CABLE','电缆',['IFCCABLESEGMENT']],['PIPE','管道',['IFCPIPESEGMENT']],['PIPE_FITTING','管件',['IFCPIPEFITTING']],
 ['PIPE_ACCESSORY','管道附件',['IFCVALVE','IFCPIPEACCESSORY']],['DUCT','风管',['IFCDUCTSEGMENT']],
 ['DUCT_FITTING','风管管件',['IFCDUCTFITTING']],['DUCT_ACCESSORY','风管附件',['IFCDAMPER','IFCDUCTSILENCER']],
 ['AIR_TERMINAL','风口',['IFCAIRTERMINAL']],['EQUIPMENT','机电设备',['IFCPUMP','IFCFAN','IFCBOILER','IFCCHILLER','IFCCOIL','IFCUNITARYEQUIPMENT','IFCAIRTOAIRHEATRECOVERY','IFCFLOWMOVINGDEVICE','IFCENERGYCONVERSIONDEVICE','IFCFLOWSTORAGEDEVICE','IFCTANK','IFCFILTER','IFCHEATEXCHANGER']],
 ['SPRINKLER','喷头',[]],['FIRE_TERMINAL','消防终端',['IFCFIRESUPPRESSIONTERMINAL']],
 ['SANITARY','卫生器具',['IFCSANITARYTERMINAL']],['ELECTRICAL','电气设备',['IFCELECTRICDISTRIBUTIONBOARD','IFCELECTRICAPPLIANCE','IFCLIGHTFIXTURE','IFCOUTLET','IFCSWITCHINGDEVICE','IFCCONTROLLER','IFCPROTECTIVEDEVICE']],
 ['SPACE','房间',['IFCSPACE']],['COVERING','保温与覆层',['IFCCOVERING']],['DOOR','门',['IFCDOOR']],['WINDOW','窗',['IFCWINDOW']],
 ['ARCHITECTURE','建筑构件',['IFCWALL','IFCWALLSTANDARDCASE','IFCSLAB','IFCROOF','IFCSTAIR','IFCRAILING']],
 ['STRUCTURE','结构构件',['IFCBEAM','IFCCOLUMN','IFCMEMBER','IFCPLATE','IFCFOOTING','IFCPILE']],
 ['PROXY','通用构件',['IFCBUILDINGELEMENTPROXY']],['UNKNOWN','未分类构件',[]],
];
const categories=new Map(CATEGORY_DEFINITIONS.map(([key,label,classes],order)=>[key,{key,label,classes,order}]));
const generic=/^IFC(?:FLOW(?:SEGMENT|FITTING|TERMINAL|CONTROLLER|MOVINGDEVICE|STORAGEDEVICE|TREATMENTDEVICE)|ENERGYCONVERSIONDEVICE)$/;
export function effectiveViewerIfcClass(component){
 const source=String(component.ifcClass??'').toUpperCase();
 const resolved=String(component.type?.ifcClass??'').toUpperCase().replace(/TYPE$/,'');
 const effective=generic.test(source)&&resolved?resolved:source;
 return effective==='IFCWALLSTANDARDCASE'?'IFCWALL':effective;
}
export function classifyViewerComponent(component){
 const effective=effectiveViewerIfcClass(component);
 if(effective==='IFCFIRESUPPRESSIONTERMINAL'&&component.type?.predefinedType==='SPRINKLER')return categories.get('SPRINKLER');
 return [...categories.values()].find(category=>category.classes.includes(effective))??categories.get('UNKNOWN');
}
const page=(ids,options={},resolve=id=>id)=>{
 const offset=Number.isSafeInteger(options.offset)&&options.offset>=0?options.offset:0;
 const limit=Number.isSafeInteger(options.limit)?Math.max(1,Math.min(200,options.limit)):100;
 const end=Math.min(ids.length,offset+limit);
 return Object.freeze({items:Object.freeze(ids.slice(offset,end).map(resolve)),total:ids.length,hasMore:end<ids.length,nextOffset:end<ids.length?end:null});
};
/** Model-local browser taxonomy. IFC identities and classes are never rewritten. */
export function createViewerCategoryTree({components=[]}={}){
 const all=[...components],byStableId=new Map(all.map(component=>[component.stableId,component]));
 let currentView=null,currentKey=null;
 return Object.freeze({getView(filters={}){
  const key=JSON.stringify([filters.floorId??'',filters.systemId??'']);
  if(currentView&&currentKey===key)return currentView;
  const nodes=new Map(),children=new Map(),members=new Map(),paths=new Map(),groups=new Map();
  for(const component of all){
   const applies=(selected,values)=>selected===undefined||selected===null||selected===''?true:selected==='unassigned'?!values?.length:values?.includes(selected);
   if(!applies(filters.floorId,component.floorIds)||!applies(filters.systemId,component.systemIds))continue;
   const category=classifyViewerComponent(component),type=component.type??{};
   const typeIdentity=clean(type.globalId)?`global:${type.globalId}`:Number.isSafeInteger(type.sourceId)?`id:${type.sourceId}`:`unknown:${component.ifcClass??''}:${type.ifcClass??''}`;
   const categoryId=`category:${category.key}`,typeId=`${categoryId}:type:${encodeURIComponent(typeIdentity)}`;
   if(!groups.has(categoryId))groups.set(categoryId,{category,typeGroups:new Map(),stableIds:[]});
   const group=groups.get(categoryId);group.stableIds.push(component.stableId);
   if(!group.typeGroups.has(typeId))group.typeGroups.set(typeId,{type,stableIds:[]});
   group.typeGroups.get(typeId).stableIds.push(component.stableId);
   const leafId=`component:${encodeURIComponent(component.stableId)}`;
   nodes.set(leafId,Object.freeze({nodeId:leafId,kind:'component',stableId:component.stableId,name:clean(component.name)??`未命名构件 #${component.localIds[0]}`,
    ifcClass:component.ifcClass,source:'MODEL_CATEGORY_TREE',hasChildren:false,childCount:0,componentCount:1}));
   children.set(leafId,[]);paths.set(component.stableId,[categoryId,typeId]);
  }
  const rootIds=[...groups].sort(([,a],[,b])=>a.category.order-b.category.order).map(([id])=>id);
  for(const categoryId of rootIds){
   const group=groups.get(categoryId),typeIds=[...group.typeGroups.keys()];
   const nameCounts=new Map();
   for(const {type}of group.typeGroups.values()){const name=typeLabel(type);nameCounts.set(name,(nameCounts.get(name)??0)+1)}
   typeIds.sort((a,b)=>typeLabel(group.typeGroups.get(a).type).localeCompare(typeLabel(group.typeGroups.get(b).type),'zh-CN',{numeric:true})||a.localeCompare(b));
   for(const typeId of typeIds){
    const {type,stableIds}=group.typeGroups.get(typeId),name=typeLabel(type);
    const label=nameCounts.get(name)>1&&Number.isSafeInteger(type.sourceId)?`${name} #${type.sourceId}`:name;
    nodes.set(typeId,Object.freeze({nodeId:typeId,kind:'group',groupKind:'type',name:label,typeName:clean(type.name),familyName:clean(type.familyName),
     typeGlobalId:clean(type.globalId),typeId:type.sourceId??null,ifcClass:clean(type.ifcClass),source:'MODEL_TYPE_IDENTITY',hasChildren:true,
     childCount:stableIds.length,componentCount:stableIds.length,geometryCount:stableIds.reduce((n,id)=>n+byStableId.get(id).localIds.length,0)}));
    children.set(typeId,stableIds.map(id=>`component:${encodeURIComponent(id)}`));members.set(typeId,stableIds);
   }
   nodes.set(categoryId,Object.freeze({nodeId:categoryId,kind:'group',groupKind:'category',categoryKey:group.category.key,name:group.category.label,
    source:'MODEL_CATEGORY_TREE',hasChildren:true,childCount:typeIds.length,typeCount:typeIds.length,componentCount:group.stableIds.length,
    geometryCount:group.stableIds.reduce((n,id)=>n+byStableId.get(id).localIds.length,0)}));
   children.set(categoryId,typeIds);members.set(categoryId,group.stableIds);
  }
  const leafIds=rootIds.flatMap(root=>children.get(root).flatMap(type=>children.get(type)));
  let searchGeneration=0,searchCache=null;
  const termOf=query=>typeof query==='string'?query.trim().slice(0,256).toLocaleLowerCase():'';
  const valuesFor=id=>{
   const leaf=nodes.get(id),component=byStableId.get(leaf.stableId),type=component.type??{};
   return [component.stableId,component.name,component.ifcClass,type.name,type.familyName,type.globalId,type.sourceId,
    nodes.get(paths.get(component.stableId)[0]).name,...(component.floorNames??[]),...(component.systemNames??[])];
  };
  const complete=(term,found,counts)=>{searchCache={term,found,counts};return searchCache;};
  const addMatch=(id,found,counts)=>{found.push(id);for(const parent of paths.get(nodes.get(id).stableId))counts.set(parent,(counts.get(parent)??0)+1);};
  const search=(query,options)=>{
   const term=termOf(query);if(searchCache?.term===term)return page(searchCache.found,options,id=>nodes.get(id));
   searchGeneration++;const found=[],counts=new Map();
   if(term)for(const id of leafIds){const component=byStableId.get(nodes.get(id).stableId);
    if([...valuesFor(id),...component.localIds].some(value=>String(value??'').toLocaleLowerCase().includes(term)))addMatch(id,found,counts);
   }
   complete(term,found,counts);return page(found,options,id=>nodes.get(id));
  };
  const searchAsync=async(query,options={})=>{
   if(options.signal?.aborted)return null;const term=termOf(query);
   if(searchCache?.term===term)return page(searchCache.found,options,id=>nodes.get(id));
   const generation=++searchGeneration;searchCache=null;const found=[],counts=new Map();
   const now=()=>globalThis.performance?.now?.()??Date.now();let fields=0,started=now();
   const stale=()=>options.signal?.aborted||generation!==searchGeneration;
   if(term)for(const id of leafIds){const component=byStableId.get(nodes.get(id).stableId),values=valuesFor(id);
    for(let index=0;index<values.length+component.localIds.length;index++){
     if(stale())return null;
     const value=index<values.length?values[index]:component.localIds[index-values.length];
     const matched=String(value??'').toLocaleLowerCase().includes(term);fields++;
     if(fields%4096===0||(fields%32===0&&now()-started>=4)){
      await new Promise(resolve=>setTimeout(resolve,0));if(stale())return null;started=now();
     }
     if(matched){addMatch(id,found,counts);break;}
    }
   }
   if(stale())return null;complete(term,found,counts);return page(found,options,id=>nodes.get(id));
  };
  currentKey=key;currentView=Object.freeze({state:'category-types',hierarchicalSearch:true,
   componentCount:paths.size,hasComponent:stableId=>paths.has(stableId),search,searchAsync,clearSearch(){searchGeneration++;searchCache=null;},
   getRoots:options=>page(rootIds,options,id=>nodes.get(id)),getChildren:(id,options)=>page(children.get(id)??[],options,key=>nodes.get(key)),
   getNode:id=>nodes.get(id)??null,ancestors:(stableId,options={})=>(paths.get(stableId)??[]).map(id=>{const node=nodes.get(id);return options.query&&searchCache?.term===termOf(options.query)?Object.freeze({...node,matchCount:searchCache.counts.get(id)??0}):node;}),
   groupLocalIds:id=>Object.freeze([...new Set((members.get(id)??[]).flatMap(key=>byStableId.get(key).localIds))].sort((a,b)=>a-b)),
  });return currentView;
 }});
}
