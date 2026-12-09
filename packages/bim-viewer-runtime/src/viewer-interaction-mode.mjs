const MODES=new Set(['browse','point-measure','clearance-measure','angle-measure','area-measure','annotate-image','roam','section-line']);

/** Input ownership only; completed measurements and display tools have separate owners. */
export function createViewerInteractionMode({revisionKey=null,onChange=()=>{},onError=()=>{}}={}){
  let mode='browse',generation=0,disposed=false,revision=revisionKey;
  const pending=new Set();
  const ticket=()=>Object.freeze({mode,generation,revisionKey:revision});
  const state=()=>Object.freeze({...ticket(),disposed});
  const notify=()=>{try{onChange(state());}catch(error){onError(error);}};
  const cancel=reason=>{const callbacks=[...pending];pending.clear();for(const callback of callbacks){try{callback(reason);}catch(error){onError(error);}}};
  const live=()=>{if(disposed)throw new Error('Interaction mode disposed');};
  return Object.freeze({
    enter(next){live();if(!MODES.has(next))throw new TypeError('Unknown Viewer input mode');
      if(mode!==next){cancel('MODE_CHANGED');mode=next;generation++;notify();}return ticket();},
    invalidate(reason='INPUT_CANCELLED'){if(disposed)return;cancel(reason);generation++;notify();},
    bindRevision(next){live();if(typeof next!=='string'||!next.trim()||next.length>2048)throw new TypeError('Fixed revision key required');
      if(revision!==next){cancel('REVISION_CHANGED');revision=next;mode='browse';generation++;notify();}return ticket();},
    onCancel(callback){live();if(typeof callback!=='function')throw new TypeError('Cancellation callback required');pending.add(callback);return()=>pending.delete(callback);},
    ticket,getState:state,
    isCurrent(value){return !disposed&&value?.generation===generation&&value.mode===mode&&value.revisionKey===revision;},
    dispose(){if(disposed)return;cancel('DISPOSED');disposed=true;mode='browse';generation++;notify();},
  });
}
