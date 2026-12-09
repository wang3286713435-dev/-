import {Matrix3,Vector2,Color} from 'three';
import {buildSemanticOffsetTexture,buildSemanticWireOverlay,patchSemanticExplosionShader} from './viewer-semantic-explosion-animation.mjs';

const activeLayers=new WeakSet();
const cancelled=()=>new DOMException('Live explosion layer cancelled','AbortError');
const finiteProgress=value=>Number.isFinite(value)&&value>=0&&value<=1;
const wireLookup=`
uniform sampler2D semanticOffsets;
uniform vec2 semanticTextureSize;
uniform float semanticCoefficient;
uniform mat3 semanticWorldToLocal;
vec3 semanticOffset(float itemIndex) {
 vec2 uv=vec2(mod(itemIndex,semanticTextureSize.x)+0.5,floor(itemIndex/semanticTextureSize.x)+0.5)/semanticTextureSize;
 return semanticWorldToLocal*texture2D(semanticOffsets,uv).xyz*semanticCoefficient;
}`;
function patchWire(shader,uniforms){
 const first='vec4 rawFirst = vec4(itemFirst, 1.0);',last='vec4 rawLast = vec4(itemLast, 1.0);',alpha='float alpha = mix(lodOpacity, highlightOpacity, vHighlight);';
 if(!shader.vertexShader.includes(first)||!shader.vertexShader.includes(last)||!shader.fragmentShader.includes(alpha))throw Error('Unsupported live Wire shader');
 Object.assign(shader.uniforms,uniforms);
 shader.vertexShader=`attribute float semanticIndex;\nattribute float semanticAlpha;\nvarying float vSemanticAlpha;\n${wireLookup}\n${shader.vertexShader}`
  .replace(first,'vSemanticAlpha=semanticAlpha;\nvec4 rawFirst = vec4(itemFirst + semanticOffset(semanticIndex), 1.0);')
  .replace(last,'vec4 rawLast = vec4(itemLast + semanticOffset(semanticIndex), 1.0);');
 shader.fragmentShader=`varying float vSemanticAlpha;\n${shader.fragmentShader}`.replace(alpha,'float alpha = vSemanticAlpha;');
}

/** Display-only semantic translation on immutable base geometry. This layer does
 * not make the SDK's base bounds/raycast authoritative for its displayed shape;
 * its owner must supply the corresponding exact displayed-geometry adapter.
 * Loaded Shell tiles retain source LOD. Public endpoint Wire coverage provides
 * all semantic items at a declared lower LOD while displacement is active. */
