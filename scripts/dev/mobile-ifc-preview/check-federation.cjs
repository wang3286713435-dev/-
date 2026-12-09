#!/usr/bin/env node
// Two independently converted synthetic IFCs in one shared Viewer document.
// Own Chrome for Testing only. No user profile/CDP attach, business model, or remote server.
const fs=require('node:fs/promises'),path=require('node:path'),os=require('node:os'),http=require('node:http');
const crypto=require('node:crypto'),assert=require('node:assert/strict');
const {createRequire}=require('node:module'),{pathToFileURL}=require('node:url');
const root=path.resolve(__dirname,'../../..');
const req=createRequire(path.join(root,'workers/bim-fragments-worker/viewer-preview/package.json'));
const {chromium}=require('playwright'),THREE=req('three');
const hash=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const jsonBytes=value=>Buffer.from(JSON.stringify(value,null,2)+'\n');
const frame=page=>page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
const distance=(a,b)=>Math.hypot(...a.map((value,index)=>value-b[index]));

async function sourceManifest(directory){
 const rows=[];
 for(const entry of (await fs.readdir(directory,{withFileTypes:true})).sort((a,b)=>a.name.localeCompare(b.name))){
  const file=path.join(directory,entry.name);
  if(entry.isDirectory())rows.push(...await sourceManifest(file));
  else rows.push({path:path.relative(root,file),sizeBytes:(await fs.stat(file)).size,sha256:hash(await fs.readFile(file))});
 }
 return rows;
}
function boundsOf(parts,three){
 const box=new three.Box3();
 for(const part of parts)for(let i=0;i<part.positions.length;i+=3)box.expandByPoint(new three.Vector3().fromArray(part.positions,i).applyMatrix4(part.transform));
 assert(!box.isEmpty(),'A real converted source must have nonempty geometry');
 return {min:box.min.toArray(),max:box.max.toArray(),center:box.getCenter(new three.Vector3()).toArray(),lengths:box.getSize(new three.Vector3()).toArray()};
}
async function fixtures(directory){
 const {createRealSdkGeometryFixture}=await import(pathToFileURL(path.join(root,'packages/bim-viewer-runtime/test/fixtures/exploded-picking-fixture.mjs')).href);
 const built=new Map();
 for(const config of [{key:'A',name:'专业甲',dimensions:[2,1,3],millimetres:false,expectedMeters:[2,1,3]},
   {key:'B',name:'专业乙',dimensions:[4000,1000,2000],millimetres:true,expectedMeters:[4,1,2],placementMeters:[20,0,0]}]){
  const initial=await createRealSdkGeometryFixture(config);let model=initial.model,bytes=initial.bytes,raw=initial.rawIfcBytes;
  try{
   const propertyMarker='IFC_SOURCE_PROPERTIES_'+config.key+(config.millimetres?'_MILLIMETRE':'_METRE');
   let modified=new TextDecoder().decode(raw);
   assert(modified.includes("'Fixture A',$,$,#9"));
   modified=modified.replace("'Fixture A',$,$,#9","'Fixture A','"+propertyMarker+"',$,#9");
   if(config.key==='B'){
    const replacement="#9=IFCLOCALPLACEMENT($,#91);\n#90=IFCCARTESIANPOINT((20000.,0.,0.));\n#91=IFCAXIS2PLACEMENT3D(#90,#4,#5);";
    assert(modified.includes('#9=IFCLOCALPLACEMENT($,#6);'));
    modified=modified.replace('#9=IFCLOCALPLACEMENT($,#6);',replacement).replace("'Fixture A'","'Federation B'");
    assert(modified.includes('#90=IFCCARTESIANPOINT((20000.,0.,0.));')&&modified.includes('.MILLI.'));
   }
   raw=new TextEncoder().encode(modified);
   const sdk=req('@thatopen/fragments'),sdkRequire=createRequire(req.resolve('@thatopen/fragments'));
   const importer=new sdk.IfcImporter();importer.wasm={path:path.dirname(sdkRequire.resolve('web-ifc/web-ifc-node.wasm'))+path.sep,absolute:true};
   bytes=await importer.process({id:'federation-source-'+config.key,raw:false,bytes:raw});
   initial.model.dispose();model=new sdk.SingleThreadedFragmentsModel('federation-source-'+config.key,bytes);
   const ids=await model.getItemsIdsWithGeometry(),guids=await model.getGuidsByLocalIds(ids),records=await model.getItemsData(ids),geometries=await model.getItemsGeometry(ids);
   assert.equal(ids.length,1);assert.equal(ids[0],16);assert.equal(guids.length,1);
   const actual=boundsOf(geometries[0],initial.three),expected=[...config.expectedMeters].sort((a,b)=>a-b);
   actual.lengths.slice().sort((a,b)=>a-b).forEach((value,index)=>assert(Math.abs(value-expected[index])<1e-4,'Pinned importer must independently normalize source dimensions to SI metres'));
   const componentRecords=ids.map((localId,index)=>({localId,sourceStableId:guids[index],ifcClass:records[index]._category.value,name:records[index].Name?.value??null}));
   assert(componentRecords.every((item,index)=>item.sourceStableId===records[index]._guid.value&&new TextDecoder().decode(raw).includes("'"+item.sourceStableId+"'")));
   assert(componentRecords.every(item=>typeof item.name==='string'&&item.name.length>0),'Property source markers must come from actual IFC Name attributes');
   assert(records.every(record=>record.Description?.value===propertyMarker),'Independent property marker must be present in the actual IFC conversion');
   const triangleCount=geometries.flat().reduce((sum,part)=>sum+(part.indices?.length??0)/3,0);
   const artifacts=new Map([
    ['model.frag',Buffer.from(bytes)],
    ['component-index.json',jsonBytes({schemaVersion:'bim-lw-component-index/1',sourceSystem:'IFC_GLOBAL_ID',components:componentRecords})],
    ['relations.json',jsonBytes({schemaVersion:'bim-lw-relations/1',spatialTree:[],relations:[]})],
    ['properties.json',jsonBytes({schemaVersion:'bim-lw-properties/1',records:componentRecords.map((item,index)=>({localId:item.localId,sourceStableId:item.sourceStableId,ifcType:item.ifcClass,
     attributes:Object.fromEntries(Object.entries(records[index]).filter(([key,value])=>!key.startsWith('_')&&value&&['string','number','boolean'].includes(typeof value.value)).map(([key,value])=>[key,value.value])),propertySets:[]}))})],
    ['model-metadata.json',jsonBytes({schemaVersion:'bim-lw-model-metadata/1',ifcSchema:'IFC4',componentCount:ids.length,geometricComponentCount:ids.length,triangleCount,
      lengthUnit:config.millimetres?'MILLI_METRE':'METRE',sourceLengthUnit:config.millimetres?'MILLI_METRE':'METRE',geometryCoordinateUnit:'METRE',geometryMetersPerUnit:1,
      geometryUnitEvidence:'Pinned IfcImporter SI conversion independently measured against this generated IFC profile and extrusion'})],
   ]);
   const slots=['FRAGMENTS_MODEL','COMPONENT_INDEX','RELATIONS','PROPERTIES','MODEL_METADATA'];
   const manifest={profile:'BIM_VIEW',publicationState:'CANDIDATE_UNBOUND',source:{checksum:hash(raw),sizeBytes:raw.byteLength,ifcSchema:'IFC4'},
    artifacts:[...artifacts].map(([file,data],index)=>({slot:slots[index],path:file,checksum:hash(data),sizeBytes:data.length}))};
   const manifestBytes=jsonBytes(manifest);artifacts.set('manifest.json',manifestBytes);
   const descriptor={key:config.key,name:config.name,discipline:config.key,fileName:'source-'+config.key.toLowerCase()+'.ifc',resourcePrefix:'/models/'+config.key,
    sourceSha256:hash(raw),manifestSha256:hash(manifestBytes),geometryUnit:{evidence:'CONVERTER_GEOMETRY_FRAME',symbol:'m',metersPerUnit:1,fragmentSha256:hash(bytes)}};
   assert(!artifacts.get('component-index.json').toString().includes(propertyMarker),'Property-only source marker must not be copied into component search/name data');
   const evidence={...config,sourceLocalIds:ids,sourceGuids:guids,sourceNames:componentRecords.map(item=>item.name),sourceDescriptions:records.map(record=>record.Description.value),sourceSha256:hash(raw),fragmentSha256:hash(bytes),convertedLocalBounds:actual,
    sourcePlacementEdit:config.key==='B'?{entity:'#9',original:'#9=IFCLOCALPLACEMENT($,#6);',replacement:'#9=IFCLOCALPLACEMENT($,#91);',point:'#90=IFCCARTESIANPOINT((20000.,0.,0.));',sourceUnit:'mm',physicalTranslationMeters:[20,0,0]}:null,
    boundary:'Source placement was changed in the generated IFC before real conversion; no scene/model placement is changed by this test to manufacture alignment.'};
   const target=path.join(directory,'models',config.key);await fs.mkdir(target,{recursive:true});await fs.writeFile(path.join(target,'source.ifc'),raw);
   for(const [file,data]of artifacts)await fs.writeFile(path.join(target,file),data);
   await fs.writeFile(path.join(target,'source-evidence.json'),jsonBytes(evidence));built.set(config.key,{descriptor,evidence,artifacts});
  }finally{model.dispose();}
 }
 assert.deepEqual(built.get('A').evidence.sourceLocalIds,built.get('B').evidence.sourceLocalIds,'The independent models must really collide on raw local IDs');
 assert.deepEqual(built.get('A').evidence.sourceGuids,built.get('B').evidence.sourceGuids,'The independent models must really collide on raw GUIDs');
 assert.notEqual(built.get('A').descriptor.sourceSha256,built.get('B').descriptor.sourceSha256);assert.notEqual(built.get('A').descriptor.geometryUnit.fragmentSha256,built.get('B').descriptor.geometryUnit.fragmentSha256);
 return built;
}

