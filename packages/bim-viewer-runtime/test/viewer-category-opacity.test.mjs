import test from 'node:test';
import assert from 'node:assert/strict';
import {resolveViewerStyle,resolveStoredViewerStyle,DEFAULT_PALETTE} from '../src/viewer-colors.mjs';

test('category and highlight opacity preferences are independent, bounded and compatible with existing overall opacity',()=>{
 const old=resolveStoredViewerStyle({opacity:.8,paletteVersion:3});
 assert.equal(old.opacity,.8);assert.equal(old.selectionOpacity,1);
 assert.deepEqual(old.categoryOpacity,Object.fromEntries(Object.keys(DEFAULT_PALETTE).map(k=>[k,1])));
 const value=resolveViewerStyle({...old,categoryOpacity:{PIPE:.5,DUCT:0,ELECTRICAL:'0.3',UNKNOWN:.4},selectionOpacity:.6});
 assert.equal(value.categoryOpacity.PIPE,.5);assert.equal(value.categoryOpacity.DUCT,0);assert.equal(value.categoryOpacity.ELECTRICAL,1);
 assert(!Object.hasOwn(value.categoryOpacity,'UNKNOWN'));assert.equal(value.selectionOpacity,.6);assert.equal(value.opacity,.8);
 for(const invalid of [-1,2,NaN,Infinity,'0.5',null])assert.equal(resolveViewerStyle({selectionOpacity:invalid}).selectionOpacity,1);
 assert.equal(resolveStoredViewerStyle(JSON.parse(JSON.stringify(value))).categoryOpacity.PIPE,.5);
});

test('one shared rule composes overall ceiling, category, highlight and isolation without coupling equal RGB colors',async()=>{
 const colors=await import('../src/viewer-colors.mjs');
 assert.equal(typeof colors.resolveItemDisplayOpacity,'function');
 const style=resolveViewerStyle({opacity:.8,palette:{PIPE:'#1677FF',DUCT:'#1677FF'},categoryOpacity:{PIPE:.5,DUCT:0},selectionOpacity:.7});
 assert.equal(colors.resolveItemDisplayOpacity(style,'PIPE'),.5);assert.equal(colors.resolveItemDisplayOpacity(style,'DUCT'),0);
 assert.equal(colors.resolveItemDisplayOpacity(style,'PIPE',{selected:true}),.7);
 assert.equal(colors.resolveItemDisplayOpacity(style,'PIPE',{isolatedBackground:true}),.06);
 assert.equal(colors.resolveItemDisplayOpacity(style,'DUCT',{isolatedBackground:true}),0);
 assert.equal(colors.resolveItemDisplayOpacity(style,'OTHER'),.8);
});

test('normal materials and isolation use the same per-item alpha and restore it on close',async()=>{
 const {buildMaterialOpacityPlan}=await import('../src/viewer-material-style.mjs');
 const {buildGhostOpacityPlan}=await import('../src/viewer-ghost-isolation.mjs');
 const sourceOpacityGroups=[{opacity:.2,localIds:[1,2,3]}],displayOpacityGroups=[{opacity:.5,localIds:[1]},{opacity:0,localIds:[2]},{opacity:.7,localIds:[3]}];
 const base={geometryIds:[1,2,3],sourceOpacityGroups,displayOpacityGroups,baseCeiling:.8,overrideSourceOpacity:true};
 const expected=[{opacity:0,localIds:[2]},{opacity:.5,localIds:[1]},{opacity:.7,localIds:[3]}];
 assert.deepEqual(buildMaterialOpacityPlan(sourceOpacityGroups,[1,2,3],{opacityCeiling:.8,overrideSourceOpacity:true,displayOpacityGroups}).groups,expected);
 assert.deepEqual(buildGhostOpacityPlan({...base,targetIds:[3]}).groups,[{opacity:0,localIds:[2]},{opacity:.06,localIds:[1]},{opacity:.7,localIds:[3]}]);
 assert.deepEqual(buildGhostOpacityPlan({...base,targetIds:null}).groups,expected);
 assert.throws(()=>buildGhostOpacityPlan({...base,displayOpacityGroups:[{opacity:.5,localIds:[99]}]}));
});

test('selection switches alpha with identity and restores each previous category when cleared',async()=>{
 const {NativeSelectionController}=await import('../src/native-selection-controller.mjs');
 const state=new Map([[1,1],[2,1]]),base=new Map([[1,.5],[2,.2]]);
 const model={setColor:async()=>{},setOpacity:async(ids,alpha)=>ids.forEach(id=>state.set(id,alpha))};
 const controller=new NativeSelectionController({model,fragments:{update:async()=>{}},createColor:v=>v,resolveBaseColor:()=> '#1677FF',
  resolveOpacity:(id,{selected})=>selected?.7:base.get(id)});
 await controller.select({localIds:[1],color:'#FFD400'});assert.equal(state.get(1),.7);
 await controller.select({localIds:[2],color:'#FFD400'});assert.equal(state.get(1),.5);assert.equal(state.get(2),.7);
 await controller.clear();assert.equal(state.get(2),.2);
});

