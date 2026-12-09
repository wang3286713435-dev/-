const cancelled=()=>new DOMException('Viewer preparation cancelled','AbortError');
const pause=(ms,signal)=>new Promise((resolve,reject)=>{
 const abort=()=>{clearTimeout(timer);signal?.removeEventListener('abort',abort);reject(signal.reason??cancelled());};
 const timer=setTimeout(()=>{signal?.removeEventListener('abort',abort);resolve();},ms);signal?.addEventListener('abort',abort,{once:true});if(signal?.aborted)abort();
});

/** Confirm every source has drained, including trailing SDK tile messages. */
export async function waitForViewerSourcesIdle({getModels, signal, timeoutMs=10000}={}) {
 const start=performance.now();let quietSince=null;
 while(true){
  signal?.throwIfAborted();const now=performance.now();
  if(now-start>timeoutMs)throw Object.assign(new Error('模型画面仍在更新，请稍后重试'),{code:'VIEWER_NATIVE_IDLE_TIMEOUT'});
  const models=[...getModels()];if(!models.length)throw new Error('模型已释放');
  if(models.every(model=>model.isBusy!==true)){quietSince??=now;if(now-quietSince>=100)return true;}
  else quietSince=null;
  await pause(16,signal);
 }
}

/** A completed download or shared worker fence does not prove that all sources
 * have settled or that the display camera has actually drawn its first frame. */
export async function waitForViewerFirstFrame({getModels,refresh,render,waitForGraphics=async()=>true,signal,timeoutMs=60000}={}) {
 if(![getModels,refresh,render,waitForGraphics].every(f=>typeof f==='function')||!Number.isFinite(timeoutMs)||timeoutMs<=0)throw new TypeError('Invalid first frame host');
 const start=performance.now();
 const current=()=>{signal?.throwIfAborted();if(performance.now()-start>timeoutMs)throw new Error('首帧渲染仍未完成，请降低显示负载后重试');};
 while(true){
  current();if(!await waitForGraphics({signal}))throw cancelled();current();
  await refresh();current();
  await waitForViewerSourcesIdle({getModels,signal,timeoutMs:timeoutMs-(performance.now()-start)});
  if(!await waitForGraphics({signal}))throw cancelled();current();
  if(await render()){current();return true;}
  // A graphics reset may interrupt this frame. Its recovery reuses the source
  // models; wait and draw again, never tell the host to download them again.
  await pause(16,signal);
 }
}
