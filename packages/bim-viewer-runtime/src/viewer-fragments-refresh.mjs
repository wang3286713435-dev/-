import {waitForViewerSourcesIdle} from './viewer-first-frame.mjs';

// Public Fragments refresh synchronization; no private SDK state access.
export function createViewerFragmentsRefresh({ fragments }) {
  let tail = Promise.resolve();
  let pendingForces = 0;
  let ordinary = null;
  let disposed = false;
  const lifetime = new AbortController();
  const enqueue = (operation) => {
    const result = tail.then(operation);
    tail = result.catch(() => {});
    return result;
  };
  const enqueueForced = (operation) => {
    pendingForces += 1;
    return enqueue(async () => {
      try { return disposed ? false : await operation(); }
      finally { pendingForces -= 1; }
    });
  };
  async function updateWithoutThrottle(force) {
    const previous = fragments.settings.maxUpdateRate;
    fragments.settings.maxUpdateRate = 0;
    try { await fragments.update(force); }
    finally { fragments.settings.maxUpdateRate = previous; }
  }
  return Object.freeze({
    force() {
      if (disposed) return Promise.resolve(false);
      return enqueueForced(async () => {
        await updateWithoutThrottle(true);
        return true;
      });
    },
    async forceSettled({signal,timeoutMs=10000}={}) {
      if (disposed) return false;
      if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) throw new RangeError('Invalid view settlement timeout');
      signal?.throwIfAborted();
      const deadline = new AbortController();
      const withinDeadline = AbortSignal.any([lifetime.signal,deadline.signal,...(signal?[signal]:[])]);
      const timer = setTimeout(() => deadline.abort(new Error('模型画面仍在更新，请稍后重试')),timeoutMs);
      let onAbort;
      const cancelled = new Promise((_,reject) => {
        onAbort = () => reject(withinDeadline.reason);
        withinDeadline.addEventListener('abort',onAbort,{once:true});
      });
      // A source may still be processing after a different worker advances the
      // manager's force fence. Keep newer requests behind this per-source check.
      const operation = enqueueForced(async () => {
        withinDeadline.throwIfAborted();
        const models = [...fragments.models.list.values()];
        const getModels = () => models;
        await updateWithoutThrottle(false);
        withinDeadline.throwIfAborted();
        if(timeoutMs>=5000){
          try { return await waitForViewerSourcesIdle({getModels,signal:withinDeadline,timeoutMs:2800}); }
          catch(error){
            if(error?.code!=='VIEWER_NATIVE_IDLE_TIMEOUT')throw error;
            withinDeadline.throwIfAborted();
            // A FINISH can be lost across SDK view generations. Resubmit the
            // same ordinary view once under the queue and require real idle.
            await updateWithoutThrottle(false);
          }
        }
        return waitForViewerSourcesIdle({getModels,signal:withinDeadline,timeoutMs});
      });
      try {
        // A caller can leave on timeout without releasing an in-flight SDK
        // submission from the FIFO. It must not overlap a subsequent refresh.
        return await Promise.race([operation,cancelled]);
      } catch(error) {
        if (disposed) return false;
        throw error;
      } finally {
        clearTimeout(timer);
        withinDeadline.removeEventListener('abort',onAbort);
      }
    },
    update() {
      if (disposed || pendingForces > 0) return Promise.resolve(false);
      if(ordinary){ordinary.dirty=true;return ordinary.promise;}
      const ticket={dirty:false,promise:null};ordinary=ticket;
      ticket.promise=enqueue(async()=>{
        let updated=false;
        do{
          ticket.dirty=false;
          if(disposed||pendingForces>0)return updated;
          await fragments.update();updated=true;
          // Camera state is read by the SDK at execution time. Retain only the
          // newest view requested during that RPC, never every damping frame.
        }while(ticket.dirty&&!disposed&&pendingForces===0);
        return updated;
      }).finally(()=>{if(ordinary===ticket)ordinary=null;});
      return ticket.promise;
    },
    dispose() { disposed = true; lifetime.abort(); },
  });
}
