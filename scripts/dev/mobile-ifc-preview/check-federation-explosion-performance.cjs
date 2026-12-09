#!/usr/bin/env node
// Bounded explosion performance profile: actual sources and shared Viewer core.
// Required: FEDERATION_ACTUAL_URL, FEDERATION_ACTUAL_CONFIG, FEDERATION_ACTUAL_INVENTORY.
// Optional: FEDERATION_ACTUAL_COORDINATE_AUDIT_DIR, FEDERATION_ACTUAL_EXPECTATIONS,
// FEDERATION_ACTUAL_TARGET_GUID, FEDERATION_ACTUAL_DEVICES=desktop,phone,
// FEDERATION_ACTUAL_QA_DIR, FEDERATION_ACTUAL_TIMEOUT_MS. No external Chrome attach.
const fs=require('node:fs/promises'),path=require('node:path'),os=require('node:os'),http=require('node:http');
const crypto=require('node:crypto'),assert=require('node:assert/strict');
const {createRequire}=require('node:module'),{pathToFileURL}=require('node:url');
const {Readable,Transform}=require('node:stream'),{pipeline}=require('node:stream/promises');
const root=path.resolve(__dirname,'../../..'),req=createRequire(path.join(root,'workers/bim-fragments-worker/viewer-preview/package.json'));
const {chromium}=require('playwright');
const hash=bytes=>crypto.createHash('sha256').update(bytes).digest('hex'),jsonBytes=value=>Buffer.from(JSON.stringify(value,null,2)+'\n');
const distance=(a,b)=>Math.hypot(...a.map((v,i)=>v-b[i]));
const timeout=Number(process.env.FEDERATION_ACTUAL_TIMEOUT_MS??600000);
async function fileSnapshot(file){const bytes=await fs.readFile(file);return{path:file,sizeBytes:bytes.length,sha256:hash(bytes)};}
async function sourceManifest(directory){const rows=[];for(const entry of(await fs.readdir(directory,{withFileTypes:true})).sort((a,b)=>a.name.localeCompare(b.name))){const file=path.join(directory,entry.name);if(entry.isDirectory())rows.push(...await sourceManifest(file));else rows.push(await fileSnapshot(file));}return rows;}
async function readJson(file){return JSON.parse(await fs.readFile(file,'utf8'));}
function finite3(value){return Array.isArray(value)&&value.length===3&&value.every(Number.isFinite);}
function flattenSpatial(nodes,out=[]){for(const node of nodes??[]){out.push(node);flattenSpatial(node.children,out);}return out;}
function slot(manifest,name){const entries=manifest.artifacts.filter(item=>item.slot===name);assert.equal(entries.length,1,'Exactly one '+name+' artifact is required');return entries[0];}
async function prepare(report){
 const configFile=await fs.realpath(process.env.FEDERATION_ACTUAL_CONFIG),inventoryFile=await fs.realpath(process.env.FEDERATION_ACTUAL_INVENTORY);
 const config=await readJson(configFile),inventory=await readJson(inventoryFile),expectations=process.env.FEDERATION_ACTUAL_EXPECTATIONS?await readJson(await fs.realpath(process.env.FEDERATION_ACTUAL_EXPECTATIONS)):{};
 assert.equal(config.schemaVersion,'bim-viewer-federation-server/1');assert(Array.isArray(config.members)&&config.members.length>=2&&config.members.length<=12);assert(Array.isArray(inventory));
 const url=new URL(process.env.FEDERATION_ACTUAL_URL);assert(['http:','https:'].includes(url.protocol)&&!url.username&&!url.password,'An explicit read-only artifact origin is required');
 const catalogResponse=await fetch(new URL('/assets/federation.json',url),{cache:'no-store',signal:AbortSignal.timeout(30000)});assert.equal(catalogResponse.status,200);const catalogBytes=Buffer.from(await catalogResponse.arrayBuffer()),catalog=JSON.parse(catalogBytes);
 assert.equal(catalog.schemaVersion,'bim-viewer-federation-preview/1');assert.equal(catalog.publicationState,'LOCAL_PREVIEW_ONLY');assert.equal(catalog.coordinateSystemKey,config.coordinateSystemKey);
 assert.deepEqual(catalog.members.map(m=>m.key).sort(),config.members.map(m=>m.key).sort());if(expectations.modelKeys)assert.deepEqual(catalog.members.map(m=>m.key).sort(),expectations.modelKeys.slice().sort());
 const models=new Map(),allowed=new Map([['/assets/federation.json',{sizeBytes:catalogBytes.length,checksum:hash(catalogBytes),kind:'catalog'}]]);report.inputFiles=[await fileSnapshot(configFile),await fileSnapshot(inventoryFile)];
 if(process.env.FEDERATION_ACTUAL_EXPECTATIONS)report.inputFiles.push(await fileSnapshot(await fs.realpath(process.env.FEDERATION_ACTUAL_EXPECTATIONS)));
 let audits=[];if(process.env.FEDERATION_ACTUAL_COORDINATE_AUDIT_DIR){const dir=await fs.realpath(process.env.FEDERATION_ACTUAL_COORDINATE_AUDIT_DIR);for(const name of(await fs.readdir(dir)).filter(name=>name.endsWith('-coordinate-audit.json')).sort()){const file=path.join(dir,name);audits.push(await readJson(file));report.inputFiles.push(await fileSnapshot(file));}}
 for(const member of config.members){
  const descriptor=catalog.members.find(item=>item.key===member.key),directory=await fs.realpath(member.artifactsDirectory),manifestFile=path.join(directory,'manifest.json'),manifestBytes=await fs.readFile(manifestFile),manifest=JSON.parse(manifestBytes);
  assert.equal(descriptor.manifestSha256,hash(manifestBytes));assert.equal(descriptor.sourceSha256,member.expectedSourceSha256);assert.equal(manifest.source.checksum,member.expectedSourceSha256);assert(inventory.some(row=>row.sha256===member.expectedSourceSha256&&path.basename(row.path)===member.fileName),'Source inventory must bind '+member.key);
  const prefix='/models/'+member.key;assert.equal(descriptor.resourcePrefix,prefix);allowed.set(prefix+'/assets/manifest.json',{sizeBytes:manifestBytes.length,checksum:hash(manifestBytes),kind:'manifest'});
  for(const artifact of manifest.artifacts){assert(/^[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+)+$/.test(artifact.path),'Bound artifact filename only');allowed.set(prefix+'/assets/'+artifact.path,{...artifact,modelKey:member.key,kind:artifact.slot});}
  const readBound=async artifact=>{const file=path.join(directory,artifact.path),bytes=await fs.readFile(file);assert.equal(bytes.length,artifact.sizeBytes);assert.equal(hash(bytes),artifact.checksum);report.inputFiles.push(await fileSnapshot(file));return JSON.parse(bytes);};
  const index=await readBound(slot(manifest,'COMPONENT_INDEX')),relations=await readBound(slot(manifest,'RELATIONS')),metadata=await readBound(slot(manifest,'MODEL_METADATA'));
  const geometry=slot(manifest,'FRAGMENTS_MODEL');assert.equal(descriptor.geometryUnit.fragmentSha256,geometry.checksum);assert(Number.isSafeInteger(metadata.geometricComponentCount));
  const layout=manifest.localPreview?.properties;assert.equal(layout?.layout,'PER_COMPONENT','Actual on-demand test requires the real per-component publication profile');
  const byGuid=new Map();for(const item of index.components){if(!byGuid.has(item.sourceStableId))byGuid.set(item.sourceStableId,[]);byGuid.get(item.sourceStableId).push(item.localId);}
  for(const shard of layout.shards){assert.equal(shard.path,'properties/component-'+shard.localId+'.json');allowed.set(prefix+'/assets/'+shard.path,{...shard,modelKey:member.key,kind:'COMPLETE_COMPONENT_PROPERTIES'});}
  for(const sidecar of Object.values(descriptor.sidecars??{})){assert(sidecar.path.startsWith('/assets/'));allowed.set(prefix+sidecar.path,{...sidecar,modelKey:member.key,kind:'SIDECAR'});}
  const audit=audits.find(item=>item.sha256===member.expectedSourceSha256);if(audits.length)assert(audit,'Independent source coordinate audit must bind '+member.key);
  const floors=flattenSpatial(relations.spatialTree).filter(node=>String(node.ifcClass).toUpperCase()==='IFCBUILDINGSTOREY'),geometryIds=new Set(index.components.map(item=>item.localId));const occupiedFloors=floors.filter(floor=>flattenSpatial(floor.children).some(node=>geometryIds.has(node.localId)));if(audit)assert.equal(floors.length,audit.storeyCount,'All independently audited source storeys must survive conversion');
  models.set(member.key,{member,descriptor,manifest,index,metadata,byGuid,floors,occupiedFloors,audit});report.inputFiles.push(await fileSnapshot(manifestFile));
 }
 const total=[...models.values()].reduce((n,m)=>n+m.metadata.geometricComponentCount,0);if(expectations.geometryCount!==undefined)assert.equal(total,expectations.geometryCount);
 const candidates=new Map();for(const[key,model]of models)for(const[guid,ids]of model.byGuid){if(!candidates.has(guid))candidates.set(guid,[]);candidates.get(guid).push({modelKey:key,sourceLocalIds:ids});}
 const targetGuid=process.env.FEDERATION_ACTUAL_TARGET_GUID??expectations.duplicate?.guid;
 const duplicate=targetGuid?{guid:targetGuid,members:candidates.get(targetGuid)}:[...candidates].filter(([,entries])=>entries.length>=2).sort((a,b)=>b[1].length-a[1].length||new Set(b[1].flatMap(x=>x.sourceLocalIds)).size-new Set(a[1].flatMap(x=>x.sourceLocalIds)).size||a[0].localeCompare(b[0])).map(([guid,members])=>({guid,members}))[0];
 assert(duplicate?.members?.length>=2,'At least one real cross-source duplicate GUID is required');if(expectations.duplicate?.modelKeys)assert.deepEqual(duplicate.members.map(m=>m.modelKey).sort(),expectations.duplicate.modelKeys.slice().sort());
 const floorPairs=[];for(const pair of expectations.floorPairs??[]){const get=target=>{const model=models.get(target.modelKey);assert(model?.audit,'Source-audited floor expected');const floor=model.audit.spatial.find(item=>item.type==='IFCBUILDINGSTOREY'&&item.name===target.name);assert(floor);return{...target,guid:floor.guid,elevationMetres:floor.elevationMetres,sourceSha256:model.audit.sha256};};const left=get(pair.left),right=get(pair.right),differenceMeters=Math.abs(left.elevationMetres-right.elevationMetres);assert(Math.abs(differenceMeters-pair.differenceMeters)<1e-9);floorPairs.push({left,right,differenceMeters,boundary:'Independent source-storey elevation difference only; no unrelated product coincidence or display-alignment correction is inferred.'});}
 report.upstream=url.href;report.catalog={sha256:hash(catalogBytes),sizeBytes:catalogBytes.length,value:catalog};report.expectations={...expectations,geometryCount:total,duplicate};report.models=[...models].map(([key,m])=>({key,name:m.member.name,fileName:m.member.fileName,sourceSha256:m.member.expectedSourceSha256,geometrySha256:m.descriptor.geometryUnit.fragmentSha256,geometryCount:m.metadata.geometricComponentCount,triangleCount:m.metadata.triangleCount,sourceFloorCount:m.floors.length,selectableSourceFloorCount:m.occupiedFloors.length,sourceAuditFloorCount:m.audit?.storeyCount??null}));report.sourceFloorPairs=floorPairs;
 return{models,allowed,catalogBytes,duplicate,expectations,upstream:url};
}

