import {Box3,Group,Matrix4,Vector3} from 'three';
import {takeLoadedFederationGeometryIds} from './viewer-federation-loading.mjs';

const validKey=value=>typeof value==='string'&&value.length>0&&value.length<=512&&!/[\u0000-\u001f\u007f]/.test(value);
const validId=value=>Number.isSafeInteger(value)&&value>0;
const event=()=>{const listeners=new Set();return {add(fn){listeners.add(fn);},remove(fn){listeners.delete(fn);},trigger(value){for(const fn of listeners)fn(value);},clear(){listeners.clear();}};};
const tileKey=(key,id)=>JSON.stringify([key,id]);

/** Internal model adapter. Runtime IDs are never source IDs or source GUIDs.
 * The caller supplies already-coordinated raw models; this layer never centers them.
 * SDK model ownership remains with the shared manager; dispose only detaches this view.
 */
export async function createFederatedModel({members,modelId='viewer-federation',maxMembers=32,maxGeometryIds=500000}={}){
 if(!Number.isSafeInteger(maxMembers)||maxMembers<1||maxMembers>32||!Number.isSafeInteger(maxGeometryIds)||maxGeometryIds<1||maxGeometryIds>500000||!Array.isArray(members)||!members.length||members.length>maxMembers||!validKey(modelId))throw new TypeError('Invalid federation members');
 const object=new Group();object.name=modelId;
 const entries=new Map(),byRuntime=new Map();let nextId=1,disposed=false,epoch=0;
 const prepare=async input=>{
  if(!validKey(input?.key)||entries.has(input.key)||!input.model?.object?.isObject3D)throw new TypeError('Invalid or duplicate federation member');
  const ids=takeLoadedFederationGeometryIds(input)??await input.model.getItemsIdsWithGeometry();
  if(!Array.isArray(ids)||!ids.length||new Set(ids).size!==ids.length||ids.some(id=>!validId(id)))throw new RangeError('Invalid federation geometry coverage');
  input.model.object.updateWorldMatrix(true,false);const bounds=input.model.box;
  if(!bounds?.isBox3||bounds.isEmpty()||![...bounds.min.toArray(),...bounds.max.toArray()].every(Number.isFinite)||!input.model.object.matrixWorld.elements.every(Number.isFinite)||input.model.object.matrixWorld.determinant()===0)throw new Error('Invalid federation member placement');
  return {...input,baseModel:input.model,renderModel:input.model,enabled:input.visible!==false,ids:Object.freeze([...ids]),runtime:new Map(),cleanups:[]};
 };
 const register=entry=>{
  entries.set(entry.key,entry);
  for(const sourceLocalId of entry.ids){const runtimeId=nextId++;entry.runtime.set(sourceLocalId,runtimeId);byRuntime.set(runtimeId,Object.freeze({runtimeId,modelKey:entry.key,sourceLocalId}));}
  object.add(entry.baseModel.object);entry.baseModel.object.visible=entry.enabled;
 };
 const prepared=[],keys=new Set();let total=0;
 for(const input of members){if(keys.has(input?.key))throw new TypeError('Duplicate federation member');keys.add(input?.key);const entry=await prepare(input);total+=entry.ids.length;if(total>maxGeometryIds)throw new RangeError('Federation geometry budget exceeded');prepared.push(entry);}
 for(const entry of prepared)register(entry);
 object.updateWorldMatrix(true,true);
 const originalBounds=new Box3();for(const entry of entries.values())originalBounds.union(entry.baseModel.box);
 const assertLive=()=>{if(disposed)throw new Error('Federated model is disposed');};
 const resolveId=id=>{const value=byRuntime.get(id);if(!value)throw new RangeError('Unknown federation runtime ID');return value;};
 const groups=(ids)=>{
  assertLive();const values=ids===undefined?[...byRuntime.keys()]:[...ids],result=new Map();
  for(const id of values){const identity=resolveId(id);if(!result.has(identity.modelKey))result.set(identity.modelKey,[]);result.get(identity.modelKey).push(identity.sourceLocalId);}
  return result;
 };
 const metadataKinds=['samples','materials','transforms','representations','localTransforms'];
 const metadata=new Map(metadataKinds.map(kind=>[kind,{next:1,reverse:new Map(),forward:new Map()}]));
 const metadataId=(kind,key,id)=>{
  if(!Number.isSafeInteger(id)||id<0)throw new Error('Invalid source metadata identity');
  const store=metadata.get(kind),composite=tileKey(key,id);
  if(!store.forward.has(composite)){
   if(store.next>2000000)throw new RangeError('Federation metadata budget exceeded');
   const runtime=store.next++;store.forward.set(composite,runtime);store.reverse.set(runtime,{key,id});
  }return store.forward.get(composite);
 };
 const metadataGroups=(kind,ids)=>{
  assertLive();if(ids===undefined)return new Map([...entries.keys()].map(key=>[key,undefined]));
  const result=new Map();for(const runtime of ids){const row=metadata.get(kind).reverse.get(runtime);if(!row)throw new RangeError('Unknown federation metadata identity');if(!result.has(row.key))result.set(row.key,[]);result.get(row.key).push(row.id);}return result;
 };
 const viewUpdated=event();
 let clipping=()=>[],memberQueue=Promise.resolve();
 const bounds=(base=false,visibleOnly=true)=>{object.updateWorldMatrix(true,true);const box=new Box3();for(const entry of entries.values())if(!visibleOnly||entry.enabled)box.union((base?entry.baseModel:entry.renderModel).box);return box;};
 const tileEvents={onItemSet:event(),onItemUpdated:event(),onItemDeleted:event()};
 const tilesFor=(base)=>{
  const rows=function*(){for(const entry of entries.values())if(entry.enabled)for(const [id,mesh]of (base?entry.baseModel:entry.renderModel).tiles??[])yield [tileKey(entry.key,id),mesh];};
  return {...tileEvents,
   get size(){return [...rows()].length;},get(key){try{const [owner,id]=JSON.parse(key),entry=entries.get(owner);return entry?.enabled?(base?entry.baseModel:entry.renderModel).tiles.get(id):undefined;}catch{return undefined;}},
   has(key){return this.get(key)!==undefined;},entries:rows,keys:function*(){for(const [key]of rows())yield key;},values:function*(){for(const [,mesh]of rows())yield mesh;},[Symbol.iterator]:rows,
   forEach(fn,thisArg){for(const [key,value]of rows())fn.call(thisArg,value,key,this);},
  };
 };
 const bindEntry=entry=>{
  entry.cleanups.splice(0).forEach(fn=>fn());const source=entry.renderModel;
  const bind=(sourceEvent,target,transform)=>{if(!sourceEvent?.add||!sourceEvent?.remove)return;const forward=value=>{if(!disposed&&entry.renderModel===source)target.trigger(transform?transform(value):value);};sourceEvent.add(forward);entry.cleanups.push(()=>sourceEvent.remove(forward));};
  bind(source.onViewUpdated,viewUpdated,value=>({modelId,modelKey:entry.key,sourceEvent:value}));
  for(const name of Object.keys(tileEvents))bind(source.tiles?.[name],tileEvents[name],value=>value&&typeof value==='object'?{...value,key:tileKey(entry.key,value.key),modelKey:entry.key}:{key:tileKey(entry.key,value),modelKey:entry.key});
 };
 const makeView=(base=false)=>({
  object,modelId,parentModelId:null,onViewUpdated:viewUpdated,tiles:tilesFor(base),
  get box(){return bounds(base);},get allBounds(){return originalBounds.clone();},
  get getClippingPlanesEvent(){return clipping;},set getClippingPlanesEvent(fn){if(typeof fn!=='function')throw new TypeError('Clipping callback required');clipping=fn;for(const entry of entries.values()){entry.baseModel.getClippingPlanesEvent=fn;entry.renderModel.getClippingPlanesEvent=fn;}},
  async getItemsIdsWithGeometry(){assertLive();return [...byRuntime.keys()];},
  async raycast(config){
   assertLive();const stamp=epoch,candidates=[...entries.values()].filter(entry=>entry.enabled);
   const results=await Promise.all(candidates.map(async entry=>{
    const source=base?entry.baseModel:entry.renderModel,hit=await source.raycast(config);
    if(!hit||!entry.runtime.has(hit.localId))return null;
    const point=hit.point,worldDistance=point&&[point.x,point.y,point.z].every(Number.isFinite)&&config.camera?.getWorldPosition
      ?new Vector3(point.x,point.y,point.z).distanceTo(config.camera.getWorldPosition(new Vector3())):NaN;
    // The SDK's local-distance * maxScale approximation misorders differently
    // scaled models. Its actual world hit is the shared comparison frame.
    const distance=Number.isFinite(worldDistance)?worldDistance:Number.isFinite(hit.distance)&&hit.distance>=0?hit.distance:NaN;
    if(!Number.isFinite(distance))return null;
    return {...hit,fragments:this,localId:entry.runtime.get(hit.localId),sourceModelKey:entry.key,sourceLocalId:hit.localId,distance};
   }));
   if(disposed||stamp!==epoch)return null;return results.filter(Boolean).sort((a,b)=>a.distance-b.distance)[0]??null;
  },
  async raycastWithSnapping(config){
   assertLive();const stamp=epoch,candidates=[...entries.values()].filter(entry=>entry.enabled);
   const cameraPoint=config?.camera?.getWorldPosition?.(new Vector3());
   if(!cameraPoint||!cameraPoint.toArray().every(Number.isFinite))return null;
   const results=await Promise.all(candidates.map(async entry=>{
    const source=base?entry.baseModel:entry.renderModel;
    if(typeof source.raycastWithSnapping!=='function')return [];
    const hits=await source.raycastWithSnapping(config);if(!Array.isArray(hits))return [];
    return hits.flatMap(hit=>{
     if(!hit||!entry.runtime.has(hit.localId)||![hit.point?.x,hit.point?.y,hit.point?.z].every(Number.isFinite))return [];
     // Public SDK hit points and snapped edges are already in world space.
     // Preserve other public fields as supplied, including facePoints' SDK frame.
     // Source scale-based distance approximations cannot order members.
     const distance=new Vector3(hit.point.x,hit.point.y,hit.point.z).distanceTo(cameraPoint);if(!Number.isFinite(distance))return [];
     return [{...hit,fragments:this,localId:entry.runtime.get(hit.localId),sourceModelKey:entry.key,sourceLocalId:hit.localId,distance}];
    });
   }));
   if(disposed||stamp!==epoch)return null;const hits=results.flat().sort((a,b)=>a.distance-b.distance);return hits.length?hits:null;
  },
  async getCategories(){assertLive();const names=new Set();for(const entry of entries.values())for(const category of await (base?entry.baseModel:entry.renderModel).getCategories())names.add(category);return [...names].sort();},
  async getItemsOfCategories(patterns){assertLive();const result=Object.create(null);for(const entry of entries.values()){
   const rows=await (base?entry.baseModel:entry.renderModel).getItemsOfCategories(patterns);for(const [name,ids]of rows instanceof Map?rows:Object.entries(rows)){result[name]??=[];for(const id of ids){const mapped=entry.runtime.get(id);if(mapped)result[name].push(mapped);}}
  }return result;},
  async getSection(plane,ids=[...byRuntime.keys()]){
   if(!plane?.isPlane||![...plane.normal.toArray(),plane.constant].every(Number.isFinite)||plane.normal.lengthSq()===0)throw new TypeError('Finite federation clipping plane required');
   object.updateWorldMatrix(true,true);const worldPlane=plane.clone().applyMatrix4(object.matrixWorld),inverse=object.matrixWorld.clone().invert(),chunks=[],fillsIndices=[];let count=0;
   for(const [key,sourceIds]of groups(ids)){
    const entry=entries.get(key);if(!entry.enabled)continue;const source=base?entry.baseModel:entry.renderModel;
    const world=source.object.matrixWorld;if(!world.elements.every(Number.isFinite)||world.determinant()===0)throw new Error('Invalid federation source placement');
    const localPlane=worldPlane.clone().applyMatrix4(world.clone().invert()),result=await source.getSection(localPlane,sourceIds);
    const used=result?.index,buffer=result?.buffer;
    if(!(buffer instanceof Float32Array)||!Number.isSafeInteger(used)||used<0||used%2||used*3>=buffer.length)throw new Error('Invalid or capacity-limited source section');
    if(count+used>300000)throw new RangeError('Federation section segment budget exceeded');
    const relative=new Matrix4().multiplyMatrices(inverse,world),points=buffer.slice(0,used*3),point=new Vector3();
    for(let offset=0;offset<points.length;offset+=3){point.fromArray(points,offset).applyMatrix4(relative);if(!point.toArray().every(Number.isFinite))throw new Error('Invalid section coordinates');point.toArray(points,offset);}
    for(const index of result.fillsIndices??[]){if(!Number.isSafeInteger(index)||index<0||index>=used)throw new Error('Invalid section fill index');fillsIndices.push(index+count);}
    chunks.push(points);count+=used;
   }
   const buffer=new Float32Array(count*3+6);let offset=0;for(const chunk of chunks){buffer.set(chunk,offset);offset+=chunk.length;}
   return {buffer,index:count,fillsIndices};
  },
  async getItemDrawChunks(ids){const result=[];for(const [key,localIds]of groups(ids)){const entry=entries.get(key);if(!entry.enabled)continue;for(const chunk of await (base?entry.baseModel:entry.renderModel).getItemDrawChunks(localIds))result.push({...chunk,tileId:tileKey(key,chunk.tileId)});}return result;},
  async useCamera(camera){assertLive();for(const entry of entries.values())await (base?entry.baseModel:entry.renderModel).useCamera(camera);},
  async setLodMode(mode){assertLive();for(const entry of entries.values())await (base?entry.baseModel:entry.renderModel).setLodMode(mode);},
  async getHighlight(ids=[...byRuntime.keys()]){const values=[...ids],result=new Map();for(const [key,sourceIds]of groups(values)){const entry=entries.get(key),rows=await (base?entry.baseModel:entry.renderModel).getHighlight(sourceIds);if(rows.length!==sourceIds.length)throw new Error('Highlight identity coverage mismatch');sourceIds.forEach((id,i)=>result.set(entry.runtime.get(id),rows[i]));}return values.map(id=>result.get(id));},
  async getSamples(ids){const result=new Map();for(const [key,sourceIds]of metadataGroups('samples',ids)){
   const entry=entries.get(key),records=await (base?entry.baseModel:entry.renderModel).getSamples(sourceIds);
   if(!(records instanceof Map))throw new Error('Invalid source samples');for(const [id,row]of records)result.set(metadataId('samples',key,id),{...row,
    item:metadataId('transforms',key,row.item),material:metadataId('materials',key,row.material),representation:metadataId('representations',key,row.representation),localTransform:metadataId('localTransforms',key,row.localTransform)});
  }return result;},
  async getGlobalTransforms(ids){const result=new Map();for(const [key,sourceIds]of metadataGroups('transforms',ids)){
   const entry=entries.get(key),records=await (base?entry.baseModel:entry.renderModel).getGlobalTransforms(sourceIds);
   if(!(records instanceof Map))throw new Error('Invalid source transforms');for(const [id,row]of records){const runtime=entry.runtime.get(row.itemId);if(!runtime)throw new Error('Source transform has no federated geometry owner');result.set(metadataId('transforms',key,id),{...row,itemId:runtime});}
  }return result;},
  async getGlobalTransformsIds(){return [...(await this.getGlobalTransforms()).keys()];},
  async getMaterials(ids){const result=new Map();for(const [key,sourceIds]of metadataGroups('materials',ids)){
   const entry=entries.get(key),records=await (base?entry.baseModel:entry.renderModel).getMaterials(sourceIds);
   if(!(records instanceof Map))throw new Error('Invalid source materials');for(const [id,row]of records)result.set(metadataId('materials',key,id),{...row});
  }return result;},
  async getBoxes(ids=[...byRuntime.keys()]){
   const values=[...ids],byId=new Map();object.updateWorldMatrix(true,true);
   for(const [key,localIds]of groups(values)){const entry=entries.get(key),source=base?entry.baseModel:entry.renderModel,boxes=await source.getBoxes(localIds);
    if(!Array.isArray(boxes)||boxes.length!==localIds.length)throw new Error('Federation box coverage mismatch');
    localIds.forEach((id,index)=>byId.set(entry.runtime.get(id),boxes[index].clone()));
   }return values.map(id=>byId.get(id));
  },
  async getMergedBox(ids){const box=new Box3();for(const value of await this.getBoxes(ids))box.union(value);return box;},
  async getItemsGeometry(ids,lod){
   const values=[...ids],byId=new Map();object.updateWorldMatrix(true,true);const inverse=object.matrixWorld.clone().invert();
   for(const [key,localIds]of groups(values)){const entry=entries.get(key),source=base?entry.baseModel:entry.renderModel,rows=await source.getItemsGeometry(localIds,lod);
    if(!Array.isArray(rows)||rows.length!==localIds.length)throw new Error('Federation geometry coverage mismatch');
    const relative=new Matrix4().multiplyMatrices(inverse,source.object.matrixWorld);
    localIds.forEach((id,index)=>byId.set(entry.runtime.get(id),rows[index].map(part=>{
     if(part.localId!==id||!part.transform?.elements)throw new Error('Federation geometry source mismatch');
     return {...part,localId:entry.runtime.get(id),...(Number.isSafeInteger(part.sampleId)?{sampleId:metadataId('samples',key,part.sampleId)}:{}),...(Number.isSafeInteger(part.representationId)?{representationId:metadataId('representations',key,part.representationId)}:{}),transform:new Matrix4().multiplyMatrices(relative,new Matrix4().fromArray(part.transform.elements))};
    })));
   }return values.map(id=>byId.get(id));
  },
  async setVisible(ids,value){for(const [key,localIds]of groups(ids))await (base?entries.get(key).baseModel:entries.get(key).renderModel).setVisible(localIds,value);},
  async resetVisible(){assertLive();for(const entry of entries.values())await (base?entry.baseModel:entry.renderModel).resetVisible();},
  async getVisible(ids){const values=[...ids],result=new Map();for(const [key,localIds]of groups(values)){const entry=entries.get(key),visible=await (base?entry.baseModel:entry.renderModel).getVisible(localIds);localIds.forEach((id,i)=>result.set(entry.runtime.get(id),entry.enabled&&visible[i]===true));}return values.map(id=>result.get(id));},
 });
 const facade=makeView(),baseView=makeView(true);
 for(const [view,base]of [[facade,false],[baseView,true]])for(const method of ['setColor','resetColor','setOpacity','resetOpacity','highlight','resetHighlight'])view[method]=async(ids,...args)=>{
  const batch=groups(ids);for(const [key,sourceIds]of batch){assertLive();await (base?entries.get(key).baseModel:entries.get(key).renderModel)[method](sourceIds,...args);}
 };
 for(const entry of entries.values())bindEntry(entry);
 Object.assign(facade,{
  toRuntimeId(key,id){assertLive();const result=entries.get(key)?.runtime.get(id);if(!result)throw new RangeError('Unknown federation source ID');return result;},
  resolveId,memberForId:id=>{const key=resolveId(id).modelKey;return facade.getMembers().find(member=>member.key===key);},
  getMembers(){return Object.freeze([...entries.values()].map(entry=>Object.freeze({key:entry.key,name:String(entry.name??entry.key),visible:entry.enabled,modelId:entry.baseModel.modelId,geometryCount:entry.ids.length})));},
  getMemberModel(key,{base=false}={}){assertLive();const entry=entries.get(key);if(!entry)throw new RangeError('Unknown federation member');return base?entry.baseModel:entry.renderModel;},
  getMemberSource(key){assertLive();const entry=entries.get(key);if(!entry)throw new RangeError('Unknown federation member');return Object.freeze({key:entry.key,name:entry.name,sourceBytes:entry.sourceBytes,geometryUnit:entry.geometryUnit,model:entry.baseModel});},
  getBaseView:()=>baseView,
  addMember(input){
   const operation=memberQueue.catch(()=>{}).then(async()=>{
    assertLive();if(entries.size>=maxMembers)throw new RangeError('Federation member budget exceeded');const entry=await prepare(input);assertLive();
    if(byRuntime.size+entry.ids.length>maxGeometryIds)throw new RangeError('Federation geometry budget exceeded');register(entry);object.updateWorldMatrix(true,true);originalBounds.union(entry.baseModel.box);
    entry.baseModel.getClippingPlanesEvent=clipping;bindEntry(entry);epoch++;viewUpdated.trigger({modelId,modelKey:entry.key,added:true});return facade.getMembers().find(member=>member.key===entry.key);
   });memberQueue=operation;return operation;
  },
  async replaceRenderModel(key,next,baseModel=entries.get(key)?.baseModel){
   assertLive();const entry=entries.get(key);if(!entry||!next?.object?.isObject3D||!baseModel?.object?.isObject3D)throw new TypeError('Known member and source models required');
   if(baseModel.modelId!==entry.baseModel.modelId||baseModel.parentModelId||(next!==baseModel&&next.parentModelId!==baseModel.modelId))throw new Error('Foreign render model does not belong to this source owner');
   const ids=await next.getItemsIdsWithGeometry(),baseIds=baseModel===entry.baseModel?entry.ids:await baseModel.getItemsIdsWithGeometry();assertLive();
   for(const values of [ids,baseIds])if(values.length!==entry.ids.length||new Set(values).size!==values.length||values.some(id=>!entry.runtime.has(id)))throw new Error('Render model geometry coverage changed');
   if(baseModel!==entry.baseModel&&entry.baseModel.object.parent===object)object.remove(entry.baseModel.object);
   if(baseModel!==entry.baseModel)entry.source={...entry.source,model:baseModel};
   entry.baseModel=baseModel;entry.renderModel=next;
   if(baseModel.object.parent!==object)object.add(baseModel.object);
   if(next!==baseModel&&!next.object.parent)baseModel.object.add(next.object);
   entry.baseModel.getClippingPlanesEvent=clipping;entry.renderModel.getClippingPlanesEvent=clipping;
   baseModel.object.visible=entry.enabled;next.object.visible=entry.enabled;epoch++;bindEntry(entry);viewUpdated.trigger({modelId,modelKey:key,rebound:true});
  },
  setMemberVisible(key,value){assertLive();const entry=entries.get(key);if(!entry||typeof value!=='boolean')throw new TypeError('Known member and boolean visibility required');entry.enabled=value;epoch++;entry.baseModel.object.visible=value;entry.renderModel.object.visible=value;viewUpdated.trigger({modelId,modelKey:key});},
  refreshBounds(){assertLive();object.updateWorldMatrix(true,true);originalBounds.makeEmpty();for(const entry of entries.values())originalBounds.union(entry.baseModel.box);epoch++;viewUpdated.trigger({modelId,aligned:true});return originalBounds.clone();},
  dispose(){if(disposed)return;disposed=true;epoch++;for(const entry of entries.values())entry.cleanups.splice(0).forEach(fn=>fn());viewUpdated.clear();Object.values(tileEvents).forEach(value=>value.clear());object.removeFromParent();},
 });
 return facade;
}
