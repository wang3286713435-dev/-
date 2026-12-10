const differs=(a,b)=>JSON.stringify(a)!==JSON.stringify(b);

/** Inputs are already validated, fixed-binding snapshots. This grants no access. */
export function planViewerViewpointDelta(previous,next,{force=false,forceFloor=false}={}){
 const tools=force||differs(previous.visibility.manualHidden,next.visibility.manualHidden)||differs(previous.visibility.tools,next.visibility.tools);
 const models=force||differs(previous.visibility.models,next.visibility.models);
 const floor=force||forceFloor||differs(previous.floor,next.floor),sections=force||differs(previous.sections,next.sections);
 const palette=force||differs(previous.appearance.palette,next.appearance.palette);
 const covering=force||previous.appearance.palette.COVERING!==next.appearance.palette.COVERING;
 const materials=force||tools||palette||previous.appearance.opacity!==next.appearance.opacity
  ||differs(previous.appearance.categoryOpacity,next.appearance.categoryOpacity);
 const visibility=force||tools||models||floor;
 return Object.freeze({tools,models,floor,sections,palette,covering,materials,visibility,
  cameraOnly:![tools,models,floor,sections,palette,materials].some(Boolean)});
}

/** Camera feedback starts before necessary display work; rollback uses force=true. */
export async function applyViewerViewpointDelta(previous,next,operations,{force=false,forceFloor=false,signal}={}){
 const delta=planViewerViewpointDelta(previous,next,{force,forceFloor});
 const run=async key=>{signal?.throwIfAborted();await operations[key]();signal?.throwIfAborted();};
 await run('camera');await run('selection');
 for(const key of ['tools','models','floor','sections','palette','covering','materials','visibility'])if(delta[key])await run(key);
 await run('display');return delta;
}