// Runs only in the private entry. It exposes no source mutation or LOD override.
function installPrivateProbe({mountViewer,THREE,identities}){
 const metrics=globalThis.__PROFILE_METRICS__={fragmentUpdates:[],sourceViewUpdates:[],resizeObserver:[],windowResizes:[]};
 const NativeResizeObserver=globalThis.ResizeObserver;
 if(NativeResizeObserver)globalThis.ResizeObserver=class extends NativeResizeObserver{constructor(callback){super((entries,observer)=>{if(metrics.resizeObserver.length<10000)metrics.resizeObserver.push({at:performance.now(),entries:entries.map(entry=>({target:entry.target.id||entry.target.className,width:entry.contentRect.width,height:entry.contentRect.height}))});callback(entries,observer);});}};
 window.addEventListener('resize',()=>metrics.windowResizes.push({at:performance.now(),width:innerWidth,height:innerHeight}));
 const abort=new AbortController(),handle=mountViewer({mode:'sample',sampleFederation:true,title:'多专业真实模型独立验收',workerPath:'/fragments-worker.mjs',signal:abort.signal});
 window.viewerQA={state:()=>handle.getState(),command:value=>handle.execute(value),capabilities:()=>handle.getCapabilities(),dispose:()=>abort.abort()};
 const perf=window.explosionPerformance={events:[],heartbeats:[],longTasks:[],renders:[],dataset:[],triggerAt:null};
 window.__EXPLOSION_PERF_RECORD__=event=>{if(perf.events.length<20000)perf.events.push({at:performance.now(),...event});};
 const record=window.__EXPLOSION_PERF_RECORD__;
 let previous=performance.now();setInterval(()=>{const at=performance.now();if(perf.triggerAt!==null)perf.heartbeats.push({at,gap:at-previous});previous=at;},50);
 try{new PerformanceObserver(list=>{for(const e of list.getEntries())if(perf.triggerAt!==null&&e.startTime>=perf.triggerAt)perf.longTasks.push({at:e.startTime,duration:e.duration,name:e.name});}).observe({type:'longtask',buffered:true});}catch{}
 new MutationObserver(()=>{if(perf.triggerAt!==null&&perf.dataset.length<10000){const value=Object.fromEntries(Object.entries(document.documentElement.dataset).filter(([key])=>key.startsWith('explosion')));const last=perf.dataset.at(-1);if(!last||JSON.stringify(last.value)!==JSON.stringify(value))perf.dataset.push({at:performance.now(),value});}}).observe(document.documentElement,{attributes:true});
 document.addEventListener('input',e=>{if(e.target.id==='explode'){perf.triggerAt??=performance.now();record({phase:'trusted-slider-input',value:e.target.value,trusted:e.isTrusted});}},{capture:true});
 document.addEventListener('change',e=>{if(e.target.id==='explode')record({phase:'trusted-slider-change',value:e.target.value,trusted:e.isTrusted});},{capture:true});
 const inScene=object=>{const scene=globalThis.__ACTUAL_FRAME__?.scene;for(let node=object;node;node=node.parent)if(node===scene)return true;return false;};
 const visible=object=>{for(let node=object;node;node=node.parent)if(node.visible===false)return false;return true;};
 const source=key=>{const expected=identities[key],entry=(globalThis.__ACTUAL_LOADS__??[]).find(row=>row.sha256===expected.sha256&&row.manager.models.list.get(row.model.modelId)===row.model);if(!entry)throw Error('No actual source SDK model '+key);return entry;};
 window.actualProbe={
  async snapshot(){const frame=globalThis.__ACTUAL_FRAME__;if(!frame)throw Error('No real shared Viewer frame');frame.scene.updateMatrixWorld(true);const models=[];for(const key of Object.keys(identities)){const entry=source(key),model=entry.model;model.object.updateWorldMatrix(true,false);const box=model.box;models.push({key,modelId:model.modelId,sha256:entry.sha256,coordinates:await model.getCoordinates(),coordinationMatrix:(await model.getCoordinationMatrix()).toArray(),objectPosition:model.object.position.toArray(),objectScale:model.object.scale.toArray(),objectMatrix:model.object.matrixWorld.toArray(),inScene:inScene(model.object),visible:visible(model.object),tileCount:model.tiles.size,shellTiles:[...model.tiles.values()].filter(mesh=>mesh.geometry?.getAttribute('id')).length,wireTiles:[...model.tiles.values()].filter(mesh=>!mesh.geometry?.getAttribute('id')).length,box:{min:box.min.toArray(),max:box.max.toArray()}});}const gl=frame.renderer.getContext(),debug=gl.getExtension('WEBGL_debug_renderer_info');return{models,managerCount:(globalThis.__ACTUAL_MANAGERS__??[]).length,registeredCount:(globalThis.__ACTUAL_MANAGERS__??[]).reduce((n,m)=>n+m.models.list.size,0),gpuRenderer:gl.getParameter(debug?debug.UNMASKED_RENDERER_WEBGL:gl.RENDERER),rendererInfo:{calls:frame.renderer.info.render.calls,triangles:frame.renderer.info.render.triangles},lodPolicy:'UNCHANGED_PRODUCT_DEFAULT_NO_ALL_VISIBLE'};},
  async component(key,ids){const model=source(key).model;model.object.updateWorldMatrix(true,false);return{key,sourceLocalIds:ids,visible:await model.getVisible(ids),boxes:(await model.getBoxes(ids)).map(box=>({min:box.min.toArray(),max:box.max.toArray()}))};},
  async displaySamples(){
   const rows=globalThis.__PROFILE_FACTORIES__??[],interactive=rows.find(row=>row.kind==='interactive'),geometry=rows.find(row=>row.kind==='geometry');
   if(!interactive||!geometry)throw Error('No prepared live display observed');
   const model=interactive.options.model,offsets=await interactive.options.basis.getWorldOffsets(),samples=[];
   for(const key of Object.keys(identities)){const raw=source(key).model,id=identities[key].sampleId,runtimeId=model.toRuntimeId(key,id),base=(await raw.getBoxes([id]))[0],moved=(await geometry.object.getBoxes([runtimeId]))[0];samples.push({key,rawId:id,runtimeId,offset:offsets.get(runtimeId),base:{min:base.min.toArray(),max:base.max.toArray()},moved:{min:moved.min.toArray(),max:moved.max.toArray()}});}
   return{progress:interactive.object.getProgress(),controller:interactive.object.stats,layers:rows.filter(row=>row.kind==='layer').map(row=>({modelId:row.options.model.modelId,...row.object.stats})),samples};
  },
  async pointerCandidate(runtimeId){
   const row=(globalThis.__PROFILE_FACTORIES__??[]).find(row=>row.kind==='geometry');if(!row)throw Error('No live geometry view');const model=row.object,frame=globalThis.__ACTUAL_FRAME__,canvas=frame.renderer.domElement,rect=canvas.getBoundingClientRect(),parts=(await model.getItemsGeometry([runtimeId],0))[0],camera=frame.camera,candidates=[];
   model.object.updateWorldMatrix(true,false);camera.updateMatrixWorld(true);
   for(const part of parts){const transform=new THREE.Matrix4().multiplyMatrices(model.object.matrixWorld,part.transform),positions=part.positions,indices=part.indices;for(let i=0;i<indices.length&&i<6000;i+=3){const point=new THREE.Vector3();for(let j=0;j<3;j++)point.add(new THREE.Vector3().fromArray(positions,indices[i+j]*3));point.multiplyScalar(1/3).applyMatrix4(transform);const screen=point.clone().project(camera);if(Math.abs(screen.x)>.98||Math.abs(screen.y)>.98||Math.abs(screen.z)>1)continue;const x=rect.x+(screen.x+1)*rect.width/2,y=rect.y+(1-screen.y)*rect.height/2;if(document.elementFromPoint(x,y)!==canvas)continue;candidates.push({x,y,point:point.toArray(),distance:point.distanceTo(camera.position)});}}
   candidates.sort((a,b)=>a.distance-b.distance);for(const point of candidates.slice(0,12)){const hit=await model.raycast({camera,dom:canvas,mouse:{x:point.x,y:point.y}});if(hit?.localId===runtimeId)return{...point,hit:{localId:hit.localId,sourceModelKey:hit.sourceModelKey,sourceLocalId:hit.sourceLocalId}};}throw Error('No unobstructed actual face point for selected expanded component');
  },
  resources(){return{registeredCount:(globalThis.__ACTUAL_MANAGERS__??[]).reduce((n,m)=>n+m.models.list.size,0),canvases:document.querySelectorAll('#stage').length,overlays:document.querySelectorAll('.viewer-tool-overlay,[data-axis-dimensions]').length};},
 };
}
async function buildHost(input,output,prepared){
 const threeDir=path.dirname(req.resolve('three')),threeModule=path.join(threeDir,'three.module.js'),sdk=req.resolve('@thatopen/fragments').replace(/index\.cjs$/,'index.mjs'),threeObserver=path.join(input,'three-observer.mjs'),sdkObserver=path.join(input,'sdk-observer.mjs');
 await fs.writeFile(threeObserver,'export * from '+JSON.stringify(threeModule)+';import {WebGLRenderer as Base} from '+JSON.stringify(threeModule)+';export class WebGLRenderer extends Base{constructor(...args){super(...args);const render=this.render;this.render=(scene,camera)=>{if(this.domElement?.id==="stage")globalThis.__ACTUAL_FRAME__={renderer:this,scene,camera};const start=performance.now();const result=render.call(this,scene,camera);const draws=(globalThis.__PROFILE_RENDERS__??=[]);if(draws.length<20000)draws.push({at:start,duration:performance.now()-start,calls:this.info.render.calls,triangles:this.info.render.triangles,pixelRatio:this.getPixelRatio()});const perf=globalThis.explosionPerformance;if(perf?.triggerAt!==null&&perf?.renders?.length<10000)perf.renders.push({at:start,duration:performance.now()-start,calls:this.info.render.calls,triangles:this.info.render.triangles,sourceProgress:(globalThis.__ACTUAL_LOADS__??[]).map(entry=>{let uniforms;for(const mesh of entry.model.tiles.values())if(mesh.userData?.viewerLiveExplosion){uniforms=mesh.userData.viewerLiveExplosion;break;}if(!uniforms)uniforms=entry.model.object.children.find(mesh=>mesh.userData?.viewerLiveExplosion)?.userData.viewerLiveExplosion;return{modelId:entry.model.modelId,progress:uniforms?.semanticCoefficient?.value??null};})});return result;};}}');
 await fs.writeFile(sdkObserver,'export * from '+JSON.stringify(sdk)+';import {FragmentsModels as Base} from '+JSON.stringify(sdk)+';export class FragmentsModels extends Base{constructor(...args){super(...args);const actualUpdate=this.update.bind(this);this.update=async(...values)=>{const row={at:performance.now(),force:values[0]};const metrics=globalThis.__PROFILE_METRICS__;if(metrics?.fragmentUpdates.length<10000)metrics.fragmentUpdates.push(row);try{return await actualUpdate(...values);}finally{row.duration=performance.now()-row.at;}};for(const method of ["edit","reset"]){const original=this.editor[method].bind(this.editor);this.editor[method]=async(...values)=>{const start=performance.now(),record=globalThis.__EXPLOSION_PERF_RECORD__,info={method,modelId:values[0],actionCount:Array.isArray(values[1])?values[1].length:undefined};record?.({phase:"sdk.editor."+method+"-start",...info});try{const result=await original(...values);record?.({phase:"sdk.editor."+method+"-end",duration:performance.now()-start,...info});return result;}catch(error){record?.({phase:"sdk.editor."+method+"-error",duration:performance.now()-start,error:error.message,...info});throw error;}};}(globalThis.__ACTUAL_MANAGERS__??=[]).push(this);const load=this.load;this.load=async(...values)=>{const bytes=values[0] instanceof Uint8Array?values[0]:new Uint8Array(values[0]),sha256=[...new Uint8Array(await crypto.subtle.digest("SHA-256",bytes))].map(v=>v.toString(16).padStart(2,"0")).join("");const model=await load.apply(this,values);model.onViewUpdated.add(()=>{const metrics=globalThis.__PROFILE_METRICS__;if(metrics?.sourceViewUpdates.length<10000)metrics.sourceViewUpdates.push({at:performance.now(),modelId:model.modelId});});(globalThis.__ACTUAL_LOADS__??=[]).push({sha256,model,manager:this});return model;};}}');
 await fs.writeFile(path.join(input,'index.html'),'<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><link rel="icon" href="data:,"><title>Private actual federation acceptance</title></head><body><div id="app"></div><script type="module" src="/entry.mjs"></script></body></html>');
 const identities=Object.fromEntries([...prepared.models].map(([key,m])=>[key,{sha256:m.descriptor.geometryUnit.fragmentSha256,sampleId:m.index.components[0].localId}]));
 await fs.writeFile(path.join(input,'entry.mjs'),['import * as THREE from "three";','import {mountViewer} from '+JSON.stringify(path.join(root,'packages/bim-viewer-runtime/src/main.js'))+';', '('+installPrivateProbe.toString()+')({mountViewer,THREE,identities:'+JSON.stringify(identities)+'});'].join('\n'));
 const runtime=path.join(root,'packages/bim-viewer-runtime/src');
 const observerFactory=async(file,exportName,kind)=>{
  const target=path.join(input,kind+'-observer.mjs'),actual=path.join(runtime,file);
  const body=`export * from ${JSON.stringify(actual)};import {${exportName} as actual} from ${JSON.stringify(actual)};
const record=event=>globalThis.__EXPLOSION_PERF_RECORD__?.(event);
const timed=(label,fn,extra={})=>async(...args)=>{const start=performance.now();record({phase:label+'-start',...extra});try{const result=await fn(...args);record({phase:label+'-end',duration:performance.now()-start,status:result?.status,...extra});return result;}catch(error){record({phase:label+'-error',duration:performance.now()-start,error:error.message,...extra});throw error;}};
export ${['animation','interactive','layer','geometry'].includes(kind)?'async ':''}function ${exportName}(options){
 const wrapped={...options};if(typeof options.onFrame==='function')wrapped.onFrame=info=>{record({phase:'${kind}.onFrame',progress:info.progress,frameCount:info.frameCount,elapsedMs:info.elapsedMs});return options.onFrame(info);};
 for(const name of ['onBusy','onRenderModel','onStart','settle'])if(typeof options[name]==='function')wrapped[name]=(...args)=>timed('${kind}.'+name,options[name],{value:typeof args[0]==='boolean'?args[0]:undefined,modelId:options.modelId??options.model?.modelId})(...args);
 ${['animation','interactive','layer','geometry'].includes(kind)?"const start=performance.now();record({phase:'"+kind+".prepare-start',modelId:options.model?.modelId});const object=await actual(wrapped);record({phase:'"+kind+".prepare-end',duration:performance.now()-start,modelId:options.model?.modelId});":"const object=actual(wrapped);"}
 (globalThis.__PROFILE_FACTORIES__??=[]).push({kind:${JSON.stringify(kind)},object,options});${kind==='geometry'?'return object;':''}const descriptors=Object.getOwnPropertyDescriptors(object),result=Object.create(Object.getPrototypeOf(object));
 for(const name of ['request','getWorldOffsets','getAnimationMembers','play'])if(typeof object[name]==='function')descriptors[name]={...descriptors[name],value:timed('${kind}.'+name,object[name].bind(object),{modelId:options.modelId??options.model?.modelId})};Object.defineProperties(result,descriptors);
 return result;
}`;
  await fs.writeFile(target,body);return{find:new RegExp('^\\./'+file.replaceAll('.','\\.')+'$'),replacement:target};
 };
 const observers=await Promise.all([
  observerFactory('viewer-federation-explosion.mjs','createFederatedExplosionController','federated'),
  observerFactory('viewer-native-explosion.mjs','createNativeExplosionController','native'),
  observerFactory('viewer-semantic-explosion-animation.mjs','createSemanticExplosionAnimation','animation'),
  observerFactory('viewer-interactive-explosion.mjs','createInteractiveExplosionController','interactive'),
  observerFactory('viewer-live-explosion-layer.mjs','createLiveExplosionLayer','layer'),
  observerFactory('viewer-explosion-geometry-view.mjs','createExplosionGeometryView','geometry'),
 ]);
 const{build}=await import(pathToFileURL(req.resolve('vite')).href);await build({configFile:false,root:input,logLevel:'error',resolve:{alias:[...observers,{find:/^three$/,replacement:threeObserver},{find:/^three\/(.*)$/,replacement:path.resolve(threeDir,'..')+'/$1'},{find:/^@thatopen\/fragments$/,replacement:sdkObserver}]},build:{target:'es2022',outDir:output,emptyOutDir:true}});
 await fs.copyFile(path.join(path.dirname(sdk),'Worker/worker.mjs'),path.join(output,'fragments-worker.mjs'));
}
async function proxyArtifact(requestPath,response,prepared,report,scenario){
 const expected=prepared.allowed.get(requestPath);assert(expected,'Unlisted model artifact');
 const upstream=await fetch(new URL(requestPath,prepared.upstream),{cache:'no-store',signal:AbortSignal.timeout(180000)});assert.equal(upstream.status,200,'Actual artifact fetch '+requestPath);
 response.setHeader('Content-Type',requestPath.endsWith('.json')?'application/json':'application/octet-stream');response.setHeader('Cache-Control','no-store');
 const digest=crypto.createHash('sha256'),chunks=[];let count=0;const smallProperty=expected.kind==='COMPLETE_COMPONENT_PROPERTIES'&&expected.sizeBytes<=2097152;
 const observe=new Transform({transform(chunk,encoding,callback){digest.update(chunk);count+=chunk.length;if(smallProperty)chunks.push(Buffer.from(chunk));callback(null,chunk);}});
 await pipeline(Readable.fromWeb(upstream.body),observe,response);const record={scenario,path:requestPath,sizeBytes:count,sha256:digest.digest('hex'),expectedSha256:expected.checksum,expectedBytes:expected.sizeBytes,kind:expected.kind,modelKey:expected.modelKey??null};
 if(smallProperty)record.payload=JSON.parse(Buffer.concat(chunks).toString());report.requests.push(record);assert.equal(count,expected.sizeBytes);assert.equal(record.sha256,expected.checksum);
}
async function touchDrag(context,page,element,dy){
 const rect=await element.boundingBox();assert(rect);const x=rect.x+rect.width/2,y=rect.y+rect.height/2,session=await context.newCDPSession(page);
 try{await session.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{x,y,id:1}]});for(let i=1;i<=8;i++){await session.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{x,y:y+dy*i/8,id:1}]});await page.waitForTimeout(20);}await session.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});}finally{await session.detach();}
}

