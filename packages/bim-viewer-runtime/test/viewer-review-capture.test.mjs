import test from 'node:test';
import assert from 'node:assert/strict';
import {composeViewerMeasurementLabels} from '../src/viewer-review-capture.mjs';
test('screenshot keeps Chinese measurement values at scaled canvas positions, excluding unrelated UI',()=>{
 const calls=[],ctx={save(){},restore(){},fillRect(...v){calls.push(['box',...v]);},fillText(...v){calls.push(['text',...v]);},beginPath(){},moveTo(){},lineTo(){},stroke(){}};
 const label={hidden:false,textContent:'净距 1.250 m',getClientRects:()=>[1],getBoundingClientRect:()=>({left:110,top:70,width:80,height:24}),closest:()=>null};
 const container={querySelectorAll:selector=>selector.includes('guide')?[]:[label]};
 composeViewerMeasurementLabels(ctx,{container,canvasRect:{left:10,top:20,width:400,height:300},width:800,height:600});
 assert.deepEqual(calls[0],['box',200,100,160,48]);assert.deepEqual(calls[1],['text','净距 1.250 m',208,124]);
 label.hidden=true;composeViewerMeasurementLabels(ctx,{container,canvasRect:{left:10,top:20,width:400,height:300},width:800,height:600});assert.equal(calls.length,2);
});