export async function createLiveExplosionLayer({model,worldOffsets,settle=async()=>{},requestRender=()=>{},styleFor,isVisible,signal,onError=()=>{}}={}){
 if(!model?.object||!model.tiles?.values||!(worldOffsets instanceof Map)||!worldOffsets.size)throw new TypeError('Live explosion requires an immutable source and semantic world offsets');
 if(activeLayers.has(model))throw Error('Live explosion layer already owns this model');
 signal?.throwIfAborted();activeLayers.add(model);
 const lifetime=new AbortController(),localSignal=signal?AbortSignal.any([signal,lifetime.signal]):lifetime.signal;
 const coefficient={value:0},states=new Map();let lookup,overlay,wireTemplate,disposed=false,warming=false,refreshing=null,pendingRefresh=false,pendingAppearance=false;
 const counters={perFrameEditorCalls:0,copiedShellVertexBytes:0,sourceGeometryMutations:0,shellTiles:0,nativeWireTiles:0,refreshCount:0,wireGeometryReads:0};
 const ensureLive=()=>{if(disposed||localSignal.aborted)throw cancelled();};
 const safeRender=()=>{if(!disposed)try{const p=requestRender();if(p?.catch)p.catch(onError);}catch(error){onError(error);}};
 const uniforms=mesh=>{
  mesh.updateWorldMatrix(true,false);
  return{semanticOffsets:{value:lookup.texture},semanticTextureSize:{value:new Vector2(lookup.texture.image.width,lookup.texture.image.height)},
   semanticCoefficient:coefficient,semanticWorldToLocal:{value:new Matrix3().setFromMatrix4(mesh.matrixWorld).invert()}};
 };
 const restoreUserData=state=>{
  for(const[key,value]of Object.entries({viewerLiveExplosion:state.uniforms,viewerPatchSemanticShader:state.patchShader})){
   if(state.mesh.userData?.[key]!==value)continue;
   if(state.previousUserData[key].present)state.mesh.userData[key]=state.previousUserData[key].value;else delete state.mesh.userData[key];
  }
 };
 const releaseState=state=>{
  const {mesh}=state;
  if(mesh.material===state.installed)mesh.material=state.original;
  if(mesh.onBeforeRender===state.hook)mesh.onBeforeRender=state.originalHook;
  if(mesh.frustumCulled===false)mesh.frustumCulled=state.frustumCulled;
  if(state.wire&&mesh.visible===false)mesh.visible=state.visible;
  for(const clone of state.clones)clone.dispose();
  restoreUserData(state);
 };
 const activateState=state=>{
  if(coefficient.value===0&&!warming){
   if(state.mesh.material===state.installed)state.mesh.material=state.original;
   if(state.mesh.onBeforeRender===state.hook)state.mesh.onBeforeRender=state.originalHook;
   state.mesh.frustumCulled=state.frustumCulled;
   if(state.wire)state.mesh.visible=state.visible;
   restoreUserData(state);return;
  }
  state.mesh.frustumCulled=false;
  if(state.wire){state.mesh.visible=false;return;}
  state.mesh.material=state.installed;state.mesh.onBeforeRender=state.hook;
  state.mesh.userData.viewerLiveExplosion=state.uniforms;state.mesh.userData.viewerPatchSemanticShader=state.patchShader;
 };
 function reconcile(){
  if(disposed||!lookup)return false;
  let changed=false;
  const current=new Set(model.tiles.values());
  for(const[mesh,state]of states){
   if(!current.has(mesh)||mesh.geometry!==state.geometry||(mesh.material!==state.original&&mesh.material!==state.installed)
    ||(mesh.onBeforeRender!==state.originalHook&&mesh.onBeforeRender!==state.hook)){
    releaseState(state);states.delete(mesh);changed=true;
   }
  }
  for(const mesh of current){
   const shell=Boolean(mesh.geometry?.getAttribute('id')),wire=Boolean(mesh.geometry?.getAttribute('itemFirst'));
   if(!shell&&!wire)continue;
   let state=states.get(mesh);
   if(!state){
    changed=true;
    state={mesh,geometry:mesh.geometry,original:mesh.material,originalHook:mesh.onBeforeRender,frustumCulled:mesh.frustumCulled,visible:mesh.visible,wire,clones:[],previousUserData:Object.fromEntries(['viewerLiveExplosion','viewerPatchSemanticShader'].map(key=>[key,{present:Object.hasOwn(mesh.userData,key),value:mesh.userData[key]}]))};
    if(!wire){
     state.uniforms=uniforms(mesh);state.patchShader=shader=>patchSemanticExplosionShader(shader,state.uniforms);
     const originals=Array.isArray(state.original)?state.original:[state.original];state.originals=[...originals];state.originalVersions=originals.map(material=>material.version);
     const clones=originals.map(original=>{
      const clone=original.clone();
      clone.onBeforeCompile=function(shader,renderer){original.onBeforeCompile?.call(this,shader,renderer);patchSemanticExplosionShader(shader,state.uniforms);};
      clone.customProgramCacheKey=()=>`${original.customProgramCacheKey()}|live-semantic-shell-v1`;
      clone.needsUpdate=true;return clone;
     });
     state.clones=clones;state.installed=Array.isArray(state.original)?clones:clones[0];
     state.hook=function(...args){state.originalHook?.apply(this,args);state.uniforms.semanticWorldToLocal.value.setFromMatrix4(mesh.matrixWorld).invert();};
    }
    states.set(mesh,state);
   }
   if(wire&&mesh.visible!==false){if(coefficient.value>0||warming)changed=true;state.visible=mesh.visible;}
   activateState(state);
  }
  counters.shellTiles=[...states.values()].filter(state=>!state.wire).length;
  counters.nativeWireTiles=states.size-counters.shellTiles;
  if(overlay)overlay.mesh.visible=coefficient.value>0||warming;
  return changed;
 }
 function syncWireTemplate(template){
  const material=overlay.mesh.material;
  let changed=false;
  // Keep the SDK's live clipping/style uniforms by reference; only our semantic
  // uniforms are independently owned. Camera LOD updates do not reread endpoints.
  for(const[key,value]of Object.entries(template.uniforms??{})){if(material.uniforms[key]!==value)changed=true;material.uniforms[key]=value;}
  for(const key of ['clippingPlanes','clipIntersection','side','depthTest','colorWrite','polygonOffset','polygonOffsetFactor','polygonOffsetUnits']){if(material[key]!==template[key])changed=true;material[key]=template[key];}
  return changed;
 }
 function disposeWire(wire){
  wire.mesh.removeFromParent();wire.mesh.geometry.dispose();wire.mesh.material.dispose();
 }
 function releaseWire(){
  if(!overlay)return false;
  const previous=overlay;overlay=null;wireTemplate=null;
  disposeWire(previous);
  Object.assign(counters,{wireSegments:0,wireSemanticCount:0,wireSourceBytes:0,wireOverlayBytes:0});
  delete counters.wirePresentation;
  return true;
 }
 async function ensureWire(){
  // Per-item state still belongs to the semantic layer. A whole hidden source
  // needs no Wire payload until it is visible and its SDK tiles refresh.
  if(model.object.visible===false)return {created:false,changed:releaseWire()};
  const state=[...states.values()].find(state=>state.wire);if(!state)return {created:false,changed:false};
  const template=Array.isArray(state.original)?state.original[0]:state.original;
  if(overlay)return {created:false,changed:syncWireTemplate(template)};
  const prepared=await buildSemanticWireOverlay(model,lookup.localIds,template,{styleFor,isVisible,texelIndexFor:id=>lookup.texelIndexByLocalId.get(id),signal:localSignal});
  if(disposed||localSignal.aborted){disposeWire(prepared);throw cancelled();}
  if(model.object.visible===false){disposeWire(prepared);return {created:false,changed:false};}
  overlay=prepared;wireTemplate=template;counters.wireGeometryReads++;
  overlay.mesh.name='viewer-live-explosion-public-wire-overlay';
  const values=uniforms(overlay.mesh),originalCompile=template.onBeforeCompile;
  overlay.mesh.material.onBeforeCompile=function(shader,renderer){originalCompile?.call(this,shader,renderer);patchWire(shader,values);};
  overlay.mesh.material.customProgramCacheKey=()=>`${template.customProgramCacheKey()}|live-semantic-wire-v1`;
  overlay.mesh.material.needsUpdate=true;
  overlay.mesh.userData.viewerLiveExplosion=values;
  syncWireTemplate(template);model.object.add(overlay.mesh);overlay.mesh.visible=coefficient.value>0||warming;
  // Compute after parenting: source coordination can include rotation and scale.
  overlay.mesh.updateWorldMatrix(true,false);values.semanticWorldToLocal.value.setFromMatrix4(overlay.mesh.matrixWorld).invert();
  const before=overlay.mesh.onBeforeRender;
  overlay.mesh.onBeforeRender=function(...args){before?.apply(this,args);values.semanticWorldToLocal.value.setFromMatrix4(overlay.mesh.matrixWorld).invert();};
  Object.assign(counters,overlay.stats,{wirePresentation:'ALL_SEMANTIC_PUBLIC_ENDPOINTS_PERSISTENT_LOWER_LOD'});
  return {created:true,changed:true};
 }
 async function appearance(){
  if(!overlay)return;
  const ids=lookup.localIds;
  const visible=isVisible?await Promise.all(ids.map(id=>isVisible(id))):await model.getVisible(ids);
  const highlights=styleFor?null:await model.getHighlight(ids);ensureLive();
  if(visible.length!==ids.length||(highlights&&highlights.length!==ids.length))throw Error('Incomplete live Wire appearance');
  const byId=new Map();
  for(let index=0;index<ids.length;index++){
   const id=ids[index],raw=styleFor?styleFor(id,wireTemplate):highlights[index]??{},style=raw?.then?await raw:raw;ensureLive();
   const color=style?.color?.isColor?style.color:new Color(style?.color??wireTemplate.uniforms?.lodColor?.value??'#CCCCCC');
   const opacity=style?.opacity??wireTemplate.uniforms?.lodOpacity?.value??1;
   if(![color.r,color.g,color.b,opacity].every(Number.isFinite)||opacity<0||opacity>1)throw Error('Invalid live Wire appearance');
   byId.set(id,{color,opacity,visible:Boolean(visible[index])});
  }
  const geometry=overlay.mesh.geometry,index=geometry.getAttribute('semanticIndex'),alpha=geometry.getAttribute('semanticAlpha'),filter=geometry.getAttribute('itemFilter'),colors=geometry.getAttribute('itemHighlightColor');let transparent=false;
  for(let row=0;row<index.count;row++){
   const style=byId.get(lookup.internalLocalIds[index.getX(row)]);if(!style)throw Error('Unknown live Wire semantic owner');
   alpha.setX(row,style.opacity);filter.setX(row,style.visible&&style.opacity>0?2:0);colors.setXYZ(row,style.color.r,style.color.g,style.color.b);transparent ||= style.opacity<1;
  }
  alpha.needsUpdate=true;filter.needsUpdate=true;colors.needsUpdate=true;
  if(overlay.mesh.material.transparent!==transparent){overlay.mesh.material.transparent=transparent;overlay.mesh.material.needsUpdate=true;}
  overlay.mesh.material.depthWrite=!transparent;
 }
 const refreshShellAppearance=()=>{
  for(const state of states.values())if(!state.wire)state.clones.forEach((clone,index)=>{
   const source=state.originals[index],changed=clone.transparent!==source.transparent||state.originalVersions[index]!==source.version;
   clone.copy(source);if(changed)clone.needsUpdate=true;state.originalVersions[index]=source.version;
  });
 };
 const refresh=({appearance:withAppearance=true}={})=>{
  if(disposed)return Promise.resolve(false);
  pendingRefresh=true;pendingAppearance ||= withAppearance;
  if(refreshing)return refreshing;
  refreshing=(async()=>{
   let changed=false;
   do{
    const updateAppearance=pendingAppearance;pendingRefresh=false;pendingAppearance=false;ensureLive();changed=reconcile()||changed;if(updateAppearance){refreshShellAppearance();changed=true;}
    const wire=await ensureWire();ensureLive();if(updateAppearance&&!wire.created)await appearance();
    changed=wire.changed||changed;
    counters.refreshCount++;
   }while(pendingRefresh&&!disposed);
   if(changed)safeRender();return !disposed;
  })().finally(()=>{refreshing=null;});return refreshing;
 };
 const onViewUpdated=()=>{if(coefficient.value===0&&!warming)return;void refresh({appearance:false}).catch(error=>{if(error?.name!=='AbortError'){counters.lastRefreshError=error.message;onError(error);}});};
 function dispose(){
  if(disposed)return;disposed=true;lifetime.abort();signal?.removeEventListener('abort',dispose);
  model.onViewUpdated?.remove?.(onViewUpdated);
  for(const state of states.values())releaseState(state);states.clear();
  releaseWire();lookup?.texture.dispose();activeLayers.delete(model);
 }
 signal?.addEventListener('abort',dispose,{once:true});
 try{
  await settle();ensureLive();lookup=await buildSemanticOffsetTexture(model,worldOffsets,{signal:localSignal});ensureLive();
  Object.assign(counters,{semanticCount:lookup.localIds.length,internalItemCount:lookup.internalLocalIds.length,metadataBatches:lookup.metadataBatches,semanticOffsetBytes:lookup.texture.image.data.byteLength});
  await refresh();ensureLive();model.onViewUpdated?.add?.(onViewUpdated);
 }catch(error){dispose();throw error;}
 return Object.freeze({
  setProgress(progress){if(!finiteProgress(progress))throw new RangeError('Live explosion progress must be 0..1');ensureLive();const wasActive=coefficient.value>0||warming;warming=false;coefficient.value=progress;
   if(wasActive!==Boolean(progress)){for(const state of states.values())activateState(state);if(overlay)overlay.mesh.visible=progress>0;}
   safeRender();return progress;},
  async warmup(progress=coefficient.value){if(!finiteProgress(progress))throw new RangeError('Live explosion progress must be 0..1');ensureLive();coefficient.value=progress;warming=true;
   // Zero-state SDK updates belong to the ordinary source renderer. Reconcile
   // their latest tiles/materials now, and await a newly required Wire overlay,
   // before the owner starts its first patched paint and animation clock.
   await refresh({appearance:false});ensureLive();for(const state of states.values())activateState(state);if(overlay)overlay.mesh.visible=true;safeRender();return progress;},
  getProgress:()=>coefficient.value,refresh,dispose,
  get stats(){return Object.freeze({...counters,progress:coefficient.value,warming,disposed});},
 });
}
