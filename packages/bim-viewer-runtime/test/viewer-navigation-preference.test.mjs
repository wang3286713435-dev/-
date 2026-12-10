import test from 'node:test';
import assert from 'node:assert/strict';
import {createViewerNavigationPreference} from '../src/viewer-navigation-preference.mjs';

function target(){const listeners=new Map();return {checked:false,listeners,addEventListener(type,fn){listeners.set(type,fn);},removeEventListener(type,fn){if(listeners.get(type)===fn)listeners.delete(type);},fire(type){listeners.get(type)?.();}};}
function fixture(stored=null){
 const input=target(),controls={...target(),enableDamping:true,dampingFactor:.075},output={textContent:''},writes=[],stops=[];
 const storage={getItem(){return stored;},setItem(key,value){writes.push({key,value});}};
 const preference=createViewerNavigationPreference({input,controls,output,storage,stopMotion(){stops.push('drain-current-view');},requestRender(){}});
 return {input,controls,output,writes,stops,preference};
}

test('default navigation disables the actual controller damping and drains the old pending tail',()=>{
 const f=fixture();try{assert.equal(f.controls.enableDamping,false);assert.equal(f.input.checked,false);assert.deepEqual(f.stops,['drain-current-view']);assert.match(f.output.textContent,/松手立即停止/);assert.deepEqual(f.writes,[]);}finally{f.preference.dispose();}
});

test('enabling uses existing damping and disabling saves the choice without changing saved-view appearance',()=>{
 const f=fixture();try{
  f.input.checked=true;f.input.fire('change');assert.equal(f.controls.enableDamping,true);assert.equal(f.controls.dampingFactor,.075);
  f.input.checked=false;f.input.fire('change');assert.equal(f.controls.enableDamping,false);assert.equal(f.stops.length,2);
  assert.deepEqual(f.writes.map(w=>JSON.parse(w.value)),[{version:1,inertia:true},{version:1,inertia:false}]);
  const restored=fixture(f.writes[0].value);try{assert.equal(restored.controls.enableDamping,true);}finally{restored.preference.dispose();}
 }finally{f.preference.dispose();}
});
