/** Counts completed Viewer draws; it never schedules or invokes a 3D render. */
export function createViewerFps({container,document=container?.ownerDocument,now=()=>performance.now(),
 setInterval:repeat=globalThis.setInterval,clearInterval:stop=globalThis.clearInterval,windowMs=1000,idleMs=1200}={}){
 if(!container?.append||!document?.createElement||typeof now!=='function'||typeof repeat!=='function'||typeof stop!=='function'
  ||!Number.isFinite(windowMs)||windowMs<500||windowMs>5000||!Number.isFinite(idleMs)||idleMs<windowMs||idleMs>10000)throw new TypeError('Invalid Viewer FPS dependencies');
 const element=document.createElement('span');element.className='viewer-fps';
 element.setAttribute('aria-label','模型绘制帧率');element.setAttribute('aria-live','off');
 element.title='仅统计实际模型画面绘制；静止时按需渲染，不代表性能为零。';
 container.append(element);
 const samples=[];let disposed=false,movementSpeed=null;
 const state=()=>{
  const count=samples.length,currentTime=now(),span=count>1?Math.max(currentTime,samples[count-1])-samples[0]:0;
  if(disposed||document.hidden)return Object.freeze({status:disposed?'disposed':'hidden',fps:null,sampleCount:0});
  if(!count||currentTime-samples[count-1]>=idleMs)return Object.freeze({status:'idle',fps:null,sampleCount:count});
  return Object.freeze({status:count>1?'active':'sampling',fps:span>0?(count-1)*1000/span:null,sampleCount:count});
 };
 const publish=()=>{if(disposed)return;const value=state();element.dataset.state=value.status;element.dataset.hasSpeed=String(movementSpeed!==null);
  const fpsText=value.status==='hidden'?'FPS — · 后台':value.status==='idle'?'FPS — · 静止':value.fps===null?'FPS — · 采样':`FPS ${Math.round(value.fps)}`;
  element.textContent=fpsText+(movementSpeed===null?'':` · 速度 ${movementSpeed.toFixed(1)} m/s`);};
 let timer=null;
 const visibilityChanged=()=>{samples.length=0;if(timer!==null){stop(timer);timer=null;}if(!disposed&&!document.hidden)timer=repeat(publish,500);publish();};
 document.addEventListener('visibilitychange',visibilityChanged);visibilityChanged();
 return Object.freeze({
  recordFrame(timestamp=now()){
   if(disposed||document.hidden||!Number.isFinite(timestamp))return false;
   if(samples.length&&timestamp<=samples[samples.length-1])return false;
   if(samples.length&&timestamp-samples[samples.length-1]>=idleMs)samples.length=0;
   samples.push(timestamp);
   while(samples.length>240||samples[0]<timestamp-windowMs)samples.shift();
   return true;
  },
  getState:state,
  setMovementSpeed(value){
   if(value!==null&&(!Number.isFinite(value)||value<0))throw new TypeError('Invalid movement speed');
   if(disposed)return;
   if(value===movementSpeed)return;
   const previous=movementSpeed;movementSpeed=value;
   // The existing 500ms timer publishes changing nonzero speeds. Stop and
   // mode transitions publish immediately, independently of the 3D frame rate.
   if(value===0||value===null||previous===null)publish();
  },
  dispose(){if(disposed)return;disposed=true;if(timer!==null){stop(timer);timer=null;}document.removeEventListener('visibilitychange',visibilityChanged);samples.length=0;element.remove();},
 });
}