async function thinHost(input,output,built){
 const runtime=path.join(root,'packages/bim-viewer-runtime/src'),threeDir=path.dirname(req.resolve('three')),sdk=req.resolve('@thatopen/fragments').replace(/index\.cjs$/,'index.mjs');
 const threeObserver=path.join(input,'three-observation.mjs'),sdkObserver=path.join(input,'sdk-observation.mjs'),orbitObserver=path.join(input,'orbit-observation.mjs');
 await fs.writeFile(threeObserver,`export * from ${JSON.stringify(path.join(threeDir,'three.module.js'))};import {WebGLRenderer as Base} from ${JSON.stringify(path.join(threeDir,'three.module.js'))};export class WebGLRenderer extends Base{constructor(...args){super(...args);const render=this.render;this.render=(scene,camera)=>{if(this.domElement?.id==='stage')globalThis.__FEDERATION_QA_FRAME__={renderer:this,scene,camera};return render.call(this,scene,camera);};}}`);
 await fs.writeFile(sdkObserver,`export * from ${JSON.stringify(sdk)};import {FragmentsModels as Base} from ${JSON.stringify(sdk)};export class FragmentsModels extends Base{constructor(...args){super(...args);(globalThis.__FEDERATION_QA_MANAGERS__??=[]).push(this);const load=this.load;this.load=async(...values)=>{const bytes=values[0] instanceof Uint8Array?values[0]:new Uint8Array(values[0]);const sourceHash=[...new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))].map(v=>v.toString(16).padStart(2,'0')).join('');const model=await load.apply(this,values);const coordinationAtLoad={sourceHash,modelId:model.modelId,sourceCoordinates:await model.getCoordinates(),sourceCoordinationMatrix:(await model.getCoordinationMatrix()).toArray(),objectPosition:model.object.position.toArray(),managerBaseCoordinates:this.baseCoordinates==null?null:[...this.baseCoordinates]};(globalThis.__FEDERATION_QA_LOADS__??=[]).push({sourceHash,model,manager:this,coordinationAtLoad});return model;};}}`);
 const actualOrbit=path.resolve(threeDir,'../examples/jsm/controls/OrbitControls.js');
 await fs.writeFile(orbitObserver,`export * from ${JSON.stringify(actualOrbit)};import {OrbitControls as Base} from ${JSON.stringify(actualOrbit)};export class OrbitControls extends Base{constructor(...args){super(...args);globalThis.__FEDERATION_QA_ORBIT__=this;}}`);
 const identities=Object.fromEntries([...built].map(([key,value])=>[key,{hash:value.evidence.fragmentSha256,localId:value.evidence.sourceLocalIds[0]}]));
 await fs.writeFile(path.join(input,'index.html'),'<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><link rel="icon" href="data:,"><title>Private shared Viewer federation QA</title></head><body><div id="app"></div><script type="module" src="/entry.mjs"></script></body></html>');
 await fs.writeFile(path.join(input,'entry.mjs'),`
import * as THREE from 'three';import {LodMode} from '@thatopen/fragments';
import {mountViewer} from ${JSON.stringify(path.join(runtime,'main.js'))};
import {readDisplayedMaterialSnapshot} from ${JSON.stringify(path.join(runtime,'viewer-display-diagnostics.mjs'))};
const identities=${JSON.stringify(identities)},life=new AbortController(),events=[];
const handle=mountViewer({mode:'sample',sampleFederation:true,title:'多专业共享核心独立验收',workerPath:'/fragments-worker.mjs',signal:life.signal});
window.viewerQA={state:()=>handle.getState(),command:value=>handle.execute(value),capabilities:()=>handle.getCapabilities(),dispose:()=>life.abort()};
for(const type of ['pointerdown','pointerup','click'])document.addEventListener(type,event=>{if(events.length<2000&&event.target.id==='stage')events.push({type,pointerType:event.pointerType,isTrusted:event.isTrusted,x:event.clientX,y:event.clientY,time:performance.now()});},{capture:true});
const frame=()=>{const value=globalThis.__FEDERATION_QA_FRAME__;if(!value)throw Error('No actual Viewer frame observed');return value;};
const inScene=object=>{const scene=frame().scene;for(let node=object;node;node=node.parent)if(node===scene)return true;return false;};
const ancestorsVisible=object=>{for(let node=object;node;node=node.parent)if(node.visible===false)return false;return true;};
const member=key=>{const expected=identities[key],entry=(globalThis.__FEDERATION_QA_LOADS__??[]).slice().reverse().find(value=>value.sourceHash===expected.hash&&value.manager.models.list.get(value.model.modelId)===value.model);if(!entry)throw Error('No active actual source model for '+key);const deltas=[...entry.manager.models.list.values()].filter(model=>model.parentModelId===entry.model.modelId);if(deltas.length>1)throw Error('More than one active source delta');return {...entry,renderModel:deltas[0]??entry.model,localId:expected.localId};};
const exactBounds=async model=>{model.object.updateWorldMatrix(true,false);const parts=(await model.getItemsGeometry([16],0))[0],box=new THREE.Box3(),local=new THREE.Box3();let componentFrame=null,inverse=null;for(const part of parts){const world=new THREE.Matrix4().multiplyMatrices(model.object.matrixWorld,part.transform);if(!componentFrame){componentFrame=world.clone();inverse=world.clone().invert();}for(let i=0;i<part.positions.length;i+=3){const point=new THREE.Vector3().fromArray(part.positions,i).applyMatrix4(world);box.expandByPoint(point);local.expandByPoint(point.clone().applyMatrix4(inverse));}}return {min:box.min.toArray(),max:box.max.toArray(),center:box.getCenter(new THREE.Vector3()).toArray(),lengths:box.getSize(new THREE.Vector3()).toArray(),componentFrame:componentFrame.toArray(),localMin:local.min.toArray(),localMax:local.max.toArray()};};
const projected=point=>{const value=frame(),r=value.renderer.domElement.getBoundingClientRect(),p=new THREE.Vector3().fromArray(point).project(value.camera);return{x:r.x+(p.x+1)*r.width/2,y:r.y+(1-p.y)*r.height/2,z:p.z};};
window.federationProbe={
 events:()=>events.slice(),
 coordinateLoadEvidence:()=>({loads:(globalThis.__FEDERATION_QA_LOADS__??[]).map(entry=>entry.coordinationAtLoad),boundary:'Copied from the actual SDK immediately after successful load, before any Viewer validation or failure cleanup; source objects are never relocated by this observer.'}),
 async flush(){for(const manager of globalThis.__FEDERATION_QA_MANAGERS__??[]){await manager.update(true);await manager.models.forceUpdateFinish();}},
 async forceShells(){for(const key of Object.keys(identities))await member(key).renderModel.setLodMode(LodMode.ALL_VISIBLE);await this.flush();},
 async snapshot(){const value=frame();value.scene.updateMatrixWorld(true);value.camera.updateMatrixWorld(true);const models=[];
 for(const key of Object.keys(identities)){const source=member(key);models.push({key,baseModelId:source.model.modelId,renderModelId:source.renderModel.modelId,parentModelId:source.renderModel.parentModelId??null,inScene:inScene(source.model.object),ancestorsVisible:ancestorsVisible(source.renderModel.object),sourceCoordinates:await source.model.getCoordinates(),sourceCoordinationMatrix:(await source.model.getCoordinationMatrix()).toArray(),baseObjectPosition:source.model.object.position.toArray(),renderObjectPosition:source.renderModel.object.position.toArray(),baseObjectMatrix:source.model.object.matrixWorld.toArray(),baseBounds:await exactBounds(source.model),renderBounds:await exactBounds(source.renderModel),componentVisible:(await source.renderModel.getVisible([source.localId]))[0]});}
 const group=value.scene.getObjectByName('viewer-axis-dimensions'),lines=[];for(const axis of ['x','y','z']){const line=group?.getObjectByName('axis-dimension-'+axis);if(!line)continue;const position=line.geometry.getAttribute('position');const endpoints=[0,1].map(index=>new THREE.Vector3().fromBufferAttribute(position,index).applyMatrix4(line.matrixWorld).toArray());lines.push({axis,visible:group.visible&&line.visible,endpoints,length:new THREE.Vector3().fromArray(endpoints[0]).distanceTo(new THREE.Vector3().fromArray(endpoints[1]))});}
 const gl=value.renderer.getContext(),debug=gl.getExtension('WEBGL_debug_renderer_info');return{models,managerCount:(globalThis.__FEDERATION_QA_MANAGERS__??[]).length,registeredModelCount:(globalThis.__FEDERATION_QA_MANAGERS__??[]).reduce((sum,m)=>sum+m.models.list.size,0),lines,axisLabels:[...document.querySelectorAll('[data-axis-dimensions] [data-axis]')].map(e=>({axis:e.dataset.axis,text:e.textContent,hidden:e.hidden})),gpuRenderer:gl.getParameter(debug?debug.UNMASKED_RENDERER_WEBGL:gl.RENDERER),view:handle.getState().view};},
 async materials(){const rows=[];for(const key of Object.keys(identities)){const source=member(key);rows.push({key,ancestorsVisible:ancestorsVisible(source.renderModel.object),draw:await readDisplayedMaterialSnapshot({model:source.renderModel,localIds:[source.localId],geometryIds:new Set([source.localId])})});}return rows;},
 async point(key){const bounds=await exactBounds(member(key).renderModel);return{...projected(bounds.center),world:bounds.center};},
 async depthCamera(){const a=(await exactBounds(member('A').renderModel)).center,b=(await exactBounds(member('B').renderModel)).center,controls=globalThis.__FEDERATION_QA_ORBIT__,value=frame(),direction=new THREE.Vector3().fromArray(b).sub(new THREE.Vector3().fromArray(a)).normalize();if(!controls)throw Error('No observed public Orbit controls');controls.target.fromArray(a);value.camera.position.fromArray(b).addScaledVector(direction,10);controls.update();value.camera.updateMatrixWorld(true);await this.flush();return{source:'QA_PUBLIC_ORBIT_POSE_THEN_NATIVE_CANVAS_PICK',near:'B',far:'A',point:projected(a),view:handle.getState().view};},
 async pixels(points=[]){const value=frame();value.renderer.render(value.scene,value.camera);const gl=value.renderer.getContext(),size=value.renderer.getDrawingBufferSize(new THREE.Vector2()),bytes=new Uint8Array(size.x*size.y*4);gl.readPixels(0,0,size.x,size.y,gl.RGBA,gl.UNSIGNED_BYTE,bytes);if(gl.getError()!==gl.NO_ERROR)throw Error('Actual GPU readback failed');const r=value.renderer.domElement.getBoundingClientRect(),patches=points.map(point=>{const x=Math.round((point.x-r.x)*size.x/r.width),y=Math.round((r.height-point.y+r.y)*size.y/r.height),sum=[0,0,0];let count=0;for(let dy=-2;dy<=2;dy++)for(let dx=-2;dx<=2;dx++){const px=x+dx,py=y+dy;if(px<0||py<0||px>=size.x||py>=size.y)continue;const i=(py*size.x+px)*4;for(let c=0;c<3;c++)sum[c]+=bytes[i+c];count++;}return{point,meanRgb:sum.map(v=>v/count),count};});return{width:size.x,height:size.y,sha256:[...new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))].map(v=>v.toString(16).padStart(2,'0')).join(''),patches};},
 resources(){return{registeredModels:(globalThis.__FEDERATION_QA_MANAGERS__??[]).reduce((sum,m)=>sum+m.models.list.size,0),canvasCount:document.querySelectorAll('#stage').length,overlayCount:document.querySelectorAll('.viewer-tool-overlay,[data-axis-dimensions]').length};},
};`);
 const {build}=await import(pathToFileURL(req.resolve('vite')).href);
 await build({configFile:false,root:input,logLevel:'error',resolve:{alias:[
  {find:/^three\/examples\/jsm\/controls\/OrbitControls\.js$/,replacement:orbitObserver},
  {find:/^three$/,replacement:threeObserver},{find:/^three\/(.*)$/,replacement:path.resolve(threeDir,'..')+'/$1'},
  {find:/^@thatopen\/fragments$/,replacement:sdkObserver},
 ]},build:{target:'es2022',outDir:output,emptyOutDir:true}});
 await fs.copyFile(path.join(path.dirname(sdk),'Worker/worker.mjs'),path.join(output,'fragments-worker.mjs'));
}

