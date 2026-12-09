import {Vector2,Vector3} from 'three';
import {createViewerHitFaceWitness,readViewerActualSurfaceWitness} from './viewer-surface-witness.mjs';

/** Public model rays only; finite geometry witnesses keep centers, helpers and bounds out. */
export async function pickViewerSurface({model,camera,canvas,clientX,clientY,hiddenIds=new Set(),planes=[],isCurrent=()=>true,snapPixels=14}={}){
 if(!model?.raycast||!camera?.isCamera||!canvas?.getBoundingClientRect||![clientX,clientY].every(Number.isFinite))throw new TypeError('Real model surface picking requires camera and canvas');
 const box=canvas.getBoundingClientRect();if(box.width<=0||box.height<=0||clientX<box.left||clientX>box.left+box.width||clientY<box.top||clientY>box.top+box.height)return null;
 const valid=hit=>Number.isSafeInteger(hit?.localId)&&!hiddenIds.has(hit.localId)&&hit.point?.isVector3&&hit.point.toArray().every(Number.isFinite)&&planes.every(plane=>plane.distanceToPoint(hit.point)>=-1e-7);
 const config={camera,mouse:new Vector2(clientX,clientY),dom:canvas};let hit=await model.raycast(config);if(!isCurrent()||!valid(hit))return null;
 // SDK 3.4.7 exposes ObjectClass.LINE (0) for native circle extrusions as well
 // as wires. Only actual LOD0 triangles may prove a real surface in that case.
 let actual=null;
 if(hit.representationClass===0){
  try{actual=await readViewerActualSurfaceWitness({model,localId:hit.localId,camera,canvas,clientX,clientY,planes,isCurrent});}catch{return null;}
  if(!actual||!isCurrent())return null;hit={...hit,point:new Vector3().fromArray(actual.point)};
 }else if(![1,2].includes(hit.representationClass))return null;
 const tolerance=Math.max(1e-6,hit.point.distanceTo(camera.position)*1e-7);
 const face=actual??createViewerHitFaceWitness(hit,{toleranceWorld:tolerance});
 let selected=hit,snap='FACE';
 if(face&&typeof model.raycastWithSnapping==='function'){
  const candidates=await model.raycastWithSnapping({...config,snappingClasses:[0,1]});if(!isCurrent())return null;
  const project=point=>{const p=point.clone().project(camera);if(p.z< -1||p.z>1)return null;return new Vector2(box.left+(p.x+1)*box.width/2,box.top+(1-p.y)*box.height/2);};
  const screen=project(hit.point),pointer=new Vector2(clientX,clientY);
  const nearest=(Array.isArray(candidates)?candidates:[]).filter(candidate=>valid(candidate)&&candidate.localId===hit.localId&&[0,1].includes(candidate.snappingClass)&&face.contains(candidate.point))
   .map(candidate=>{const p=project(candidate.point);return {candidate,p,pixel:p?p.distanceTo(pointer):Infinity,offset:p&&screen?p.distanceTo(screen):Infinity};})
   .filter(value=>value.pixel<=snapPixels&&value.offset<=snapPixels).sort((a,b)=>a.candidate.snappingClass-b.candidate.snappingClass||a.pixel-b.pixel).slice(0,4);
  for(const entry of nearest){
   const candidate=entry.candidate,raw=await model.raycast({...config,mouse:entry.p});if(!isCurrent())return null;
   let proven=valid(raw)&&raw.localId===candidate.localId&&raw.point.distanceTo(candidate.point)<=tolerance;
   if(proven&&actual){const witness=actual.raycast(entry.p.x,entry.p.y);proven=!!witness&&new Vector3().fromArray(witness).distanceTo(candidate.point)<=tolerance;}
   // Only a true boundary miss permits an inward check on this same finite
   // shell face. Any returned occluder, including a circle or wire, blocks it.
   if(!proven&&raw==null&&!actual){
    const probe=candidate.point.clone().lerp(hit.point,.25),pixel=project(probe);
    if(pixel&&face.contains(probe)){
     const inward=await model.raycast({...config,mouse:pixel});if(!isCurrent())return null;
     proven=valid(inward)&&inward.localId===candidate.localId&&inward.point.distanceTo(probe)<=tolerance;
    }
   }
   if(proven){selected=candidate;snap=candidate.snappingClass===0?'POINT':'LINE';break;}
  }
 }
 if(!isCurrent())return null;
 return Object.freeze({localId:selected.localId,point:Object.freeze(selected.point.toArray()),snap});
}
