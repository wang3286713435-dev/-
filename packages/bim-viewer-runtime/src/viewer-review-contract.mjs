import {validateViewpointBinding,validateViewpointSnapshot,assertViewpointBinding,VIEWPOINT_LIMITS} from './viewer-viewpoint-state.mjs';

export const ANNOTATION_SCHEMA_VERSION='bim-viewer-annotation/1';
export const REVIEW_LIMITS=Object.freeze({marks:500,pointsPerMark:2000,totalPoints:10000,description:8192,markText:2048,jsonBytes:VIEWPOINT_LIMITS.jsonBytes});
export const NO_REVIEW_CAPABILITIES=Object.freeze({read:false,create:false,edit:false,delete:false,restore:false,attachImage:false});
const invalid=(path,message,code='VIEWER_REVIEW_INVALID')=>{const error=new TypeError(`${path}: ${message}`);error.code=code;throw error;};
const shape=(value,required,optional=[],path='review')=>{
 if(value===null||typeof value!=='object'||Array.isArray(value)||![Object.prototype,null].includes(Object.getPrototypeOf(value)))invalid(path,'plain object required');
 const keys=new Set([...required,...optional]);
 for(const key of Reflect.ownKeys(value))if(typeof key!=='string'||!keys.has(key)||!('value' in Object.getOwnPropertyDescriptor(value,key)))invalid(path,'unknown or accessor field');
 for(const key of required)if(!Object.hasOwn(value,key))invalid(path,`missing ${key}`);
 return value;
};
const freeze=value=>{if(value&&typeof value==='object'&&!Object.isFrozen(value)){for(const child of Object.values(value))freeze(child);Object.freeze(value);}return value;};
const text=(value,path,max,{empty=false,multiline=false}={})=>{
 if(typeof value!=='string'||value.length>max||!empty&&!value.trim()||(multiline?/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/:/[\u0000-\u001f\u007f]/).test(value))invalid(path,'bounded text required');
 return value;
};
const identifier=(value,path,max=512)=>{const result=text(value,path,max);if(result!==result.trim()||/\s|:\/\/|[?#]/.test(result))invalid(path,'opaque identifier required');return result;};
const number=(value,path,min,max)=>{if(typeof value!=='number'||!Number.isFinite(value)||value<min||value>max)invalid(path,'finite number outside accepted bounds');return Object.is(value,-0)?0:value;};
const list=(value,path,max)=>{
 if(!Array.isArray(value)||value.length>max||Reflect.ownKeys(value).length!==value.length+1)invalid(path,'bounded dense array required');
 for(let i=0;i<value.length;i++)if(!Object.hasOwn(value,i)||!('value' in Object.getOwnPropertyDescriptor(value,String(i))))invalid(path,'dense value array required');
 return value;
};
const point=(value,path)=>{list(value,path,2);if(value.length!==2)invalid(path,'two normalized coordinates required');return Array.from(value,(v,i)=>number(v,`${path}[${i}]`,0,1));};
const equal=(a,b)=>JSON.stringify(a)===JSON.stringify(b);
const byteBudget=(value,path)=>{if(new TextEncoder().encode(JSON.stringify(value)).byteLength>REVIEW_LIMITS.jsonBytes)invalid(path,'JSON byte budget exceeded');return value;};
function marks(value){
 let totalPoints=0;const ids=new Set();
 return list(value,'annotation.marks',REVIEW_LIMITS.marks).map((mark,i)=>{
  const path=`annotation.marks[${i}]`;
  shape(mark,['id','type','color'],['strokeWidth','center','radius','points','start','end','position','text','fontSize'],path);
  const type=mark.type;if(typeof type!=='string'||!['circle','freehand','arrow','text'].includes(type))invalid(path,'supported mark type required');
  const fields={circle:['strokeWidth','center','radius'],freehand:['strokeWidth','points'],arrow:['strokeWidth','start','end'],text:['position','text','fontSize']}[type];
  if(!fields)invalid(path,'supported mark type required');shape(mark,['id','type','color',...fields],[],path);
  const id=identifier(mark.id,`${path}.id`,128);if(ids.has(id))invalid(path,'duplicate mark id');ids.add(id);
  if(typeof mark.color!=='string'||!/^#[a-f0-9]{6}$/i.test(mark.color))invalid(path,'six-digit color required');
  const result={id,type,color:mark.color.toUpperCase()};
  if(type!=='text')result.strokeWidth=number(mark.strokeWidth,`${path}.strokeWidth`,Number.MIN_VALUE,.05);
  if(type==='freehand'){
   const points=list(mark.points,`${path}.points`,REVIEW_LIMITS.pointsPerMark);if(points.length<2)invalid(path,'freehand requires at least two points');
   totalPoints+=points.length;if(totalPoints>REVIEW_LIMITS.totalPoints)invalid(path,'point budget exceeded');
   result.points=points.map((p,index)=>point(p,`${path}.points[${index}]`));
  }else if(type==='circle'){
   const center=point(mark.center,`${path}.center`),radius=point(mark.radius,`${path}.radius`);
   if(radius.some((r,index)=>r<=0||center[index]-r<0||center[index]+r>1))invalid(path,'circle must remain inside normalized image');
   result.center=center;result.radius=radius;
  }else if(type==='arrow'){
   result.start=point(mark.start,`${path}.start`);result.end=point(mark.end,`${path}.end`);
   if(equal(result.start,result.end))invalid(path,'distinct arrow endpoints required');
  }else{
   result.position=point(mark.position,`${path}.position`);result.text=text(mark.text,`${path}.text`,REVIEW_LIMITS.markText,{multiline:true});
   result.fontSize=number(mark.fontSize,`${path}.fontSize`,Number.MIN_VALUE,.2);
  }
  return result;
 });
}
/** Validate only editable vector data, without copying a potentially large fixed viewpoint. */
export const validateAnnotationMarks=value=>freeze(marks(value));
export function validateAnnotationPayload(value,{binding}={}){
 shape(value,['schemaVersion','viewpoint','description','marks'],['viewpointId'],'annotation');
 if(value.schemaVersion!==ANNOTATION_SCHEMA_VERSION)invalid('annotation.schemaVersion','unsupported annotation format');
 const viewpoint=validateViewpointSnapshot(value.viewpoint);if(binding!==undefined)assertViewpointBinding(viewpoint,binding);
 const result={schemaVersion:ANNOTATION_SCHEMA_VERSION,viewpoint};
 if(Object.hasOwn(value,'viewpointId'))result.viewpointId=identifier(value.viewpointId,'annotation.viewpointId');
 result.description=text(value.description,'annotation.description',REVIEW_LIMITS.description,{empty:true,multiline:true});result.marks=marks(value.marks);
 return freeze(byteBudget(result,'annotation'));
}
function payload(kind,value,binding){
 if(kind==='annotation')return validateAnnotationPayload(value,{binding});
 if(kind!=='viewpoint')invalid('review.kind','viewpoint or annotation required');
 const result=validateViewpointSnapshot(value);assertViewpointBinding(result,binding);return result;
}
export function validateReviewCreateInput(value){
 shape(value,['kind','name','binding','payload']);
 const binding=validateViewpointBinding(value.binding);
 return freeze(byteBudget({kind:value.kind,name:text(value.name,'review.name',256).trim(),binding,payload:payload(value.kind,value.payload,binding)},'review'));
}
function timestamp(value,path){
 if(typeof value!=='string'||!/^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z$/.test(value))invalid(path,'UTC ISO8601 timestamp required');
 const parsed=new Date(value);
 if(!Number.isFinite(parsed.getTime())||parsed.toISOString().slice(0,19)!==value.slice(0,19))invalid(path,'valid calendar timestamp required');
 return value;
}
const timestampKey=value=>`${value.slice(0,19)}.${(value.slice(19,-1).replace(/^\./,'')).padEnd(9,'0')}`;
function digest(value,path){if(typeof value!=='string'||! /^[a-f0-9]{64}$/.test(value))invalid(path,'opaque lowercase SHA256 digest required');return value;}
/** This validates a host/server response; it never grants authority to a self-reported principal. */
export function validateReviewAuthorization(value,{expectedProjectId}={}){
 shape(value,['projectId','userId','memberId','principalKind','authVersion','expiresAt','bindingDigest','capabilities'],[],'authorization');
 const projectId=identifier(value.projectId,'authorization.projectId');
 if(expectedProjectId!==undefined&&projectId!==identifier(expectedProjectId,'expectedProjectId'))invalid('authorization.projectId','project binding mismatch');
 if(!['INTERNAL','EXTERNAL'].includes(value.principalKind)||!Number.isSafeInteger(value.authVersion)||value.authVersion<0)invalid('authorization','valid authority version and principal kind required');
 shape(value.capabilities,Object.keys(NO_REVIEW_CAPABILITIES),[],'authorization.capabilities');
 const capabilities=Object.fromEntries(Object.keys(NO_REVIEW_CAPABILITIES).map(key=>{
  if(typeof value.capabilities[key]!=='boolean')invalid(`authorization.capabilities.${key}`,'boolean required');return [key,value.capabilities[key]];
 }));
 return freeze({projectId,userId:identifier(value.userId,'authorization.userId'),memberId:identifier(value.memberId,'authorization.memberId'),principalKind:value.principalKind,authVersion:value.authVersion,
  expiresAt:timestamp(value.expiresAt,'authorization.expiresAt'),bindingDigest:digest(value.bindingDigest,'authorization.bindingDigest'),capabilities});
}
/** Paged list data deliberately cannot carry model-sized bindings or snapshot payloads. */
export function validateReviewSummary(value,{expectedProjectId,expectedBindingDigest}={}){
 shape(value,['id','kind','name','version','createdBy','updatedBy','createdAt','updatedAt','deletedAt','imageAvailable','projectId','bindingDigest'],[],'summary');
 if(!['viewpoint','annotation'].includes(value.kind))invalid('summary.kind','viewpoint or annotation required');
 if(!Number.isSafeInteger(value.version)||value.version<1)invalid('summary.version','positive safe integer required');
 if(typeof value.imageAvailable!=='boolean')invalid('summary.imageAvailable','boolean required');
 const projectId=identifier(value.projectId,'summary.projectId'),bindingDigest=digest(value.bindingDigest,'summary.bindingDigest');
 if(expectedProjectId!==undefined&&projectId!==identifier(expectedProjectId,'expectedProjectId'))invalid('summary.projectId','project binding mismatch');
 if(expectedBindingDigest!==undefined&&bindingDigest!==digest(expectedBindingDigest,'expectedBindingDigest'))invalid('summary.bindingDigest','bindingDigest mismatch');
 const createdAt=timestamp(value.createdAt,'summary.createdAt'),updatedAt=timestamp(value.updatedAt,'summary.updatedAt'),deletedAt=value.deletedAt===null?null:timestamp(value.deletedAt,'summary.deletedAt');
 if(timestampKey(updatedAt)<timestampKey(createdAt)||deletedAt!==null&&timestampKey(deletedAt)<timestampKey(createdAt))invalid('summary','response times are inconsistent');
 return freeze({id:identifier(value.id,'summary.id'),kind:value.kind,name:text(value.name,'summary.name',256).trim(),version:value.version,
  createdBy:identifier(value.createdBy,'summary.createdBy'),updatedBy:identifier(value.updatedBy,'summary.updatedBy'),createdAt,updatedAt,deletedAt,imageAvailable:value.imageAvailable,projectId,bindingDigest});
}
export function validateReviewRecord(value,{expectedBinding}={}){
 shape(value,['id','kind','name','binding','payload','version','createdBy','updatedBy','createdAt','updatedAt','deletedAt','imageAvailable'],['bindingDigest','projectId']);
 const binding=validateViewpointBinding(value.binding);if(expectedBinding!==undefined)assertViewpointBinding({binding},expectedBinding);
 if(!Number.isSafeInteger(value.version)||value.version<1)invalid('review.version','positive safe integer required');
 if(typeof value.imageAvailable!=='boolean')invalid('review.imageAvailable','boolean required');
 const createdAt=timestamp(value.createdAt,'review.createdAt'),updatedAt=timestamp(value.updatedAt,'review.updatedAt'),deletedAt=value.deletedAt===null?null:timestamp(value.deletedAt,'review.deletedAt');
 if(timestampKey(updatedAt)<timestampKey(createdAt)||deletedAt!==null&&timestampKey(deletedAt)<timestampKey(createdAt))invalid('review','response times are inconsistent');
 const result={id:identifier(value.id,'review.id'),kind:value.kind,name:text(value.name,'review.name',256).trim(),binding,
  payload:payload(value.kind,value.payload,binding),version:value.version,createdBy:identifier(value.createdBy,'review.createdBy'),updatedBy:identifier(value.updatedBy,'review.updatedBy'),
  createdAt,updatedAt,deletedAt,imageAvailable:value.imageAvailable};
 if(Object.hasOwn(value,'bindingDigest'))result.bindingDigest=digest(value.bindingDigest,'review.bindingDigest');
 if(Object.hasOwn(value,'projectId')){
  result.projectId=identifier(value.projectId,'review.projectId');
  if(result.projectId!==binding.projectId)invalid('review.projectId','project binding mismatch');
 }
 return freeze(byteBudget(result,'review'));
}
export function validateReviewUpdateInput(value,currentRecord){
 shape(value,[],['name','payload']);if(!Object.keys(value).length)invalid('review','at least one editable field required');
 const current=validateReviewRecord(currentRecord),result={};
 if(Object.hasOwn(value,'name'))result.name=text(value.name,'review.name',256).trim();
 if(Object.hasOwn(value,'payload')){
  result.payload=payload(current.kind,value.payload,current.binding);
  if(current.kind==='annotation'&&(!equal(result.payload.viewpoint,current.payload.viewpoint)||result.payload.viewpointId!==current.payload.viewpointId))invalid('annotation.viewpoint','original annotation viewpoint and lineage are immutable','VIEWER_REVIEW_IMMUTABLE_VIEWPOINT');
 }
 return freeze(byteBudget(result,'review'));
}
