import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import {readFile} from 'node:fs/promises';
import {Plane,Vector3} from 'three';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');

test('enabling or disabling section handles for roaming cannot refresh unchanged clipping planes',()=>{
 let changed,refreshes=0;const plane=new Plane(new Vector3(0,1,0),2),planes=[plane];
 const context=vm.createContext({scene:{},camera:{},canvas:{},controls:{},createViewerSectionTools:options=>{changed=options.onChange;return{getPlanes:()=>planes.map(plane=>plane.clone())};},
  renderer:{clippingPlanes:[plane.clone()]},sectionDragging:false,displayVersion:0,componentInteractions:null,reviewMeasurements:null,sectionCaps:{clear(){}},
  clearSectionContours(){},scheduleSectionAppearance(){},syncToolOverlay(){},scheduleClipRefresh(){refreshes++;},emitViewerState(){},stopSectionOrbitMotion(){},cancelComponentFocus(){},tapGuard:{cancelAll(){}},renderLoop:{request(){}}});
 const start=source.indexOf('const sectionTools ='),end=source.indexOf('\nfunction stopSectionOrbitMotion(',start);assert(start>0&&end>start);vm.runInContext(source.slice(start,end),context);
 changed({dragging:false});assert.equal(refreshes,0,'handle/UI events must not ask every source worker to rebuild its view');
 plane.constant=3;changed({dragging:false});assert.equal(refreshes,1,'a real clipping-plane change must still reach the SDK');
});