async function runCase(browser,report,built,device,directory){
 const folder=path.join(directory,device.name);await fs.mkdir(folder);
 const context=await browser.newContext({viewport:device.viewport,isMobile:device.touch,hasTouch:device.touch,deviceScaleFactor:1});
 const page=await context.newPage();page.setDefaultTimeout(20000);const item={device,result:'FAIL',checks:[],states:[],snapshots:[],pageErrors:[],consoleErrors:[],assets:[]};report.scenarios.push(item);
 const pending=[];let phase='opening';
 page.on('pageerror',error=>item.pageErrors.push(error.message));page.on('console',message=>{if(message.type()==='error')item.consoleErrors.push(message.text());});
 page.on('response',response=>{if(new URL(response.url()).origin===new URL(report.url).origin&&/\.(?:m?js|css)$/.test(new URL(response.url()).pathname))pending.push(response.body().then(bytes=>item.assets.push({path:new URL(response.url()).pathname,sizeBytes:bytes.length,sha256:hash(bytes)})).catch(error=>item.assets.push({error:error.message})));});
 const state=async label=>{const value=await page.evaluate(()=>window.viewerQA.state());item.states.push({label,...value});return value;};
 const snapshot=async label=>{const value=await page.evaluate(()=>window.federationProbe.snapshot());item.snapshots.push({label,...value});return value;};
 const command=async value=>assert.notEqual(await page.evaluate(value=>window.viewerQA.command(value),value),false,JSON.stringify(value));
 const closeMenus=async()=>{
  for(const [panel,close]of [['#color-panel','#close-colors'],['#federation-panel','#close-federation'],['#section-menu','#close-sections'],['#explode-panel','#close-explode'],['#extra-tools','#close-tools'],['#component-details-panel','#component-details-close'],['#component-tree-panel','#component-tree-close']])if(await page.locator(panel).isVisible())await page.locator(close).click();
  await page.locator('#stage').focus();await page.keyboard.press('Escape');await frame(page);
 };
 const select=async key=>{await closeMenus();await page.evaluate(()=>window.federationProbe.flush());const point=await page.evaluate(key=>window.federationProbe.point(key),key),canvas=await page.locator('#stage').boundingBox();assert(point.x>canvas.x&&point.x<canvas.x+canvas.width&&point.y>canvas.y&&point.y<canvas.y+canvas.height,'Source point must project inside actual canvas');if(device.touch)await page.touchscreen.tap(point.x,point.y);else await page.mouse.click(point.x,point.y);await page.waitForFunction(key=>window.viewerQA.state().selection?.modelKey===key,key);const selected=await state('selected-'+key);assert.deepEqual(selected.selection.sourceLocalIds,built.get(key).evidence.sourceLocalIds);assert.equal(selected.selection.sourceStableId,built.get(key).evidence.sourceGuids[0]);return selected;};
 const assertProperties=async key=>{
  const expected=built.get(key).evidence.sourceDescriptions[0];
  await page.waitForFunction(expected=>document.querySelector('#component-details-panel').getAttribute('aria-busy')==='false'&&[...document.querySelectorAll('#component-details-content dt')].some(element=>element.textContent==='Description'&&element.nextElementSibling?.textContent.trim()===expected),expected);
  assert.equal(await page.locator('#component-details-status').innerText(),'','A successful detail must be resolved without a property loading/error/null message');
  assert(await page.locator('#component-detail-retry').isHidden(),'A property-source read must not silently succeed with the error retry control visible');
  const propertyName=await page.locator('#component-details-content dt').filter({hasText:/^Name$/}).evaluate(element=>element.nextElementSibling.textContent.trim());
  assert.equal(propertyName,built.get(key).evidence.sourceNames[0]);
  const text=await page.locator('#component-details-content').innerText();assert(text.includes(built.get(key).evidence.sourceGuids[0]));assert(!text.includes(JSON.stringify([key,built.get(key).evidence.sourceGuids[0]])),'Internal namespaced key must never be displayed as source GUID');
  const artifact=built.get(key).artifacts.get('properties.json'),request=report.requests.find(request=>request.path==='models/'+key+'/assets/properties.json'&&request.sha256===hash(artifact));assert(request,'Actual source properties bytes must be fetched from the selected source path');
  (item.propertyReads??=[]).push({key,propertyName,propertyOnlyDescription:expected,sourceRequest:request});
 };
 const closeTool=async(kind)=>{const value=await state('before-close-'+kind),tool=value.tools.find(entry=>entry.kind===kind);assert(tool,'Expected active '+kind);const button=page.locator('[data-tool-id='+JSON.stringify(tool.id)+'] .viewer-tool-overlay__close');if(device.touch)await button.tap();else await button.click();await page.waitForFunction(id=>!window.viewerQA.state().tools.some(tool=>tool.id===id),tool.id);await page.evaluate(()=>window.federationProbe.flush());};
 const assertDimension=(value,key)=>{assert.equal(value.lines.length,3);const actual=value.lines.map(line=>line.length).sort((a,b)=>a-b),expected=[...built.get(key).evidence.expectedMeters].sort((a,b)=>a-b);actual.forEach((length,index)=>assert(Math.abs(length-expected[index])<1e-3,'Dimensions must belong to selected source '+key));const source=value.models.find(model=>model.key===key),geometry=source.renderBounds,inverse=new THREE.Matrix4().fromArray(geometry.componentFrame).invert();
  for(const [axisIndex,axis]of ['x','y','z'].entries()){
   const line=value.lines.find(line=>line.axis===axis),expected=[geometry.localMin,geometry.localMin.map((coordinate,index)=>index===axisIndex?geometry.localMax[index]:coordinate)];
   line.endpoints.forEach((point,index)=>assert(distance(new THREE.Vector3().fromArray(point).applyMatrix4(inverse).toArray(),expected[index])<1e-5,'Dimension endpoints must follow the actual source frame and explosion displacement'));
  }};
 try{
  await page.goto(report.url,{waitUntil:'domcontentloaded'});await page.waitForFunction(()=>window.viewerQA?.state().ready||document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:180000});
  assert.equal((await state('ready')).ready,true,await page.locator('#progress').innerText());await closeMenus();await command({type:'view.fit'});await page.waitForTimeout(500);
  // Only the tiny synthetic fixtures request public SDK ALL_VISIBLE for material/GPU evidence.
  // This does not change production LOD, geometry quality, or claim mobile performance.
  await page.evaluate(()=>window.federationProbe.forceShells());const initial=await snapshot('both-sources');
  assert.equal(initial.managerCount,1);assert.equal(initial.models.length,2);assert(initial.models.every(model=>model.inScene&&model.ancestorsVisible));assert(initial.registeredModelCount>=2);
  assert.match(initial.gpuRenderer,/Metal/i);assert(!/software|swiftshader/i.test(initial.gpuRenderer));
  assert(Math.abs(initial.models.find(model=>model.key==='B').baseBounds.center[0]-initial.models.find(model=>model.key==='A').baseBounds.center[0]-20)<1e-3,'Shared coordinates must restore the actual 20m IFC source placement');
  const ready=await state('both-registered');assert.equal(ready.models.filter(model=>model.status==='ready').length,2);assert(ready.models.every(model=>model.visible));
  item.checks.push('two separate real converted IFCs coexist in one manager and restore 20m source placement across metre/mm source units');
  phase='source-identity-properties';const ids={};
  for(const key of ['A','B']){
   const selected=await select(key);ids[key]=selected.selectedLocalIds[0];assert.equal(selected.selectedLocalIds.length,1);
   await assertProperties(key);
   if(device.touch){await page.locator('#component-details-drag-handle').tap();assert.equal(await page.locator('#component-details-drag-handle').getAttribute('aria-expanded'),'true');const bounds=await page.locator('#component-details-panel').boundingBox(),workspace=await page.locator('#viewer-workspace').boundingBox();assert(bounds.height<=workspace.height*.705+2);assert((await page.locator('#component-details-summary-meta').innerText()).includes(built.get(key).descriptor.name));}
   await page.screenshot({path:path.join(folder,'source-'+key+'-properties.png')});
   await closeMenus();await command({type:'tool.activate',kind:'dimensions'});await frame(page);assertDimension(await snapshot('dimensions-'+key),key);await closeTool('dimensions');
  }
  assert.notEqual(ids.A,ids.B,'equal raw IDs and GUIDs require distinct runtime IDs');item.runtimeIds=ids;item.checks.push('actual canvas picks and property/dimension reads remain isolated for identical raw localId and GUID');
  phase='late-source-properties';
  let releaseLate,sourceResponse,lateReply,lateTimeout;const release=new Promise(resolve=>{releaseLate=resolve;}),received=new Promise(resolve=>{sourceResponse=resolve;});
  const routePattern='**/models/A/assets/properties.json',routeHandler=async route=>{try{const response=await route.fetch();sourceResponse({url:response.url(),status:response.status()});await release;await route.fulfill({response});lateReply='DELIVERED';}catch(error){lateReply=error.message;sourceResponse({error:error.message});}};
  await page.route(routePattern,routeHandler);
  try{
   await select('A');const response=await Promise.race([received,new Promise((_,reject)=>{lateTimeout=setTimeout(()=>reject(Error('No intercepted real source A property response')),20000);})]);clearTimeout(lateTimeout);assert.equal(response.status,200);
   await select('B');await assertProperties('B');releaseLate();await page.waitForTimeout(350);await assertProperties('B');assert.equal((await state('after-late-A-response')).selection.modelKey,'B');
   item.lateSourceProperties={heldSource:'A',selectedSource:'B',actualResponse:response,completion:lateReply??'CANCELLED_OR_PENDING',boundary:'Only a real source-A HTTP properties response is delayed in the private browser route; property content and Viewer/worker code are unchanged.'};
  }finally{clearTimeout(lateTimeout);releaseLate();await page.unroute(routePattern,routeHandler);}
  item.checks.push('a late real source-A property response cannot overwrite source-B property-only Description after a new source pick');
  phase='source-tree';await closeMenus();if(await page.locator('#component-tree-panel').isHidden())await page.locator('#component-tree-toggle').click();
  assert.equal(await page.locator('#component-tree-list > li[data-group-kind="model"]').count(),2);
  const treeRoot=page.locator('#component-tree-list > li[data-group-kind="model"]').first();await treeRoot.locator('.component-tree-row__copy').click();assert(await page.locator('#component-tree-list > li[data-group-kind="category"]').count());
  await page.locator('#component-tree-search').fill(built.get('A').evidence.sourceGuids[0]);await page.waitForFunction(()=>document.querySelectorAll('#component-tree-list>li[data-stable-id]').length===2);
  const treeLeaves=await page.locator('#component-tree-list>li[data-stable-id]').evaluateAll(rows=>rows.map(row=>row.dataset.stableId));assert.deepEqual(new Set(treeLeaves),new Set(['A','B'].map(key=>JSON.stringify([key,built.get(key).evidence.sourceGuids[0]]))));
  await page.screenshot({path:path.join(folder,'source-scoped-tree.png')});item.checks.push('tree groups model → category → type → component and same-GUID global search keeps both source paths');
  phase='manual-and-model-visibility';await select('A');await command({type:'tool.activate',kind:'hide'});let visibility=await snapshot('A-component-hidden');assert.equal(visibility.models.find(model=>model.key==='A').componentVisible,false);assert.equal(visibility.models.find(model=>model.key==='B').componentVisible,true);
  await command({type:'model.visibility',modelKey:'A',visible:false});await command({type:'model.visibility',modelKey:'A',visible:true});visibility=await snapshot('A-model-shown-again');assert.equal(visibility.models.find(model=>model.key==='A').componentVisible,false,'model show cannot clear component hidden owner');assert.equal(visibility.models.find(model=>model.key==='B').componentVisible,true);await closeTool('hide');
  item.checks.push('component hiding is source-scoped and survives whole-model visibility off/on until its own X');
  phase='nearest-source-pick';await closeMenus();const depth=await page.evaluate(()=>window.federationProbe.depthCamera());await frame(page);
  if(device.touch)await page.touchscreen.tap(depth.point.x,depth.point.y);else await page.mouse.click(depth.point.x,depth.point.y);await page.waitForFunction(()=>window.viewerQA.state().selection?.modelKey==='B');
  await closeMenus();await command({type:'model.visibility',modelKey:'B',visible:false});await frame(page);const hiddenView=(await state('near-model-hidden-fixed-ray')).view;for(const field of ['position','target','up'])assert(distance(hiddenView[field],depth.view[field])<1e-8,'Visibility must preserve the same camera ray');
  if(device.touch)await page.touchscreen.tap(depth.point.x,depth.point.y);else await page.mouse.click(depth.point.x,depth.point.y);await page.waitForFunction(()=>window.viewerQA.state().selection?.modelKey==='A');
  item.nearestPick={...depth,nearSelected:'B',afterNearHidden:'A'};await command({type:'model.visibility',modelKey:'B',visible:true});await closeMenus();await command({type:'view.fit'});await page.waitForTimeout(500);
  item.checks.push('one overlapping screen ray picks nearer B; hiding B makes the same trusted pointer select farther A');
  phase='cross-source-isolation';await select('A');await closeMenus();await command({type:'tool.activate',kind:'dimensions'});await command({type:'tool.activate',kind:'isolate'});await page.evaluate(()=>window.federationProbe.forceShells());
  const isolated=await page.evaluate(()=>window.federationProbe.materials());item.isolatedMaterials=isolated;
  for(const member of isolated){const shells=member.draw.samples.filter(sample=>!sample.lodGeometry);assert(shells.length>0,'Must observe actual Shell draw material for '+member.key);assert(shells.every(sample=>Math.abs(sample.opacity-(member.key==='A'?.72:.06))<1e-6));assert(member.draw.items.every(item=>item.visible));}
  await closeTool('isolate');const restored=await page.evaluate(()=>window.federationProbe.materials());item.restoredMaterials=restored;for(const member of restored){const shells=member.draw.samples.filter(sample=>!sample.lodGeometry);assert(shells.length>0&&shells.every(sample=>Math.abs(sample.opacity-.72)<1e-6));}
  assert((await state('isolation-closed')).tools.some(tool=>tool.kind==='dimensions'));await closeTool('dimensions');item.checks.push('isolation fades the other source without hiding it; its own X restores both source alpha while dimensions survive');
  phase='whole-federation-section';await closeMenus();await command({type:'view.fit'});await page.waitForTimeout(500);await select('A');await closeMenus();
  const points=await Promise.all(['A','B'].map(key=>page.evaluate(key=>window.federationProbe.point(key),key))),before=await page.evaluate(points=>window.federationProbe.pixels(points),points);
  await command({type:'section.add',kind:'x'});let section=(await state('section-created')).sections.find(section=>section.kind==='plane');assert(section);await command({type:'section.helpers',id:section.id,visible:false});
  const span=Math.max(1,section.controls.max-section.controls.min);await command({type:'section.move',id:section.id,value:section.controls.max+span*2});await page.evaluate(()=>window.federationProbe.flush());await closeMenus();
  const clipped=await page.evaluate(points=>window.federationProbe.pixels(points),points);const rgbDistances=before.patches.map((patch,index)=>distance(patch.meanRgb,clipped.patches[index].meanRgb));assert(rgbDistances.every(value=>value>5),'Both source control patches must change when the shared section clips everything');
  const movedSection=(await state('section-moved-outside-both-sources')).sections.find(candidate=>candidate.id===section.id);assert(movedSection);
  for(const point of points){
   assert(point.world.reduce((sum,value,index)=>sum+(value-movedSection.position[index])*movedSection.normal[index],0)<-1e-3,'Each sampled source point must be on the discarded side of the actual shared section');
   const pickCount=await page.evaluate(()=>Number(document.documentElement.dataset.selectionSampleCount??0));
   if(device.touch)await page.touchscreen.tap(point.x,point.y);else await page.mouse.click(point.x,point.y);
   // The real click awaits a clipping drain and asynchronous SDK raycasts. Its
   // existing accepted-pick counter advances only after selection/clear finishes.
   await page.waitForFunction(count=>Number(document.documentElement.dataset.selectionSampleCount??0)>count,pickCount);
   assert.deepEqual((await state('clipped-native-pick')).selectedLocalIds,[]);
  }
  const close=page.locator('[data-tool-id='+JSON.stringify(section.id)+'] .viewer-tool-overlay__close');if(device.touch)await close.tap();else await close.click();await page.waitForFunction(()=>window.viewerQA.state().sections.length===0);await page.evaluate(()=>window.federationProbe.flush());
  // Match the original selected-A state before comparing pixels; clipped pointer
  // misses intentionally cleared selection, so a base-vs-highlight diff is not a clip regression.
  await select('A');await closeMenus();
  const unclipped=await page.evaluate(points=>window.federationProbe.pixels(points),points);assert(unclipped.patches.every((patch,index)=>distance(patch.meanRgb,before.patches[index].meanRgb)<5),'Own section X restores actual model pixels');
  item.sectionPixels={before,clipped,unclipped,rgbDistances};await select('B');await closeMenus();item.checks.push('one scene section clips both source pixel patches and both native picks; its X restores the original pixels and source pick');
  phase='shared-explosion';await command({type:'tool.activate',kind:'dimensions'});const explosionInitial=await snapshot('explosion-original');
  if(await page.locator('#explode-panel').isHidden())await page.locator('#explode-toggle').click();
  for(const percent of [50,0]){
   await page.locator('#explode').evaluate((range,percent)=>{range.value=String(percent);range.dispatchEvent(new Event('input',{bubbles:true}));range.dispatchEvent(new Event('change',{bubbles:true}));},percent);
   await page.waitForFunction(percent=>Math.abs(window.viewerQA.state().explosion-percent/100)<1e-8&&!window.viewerQA.state().busy,percent,{timeout:90000});await page.evaluate(()=>window.federationProbe.forceShells());
   const value=await snapshot('explosion-'+percent);assertDimension(value,'B');assert.equal((await state('explosion-source-'+percent)).selection.modelKey,'B');
   if(percent===50){
    const min=explosionInitial.models[0].baseBounds.min.slice(),max=explosionInitial.models[0].baseBounds.max.slice();for(const source of explosionInitial.models)for(let i=0;i<3;i++){min[i]=Math.min(min[i],source.baseBounds.min[i]);max[i]=Math.max(max[i],source.baseBounds.max[i]);}
    const center=min.map((v,i)=>(v+max[i])/2),expectedDistance=Math.hypot(...max.map((v,i)=>v-min[i]))*.14*.5;item.explosionPlan={center,expectedDistance,shifts:[]};
    for(const source of value.models){const original=explosionInitial.models.find(candidate=>candidate.key===source.key),shift=source.renderBounds.center.map((v,i)=>v-original.baseBounds.center[i]),direction=original.baseBounds.center.map((v,i)=>v-center[i]),length=Math.hypot(...shift),dot=shift.reduce((sum,v,i)=>sum+v*direction[i],0)/(length*Math.hypot(...direction));assert(Math.abs(length-expectedDistance)<1e-3&&dot>.999,'Each source uses the same federation reference center/distance');item.explosionPlan.shifts.push({key:source.key,shift,length,dot});}
    item.animation=await page.evaluate(()=>Object.fromEntries(['explosionAnimationState','explosionAnimationFrames','explosionAnimationDurationMs','explosionAnimationTimelineMs','explosionAnimationRestored','explosionAnimationPresentation'].map(key=>[key,document.documentElement.dataset[key]??null])));assert.equal(item.animation.explosionAnimationState,'completed');assert(Number(item.animation.explosionAnimationFrames)>0);assert.equal(item.animation.explosionAnimationRestored,'true');
   }else for(const source of value.models)assert(distance(source.renderBounds.center,explosionInitial.models.find(candidate=>candidate.key===source.key).baseBounds.center)<1e-4,'Zero restores each original source placement');
  }
  await closeMenus();await closeTool('dimensions');item.checks.push('0/50/0 explosion uses common center/distance across both source editors, renders an animation, preserves source B dimensions and returns both original placements');
  phase='responsive';await page.locator('#federation-toggle').click();assert(await page.locator('#federation-panel').isVisible());assert.equal(await page.locator('#federation-panel input[type=checkbox]').count(),2);assert.equal(await page.evaluate(()=>Math.max(0,document.documentElement.scrollWidth-innerWidth)),0);
  for(const key of ['A','B']){const checkbox=page.getByRole('checkbox',{name:'显示'+built.get(key).descriptor.name,exact:true});assert(await checkbox.isChecked());}
  const toggleLabel='显示'+built.get('A').descriptor.name,uiToggle=page.getByRole('checkbox',{name:toggleLabel,exact:true});
  const waitToggle=checked=>page.waitForFunction(({label,checked})=>{const input=[...document.querySelectorAll('#federation-panel input[type=checkbox]')].find(input=>input.getAttribute('aria-label')===label);return input&&!input.disabled&&input.checked===checked;},{label:toggleLabel,checked});
  // The panel shows the acknowledged member state while its asynchronous
  // visibility operation is pending. Wait for the real command and final UI,
  // rather than Playwright's synchronous post-click checkbox-state requirement.
  await uiToggle.click();await page.waitForFunction(()=>window.viewerQA.state().models.find(model=>model.key==='A').visible===false);await waitToggle(false);assert((await state('ui-toggle-A-off')).models.find(model=>model.key==='B').visible);
  await uiToggle.click();await page.waitForFunction(()=>window.viewerQA.state().models.find(model=>model.key==='A').visible===true);await waitToggle(true);
  if(device.touch){const panel=await page.locator('#federation-panel').boundingBox(),workspace=await page.locator('#viewer-workspace').boundingBox();assert(panel.y+panel.height<=workspace.y+workspace.height+1);await page.screenshot({path:path.join(folder,'phone-model-panel.png')});await page.setViewportSize({width:844,height:390});await frame(page);assert.equal(await page.evaluate(()=>Math.max(0,document.documentElement.scrollWidth-innerWidth)),0);}
  await page.screenshot({path:path.join(folder,'final-layout.png')});item.checks.push('model panel has two independent visible toggles and phone portrait/landscape avoids page overflow');
  phase='abort';await page.evaluate(()=>window.viewerQA.dispose());await page.waitForFunction(()=>window.viewerQA.state().disposed&&!document.querySelector('#stage'));const disposed=await state('disposed');assert.equal(disposed.tools.length,0);assert.equal(disposed.sections.length,0);item.resources=await page.evaluate(()=>window.federationProbe.resources());assert.equal(item.resources.registeredModels,0);assert.equal(item.resources.canvasCount,0);assert.equal(item.resources.overlayCount,0);
  item.checks.push('host abort disposes both source models, canvas, overlays and section/dimension tools');assert.equal(item.pageErrors.length,0,item.pageErrors.join('\n'));assert.equal(item.consoleErrors.length,0,item.consoleErrors.join('\n'));item.result='PASS';
 }catch(error){item.failure={phase,message:error.message,stack:error.stack};item.failureState=await page.evaluate(()=>window.viewerQA?.state()).catch(()=>null);item.failureStatus=await page.locator('#status').innerText().catch(()=>null);item.coordinateLoadEvidence=await page.evaluate(()=>window.federationProbe?.coordinateLoadEvidence()).catch(()=>null);item.failureSnapshot=await page.evaluate(()=>window.federationProbe?.snapshot()).catch(()=>null);await page.screenshot({path:path.join(folder,'failure.png'),fullPage:true}).catch(()=>{});report.findings.push({phase,device:device.name,symptom:error.message,rootCause:null,genericFix:null,status:'NEEDS_DIAGNOSIS',boundary:'Observation only; this script does not infer a cause or claim a fix from a failing assertion.'});}
 finally{item.pointerEvents=await page.evaluate(()=>window.federationProbe?.events()).catch(()=>[]);await Promise.all(pending);await context.close();await fs.writeFile(path.join(folder,'report.json'),jsonBytes(item));console.log(JSON.stringify({device:device.name,result:item.result,phase:item.failure?.phase,failure:item.failure?.message}));}
 return item;
}

