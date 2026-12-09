export function captureCameraPose(camera,target){
 return {position:camera.position.toArray(),target:target.toArray(),up:camera.up.toArray(),
  quaternion:camera.quaternion.toArray(),projection:[...camera.projectionMatrix.elements]};
}
/** Ignore subpixel numerical acknowledgements, including q and -q rotations. */
export function hasCameraPoseChanged(previous,next){
 if(!previous)return true;
 const distance=Math.hypot(...next.position.map((n,i)=>n-next.target[i]));
 const moved=(a,b,tolerance)=>a.some((n,i)=>Math.abs(n-b[i])>Math.max(tolerance,Number.EPSILON*64*Math.max(1,Math.abs(n),Math.abs(b[i]))));
 if(moved(previous.position,next.position,Math.max(1,distance)*1e-9)||moved(previous.target,next.target,Math.max(1,distance)*1e-9)
  ||moved(previous.up,next.up,1e-10)||moved(previous.projection,next.projection,1e-12))return true;
 const dot=previous.quaternion.reduce((sum,n,i)=>sum+n*next.quaternion[i],0);
 return 1-Math.min(1,Math.abs(dot))>1e-12;
}
