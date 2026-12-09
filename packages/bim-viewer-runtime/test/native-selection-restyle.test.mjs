import test from 'node:test';
import assert from 'node:assert/strict';
import {NativeSelectionController} from '../src/native-selection-controller.mjs';
const deferred=()=>{let resolve;const promise=new Promise(done=>resolve=done);return{promise,resolve}};
function harness(){const colors=new Map(),calls=[],state={paint:null};
 const controller=new NativeSelectionController({model:{async setColor(ids,color){calls.push([ids,color]);ids.forEach(id=>colors.set(id,color));await state.paint?.(ids,color)}},
 fragments:{update:async()=>{}},resolveBaseColor:()=> '#123456',createColor:value=>value});
 return{controller,colors,calls,state,select:(id,color='#FFD500')=>controller.select({stableId:`g-${id}`,localIds:[id],color})};}

test('palette restyle queued during A to B paints the latest B and clear uses its current base',async()=>{
 const h=harness();await h.select(11);const started=deferred(),paint=deferred();
 h.state.paint=async ids=>{if(ids[0]===12){started.resolve();await paint.promise}};
 const selecting=h.select(12);await started.promise;
 const restyling=h.controller.reapplyCurrentColor('#FFD400');h.state.paint=null;paint.resolve();
 await selecting;assert.equal((await restyling).accepted,true);
 assert.equal(h.controller.current.stableId,'g-12');assert.equal(h.colors.get(12),'#FFD400');assert.equal(h.colors.get(11),'#123456');
 await h.controller.clear();assert.equal(h.colors.get(12),'#123456');
});

test('a newer component intent supersedes an old queued restyle without repainting A',async()=>{
 const h=harness();await h.select(11);const restyling=h.controller.reapplyCurrentColor('#FFD400');
 const selecting=h.select(12,'#FFD400');
 assert.equal((await restyling).accepted,false);await selecting;
 assert.equal(h.controller.current.stableId,'g-12');assert.equal(h.colors.get(12),'#FFD400');assert.equal(h.colors.get(11),'#123456');
});

test('late restyle failure cannot roll a newer C selection back to B',async()=>{
 const h=harness();await h.select(12);const started=deferred(),paint=deferred();
 h.state.paint=async(ids,color)=>{if(ids[0]===12&&color==='#FFD400'){started.resolve();await paint.promise;throw new Error('obsolete paint')}};
 const restyling=h.controller.reapplyCurrentColor('#FFD400');await started.promise;
 const selecting=h.select(13,'#FFD400');h.state.paint=null;paint.resolve();
 assert.equal((await restyling).accepted,false);await selecting;
 assert.equal(h.controller.current.stableId,'g-13');assert.equal(h.colors.get(13),'#FFD400');assert.equal(h.colors.get(12),'#123456');
});

test('an old render model guard prevents a queued restyle from reaching the SDK',async()=>{
 const h=harness();await h.select(12);const count=h.calls.length;
 const result=await h.controller.reapplyCurrentColor('#FFD400',{isCurrent:()=>false});
 assert.equal(result.accepted,false);assert.equal(h.calls.length,count);
});
