import test from 'node:test';
import assert from 'node:assert/strict';
import {NativeSelectionController} from '../src/native-selection-controller.mjs';

function harness(){
 const colors=new Map(),opacity=new Map(),state={paint:null},calls=[];
 const base=id=>id<3?'#1288AA':'#CA3377',alpha=id=>id===3?.8:.45;
 const controller=new NativeSelectionController({model:{async setColor(ids,color){calls.push(['color',[...ids],color]);for(const id of ids)colors.set(id,color);await state.paint?.(ids,color);},async setOpacity(ids,value){for(const id of ids)opacity.set(id,value);}},
  fragments:{async update(){}},resolveBaseColor:base,createColor:value=>value,resolveOpacity:(id,{selected})=>selected?1:alpha(id)});
 const group={stableId:'a',pickedLocalId:2,localIds:[1,2,3,4],color:'#FFD400',scope:'similar',groupKey:'scope-a-slabs',stableIds:['a','b'],componentCount:2,modelName:'B1机电',label:'B1机电 · 已选中 2 个构件'};
 return{controller,colors,opacity,state,calls,group,base,alpha};
}

test('native group highlights every part and keeps semantic multi identity until single selection restores the remainder',async()=>{
 const h=harness();assert.equal((await h.controller.select(h.group)).accepted,true);
 assert.equal(h.controller.current.scope,'similar');assert.deepEqual(h.controller.current.stableIds,['a','b']);assert.equal(h.controller.current.componentCount,2);
 for(const id of [1,2,3,4]){assert.equal(h.colors.get(id),'#FFD400');assert.equal(h.opacity.get(id),1);}
 await h.controller.select({stableId:'a',pickedLocalId:2,localIds:[1,2],color:'#FFD400'});
 assert.equal(h.controller.current.scope,undefined);assert.deepEqual(h.controller.current.localIds,[1,2]);
 for(const id of [3,4]){assert.equal(h.colors.get(id),h.base(id));assert.equal(h.opacity.get(id),h.alpha(id));}
 await h.controller.clear();for(const id of [1,2,3,4]){assert.equal(h.colors.get(id),h.base(id));assert.equal(h.opacity.get(id),h.alpha(id));}
});

test('a late group paint cannot override a newer single component or leave any peer highlighted',async()=>{
 const h=harness();await h.controller.select({stableId:'a',localIds:[1,2],color:'#FFD400'});
 let start,release;const started=new Promise(resolve=>start=resolve),held=new Promise(resolve=>release=resolve);
 h.state.paint=async ids=>{if(ids.includes(3)){start();await held;}};
 const obsolete=h.controller.select(h.group);await started;h.controller.cancelPending();
 const latest=h.controller.select({stableId:'c',pickedLocalId:9,localIds:[9,10],color:'#FFD400'});
 h.state.paint=null;release();assert.equal((await obsolete).accepted,false);assert.equal((await latest).accepted,true);
 assert.equal(h.controller.current.stableId,'c');assert.equal(h.controller.current.scope,undefined);
 for(const id of [1,2,3,4]){assert.equal(h.colors.get(id),h.base(id));assert.equal(h.opacity.get(id),h.alpha(id));}
 for(const id of [9,10]){assert.equal(h.colors.get(id),'#FFD400');assert.equal(h.opacity.get(id),1);}
});
