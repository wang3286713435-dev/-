import { DEFAULT_PALETTE, VIEWER_PALETTE_VERSION } from './viewer-colors.mjs';

export const VIEWPOINT_SCHEMA_VERSION='bim-viewer-viewpoint/1';
export const VIEWPOINT_LIMITS=Object.freeze({sources:128,componentReferences:100_000,tools:102,planes:24,jsonBytes:16_777_216});
const groups=Object.keys(DEFAULT_PALETTE),coordinateLimit=1e12;
const error=(path,message,code='VIEWPOINT_INVALID')=>{const value=new TypeError(`${path}: ${message}`);value.code=code;throw value;};
const plain=value=>value!==null&&typeof value==='object'&&!Array.isArray(value)
 &&[Object.prototype,null].includes(Object.getPrototypeOf(value));
const shape=(value,required,optional=[],path='value')=>{
 if(!plain(value))error(path,'plain object required');
 const allowed=new Set([...required,...optional]);
 for(const key of Reflect.ownKeys(value)){
  if(typeof key!=='string'||!allowed.has(key)||!('value' in Object.getOwnPropertyDescriptor(value,key)))error(path,'unknown or accessor field');
 }
 for(const key of required)if(!Object.hasOwn(value,key))error(path,`missing ${key}`);
 return value;
};
const text=(value,path,max=256)=>{
 if(typeof value!=='string'||!value.trim()||value.length>max||/[\u0000-\u001f\u007f]/.test(value))error(path,'bounded nonempty text required');
 return value.trim();
};
const identifier=(value,path)=>{const result=text(value,path,512);if(value!==result||/\s|:\/\/|[?#]/.test(result))error(path,'opaque identifier required');return result;};
const number=(value,path,min=-coordinateLimit,max=coordinateLimit)=>{
 if(typeof value!=='number'||!Number.isFinite(value)||value<min||value>max)error(path,'finite number outside accepted bounds');return Object.is(value,-0)?0:value;
};
const bool=(value,path)=>{if(typeof value!=='boolean')error(path,'boolean required');return value;};
const list=(value,path,max)=>{
 if(!Array.isArray(value)||value.length>max)error(path,'bounded array required');
 if(Reflect.ownKeys(value).length!==value.length+1)error(path,'dense array without extra fields required');
 for(let i=0;i<value.length;i++)if(!Object.hasOwn(value,i)||!('value' in Object.getOwnPropertyDescriptor(value,String(i))))error(path,'dense value array required');
 return value;
};
const vector=(value,path)=>{
 list(value,path,3);if(value.length!==3)error(path,'three coordinates required');return Array.from(value,(v,i)=>number(v,`${path}[${i}]`));
};
const unitVector=(value,path)=>{const result=vector(value,path),length=Math.hypot(...result);if(!Number.isFinite(length)||Math.abs(length-1)>1e-6)error(path,'unit vector required');return result;};
const freeze=value=>{if(value&&typeof value==='object'&&!Object.isFrozen(value)){for(const child of Object.values(value))freeze(child);Object.freeze(value);}return value;};
const sourceKey=value=>JSON.stringify([value.modelId,value.revisionId]);
const refKey=value=>JSON.stringify([value.modelId,value.revisionId,value.sourceStableId]);
const sortedUnique=(values,key,path)=>{
 const keyed=values.map(value=>{const id=key(value);return {value,id,tuple:JSON.parse(id)};});
 keyed.sort((a,b)=>{for(let i=0;i<a.tuple.length;i++){if(a.tuple[i]<b.tuple[i])return -1;if(a.tuple[i]>b.tuple[i])return 1;}return 0;});
 const seen=new Set();for(const {id}of keyed){if(seen.has(id))error(path,'duplicate identity');seen.add(id);}
 return keyed.map(entry=>entry.value);
};
function source(value,path){
 shape(value,['modelId','revisionId','fragmentSha256','placement','geometryScale'],[],path);
 const modelId=identifier(value.modelId,`${path}.modelId`),revisionId=identifier(value.revisionId,`${path}.revisionId`);
 if(typeof value.fragmentSha256!=='string'||! /^[a-f0-9]{64}$/.test(value.fragmentSha256))error(path,'fragment SHA256 required');
 list(value.placement,`${path}.placement`,16);if(value.placement.length!==16)error(path,'16-value affine placement required');
 const placement=Array.from(value.placement,(v,i)=>number(v,`${path}.placement[${i}]`));
 if(placement[3]!==0||placement[7]!==0||placement[11]!==0||placement[15]!==1)error(path,'affine placement required');
 const m=placement,det=m[0]*(m[5]*m[10]-m[9]*m[6])-m[4]*(m[1]*m[10]-m[9]*m[2])+m[8]*(m[1]*m[6]-m[5]*m[2]);
 if(!Number.isFinite(det)||det===0)error(path,'invertible placement required');
 const geometryScale=value.geometryScale===null?null:number(value.geometryScale,`${path}.geometryScale`,Number.MIN_VALUE,coordinateLimit);
 return {modelId,revisionId,fragmentSha256:value.fragmentSha256,placement,geometryScale};
}
export function validateViewpointBinding(value){
 shape(value,['projectId','sources'],[],'binding');
 const sources=list(value.sources,'binding.sources',VIEWPOINT_LIMITS.sources);
 if(!sources.length)error('binding.sources','at least one fixed source required');
 return freeze({projectId:identifier(value.projectId,'binding.projectId'),sources:sortedUnique(sources.map((v,i)=>source(v,`binding.sources[${i}]`)),sourceKey,'binding.sources')});
}
function camera(value){
 shape(value,['position','target','up','fov','zoom'],[],'camera');
 const position=vector(value.position,'camera.position'),target=vector(value.target,'camera.target'),up=vector(value.up,'camera.up');
 const direction=target.map((v,i)=>v-position[i]),length=Math.hypot(...direction),upLength=Math.hypot(...up);
 const cross=[direction[1]*up[2]-direction[2]*up[1],direction[2]*up[0]-direction[0]*up[2],direction[0]*up[1]-direction[1]*up[0]];
 const crossLength=Math.hypot(...cross);
 if(![length,upLength,crossLength].every(Number.isFinite)||length<=1e-12||upLength<=1e-12||crossLength/(length*upLength)<1e-8)error('camera','nondegenerate viewing frame required');
 return {position,target,up,fov:number(value.fov,'camera.fov',.01,179),zoom:number(value.zoom,'camera.zoom',Number.MIN_VALUE,10000)};
}
function appearance(value){
 shape(value,['palette','selectionColor','opacity','categoryOpacity','selectionOpacity','paletteVersion'],[],'appearance');
 shape(value.palette,groups,[],'appearance.palette');shape(value.categoryOpacity,groups,[],'appearance.categoryOpacity');
 const color=(v,path)=>{if(typeof v!=='string'||!/^#[a-f0-9]{6}$/i.test(v))error(path,'six-digit color required');return v.toUpperCase();};
 if(value.paletteVersion!==VIEWER_PALETTE_VERSION)error('appearance.paletteVersion','unsupported palette format');
 return {palette:Object.fromEntries(groups.map(key=>[key,color(value.palette[key],`appearance.palette.${key}`)])),
  selectionColor:color(value.selectionColor,'appearance.selectionColor'),opacity:number(value.opacity,'appearance.opacity',0,1),
  categoryOpacity:Object.fromEntries(groups.map(key=>[key,number(value.categoryOpacity[key],`appearance.categoryOpacity.${key}`,0,1)])),
  selectionOpacity:number(value.selectionOpacity,'appearance.selectionOpacity',0,1),paletteVersion:VIEWER_PALETTE_VERSION};
}
function floor(value){
 shape(value,['kind'],['sources'],'floor');
 if(!['all','unassigned','storey'].includes(value.kind))error('floor','known floor binding required');
 if(value.kind!=='storey'){shape(value,['kind'],[],'floor');return {kind:value.kind};}
 shape(value,['kind','sources'],[],'floor');const sources=list(value.sources,'floor.sources',VIEWPOINT_LIMITS.sources);
 if(!sources.length)error('floor.sources','at least one stable storey required');
 const normalized=sources.map((v,i)=>{const p=`floor.sources[${i}]`;shape(v,['modelId','revisionId','buildingGuid','storeyGuid'],[],p);
  return {modelId:identifier(v.modelId,`${p}.modelId`),revisionId:identifier(v.revisionId,`${p}.revisionId`),buildingGuid:identifier(v.buildingGuid,`${p}.buildingGuid`),storeyGuid:identifier(v.storeyGuid,`${p}.storeyGuid`)};});
 return {kind:'storey',sources:sortedUnique(normalized,v=>JSON.stringify([v.modelId,v.revisionId,v.buildingGuid,v.storeyGuid]),'floor.sources')};
}
function sections(value){
 let planes=0;
 return list(value,'sections',VIEWPOINT_LIMITS.planes).map((v,i)=>{
  const path=`sections[${i}]`;shape(v,['kind'],['axis','position','normal','flipped','helpersVisible','bounds','start','end'],path);
  if(v.kind==='plane'){
   shape(v,['kind','axis','position','normal','flipped','helpersVisible'],[],path);planes++;
   if(!['X','Y','Z'].includes(v.axis))error(path,'section axis required');
   const normal=unitVector(v.normal,`${path}.normal`),axis=['X','Y','Z'].indexOf(v.axis);
   if(normal.some((n,index)=>Math.abs(n-(index===axis?normal[axis]:0))>1e-6)||Math.abs(Math.abs(normal[axis])-1)>1e-6)error(path,'normal must match axis');
   return {kind:'plane',axis:v.axis,position:vector(v.position,`${path}.position`),normal,flipped:bool(v.flipped,`${path}.flipped`),helpersVisible:bool(v.helpersVisible,`${path}.helpersVisible`)};
  }
  if(v.kind==='box'){
   shape(v,['kind','bounds','helpersVisible'],[],path);shape(v.bounds,['min','max'],[],`${path}.bounds`);planes+=6;
   if(planes>VIEWPOINT_LIMITS.planes)error('sections','at most 24 clipping planes');
   const min=vector(v.bounds.min,`${path}.bounds.min`),max=vector(v.bounds.max,`${path}.bounds.max`);
   if(min.some((n,index)=>n>=max[index]))error(path,'positive box extents required');
   return {kind:'box',bounds:{min,max},helpersVisible:bool(v.helpersVisible,`${path}.helpersVisible`)};
  }
  if(v.kind==='line'){
   shape(v,['kind','start','end','normal','flipped','helpersVisible'],[],path);planes++;
   const start=vector(v.start,`${path}.start`),end=vector(v.end,`${path}.end`),normal=unitVector(v.normal,`${path}.normal`),direction=end.map((n,index)=>n-start[index]),length=Math.hypot(...direction);
   const dot=direction.reduce((sum,n,index)=>sum+n*normal[index],0);
   if(!Number.isFinite(length)||!Number.isFinite(dot)||length<=1e-12||Math.abs(dot)/length>1e-6)error(path,'nondegenerate line perpendicular to normal required');
   return {kind:'line',start,end,normal,flipped:bool(v.flipped,`${path}.flipped`),helpersVisible:bool(v.helpersVisible,`${path}.helpersVisible`)};
  }
  error(path,'unsupported section kind');
 }).map(v=>{if(planes>VIEWPOINT_LIMITS.planes)error('sections','at most 24 clipping planes');return v;});
}
export const validateViewpointSections=value=>freeze(sections(value));
function visibility(value,binding){
 shape(value,['models','manualHidden','tools'],[],'visibility');const known=new Set(binding.sources.map(sourceKey));let count=0;
 const refs=(values,path)=>sortedUnique(list(values,path,VIEWPOINT_LIMITS.componentReferences).map((v,i)=>{
  if(++count>VIEWPOINT_LIMITS.componentReferences)error('visibility','component-reference budget exceeded');
  const p=`${path}[${i}]`;shape(v,['modelId','revisionId','sourceStableId'],[],p);
  const result={modelId:identifier(v.modelId,`${p}.modelId`),revisionId:identifier(v.revisionId,`${p}.revisionId`),sourceStableId:identifier(v.sourceStableId,`${p}.sourceStableId`)};
  if(!known.has(sourceKey(result)))error(p,'reference is outside the fixed source set');return result;
 }),refKey,path);
 const models=sortedUnique(list(value.models,'visibility.models',VIEWPOINT_LIMITS.sources).map((v,i)=>{
  const p=`visibility.models[${i}]`;shape(v,['modelId','revisionId','visible'],[],p);
  const result={modelId:identifier(v.modelId,`${p}.modelId`),revisionId:identifier(v.revisionId,`${p}.revisionId`),visible:bool(v.visible,`${p}.visible`)};
  if(!known.has(sourceKey(result)))error(p,'source outside binding');return result;
 }),sourceKey,'visibility.models');
 if(models.length!==known.size)error('visibility.models','every fixed source must have visibility');
 const tools=list(value.tools,'visibility.tools',VIEWPOINT_LIMITS.tools).map((v,i)=>{
  const p=`visibility.tools[${i}]`;shape(v,['kind','scope','targets'],[],p);
  if(!['hide','isolate'].includes(v.kind)||!['component','similar'].includes(v.scope))error(p,'supported independent tool required');
  const targets=refs(v.targets,`${p}.targets`);if(!targets.length||v.kind==='isolate'&&v.scope==='component'&&targets.length!==1)error(p,'tool requires its exact semantic target');
  return {kind:v.kind,scope:v.scope,targets};
 });
 for(const kind of ['isolate'])if(tools.filter(v=>v.kind===kind).length>1)error('visibility.tools',`only one ${kind} owner allowed`);
 return {models,manualHidden:refs(value.manualHidden,'visibility.manualHidden'),tools};
}
export function validateViewpointSnapshot(value){
 shape(value,['schemaVersion','binding','camera','appearance','visibility','floor','sections'],[],'viewpoint');
 if(value.schemaVersion!==VIEWPOINT_SCHEMA_VERSION)error('schemaVersion','unsupported viewpoint format');
 const binding=validateViewpointBinding(value.binding),savedFloor=floor(value.floor),known=new Set(binding.sources.map(sourceKey));
 if(savedFloor.kind==='storey'&&savedFloor.sources.some(v=>!known.has(sourceKey(v))))error('floor','storey outside fixed source set');
 const result={schemaVersion:VIEWPOINT_SCHEMA_VERSION,binding,camera:camera(value.camera),appearance:appearance(value.appearance),visibility:visibility(value.visibility,binding),floor:savedFloor,sections:sections(value.sections)};
 if(new TextEncoder().encode(JSON.stringify(result)).byteLength>VIEWPOINT_LIMITS.jsonBytes)error('viewpoint','snapshot byte budget exceeded');
 return freeze(result);
}
export const createViewpointSnapshot=validateViewpointSnapshot;
export function assertViewpointBinding(snapshot,currentBinding){
 const expected=validateViewpointBinding(snapshot?.binding),actual=validateViewpointBinding(currentBinding);
 if(JSON.stringify(expected)!==JSON.stringify(actual))error('binding','project, revision, geometry or placement changed','VIEWPOINT_BINDING_MISMATCH');
 return true;
}

function optionFloorBinding(option,resolveModelBinding){
 if(typeof resolveModelBinding!=='function')error('floor','source binding resolver required','VIEWPOINT_FLOOR_UNAVAILABLE');
 const members=Array.isArray(option.sourceFloors)?option.sourceFloors:[{spatialIdentity:option.spatialIdentity}];
 if(!members.length)error('floor','floor has no source identities','VIEWPOINT_FLOOR_UNAVAILABLE');
 const sources=members.map(member=>{
  const spatial=member?.spatialIdentity,model=resolveModelBinding(member?.modelKey);
  if(!model||spatial?.source!=='IFC_RELATIONS'||!spatial.buildingGuid||!spatial.storeyGuid)error('floor','source building/storey GUID is missing','VIEWPOINT_FLOOR_UNAVAILABLE');
  return {modelId:model.modelId,revisionId:model.revisionId,buildingGuid:spatial.buildingGuid,storeyGuid:spatial.storeyGuid};
 });
 return floor({kind:'storey',sources});
}
export function captureFloorBinding(floorId,data,resolveModelBinding){
 if(floorId==='')return freeze({kind:'all'});
 if(floorId==='unassigned')return freeze({kind:'unassigned'});
 if(typeof floorId!=='string'||!floorId)error('floor','explicit floor identity required','VIEWPOINT_FLOOR_UNAVAILABLE');
 const options=Array.isArray(data?.floorOptions)?data.floorOptions.filter(option=>option.id===floorId):[];
 if(options.length!==1)error('floor','selected floor is missing or ambiguous','VIEWPOINT_FLOOR_UNAVAILABLE');
 return freeze(optionFloorBinding(options[0],resolveModelBinding));
}
export function resolveFloorId(savedBinding,data,resolveModelBinding){
 const saved=floor(savedBinding);
 if(saved.kind==='all')return '';
 if(saved.kind==='unassigned')return 'unassigned';
 const expected=JSON.stringify(saved),matches=[];
 for(const option of data?.floorOptions??[]){
  let candidate;
  try{candidate=optionFloorBinding(option,resolveModelBinding);}catch(error){if(error instanceof TypeError)continue;throw error;}
  if(JSON.stringify(candidate)===expected)matches.push(option.id);
 }
 if(matches.length!==1)error('floor',matches.length?'stable floor is ambiguous':'stable floor is unavailable',matches.length?'VIEWPOINT_FLOOR_AMBIGUOUS':'VIEWPOINT_FLOOR_UNAVAILABLE');
 return matches[0];
}