test('the mounted runtime passes the same categorized alpha groups to base materials and isolation',async()=>{
 const vm=await import('node:vm'),{readFile}=await import('node:fs/promises'),colors=await import('../src/viewer-colors.mjs');
 const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8'),received=[];
 const cut=(a,b)=>source.slice(source.indexOf(a),source.indexOf(b,source.indexOf(a)));
 const context=vm.createContext({viewerStyle:resolveViewerStyle({opacity:.8,categoryOpacity:{PIPE:.5,DUCT:.2},selectionOpacity:.7}),
  categoryIndex:{itemToGroup:new Map([[1,'PIPE'],[2,'DUCT']])},geometryLocalIds:new Set([1,2]),selectedComponent:{localIds:[2]},
  selectionController:null,componentTools:{find:()=>null},resolveItemDisplayOpacity:colors.resolveItemDisplayOpacity,
  ghostIsolation:{setTarget:async(_target,style)=>{received.push(style);return true;}},refreshInteractiveAppearance:async()=>{},scheduleSectionAppearance(){},sectionCaps:{clear(){}},
 });
 assert(source.includes('function currentDisplayOpacityGroups('),'runtime must build source-bound per-item display groups');
 vm.runInContext(cut('function displayOpacityForLocalId(', '\nasync function applyGhostIsolation(')+cut('async function applyGhostIsolation(', '\nfunction dispatchToolCommand(')+'\nglobalThis.run=applyGhostIsolation;',context);
 await context.run();assert.deepEqual(JSON.parse(JSON.stringify(received[0].displayOpacityGroups)),[{opacity:.5,localIds:[1]},{opacity:.7,localIds:[2]}]);
});

test('rapid category and highlight edits retain independent final values in one bounded SDK drain',async()=>{
 const vm=await import('node:vm'),{readFile}=await import('node:fs/promises');
 const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
 assert(source.includes('function scheduleItemOpacity('),'per-item slider needs a shared coalescing queue');
 const start=source.indexOf('function updateModelOpacityPreference('),end=source.indexOf('\nfunction updatePalettePreference(',start);
 const timers=new Map(),writes=[];let next=0;
 const context=vm.createContext({resolveViewerStyle,viewerStyle:resolveViewerStyle(),appearanceGeneration:0,modelOpacityInput:{},modelOpacityValue:{},
  selectionOpacityInput:{setAttribute(){}},selectionOpacityValue:{},modelOpacityTimer:null,modelOpacityVersion:0,modelOpacityDirty:false,
  persistViewerStyle(){},window:{clearTimeout:id=>timers.delete(id),setTimeout:fn=>{timers.set(++next,fn);return next;}},
  model:{},nativeExplosion:null,viewerDisposed:false,groupPaintQueue:Promise.resolve(),
  applyModelMaterialStyle:async()=>writes.push(context.viewerStyle),fragmentsRefresh:{force:async()=>{}},renderLoop:{request(){}},status:{}});
 vm.runInContext(source.slice(start,end)+'\nglobalThis.edit=scheduleItemOpacity;',context);
 context.edit('PIPE',.5);context.edit('DUCT',0);context.edit('selection',.7);assert.equal(timers.size,1);
 for(const fn of timers.values())fn();timers.clear();await context.groupPaintQueue;
 assert.equal(writes.length,1);assert.equal(writes[0].categoryOpacity.PIPE,.5);assert.equal(writes[0].categoryOpacity.DUCT,0);assert.equal(writes[0].selectionOpacity,.7);assert.equal(writes[0].opacity,1);
});

test('whole-model opacity edits serialize with a pending selection and observe the committed new identity',async()=>{
 const {NativeSelectionController}=await import('../src/native-selection-controller.mjs');
 let finish;const gate=new Promise(r=>{finish=r;}),seen=[],alpha=new Map();let delay=false;
 const controller=new NativeSelectionController({model:{setColor:async()=>{if(delay)await gate;},setOpacity:async(ids,a)=>ids.forEach(id=>alpha.set(id,a))},
  fragments:{update:async()=>{}},createColor:v=>v,resolveBaseColor:()=> '#1677FF',resolveOpacity:(_id,{selected})=>selected?.7:.3});
 assert.equal(typeof controller.runAppearance,'function');
 await controller.select({localIds:[1],color:'#FFD400'});delay=true;
 const selecting=controller.select({localIds:[2],color:'#FFD400'});
 const appearance=controller.runAppearance(async()=>{seen.push(controller.current.localIds[0]);for(const id of [1,2])alpha.set(id,controller.current.localIds.includes(id)?.7:.3);return true;});
 finish();await selecting;await appearance;assert.deepEqual(seen,[2]);assert.equal(alpha.get(1),.3);assert.equal(alpha.get(2),.7);
});
