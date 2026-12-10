const vector=value=>{
  if(!Array.isArray(value)||value.length!==3)throw new TypeError('A finite world point is required');
  const result=Array.from(value);if(result.some(x=>!Number.isFinite(x)))throw new TypeError('A finite world point is required');return Object.freeze(result);
};

/** Surface validation and model permissions stay with the host; accepted picks commit atomically. */
export function createViewerPointMeasurement({getUnit=()=>null,onChange=()=>{}}={}){
  let points=[],candidate=null,disposed=false;
  const result=()=>{
    if(points.length!==2)return null;
    const unit=getUnit(),scale=unit?.status==='BOUND'?unit.unit?.metersPerUnit:null;
    if(!Number.isFinite(scale)||scale<=0)return Object.freeze({status:'UNIT_UNAVAILABLE',meters:null,componentsMeters:null});
    const components=points[1].point.map((value,i)=>(value-points[0].point[i])*scale),distance=Math.hypot(...components);
    if(!components.every(Number.isFinite)||!Number.isFinite(distance))return Object.freeze({status:'NUMERIC_UNAVAILABLE',meters:null,componentsMeters:null});
    return Object.freeze({status:'READY',meters:distance,componentsMeters:Object.freeze(components),points:Object.freeze(points.map(x=>x.point))});
  };
  const state=()=>Object.freeze({points:Object.freeze([...points]),candidate,result:result(),disposed});
  const notify=()=>onChange(state());
  const live=()=>{if(disposed)throw new Error('Point measurement disposed');};
  const capture=value=>{
    if(!['POINT','LINE','FACE'].includes(value?.snap))throw new TypeError('A real surface snap is required');
    return Object.freeze({point:vector(value.point),snap:value.snap,...(value.source?{source:Object.freeze({...value.source})}:{})});
  };
  return Object.freeze({
    accept(value){live();if(points.length===2)throw new Error('Undo or clear before picking another point');
      const accepted=capture(value);points=[...points,accepted];candidate=null;notify();return accepted;},
    propose(value){live();if(points.length===2)throw new Error('Undo or clear before picking another point');
      candidate=capture(value);notify();return candidate;},
    confirm(){live();if(!candidate)return false;points=[...points,candidate];candidate=null;notify();return true;},
    reselect(){live();if(candidate)candidate=null;else if(points.length)points=points.slice(0,-1);notify();},
    undo(){live();if(candidate)candidate=null;else if(points.length)points=points.slice(0,-1);notify();},
    clear(){if(disposed)return;points=[];candidate=null;notify();},
    getState:state,
    dispose(){if(disposed)return;points=[];candidate=null;disposed=true;},
  });
}

export function formatViewerDistance(meters){
  if(!Number.isFinite(meters)||meters<0)return '距离不可用';
  return meters>0&&meters<.001?'＜0.001 m':`${meters.toFixed(3)} m`;
}
