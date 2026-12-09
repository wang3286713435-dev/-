const validVector=value=>Array.isArray(value)&&value.length===3&&value.every(Number.isFinite);

/** Y remains the fixed orbit axis. A tiny pole offset keeps top/bottom stable
 * under OrbitControls.makeSafe() and gives each pole a deterministic azimuth. */
export function computeViewerOrientationView({position,target,direction}={}){
  if(![position,target,direction].every(validVector))return null;
  const distance=Math.hypot(...position.map((value,i)=>value-target[i]));
  const length=Math.hypot(...direction);
  if(!(distance>0)||!Number.isFinite(distance)||!(length>0)||!Number.isFinite(length))return null;
  const unit=direction.map(value=>value/length);
  if(Math.hypot(unit[0],unit[2])<1e-6){unit[0]=0;unit[2]=1e-6;unit[1]=Math.sign(unit[1])*Math.sqrt(1-1e-12);}
  const next=target.map((value,i)=>value+unit[i]*distance);
  if(!next.every(Number.isFinite))return null;
  return {position:next,target:[...target],direction:unit};
}