const bounded=(promise,ms,label)=>Promise.race([promise,new Promise((_,reject)=>{const timer=setTimeout(()=>reject(Object.assign(new Error(label+' timed out'),{code:'PROFILE_TIMEOUT'})),ms);timer.unref?.();})]);
(async()=>{
 for(const env of ['FEDERATION_ACTUAL_URL','FEDERATION_ACTUAL_CONFIG','FEDERATION_ACTUAL_INVENTORY'])assert(process.env[env],env+' required');
 const parent=process.env.FEDERATION_ACTUAL_QA_DIR??os.tmpdir();await fs.mkdir(parent,{recursive:true});const directory=await fs.realpath(await fs.mkdtemp(path.join(parent,'viewer-explosion-profile-'))),input=path.join(directory,'host'),output=path.join(directory,'build');await fs.mkdir(input);
 const report={schemaVersion:'viewer-federation-explosion-performance/1',directory,startedAt:new Date().toISOString(),result:'FAIL',requests:[],proxyErrors:[],pageErrors:[],consoleErrors:[],consoleWarnings:[],boundary:'Actual admitted sources; read-only observer wrappers time real factory callbacks; no geometry/transform/LOD changes. Own CFT Metal only. Timeout is retained as failure, not animation success.'};
 let server,browserServer,browser,context,page;
 try{
  report.sourceFiles=await sourceManifest(path.join(root,'packages/bim-viewer-runtime/src'));await fs.copyFile(__filename,path.join(directory,'check-federation-explosion-performance.cjs'));
  const prepared=await prepare(report);
  if(process.env.EXPLOSION_PROFILE_REUSE_BUILD){
   const priorBuild=await fs.realpath(process.env.EXPLOSION_PROFILE_REUSE_BUILD),priorReport=await readJson(path.join(priorBuild,'../report.json'));report.scope='DIAGNOSTIC_OLD_IMMUTABLE_BUNDLE';report.observedCheckoutSources=report.sourceFiles;report.sourceFiles=priorReport.sourceFiles;report.reusedBuild=priorBuild;
   await fs.cp(priorBuild,output,{recursive:true});report.buildFiles=await sourceManifest(output);
   for(const row of report.buildFiles){const relative=path.relative(output,row.path),prior=priorReport.buildFiles.find(item=>path.relative(priorBuild,item.path)===relative);assert(prior&&prior.sha256===row.sha256&&prior.sizeBytes===row.sizeBytes,'Reused build bytes changed');}
  }else{await buildHost(input,output,prepared);report.buildFiles=await sourceManifest(output);for(const row of report.sourceFiles)assert.deepEqual(await fileSnapshot(row.path),row,'A preexisting source changed while bundling');}
  report.sourceFilesAfterBuild=await sourceManifest(path.join(root,'packages/bim-viewer-runtime/src'));
  server=http.createServer(async(request,response)=>{try{const pathname=new URL(request.url,'http://localhost').pathname;if(prepared.allowed.has(pathname)){await proxyArtifact(pathname,response,prepared,report,'explosion');return;}const file=path.resolve(output,'.'+(pathname==='/'?'/index.html':pathname));assert(file.startsWith(output+path.sep));const bytes=await fs.readFile(file);response.setHeader('Content-Type',file.endsWith('.html')?'text/html; charset=utf-8':file.endsWith('.css')?'text/css':'text/javascript');response.setHeader('Cache-Control','no-store');response.end(bytes);}catch(error){report.proxyErrors.push({url:request.url,error:error.message});if(!response.headersSent)response.statusCode=404;response.end();}});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));report.url='http://127.0.0.1:'+server.address().port+'/';
  browserServer=await chromium.launchServer({headless:true,args:['--use-angle=metal']});report.browser={pid:browserServer.process().pid,version:null,ownership:'OWN_LAUNCHED_CFT_SERVER_NO_USER_ATTACH'};browser=await chromium.connect(browserServer.wsEndpoint());report.browser.version=browser.version();
  context=await browser.newContext({viewport:{width:1280,height:900},deviceScaleFactor:Number(process.env.EXPLOSION_PROFILE_DPR??1)});page=await context.newPage();page.setDefaultTimeout(30000);
  if(process.env.EXPLOSION_PROFILE_REUSE_BUILD)await page.addInitScript(()=>{
   const metrics=globalThis.__PROFILE_METRICS__={fragmentUpdates:[],sourceViewUpdates:[],resizeObserver:[],windowResizes:[]};const Native=globalThis.ResizeObserver;
   if(Native)globalThis.ResizeObserver=class extends Native{constructor(callback){super((entries,observer)=>{if(metrics.resizeObserver.length<10000)metrics.resizeObserver.push({at:performance.now(),entries:entries.map(entry=>({target:entry.target.id||entry.target.className,width:entry.contentRect.width,height:entry.contentRect.height}))});callback(entries,observer);});}};
   addEventListener('resize',()=>metrics.windowResizes.push({at:performance.now(),width:innerWidth,height:innerHeight}));
  });

  page.on('pageerror',error=>{report.pageErrors.push(error.message);console.error('PROFILE_PAGE_ERROR '+error.message);});page.on('console',message=>{if(message.type()==='error')report.consoleErrors.push(message.text());if(message.type()==='warning')report.consoleWarnings.push(message.text());});
  await page.goto(report.url,{waitUntil:'domcontentloaded'});await page.waitForFunction(count=>window.viewerQA?.state().ready&&window.viewerQA.state().models.length===count&&window.viewerQA.state().models.every(m=>m.status==='ready'),prepared.models.size,{timeout:180000});
  if(process.env.EXPLOSION_PROFILE_START_GATE){const until=Date.now()+Number(process.env.EXPLOSION_PROFILE_GATE_MS??300000);while(!await fs.stat(process.env.EXPLOSION_PROFILE_START_GATE).then(()=>true,()=>false)){if(Date.now()>until)throw Error('CPU timing gate not released');await new Promise(resolve=>setTimeout(resolve,200));}}
  if(process.env.EXPLOSION_PROFILE_REUSE_BUILD)await page.evaluate(()=>{
   const metrics=globalThis.__PROFILE_METRICS__,hasUpdates=metrics.fragmentUpdates.length>0,hasSourceUpdates=metrics.sourceViewUpdates.length>0,diagnostics=globalThis.__PROFILE_UPDATE_DIAGNOSTICS__=[];
   const cameraPose=()=>{const camera=globalThis.__ACTUAL_FRAME__?.camera;if(!camera)return null;return{cameraId:camera.id,cameraUuid:camera.uuid,position:camera.position.toArray(),up:camera.up.toArray(),quaternion:camera.quaternion.toArray(),projection:camera.projectionMatrix.toArray(),matrixWorld:camera.matrixWorld.toArray(),zoom:camera.zoom,near:camera.near,far:camera.far,fov:camera.fov,aspect:camera.aspect,view:window.viewerQA.state().view};};
   for(const manager of globalThis.__ACTUAL_MANAGERS__??[]){const update=manager.update.bind(manager);manager.update=async(...args)=>{const row={at:performance.now(),force:args[0]},trace={...row,pose:cameraPose(),stack:new Error('Observed SDK update caller').stack};diagnostics.push(trace);if(diagnostics.length>20)diagnostics.shift();if(!hasUpdates&&metrics.fragmentUpdates.length<10000)metrics.fragmentUpdates.push(row);try{return await update(...args);}finally{row.duration=performance.now()-row.at;trace.duration=row.duration;}};if(!hasSourceUpdates)for(const model of manager.models.list.values())model.onViewUpdated.add(()=>{if(metrics.sourceViewUpdates.length<10000)metrics.sourceViewUpdates.push({at:performance.now(),modelId:model.modelId});});}
  });
  report.sdkUpdatePolicy=await page.evaluate(()=>document.documentElement.dataset.viewerSdkUpdatePolicy);if(!process.env.EXPLOSION_PROFILE_REUSE_BUILD)assert.equal(report.sdkUpdatePolicy,'LOCAL_TILE_DRAIN_V347','Pinned SDK compatibility must manage tile acknowledgement drains');report.initialState=await page.evaluate(()=>window.viewerQA.state());console.log(JSON.stringify({phase:'ready',elapsedPageMs:await page.evaluate(()=>performance.now())}));await page.waitForFunction(()=> (globalThis.__ACTUAL_LOADS__??[]).length>=2&&(globalThis.__ACTUAL_LOADS__??[]).every(row=>row.model.tiles.size>0),null,{timeout:15000});report.initialObservation=await bounded(page.evaluate(()=>window.actualProbe.snapshot()),15000,'initial snapshot');assert(report.initialObservation.models.every(model=>model.tileCount>0),'Cold source tile queues must be processed for every admitted model');
  report.renderer=await page.evaluate(()=>{const f=globalThis.__ACTUAL_FRAME__,r=f.renderer;return{pixelRatio:r.getPixelRatio(),devicePixelRatio,viewport:{width:innerWidth,height:innerHeight},drawingBuffer:{width:r.domElement.width,height:r.domElement.height}};});
  if(process.env.EXPLOSION_PROFILE_SKIP_ORBIT!=='1'){
  const canvas=await page.locator('#stage').boundingBox(),orbitStart=await page.evaluate(()=>performance.now());
  await page.mouse.move(canvas.x+canvas.width*.5,canvas.y+canvas.height*.5);await page.mouse.down();for(let i=1;i<=24;i++){await page.mouse.move(canvas.x+canvas.width*(.5+.15*i/24),canvas.y+canvas.height*(.5+.05*Math.sin(i/24*Math.PI)));await page.waitForTimeout(50);}report.orbitFpsHud=await page.locator('.viewer-fps').evaluate(element=>({text:element.textContent,state:element.dataset.state}));await page.mouse.up();await page.waitForTimeout(1000);
  report.orbitDraws=await page.evaluate(start=>(globalThis.__PROFILE_RENDERS__??[]).filter(r=>r.at>=start),orbitStart);report.orbitDurationMs=(await page.evaluate(()=>performance.now()))-orbitStart;
  const orbitGaps=report.orbitDraws.slice(1).map((r,i)=>r.at-report.orbitDraws[i].at).sort((a,b)=>a-b);report.orbitMetrics={actualRenderCount:report.orbitDraws.length,observedRenderFps:report.orbitDraws.length/Math.max(1,report.orbitDurationMs)*1000,medianRenderIntervalMs:orbitGaps[Math.floor(orbitGaps.length*.5)]??null,p95RenderIntervalMs:orbitGaps[Math.floor(orbitGaps.length*.95)]??null,maxRenderIntervalMs:Math.max(0,...orbitGaps),maxCalls:Math.max(0,...report.orbitDraws.map(x=>x.calls)),maxTriangles:Math.max(0,...report.orbitDraws.map(x=>x.triangles)),boundary:'Counts actual renderer.render calls during trusted mouse orbit and settling, not monitor refresh or idle FPS.'};

  }

  await page.locator('#component-tree-close').click().catch(()=>{});await page.locator('#explode-toggle').click();await page.screenshot({path:path.join(directory,'before.png')});
  const range=page.locator('#explode'),rect=await range.boundingBox();report.slider=rect;
  const budget=Number(process.env.EXPLOSION_PROFILE_BUDGET_MS??30000);assert(budget>=1000&&budget<=90000);
  const targets=(process.env.EXPLOSION_PROFILE_TARGETS??'50,80,0').split(',').map(Number);assert(targets.length>=1&&targets.length<=8&&targets.every(x=>Number.isInteger(x)&&x>=0&&x<=100));report.targets=[];
  const allStartedAt=Date.now();
  for(const percent of targets){
   if(await page.locator('#explode-panel').isHidden())await page.locator('#explode-toggle').click();
   const target={percent,startAt:await page.evaluate(()=>performance.now())},wallStart=Date.now();report.targets.push(target);
   await bounded(range.click({position:{x:percent===0?0:8+(rect.width-16)*percent/100,y:rect.height*.5}}),budget,'trusted slider click');
   target.actualInput=Number(await range.inputValue());assert.equal(target.actualInput,percent,'Native slider thumb geometry must yield the intended target');
   const remaining=Math.max(1,budget-(Date.now()-wallStart));
   try{await bounded(page.waitForFunction(percent=>{const state=window.viewerQA.state();return !state.busy&&Math.abs(state.explosion-percent/100)<1e-7;},percent,{timeout:remaining}),remaining+500,'explosion completion');target.completed=true;}
   catch(error){target.completed=false;target.completionError={message:error.message,code:error.code};}
   target.elapsedWallMs=Date.now()-wallStart;target.endAt=await bounded(page.evaluate(()=>performance.now()),5000,'end time');
   target.state=await bounded(page.evaluate(()=>window.viewerQA.state()),5000,'target state');target.display=await bounded(page.evaluate(()=>window.actualProbe.displaySamples()),10000,'display sample');
   target.dataset=await page.evaluate(()=>Object.fromEntries(Object.entries(document.documentElement.dataset).filter(([key])=>key.startsWith('explosion'))));
   target.actualDraws=await page.evaluate(({start,end})=>window.explosionPerformance.renders.filter(row=>row.at>=start&&row.at<=end),{start:target.startAt,end:target.endAt});
   const intermediate=target.actualDraws.filter(row=>row.sourceProgress.length===prepared.models.size&&row.sourceProgress.every(s=>typeof s.progress==='number')&&new Set(row.sourceProgress.map(s=>s.progress.toFixed(6))).size===1&&Math.abs(row.sourceProgress[0].progress-percent/100)>1e-5&&row.sourceProgress[0].progress>0);
   target.intermediateActualDraws=intermediate.length;
   assert(target.completed,'Actual federation must finish each target within the bounded budget');assert.equal(target.dataset.explosionAnimationState,'completed');assert(Number(target.dataset.explosionAnimationFrames)>=3,'Actual animation must advance on multiple frames');assert(target.intermediateActualDraws>=2,'Actual rendered source uniforms must show intermediate shared progress, not just endpoint RAF ticks');
   assert.equal(target.display.controller.preparationCount,1);assert.equal(target.display.controller.nativeEditRequests,0);assert.equal(target.display.layers.length,prepared.models.size);
   for(const layer of target.display.layers){assert.equal(layer.copiedShellVertexBytes,0);assert.equal(layer.sourceGeometryMutations,0);assert(layer.wireGeometryReads<=1,'Wire endpoints may be fetched at most once per source');const before=report.targets[0]?.display?.layers?.find(row=>row.modelId===layer.modelId);if(before)assert.equal(layer.wireGeometryReads,before.wireGeometryReads,'Repeated targets must reuse the first endpoint preparation');}
   for(const sample of target.display.samples)for(const field of ['min','max'])assert(distance(sample.moved[field],sample.base[field].map((n,i)=>n+sample.offset[i]*percent/100))<1e-5,'Display boxes must move by exactly the same source-owned shader offset');
   await page.screenshot({path:path.join(directory,'target-'+percent+'.png')});
   if(percent===80&&process.env.EXPLOSION_PROFILE_PICK!=='0'){
    const candidate=[...prepared.models].flatMap(([key,m])=>m.index.components.map(component=>({key,component}))).find(x=>['IFCCOLUMN','IFCBEAM'].includes(String(x.component.ifcClass).toUpperCase()));assert(candidate,'A real structural test component is required');
    const key=JSON.stringify([candidate.key,candidate.component.sourceStableId]);
    for(const sourceKey of prepared.models.keys())if(sourceKey!==candidate.key)await page.evaluate(modelKey=>window.viewerQA.command({type:'model.visibility',modelKey,visible:false}),sourceKey);
    await page.locator('#close-explode').click();if(await page.locator('#component-tree-panel').isHidden())await page.locator('#component-tree-toggle').click();
    await page.locator('#component-tree-search').fill(candidate.component.sourceStableId);const leaf=page.locator('#component-tree-list>li[data-stable-id='+JSON.stringify(key)+']');await leaf.locator('.component-tree-row__copy').click();
    await page.waitForFunction(({modelKey,rawId})=>{const selected=window.viewerQA.state().selection;return selected?.modelKey===modelKey&&selected.sourceLocalIds.includes(rawId);},{modelKey:candidate.key,rawId:candidate.component.localId});
    const selected=await page.evaluate(()=>window.viewerQA.state()),runtimeId=selected.selectedLocalIds[0];await page.locator('#component-tree-focus').click();
    const focusCenter=await page.evaluate(async id=>{const model=(globalThis.__PROFILE_FACTORIES__??[]).find(row=>row.kind==='geometry').object,box=(await model.getBoxes([id]))[0];return box.getCenter(new (globalThis.__ACTUAL_FRAME__.camera.position.constructor)()).toArray();},runtimeId);
    await page.waitForFunction(center=>Math.hypot(...window.viewerQA.state().view.target.map((n,i)=>n-center[i]))<1e-3,focusCenter);
    for(const close of ['#component-tree-close','#component-details-close'])if(await page.locator(close).isVisible())await page.locator(close).click();
    const point=await bounded(page.evaluate(id=>window.actualProbe.pointerCandidate(id),runtimeId),15000,'expanded face candidate');
    await page.mouse.click(point.x,point.y);await page.waitForFunction(({modelKey,rawId})=>{const selected=window.viewerQA.state().selection;return selected?.modelKey===modelKey&&selected.sourceLocalIds.includes(rawId);},{modelKey:candidate.key,rawId:candidate.component.localId});
    target.movedTrustedPick={sourceKey:candidate.key,sourceGuid:candidate.component.sourceStableId,sourceLocalId:candidate.component.localId,runtimeId,focusCenter,point,selection:(await page.evaluate(()=>window.viewerQA.state())).selection};
    await page.screenshot({path:path.join(directory,'expanded-trusted-pick.png')});
    for(const sourceKey of prepared.models.keys())if(sourceKey!==candidate.key)await page.evaluate(modelKey=>window.viewerQA.command({type:'model.visibility',modelKey,visible:true}),sourceKey);
    if(await page.locator('#component-details-close').isVisible())await page.locator('#component-details-close').click();
   }
  }
  report.elapsedWallMs=Date.now()-allStartedAt;report.completed=report.targets.every(target=>target.completed);
  report.finalState=await page.evaluate(()=>window.viewerQA.state());report.performance=await page.evaluate(()=>window.explosionPerformance);report.dataset=await page.evaluate(()=>Object.fromEntries(Object.entries(document.documentElement.dataset).filter(([key])=>key.startsWith('explosion'))));
  const perf=report.performance;report.summary={triggerAt:perf.triggerAt,events:perf.events.filter(e=>e.at>=perf.triggerAt),heartbeatCount:perf.heartbeats.length,maxHeartbeatGapMs:Math.max(0,...perf.heartbeats.map(x=>x.gap)),longTaskCount:perf.longTasks.length,maxLongTaskMs:Math.max(0,...perf.longTasks.map(x=>x.duration)),renderCount:perf.renders.length,maxRenderMs:Math.max(0,...perf.renders.map(x=>x.duration))};
  report.editorOperations=perf.events.filter(e=>e.phase.startsWith('sdk.editor.'));assert.equal(report.editorOperations.length,0,'Interactive input and release must not call native Editor at all');
  const finalSource=await page.evaluate(()=>window.actualProbe.snapshot());report.finalSourceObservation=finalSource;for(const source of finalSource.models){const before=report.initialObservation.models.find(row=>row.key===source.key);assert.deepEqual(source.objectPosition,before.objectPosition);assert.deepEqual(source.objectMatrix,before.objectMatrix);}
  report.paletteInputs=await page.locator('#color-list input[type=color]').evaluateAll(inputs=>inputs.map(input=>({label:input.getAttribute('aria-label'),value:input.value})));assert(report.paletteInputs.some(row=>row.value.toUpperCase()==='#58C91E'));assert(report.paletteInputs.some(row=>row.value.toUpperCase()==='#E000A8'));
  report.treeSwatches=await page.locator('.component-tree-swatch').evaluateAll(rows=>rows.map(element=>({label:element.getAttribute('aria-label'),fill:element.style.getPropertyValue('--component-swatch-fill')})));
  report.professionalColorSwatches=[];
  for(const check of [{pattern:/PIPESEGMENT|PIPEFITTING|FLOWSEGMENT|FLOWFITTING/,expected:'#58C91E'},{pattern:/CABLE|ELECTRIC|JUNCTIONBOX|OUTLET|LIGHTFIXTURE|SWITCHINGDEVICE/,expected:'#E000A8'}]){
   const candidate=[...prepared.models].flatMap(([key,m])=>m.index.components.map(component=>({key,component}))).find(row=>check.pattern.test(String(row.component.ifcClass).toUpperCase()));assert(candidate,'An actual professional component must support the swatch check');
   if(await page.locator('#component-tree-panel').isHidden())await page.locator('#component-tree-toggle').click();await page.locator('#component-tree-search').fill(candidate.component.sourceStableId);
   const key=JSON.stringify([candidate.key,candidate.component.sourceStableId]),swatch=page.locator('#component-tree-list>li[data-stable-id='+JSON.stringify(key)+'] .component-tree-swatch');
   await swatch.waitFor({state:'visible'});const value=await swatch.evaluate(element=>({label:element.getAttribute('aria-label'),fill:element.style.getPropertyValue('--component-swatch-fill')}));assert.equal(value.fill.toUpperCase(),check.expected);report.professionalColorSwatches.push({modelKey:candidate.key,ifcClass:candidate.component.ifcClass,sourceGuid:candidate.component.sourceStableId,expected:check.expected,...value});
  }
  await page.screenshot({path:path.join(directory,'professional-tree-colors.png')});
  const idleStart=await page.evaluate(()=>({at:performance.now(),drawCount:(globalThis.__PROFILE_RENDERS__??[]).length,view:window.viewerQA.state().view,fragmentUpdates:globalThis.__PROFILE_METRICS__.fragmentUpdates.length,sourceViewUpdates:globalThis.__PROFILE_METRICS__.sourceViewUpdates.length,resizeObserver:globalThis.__PROFILE_METRICS__.resizeObserver.length}));
  try{await page.waitForFunction(()=>document.querySelector('.viewer-fps')?.dataset.state==='idle',null,{timeout:15000});}finally{report.idleTrace=await page.evaluate(start=>({start,endAt:performance.now(),hud:{text:document.querySelector('.viewer-fps')?.textContent,state:document.querySelector('.viewer-fps')?.dataset.state},documentHidden:document.hidden,view:window.viewerQA.state().view,metrics:globalThis.__PROFILE_METRICS__,updateDiagnostics:globalThis.__PROFILE_UPDATE_DIAGNOSTICS__,drawCount:(globalThis.__PROFILE_RENDERS__??[]).length,recentDraws:(globalThis.__PROFILE_RENDERS__??[]).slice(-50),layerStats:(globalThis.__PROFILE_FACTORIES__??[]).filter(row=>row.kind==='layer').map(row=>({modelId:row.options.model.modelId,...row.object.stats}))}),idleStart);}
  report.idleFpsHud=report.idleTrace.hud;
  const idleDrawCount=await page.evaluate(()=>(globalThis.__PROFILE_RENDERS__??[]).length);await page.waitForTimeout(1500);report.idleQuiet=await page.evaluate(before=>({before,after:(globalThis.__PROFILE_RENDERS__??[]).length,hud:{text:document.querySelector('.viewer-fps')?.textContent,state:document.querySelector('.viewer-fps')?.dataset.state}}),idleDrawCount);assert.equal(report.idleQuiet.before,report.idleQuiet.after,'The FPS label timer must not keep redrawing a stationary model');assert.equal(report.idleQuiet.hud.state,'idle');

  await page.evaluate(()=>window.viewerQA.dispose());await page.waitForFunction(()=>window.viewerQA.state().disposed&&!document.querySelector('#stage'));report.disposal=await page.evaluate(()=>window.actualProbe.resources());assert.deepEqual(report.disposal,{registeredCount:0,canvases:0,overlays:0});

  assert.equal(report.pageErrors.length,0);assert.equal(report.consoleErrors.length,0);
  report.checkoutSourceAfterProfile=await sourceManifest(path.join(root,'packages/bim-viewer-runtime/src'));report.postBuildCheckoutChanged=JSON.stringify(report.checkoutSourceAfterProfile)!==JSON.stringify(report.sourceFilesAfterBuild);report.immutabilityBoundary='Private bundled HTTP assets are fixed after build; checkout edits after build are recorded separately and cannot modify the running bundle.';
  if(!report.completed)throw Error('Actual federation did not complete bounded explosion');assert.equal(report.pageErrors.length,0);assert.equal(report.consoleErrors.length,0);report.result='PASS';
 }catch(error){report.failure={message:error.message,stack:error.stack};if(page){report.finalState??=await bounded(page.evaluate(()=>window.viewerQA?.state()),3000,'failure state').catch(e=>({error:e.message}));report.performance??=await bounded(page.evaluate(()=>window.explosionPerformance),3000,'failure perf').catch(e=>({error:e.message}));report.failureLive=await bounded(page.evaluate(()=>({at:performance.now(),hud:{text:document.querySelector('.viewer-fps')?.textContent,state:document.querySelector('.viewer-fps')?.dataset.state},documentHidden:document.hidden,view:window.viewerQA.state().view,metrics:globalThis.__PROFILE_METRICS__,updateDiagnostics:globalThis.__PROFILE_UPDATE_DIAGNOSTICS__,recentDraws:(globalThis.__PROFILE_RENDERS__??[]).slice(-50)})),3000,'failure live').catch(e=>({error:e.message}));}}
 finally{
  await bounded(browser?.close()??Promise.resolve(),10000,'own browser close').catch(()=>{});await bounded(browserServer?.close()??Promise.resolve(),5000,'own browser server close').catch(()=>browserServer?.kill());report.browserClosed=true;
  await new Promise(resolve=>{if(server?.listening){server.close(resolve);server.closeAllConnections();}else resolve();});report.finishedAt=new Date().toISOString();await fs.writeFile(path.join(directory,'report.json'),jsonBytes(report));console.log(JSON.stringify({directory,result:report.result,completed:report.completed,elapsedWallMs:report.elapsedWallMs,failure:report.failure?.message,summary:report.summary}));if(report.result!=='PASS')process.exitCode=1;
 }
})().catch(error=>{console.error(error);process.exitCode=1;});
