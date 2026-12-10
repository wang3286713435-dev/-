import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { readFile } from 'node:fs/promises';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
test('section slider changes move the cut while its control card retains the creation anchor',()=>{
  let sections=[{id:'section-1',kind:'plane',worldAnchor:[1,2,3],controls:{min:0,max:20,value:1}}],rendered;
  const context=vm.createContext({sectionDragging:false,componentTools:{list:()=>[]},sectionTools:{getState:()=>sections},sectionCardAnchors:new Map(),
    toolOverlay:{setTools:tools=>{rendered=tools;}},renderLoop:{request(){}}});
  const at=source.indexOf('function syncToolOverlay()');
  vm.runInContext(source.slice(at,source.indexOf('\nasync function applyEffectiveVisibility(',at))+'\nglobalThis.sync=syncToolOverlay;',context);
  context.sync();assert.deepEqual([...rendered[0].anchor],[1,2,3]);
  sections=[{...sections[0],worldAnchor:[10,20,30],controls:{min:0,max:20,value:15}}];
  context.sync();assert.deepEqual([...rendered[0].anchor],[1,2,3]);assert.equal(rendered[0].controls.value,15);
  sections=[];context.sync();assert.equal(context.sectionCardAnchors.size,0);
  sections=[{id:'section-2',kind:'plane',worldAnchor:[10,20,30]}];context.sync();assert.deepEqual([...rendered[0].anchor],[10,20,30]);
});

test('main supplies the actual six box face centers and input ownership, then removes hidden handle obstacles',()=>{
  let sections=[{id:'box',kind:'box',helpersVisible:true,position:[2,2,2],worldAnchor:[2,2,2],bounds:{min:[-1,-2,-3],max:[5,6,7]}}],rendered,options;
  const context=vm.createContext({sectionDragging:false,componentTools:{list:()=>[]},sectionTools:{getState:()=>sections},sectionCardAnchors:new Map(),
    toolOverlay:{setTools:(tools,next)=>{rendered=tools;options=next;}},renderLoop:{request(){}}});
  const at=source.indexOf('function syncToolOverlay()');vm.runInContext(source.slice(at,source.indexOf('\nasync function applyEffectiveVisibility(',at))+'\nglobalThis.sync=syncToolOverlay;',context);
  context.sync();assert.ok(Array.isArray(rendered[0].avoidAnchors),'the UI needs every real manipulator position');
  assert.deepEqual(JSON.parse(JSON.stringify(rendered[0].avoidAnchors)),[[-1,2,2],[5,2,2],[2,-2,2],[2,6,2],[2,2,-3],[2,2,7]]);
  assert.equal(options.interactionActive,false);context.sectionDragging=true;context.sync();assert.equal(options.interactionActive,true);
  sections=[{...sections[0],helpersVisible:false,position:[10,20,30]}];context.sectionDragging=false;context.sync();
  assert.deepEqual([...rendered[0].avoidAnchors],[]);assert.deepEqual([...rendered[0].anchor],[2,2,2]);assert.equal(options.interactionActive,false);
});
