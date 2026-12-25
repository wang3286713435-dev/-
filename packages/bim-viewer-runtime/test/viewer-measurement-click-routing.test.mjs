import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

test('a second nearby click is routed to continuous measurement while browse double-click remains a focus gesture',async()=>{
 const source=readFileSync(new URL('../src/main.js',import.meta.url),'utf8');
 const start=source.indexOf('async function selectAt('),end=source.indexOf('\nasync function inspectFederatedComponent',start);
 assert.ok(start>0&&end>start);let picked=0,mode='point-measure';
 const context={reviewRestoring:false,model:{},loading:{hidden:true},nativeExplosion:{isBusy:()=>false},federationRetrying:false,
  reviewMeasurements:{getState:()=>({mode}),handleTap:async()=>{picked++;return true;}},
  alignmentStudio:null,
  tapGuard:{consumeTap:()=>true},selectionGuard:{invalidate(){}},suppressDoubleClickUntil:0};
 const selectAt=new Function('context',`with(context){return (${source.slice(start,end)});}`)(context);
 await selectAt({detail:2,clientX:100,clientY:100});assert.equal(picked,1);
 mode='browse';await selectAt({detail:2});assert.equal(picked,1);
});
