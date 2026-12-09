import {Matrix4,Triangle,Vector2,Vector3,Raycaster} from 'three';
import {readViewerSurfaceGeometry} from './viewer-surface-geometry.mjs';

const now=()=>globalThis.performance?.now?.()??Date.now();
const pointArray=value=>value?.isVector3?value.toArray():Array.isArray(value)?value:null;
const finitePoint=value=>{const point=pointArray(value);return point?.length===3&&Array.from(point).every(Number.isFinite)?point:null;};
const validLimit=(value,maximum)=>Number.isSafeInteger(value)&&value>0&&value<=maximum;
function affine(value){
  const elements=value?.elements;
  if(!elements||elements.length!==16||!Array.from(elements).every(Number.isFinite)||Math.max(Math.abs(elements[3]),Math.abs(elements[7]),Math.abs(elements[11]),Math.abs(elements[15]-1))>1e-12)return null;
  const matrix=new Matrix4().fromArray(elements),det=matrix.determinant();return Number.isFinite(det)&&det!==0?matrix:null;
}
function triangleAt(positions,index,triangle){
  triangle.a.fromArray(positions,index);triangle.b.fromArray(positions,index+3);triangle.c.fromArray(positions,index+6);return triangle;
}
function validateTriangles(positions,tolerance,planar=false){
  const triangle=new Triangle(),edge=new Vector3(),cross=new Vector3(),normal=new Vector3(),point=new Vector3();let planePoint=null,planeNormal=null;
  for(let index=0;index<positions.length;index+=9){
    triangleAt(positions,index,triangle);edge.subVectors(triangle.b,triangle.a);cross.subVectors(triangle.c,triangle.a);
    const scale=Math.max(edge.length(),cross.length()),area=edge.cross(cross).length();
    if(!Number.isFinite(area)||area<=tolerance*scale)return null;
    triangle.getNormal(normal);
    if(!planePoint){planePoint=triangle.a.toArray();planeNormal=normal.toArray();}
    if(planar)for(const vertex of [triangle.a,triangle.b,triangle.c])if(Math.abs(point.subVectors(vertex,new Vector3().fromArray(planePoint)).dot(new Vector3().fromArray(planeNormal)))>tolerance)return null;
  }
  return {planePoint,normal:planeNormal};
}
function containsTriangles(positions,point,tolerance,current=()=>true){
  const values=finitePoint(point);if(!values||!current())return false;
  const target=new Vector3().fromArray(values),triangle=new Triangle(),closest=new Vector3(),started=now();
  for(let index=0;index<positions.length;index+=9){
    if((index/9)%128===0&&(!current()||now()-started>50))return false;
    triangleAt(positions,index,triangle).closestPointToPoint(target,closest);
    if(closest.distanceToSquared(target)<=tolerance*tolerance)return current();
  }
  return false;
}

/** A finite public SDK hit face, including holes. facePoints already contain the sample transform. */
export function createViewerHitFaceWitness(hit,{toleranceWorld=1e-6,maxTriangles=4096}={}){
  if(!Number.isFinite(toleranceWorld)||toleranceWorld<=0||!validLimit(maxTriangles,20_000))return null;
  const points=hit?.facePoints,indices=hit?.faceIndices;
  if(!points?.length||points.length%3||!indices?.length||indices.length%3||indices.length/3>maxTriangles||points.length>maxTriangles*9)return null;
  if(!Array.from(points).every(Number.isFinite))return null;
  hit.object?.updateWorldMatrix?.(true,false);const matrix=affine(hit.object?.matrixWorld);if(!matrix)return null;
  const positions=new Float64Array(indices.length*3),point=new Vector3();
  for(let i=0;i<indices.length;i++){
    const id=indices[i];if(!Number.isSafeInteger(id)||id<0||id>=points.length/3)return null;
    point.fromArray(points,id*3).applyMatrix4(matrix);if(!point.toArray().every(Number.isFinite))return null;point.toArray(positions,i*3);
  }
  const plane=validateTriangles(positions,toleranceWorld,true);if(!plane)return null;
  return Object.freeze({contains:point=>containsTriangles(positions,point,toleranceWorld),normal:Object.freeze(plane.normal),planePoint:Object.freeze(plane.planePoint),triangleCount:indices.length/3,
    diagnostics:Object.freeze({source:'PUBLIC_HIT_FACE',frame:'WORLD',matrixOrder:'ROOT_ONLY_SAMPLE_ALREADY_BAKED',toleranceWorld})});
}

