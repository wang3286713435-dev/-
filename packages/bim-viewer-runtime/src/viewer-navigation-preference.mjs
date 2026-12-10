import {clearViewerOrbitInertia} from './viewer-orbit-inertia.mjs';

const storageKey='zhuoyu.viewer.navigation.v1';

/** Interaction preference stays independent from strictly bound saved-view appearance. */
export function createViewerNavigationPreference({controls,camera,input,output,storage,stopMotion=()=>clearViewerOrbitInertia(controls,camera),requestRender=()=>{}}){
 if(!controls||!input?.addEventListener)throw new TypeError('查看器拖动控制器与惯性选项必填');
 let enabled=false,disposed=false;
 try{
  const value=(storage??globalThis.localStorage)?.getItem(storageKey);
  if(typeof value==='string'&&value.length<=128){const parsed=JSON.parse(value);enabled=parsed?.version===1&&parsed.inertia===true;}
 }catch{/* Storage can be unavailable in private or embedded browsers. */}
 const apply=(next,{persist=false}={})=>{
  if(disposed)return;
  enabled=next===true;
  // Drain while damping is still enabled, retaining the current public pose.
  if(!enabled&&controls.enableDamping===true)stopMotion();
  controls.enableDamping=enabled;input.checked=enabled;
  if(output)output.textContent=enabled?'开启：松手后缓动':'关闭：松手立即停止';
  if(persist)try{(storage??globalThis.localStorage)?.setItem(storageKey,JSON.stringify({version:1,inertia:enabled}));}catch{/* The current choice still works for this page. */}
 };
 const change=()=>{apply(input.checked,{persist:true});requestRender();};
 const end=()=>{if(!enabled&&controls.enableDamping===true){stopMotion();controls.enableDamping=false;}};
 input.addEventListener('change',change);controls.addEventListener?.('end',end);apply(enabled);
 return Object.freeze({getState:()=>Object.freeze({inertia:enabled}),setInertia(value){apply(value,{persist:true});requestRender();},dispose(){if(disposed)return;disposed=true;input.removeEventListener('change',change);controls.removeEventListener?.('end',end);}});
}