(async()=>{
 const parent=process.env.FEDERATION_QA_DIR||os.tmpdir();await fs.mkdir(parent,{recursive:true});const directory=await fs.realpath(await fs.mkdtemp(path.join(parent,'viewer-federation-'))),input=path.join(directory,'host'),output=path.join(directory,'build');await fs.mkdir(input);
 const report={schemaVersion:'viewer-federation-browser-qa/1',scope:'TWO_SIMULTANEOUS_INDEPENDENT_IFC_WITH_REAL_SOURCE_PLACEMENT_AND_COLLIDING_IDENTITIES',directory,startedAt:new Date().toISOString(),result:'FAIL',models:[],scenarios:[],requests:[],findings:[],sourceFiles:[],
  boundary:'Own Chrome for Testing Metal browser with mouse and touch emulation; no physical phone, production publication, smoothness or performance claim.',
  cameraEvidencePolicy:'Nearest-depth picking uses a recorded public OrbitControls pose in the private QA host followed by actual trusted canvas pointer input; source objects are never repositioned by the probe.',
  materialEvidencePolicy:'Only the two tiny synthetic models request public ALL_VISIBLE through the private probe for actual Shell material evidence. Product LOD policy and source geometry are unchanged.',
  genericRegressions:['Source-local IDs and GUIDs are not globally unique across independent exports.','IfcImporter per-file coordinate-to-origin must be reconciled in a common frame, including different source length units.','Component visibility ownership is separate from whole-member visibility.','Selection, attributes, dimensions, isolation, clipping and native Editor state must all preserve source identity.']};
 let server,browser;
 try{
  const runtime=path.join(root,'packages/bim-viewer-runtime/src');report.sourceFiles=await sourceManifest(runtime);report.sourceFiles.push({path:'packages/bim-viewer-runtime/package.json',sizeBytes:(await fs.stat(path.join(root,'packages/bim-viewer-runtime/package.json'))).size,sha256:hash(await fs.readFile(path.join(root,'packages/bim-viewer-runtime/package.json')))});
  for(const file of [__filename,path.join(root,'packages/bim-viewer-runtime/test/fixtures/exploded-picking-fixture.mjs')])report.sourceFiles.push({path:path.relative(root,file),sizeBytes:(await fs.stat(file)).size,sha256:hash(await fs.readFile(file))});
  await fs.writeFile(path.join(directory,'check-federation.cjs'),await fs.readFile(__filename));
  const built=await fixtures(directory);report.models=[...built.values()].map(value=>value.evidence);
  const catalog=jsonBytes({schemaVersion:'bim-viewer-federation-preview/1',publicationState:'LOCAL_PREVIEW_ONLY',coordinateSystemKey:'SYNTHETIC_IFC_SOURCE_FRAME_SI',members:[...built.values()].map(value=>value.descriptor)});await fs.writeFile(path.join(directory,'federation.json'),catalog);
  await thinHost(input,output,built);assert.deepEqual(await sourceManifest(runtime),report.sourceFiles.filter(file=>file.path.startsWith('packages/bim-viewer-runtime/src/')),'Runtime sources must remain frozen during build');
  report.builtFiles=await sourceManifest(output);
  server=http.createServer(async(request,response)=>{try{
   const relative=decodeURIComponent(new URL(request.url,'http://localhost').pathname).replace(/^\//,'')||'index.html';let bytes;
   if(relative==='assets/federation.json')bytes=catalog;
   else if(/^models\/[AB]\/assets\/(manifest\.json|model\.frag|component-index\.json|relations\.json|properties\.json|model-metadata\.json)$/.test(relative)){const [,key,,file]=relative.split('/');bytes=built.get(key).artifacts.get(file);}
   else{const file=path.resolve(output,relative);assert(file.startsWith(output+path.sep),'Path outside private build');bytes=await fs.readFile(file);}
   report.requests.push({path:relative,sizeBytes:bytes.length,sha256:hash(bytes)});response.setHeader('Content-Type',relative.endsWith('.html')?'text/html; charset=utf-8':relative.endsWith('.css')?'text/css':/\.(?:m?js)$/.test(relative)?'text/javascript':relative.endsWith('.json')?'application/json':'application/octet-stream');response.setHeader('Cache-Control','no-store');response.end(bytes);
  }catch{response.statusCode=404;response.end();}});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));report.url='http://127.0.0.1:'+server.address().port+'/';
  const executablePath=chromium.executablePath();browser=await chromium.launch({executablePath,headless:true,args:['--use-angle=metal']});report.browser={executablePath,version:browser.version(),args:['--use-angle=metal'],ownership:'OWN_LAUNCHED_CFT_NO_EXTERNAL_BROWSER_ATTACH'};
  const devices=[{name:'desktop',viewport:{width:1280,height:900},touch:false},{name:'phone',viewport:{width:390,height:844},touch:true}];
  const selected=process.env.FEDERATION_QA_DEVICES?.split(',');if(selected)assert(selected.every(name=>devices.some(device=>device.name===name)),'Unknown FEDERATION_QA_DEVICES case');
  for(const device of devices.filter(device=>!selected||selected.includes(device.name)))await runCase(browser,report,built,device,directory);
  assert.deepEqual(await sourceManifest(runtime),report.sourceFiles.filter(file=>file.path.startsWith('packages/bim-viewer-runtime/src/')),'Runtime sources must remain frozen through every scenario');
  for(const key of ['A','B'])assert(report.requests.some(request=>request.path==='models/'+key+'/assets/model.frag'&&request.sha256===built.get(key).evidence.fragmentSha256),'Both independent source fragment bytes must actually be requested');
  assert(report.scenarios.length>0&&report.scenarios.every(scenario=>scenario.result==='PASS'),'One or more simultaneous-federation scenarios failed');report.result='PASS';
 }catch(error){report.failure=error.stack;}
 finally{await browser?.close();await new Promise(resolve=>{if(server?.listening){server.close(resolve);server.closeAllConnections();}else resolve();});report.finishedAt=new Date().toISOString();await fs.writeFile(path.join(directory,'report.json'),jsonBytes(report));console.log(JSON.stringify({directory,result:report.result,scenarios:report.scenarios.map(item=>({device:item.device.name,result:item.result,failure:item.failure})),failure:report.failure}));if(report.result!=='PASS')process.exitCode=1;}
})().catch(error=>{console.error(error);process.exitCode=1;});