/** A bounded LOD0 triangle witness for the SDK's ambiguous native circle-extrusion hits. */
export async function readViewerActualSurfaceWitness({model,localId,camera,canvas,clientX,clientY,planes=[],isCurrent=()=>true,signal,
  toleranceWorld=1e-6,maxTriangles=10_000,maxBytes=8*1024*1024,maxReadMilliseconds=1500,yieldControl=()=>new Promise(resolve=>setTimeout(resolve,0))}={}){
  if(!model?.getItemsGeometry||!model.object?.matrixWorld||!Number.isSafeInteger(localId)||localId<=0||!camera?.isCamera||!canvas?.getBoundingClientRect
    ||!validLimit(maxTriangles,20_000)||!validLimit(maxBytes,32*1024*1024)||!Number.isFinite(maxReadMilliseconds)||maxReadMilliseconds<=0||maxReadMilliseconds>5000
    ||!Number.isFinite(toleranceWorld)||toleranceWorld<=0||!Array.isArray(planes)||![clientX,clientY].every(Number.isFinite))return null;
  signal?.throwIfAborted();model.object.updateWorldMatrix?.(true,false);camera.updateWorldMatrix(true,false);camera.updateProjectionMatrix();
  const root=affine(model.object.matrixWorld);if(!root)return null;
  const world=camera.matrixWorld.elements.slice(),projection=camera.projectionMatrix.elements.slice(),rect={...canvas.getBoundingClientRect()};
  // DOMRect's geometry properties need not be enumerable.
  for(const key of ['left','top','width','height'])rect[key]=canvas.getBoundingClientRect()[key];
  if(!['left','top','width','height'].every(key=>Number.isFinite(rect[key]))||rect.width<=0||rect.height<=0)return null;
  if(planes.some(plane=>!plane?.isPlane||![...plane.normal.toArray(),plane.constant].every(Number.isFinite)||plane.normal.lengthSq()===0))return null;
  const clipping=planes.map(plane=>plane.clone()),planeValues=planes.map(plane=>[...plane.normal.toArray(),plane.constant]);
  const current=()=>{
    if(signal?.aborted)return false;
    try{
      if(!isCurrent())return false;
      model.object.updateWorldMatrix?.(true,false);camera.updateWorldMatrix(true,false);camera.updateProjectionMatrix();
      const latest=canvas.getBoundingClientRect();
      return root.elements.every((value,index)=>value===model.object.matrixWorld.elements[index])&&world.every((value,index)=>value===camera.matrixWorld.elements[index])
        &&projection.every((value,index)=>value===camera.projectionMatrix.elements[index])&&['left','top','width','height'].every(key=>latest[key]===rect[key])
        &&planes.every((plane,index)=>[...plane.normal.toArray(),plane.constant].every((value,k)=>value===planeValues[index][k]));
    }catch{return false;}
  };
  if(!current())return null;
  const deadline=new AbortController(),abort=()=>deadline.abort(signal.reason),started=now();let timedOut=false;
  signal?.addEventListener('abort',abort,{once:true});
  const timer=setTimeout(()=>{timedOut=true;deadline.abort(new DOMException('Surface read budget exceeded','AbortError'));},maxReadMilliseconds);
  try{
    const checkedModel={object:model.object,async getItemsGeometry(ids,lod){
      const rows=await model.getItemsGeometry(ids,lod);deadline.signal.throwIfAborted();if(!current())throw new Error('GEOMETRY_CHANGED');
      if(!Array.isArray(rows))throw new Error('INCOMPLETE_GEOMETRY');let values=0,bytes=0;
      for(const parts of rows){
        if(!Array.isArray(parts))throw new Error('INCOMPLETE_GEOMETRY');
        for(const part of parts){
          const positions=part?.positions,indices=part?.indices;
          if(!(Array.isArray(positions)||ArrayBuffer.isView(positions))||!(Array.isArray(indices)||ArrayBuffer.isView(indices))
            ||!validLimit(positions.length,maxTriangles*9)||!validLimit(indices.length,maxTriangles*3))throw new Error('INVALID_TRIANGLE_ARRAY');
          values+=positions.length;bytes+=(positions.byteLength??positions.length*8)+(indices.byteLength??indices.length*8);
          if(values>maxTriangles*9||bytes>maxBytes)throw new Error('GEOMETRY_BUDGET');
        }
      }
      let inspected=0;
      for(const parts of rows)for(const part of parts)for(let index=0;index<part.positions.length;index++){
        if(!Number.isFinite(part.positions[index]))throw new Error('SPARSE_OR_NONFINITE_GEOMETRY');
        if(++inspected%2048===0){deadline.signal.throwIfAborted();if(!current())throw new Error('GEOMETRY_CHANGED');await yieldControl();}
      }
      return rows;
    }};
    const surface=await readViewerSurfaceGeometry({model:checkedModel,localIds:[localId],geometryLocalIds:new Set([localId]),signal:deadline.signal,
      isCurrent:current,maxLocalIds:1,maxParts:1024,maxTriangles,maxBytes,yieldControl});
    const positions=surface.trianglePositions;
    for(let offset=0;offset<positions.length;offset+=512*9){
      deadline.signal.throwIfAborted();if(!current()||now()-started>maxReadMilliseconds)return null;
      if(!validateTriangles(positions.subarray(offset,Math.min(positions.length,offset+512*9)),toleranceWorld))return null;
      if(offset+512*9<positions.length)await yieldControl();
    }
    const inCamera=point=>{
      if(!clipping.every(plane=>plane.distanceToPoint(point)>=-toleranceWorld))return false;
      const projected=point.clone().project(camera);
      return projected.toArray().every(Number.isFinite)&&Math.abs(projected.x)<=1+1e-9&&Math.abs(projected.y)<=1+1e-9&&projected.z>=-1-1e-9&&projected.z<=1+1e-9;
    };
    const contains=point=>{const value=finitePoint(point);return !!value&&clipping.every(plane=>plane.distanceToPoint(new Vector3().fromArray(value))>=-toleranceWorld)&&containsTriangles(positions,value,toleranceWorld,current);};
    const raycast=(x,y)=>{
      if(![x,y].every(Number.isFinite)||!current()||x<rect.left||x>rect.left+rect.width||y<rect.top||y>rect.top+rect.height)return null;
      const caster=new Raycaster();caster.setFromCamera(new Vector2((x-rect.left)/rect.width*2-1,1-(y-rect.top)/rect.height*2),camera);
      const triangle=new Triangle(),point=new Vector3(),queryStarted=now();let best=Infinity,result=null;
      for(let offset=0;offset<positions.length;offset+=9){
        if((offset/9)%128===0&&(!current()||now()-queryStarted>50))return null;
        triangleAt(positions,offset,triangle);const hit=caster.ray.intersectTriangle(triangle.a,triangle.b,triangle.c,false,point);
        if(!hit||!inCamera(hit))continue;const squared=hit.distanceToSquared(caster.ray.origin);
        if(squared<best){best=squared;result=hit.toArray();}
      }
      return current()&&result?Object.freeze(result):null;
    };
    const point=raycast(clientX,clientY);if(!point)return null;
    return Object.freeze({point,contains,raycast,triangleCount:surface.triangleCount,
      diagnostics:Object.freeze({source:'PUBLIC_LOD0_TRIANGLES',frame:'WORLD',matrixOrder:'ROOT_TIMES_PART',parts:surface.partCount,
        toleranceWorld,discreteGeometry:true,analyticCylinder:false,maxTriangles,maxBytes,maxReadMilliseconds,readMilliseconds:now()-started})});
  }catch(error){if(signal?.aborted)signal.throwIfAborted();if(timedOut)return null;return null;}
  finally{clearTimeout(timer);signal?.removeEventListener('abort',abort);}
}
