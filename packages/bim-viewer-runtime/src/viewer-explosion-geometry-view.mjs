import {Box3,Matrix3,Matrix4,Raycaster,Vector2,Vector3} from 'three';

const fail=(code,message=code)=>Object.assign(new Error(message),{code,contourReason:code});
const cancelled=()=>new DOMException('Expanded geometry view changed','AbortError');
const finiteBox=box=>box?.isBox3&&!box.isEmpty()&&[...box.min.toArray(),...box.max.toArray()].every(Number.isFinite);
const finiteMatrix=matrix=>matrix?.isMatrix4&&matrix.elements.every(Number.isFinite)&&matrix.determinant()!==0;

/** A read-only display geometry view. Source buffers and SDK transforms stay
 * immutable; only queries are translated by the same world offsets as the GPU.
 * Material/visibility/identity APIs still belong to the original model.
 */
export async function createExplosionGeometryView({model,worldOffsets,getProgress,signal,
 maxGeometryIds=500000,maxRayCandidates=512,maxRayVertices=2000000,maxRayTriangles=500000,maxSectionGroups=256,maxSectionVertices=300000,
 batchSize=32,maxCacheVertices=2000000}={}){
 if(!model?.object?.isObject3D||!(worldOffsets instanceof Map)||typeof getProgress!=='function')throw new TypeError('Expanded geometry requires a model, world offsets and progress');
 for(const [value,limit] of [[maxGeometryIds,500000],[maxRayCandidates,16384],[maxRayVertices,8000000],[maxRayTriangles,2000000],[maxSectionGroups,512],[maxSectionVertices,300000],[batchSize,128],[maxCacheVertices,8000000]])if(!Number.isSafeInteger(value)||value<1||value>limit)throw new RangeError('Invalid expanded geometry budget');
 let disposed=false,epoch=0,cacheVertices=0;const boxes=new Map(),offsets=new Map(),owners=new Map(),cache=new Map(),bound=new Map();
 const live=()=>{if(disposed||signal?.aborted)throw cancelled();};
 const progress=()=>{live();const value=getProgress();if(!Number.isFinite(value)||value<0||value>1)throw new RangeError('Expanded geometry progress must be 0..1');return value;};
 const placement=()=>{model.object.updateWorldMatrix(true,false);const matrix=model.object.matrixWorld;if(!finiteMatrix(matrix))throw fail('EXPLOSION_PLACEMENT_INVALID');return matrix;};
 live();const ids=await model.getItemsIdsWithGeometry();live();
 if(!Array.isArray(ids)||!ids.length||ids.length>maxGeometryIds||new Set(ids).size!==ids.length||ids.some(id=>!Number.isSafeInteger(id)||id<=0)||worldOffsets.size!==ids.length)throw fail('EXPLOSION_GEOMETRY_IDENTITY_INVALID');
 for(const id of ids){
  const offset=worldOffsets.get(id),values=Array.isArray(offset)?offset:offset?.toArray?.();
  if(!values||values.length!==3||!values.every(Number.isFinite))throw fail('EXPLOSION_OFFSET_INVALID');
  offsets.set(id,new Vector3(...values));if(typeof model.resolveId==='function')owners.set(id,model.resolveId(id).modelKey);
 }
 const originalPlacement=placement().clone();
 for(let start=0;start<ids.length;start+=2048){
  const batch=ids.slice(start,start+2048),result=await model.getBoxes(batch);live();if(!originalPlacement.equals(placement()))throw cancelled();
  if(!Array.isArray(result)||result.length!==batch.length||result.some(box=>!finiteBox(box)))throw fail('EXPLOSION_BOX_COVERAGE_INVALID');
  batch.forEach((id,index)=>boxes.set(id,result[index].clone()));
 }
 const checkedIds=requested=>{const result=requested===undefined?ids:[...requested];if(result.length>maxGeometryIds||new Set(result).size!==result.length||result.some(id=>!boxes.has(id)))throw fail('EXPLOSION_FOREIGN_GEOMETRY');return result;};
 const context=()=>({progress:progress(),epoch,matrix:placement().clone()});
 const check=context=>{live();if(context.epoch!==epoch||context.progress!==progress()||!context.matrix.equals(placement()))throw cancelled();};
 const displacement=(id,p)=>offsets.get(id).clone().multiplyScalar(p);
 const movedBox=(id,p)=>boxes.get(id).clone().translate(displacement(id,p));
 const localDelta=(id,p,matrix)=>displacement(id,p).applyMatrix3(new Matrix3().setFromMatrix4(matrix).invert());
 const remember=(id,parts)=>{
  if(!Array.isArray(parts))throw fail('EXPLOSION_MESH_COVERAGE_INVALID');let vertices=0;
  for(const part of parts){
   if(part.localId!==id||!finiteMatrix(part.transform)||!part.positions||part.positions.length%3||!part.indices||part.indices.length%3)throw fail('EXPLOSION_MESH_IDENTITY_INVALID');
   vertices+=part.positions.length/3;
  }
  const row={parts,vertices};if(vertices>maxCacheVertices)return row;
  while(cache.size&&cacheVertices+vertices>maxCacheVertices){const first=cache.keys().next().value;cacheVertices-=cache.get(first).vertices;cache.delete(first);}
  if(cache.has(id)){cacheVertices-=cache.get(id).vertices;cache.delete(id);}
  cache.set(id,row);cacheVertices+=vertices;return row;
 };
 const meshes=async(values,captured)=>{
  const result=new Map(),missing=[];
  for(const id of values){const row=cache.get(id);if(row){cache.delete(id);cache.set(id,row);result.set(id,row);}else missing.push(id);}
  if(missing.length){const rows=await model.getItemsGeometry(missing,0);check(captured);if(!Array.isArray(rows)||rows.length!==missing.length)throw fail('EXPLOSION_MESH_COVERAGE_INVALID');missing.forEach((id,index)=>result.set(id,remember(id,rows[index])));}
  return result;
 };
 const overrides={
  get box(){const p=progress(),result=new Box3(),members=typeof model.getMembers==='function'?new Map(model.getMembers().map(member=>[member.key,member.visible!==false])):null;for(const id of ids)if(!members||members.get(owners.get(id))!==false)result.union(movedBox(id,p));return result;},
  async getBoxes(requested){const p=progress();return checkedIds(requested).map(id=>movedBox(id,p));},
  async getMergedBox(requested){const captured=context(),values=await overrides.getBoxes(requested);check(captured);const result=new Box3();for(const box of values)result.union(box);return result;},
  async getItemsGeometry(requested,lod){
   const values=checkedIds(requested),captured=context(),result=await model.getItemsGeometry(values,lod);check(captured);
   if(!Array.isArray(result)||result.length!==values.length)throw fail('EXPLOSION_MESH_COVERAGE_INVALID');
   if(captured.progress===0)return result;
   return result.map((parts,index)=>{
    if(!Array.isArray(parts))throw fail('EXPLOSION_MESH_COVERAGE_INVALID');
    const translation=new Matrix4().makeTranslation(...localDelta(values[index],captured.progress,captured.matrix).toArray());
    return parts.map(part=>{if(part.localId!==values[index]||!finiteMatrix(part.transform))throw fail('EXPLOSION_MESH_IDENTITY_INVALID');return {...part,transform:new Matrix4().multiplyMatrices(translation,part.transform)};});
   });
  },
  async raycast(config){
   const captured=context();if(captured.progress===0){const result=await model.raycast(config);check(captured);return result;}
   const rect=config?.dom?.getBoundingClientRect?.(),camera=config?.camera,mouse=config?.mouse;
   if(!camera?.isCamera||!rect||!Number.isFinite(rect.width)||rect.width<=0||!Number.isFinite(rect.height)||rect.height<=0||![mouse?.x,mouse?.y].every(Number.isFinite))throw fail('EXPLOSION_RAY_INVALID');
   const ndc=new Vector2((mouse.x-rect.left)/rect.width*2-1,1-(mouse.y-rect.top)/rect.height*2);if(Math.abs(ndc.x)>1||Math.abs(ndc.y)>1)return null;
   camera.updateMatrixWorld(true);const caster=new Raycaster();caster.setFromCamera(ndc,camera);const ray=caster.ray,candidates=[],boxPoint=new Vector3();
   for(const id of ids){const box=movedBox(id,captured.progress);if(!ray.intersectBox(box,boxPoint))continue;candidates.push({id,lower:box.containsPoint(ray.origin)?0:boxPoint.distanceTo(ray.origin)});}
   candidates.sort((a,b)=>a.lower-b.lower);
   const planes=model.getClippingPlanesEvent?.()??[];
   if(!Array.isArray(planes)||planes.some(plane=>!plane?.isPlane||![...plane.normal.toArray(),plane.constant].every(Number.isFinite)))throw fail('EXPLOSION_CLIPPING_INVALID');
   let nearest=null,examined=0,vertices=0,triangles=0;const a=new Vector3(),b=new Vector3(),c=new Vector3(),hit=new Vector3(),screen=new Vector3();
   search:for(let start=0;start<candidates.length;start+=batchSize){
    check(captured);if(nearest&&candidates[start].lower>nearest.distance+1e-9)break;
    const batch=candidates.slice(start,start+batchSize).filter(row=>!nearest||row.lower<=nearest.distance+1e-9),values=batch.map(row=>row.id),visible=await model.getVisible(values);check(captured);
    if(!Array.isArray(visible)||visible.length!==values.length)throw fail('EXPLOSION_VISIBILITY_INVALID');
    const active=batch.filter((_row,index)=>visible[index]===true),selected=active.slice(0,Math.max(0,maxRayCandidates-examined));
    // Charge only exact work. A near triangle can prove that farther boxes in
    // this same batch cannot win; their total broadphase count is not a budget.
    const rows=await meshes(selected.map(row=>row.id),captured);check(captured);
    for(const candidate of selected){
     if(nearest&&candidate.lower>nearest.distance+1e-9)break search;
     const id=candidate.id;examined++;
     const row=rows.get(id);vertices+=row.vertices;if(vertices>maxRayVertices)throw fail('EXPLOSION_RAY_VERTEX_BUDGET_EXCEEDED');
     const delta=displacement(id,captured.progress);
     for(const part of row.parts){
      const matrix=new Matrix4().multiplyMatrices(captured.matrix,part.transform),positions=part.positions,indices=part.indices;
      triangles+=indices.length/3;if(triangles>maxRayTriangles)throw fail('EXPLOSION_RAY_TRIANGLE_BUDGET_EXCEEDED');
      for(let index=0;index<indices.length;index+=3){
       const ia=indices[index],ib=indices[index+1],ic=indices[index+2],count=positions.length/3;
       if(![ia,ib,ic].every(value=>Number.isSafeInteger(value)&&value>=0&&value<count))throw fail('EXPLOSION_MESH_INDEX_INVALID');
       a.fromArray(positions,ia*3).applyMatrix4(matrix).add(delta);b.fromArray(positions,ib*3).applyMatrix4(matrix).add(delta);c.fromArray(positions,ic*3).applyMatrix4(matrix).add(delta);
       if(![a.x,a.y,a.z,b.x,b.y,b.z,c.x,c.y,c.z].every(Number.isFinite))throw fail('EXPLOSION_MESH_POSITION_INVALID');
       if(!ray.intersectTriangle(a,b,c,false,hit)||planes.some(plane=>plane.distanceToPoint(hit)<-1e-9))continue;
       screen.copy(hit).project(camera);if(screen.z < -1-1e-9||screen.z>1+1e-9)continue;
       const distance=hit.distanceTo(ray.origin);if(nearest&&distance>=nearest.distance)continue;
       const normal=new Vector3().subVectors(b,a).cross(new Vector3().subVectors(c,a)).normalize(),identity=typeof model.resolveId==='function'?model.resolveId(id):null;
       nearest={localId:id,point:hit.clone(),normal,distance,object:model.object,fragments:proxy,ray:ray.clone(),
        ...(identity?{sourceModelKey:identity.modelKey,sourceLocalId:identity.sourceLocalId}:{})};
      }
     }
    }
    if(active.length>selected.length){
     if(nearest&&active[selected.length].lower>nearest.distance+1e-9)break;
     throw fail('EXPLOSION_RAY_CANDIDATE_BUDGET_EXCEEDED');
    }
   }
   check(captured);return nearest;
  },
  async getSection(plane,requested){
   const captured=context(),values=checkedIds(requested);if(captured.progress===0){const result=await model.getSection(plane,values);check(captured);return result;}
   if(!plane?.isPlane||![...plane.normal.toArray(),plane.constant].every(Number.isFinite)||plane.normal.lengthSq()===0)throw fail('EXPLOSION_SECTION_PLANE_INVALID');
   const worldPlane=plane.clone().applyMatrix4(captured.matrix),candidates=values.filter(id=>movedBox(id,captured.progress).intersectsPlane(worldPlane));
   const visible=await model.getVisible(candidates);check(captured);if(!Array.isArray(visible)||visible.length!==candidates.length)throw fail('EXPLOSION_VISIBILITY_INVALID');
   const groups=new Map();candidates.forEach((id,index)=>{if(visible[index]!==true)return;const delta=localDelta(id,captured.progress,captured.matrix),key=JSON.stringify(delta.toArray());if(!groups.has(key))groups.set(key,{delta,ids:[]});groups.get(key).ids.push(id);});
   if(groups.size>maxSectionGroups)throw fail('EXPLOSION_SECTION_GROUP_BUDGET_EXCEEDED');
   const chunks=[],fillsIndices=[];let count=0;
   for(const group of groups.values()){
    check(captured);const sourcePlane=plane.clone();sourcePlane.constant+=sourcePlane.normal.dot(group.delta);
    const result=await model.getSection(sourcePlane,group.ids);check(captured);
    const used=result?.index,buffer=result?.buffer;
    if(!(buffer instanceof Float32Array)||!Number.isSafeInteger(used)||used<0||used%2||used*3>=buffer.length)throw fail('EXPLOSION_SECTION_RESULT_INVALID');
    if(count+used>maxSectionVertices)throw fail('EXPLOSION_SECTION_VERTEX_BUDGET_EXCEEDED');
    const points=buffer.slice(0,used*3);for(let index=0;index<points.length;index+=3){points[index]+=group.delta.x;points[index+1]+=group.delta.y;points[index+2]+=group.delta.z;}
    if(!points.every(Number.isFinite))throw fail('EXPLOSION_SECTION_RESULT_INVALID');
    for(const index of result.fillsIndices??[]){if(!Number.isSafeInteger(index)||index<0||index>=used)throw fail('EXPLOSION_SECTION_RESULT_INVALID');fillsIndices.push(index+count);}
    chunks.push(points);count+=used;
   }
   const buffer=new Float32Array(count*3+6);let start=0;for(const chunk of chunks){buffer.set(chunk,start);start+=chunk.length;}
   return{buffer,index:count,fillsIndices};
  },
  invalidate(){epoch++;},
  dispose(){if(disposed)return;disposed=true;epoch++;cache.clear();boxes.clear();offsets.clear();owners.clear();cacheVertices=0;signal?.removeEventListener('abort',onAbort);},
 };
 const onAbort=()=>overrides.dispose();signal?.addEventListener('abort',onAbort,{once:true});
 let proxy;
 proxy=new Proxy(model,{get(target,key){if(Object.hasOwn(overrides,key))return Reflect.get(overrides,key,overrides);const value=Reflect.get(target,key,target);if(typeof value!=='function')return value;if(!bound.has(key)||bound.get(key).original!==value)bound.set(key,{original:value,fn:value.bind(target)});return bound.get(key).fn;},set(target,key,value){return Reflect.set(target,key,value,target);}});
 return proxy;
}
