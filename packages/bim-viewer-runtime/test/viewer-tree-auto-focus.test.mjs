import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const start=source.indexOf('async function selectTreeComponent('),end=source.indexOf('\nasync function revealTreeComponent(',start);

test('one tree click selects then focuses and a stale earlier selection cannot move the latest camera',async()=>{
 let resolveA;const gate=new Promise(resolve=>resolveA=resolve),calls=[];
 const context=vm.createContext({federatedModel:null,model:{},selectionController:{},nativeExplosion:{isBusy:()=>false},viewerDisposed:false,actionGeneration:0,selectedComponent:null,
  beginComponentAction(){return ++context.actionGeneration;},
  async applySelectionResult({localId},generation){calls.push(['select',localId]);if(localId===1)await gate;if(generation===context.actionGeneration)context.selectedComponent={stableId:localId===1?'A':'B'};return generation===context.actionGeneration;},
  async focusComponent(component){calls.push(['focus',component.stableId]);}});
 vm.runInContext(source.slice(start,end)+'\nglobalThis.select=selectTreeComponent;',context);
 const a=context.select({stableId:'A',localIds:[1]});
 await context.select({stableId:'B',localIds:[2]});
 assert.deepEqual(calls,[['select',1],['select',2],['focus','B']]);
 resolveA();await a;assert.deepEqual(calls.filter(x=>x[0]==='focus'),[['focus','B']]);
});
