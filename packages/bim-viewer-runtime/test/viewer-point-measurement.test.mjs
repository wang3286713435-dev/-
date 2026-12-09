import test from 'node:test';
import assert from 'node:assert/strict';
import {existsSync} from 'node:fs';
const path=new URL('../src/viewer-point-measurement.mjs',import.meta.url);
const {createViewerPointMeasurement}=existsSync(path)?await import(path):{};
test('accepting real surface picks commits immediately and an invalid second pick leaves the first ready for retry',()=>{
  const tool=createViewerPointMeasurement({getUnit:()=>({status:'BOUND',unit:{metersPerUnit:1}})});
  tool.accept({point:[0,0,0],snap:'FACE'});
  assert.equal(tool.getState().points.length,1);assert.equal(tool.getState().candidate,null);
  assert.throws(()=>tool.accept({point:[NaN,0,0],snap:'FACE'}),/finite/);
  assert.equal(tool.getState().points.length,1);assert.equal(tool.getState().result,null);
  tool.accept({point:[3,4,0],snap:'POINT'});
  assert.equal(tool.getState().result.meters,5);assert.equal(tool.getState().candidate,null);
  tool.undo();assert.equal(tool.getState().points.length,1);assert.equal(tool.getState().result,null);
  tool.accept({point:[0,0,7],snap:'FACE'});assert.equal(tool.getState().result.meters,7);
  tool.dispose();
});
test('two confirmed world surface points produce a calibrated 13m distance and can be undone and reselected',()=>{
  assert.equal(typeof createViewerPointMeasurement,'function');
  const tool=createViewerPointMeasurement({getUnit:()=>({status:'BOUND',unit:{metersPerUnit:1}})});
  tool.propose({point:[0,0,0],snap:'FACE'});assert.equal(tool.getState().points.length,0);tool.confirm();
  tool.propose({point:[3,4,12],snap:'POINT'});assert.equal(tool.getState().result,null);tool.confirm();
  assert.equal(tool.getState().result.meters,13);assert.deepEqual(tool.getState().result.componentsMeters,[3,4,12]);
  tool.undo();assert.equal(tool.getState().points.length,1);assert.equal(tool.getState().result,null);
  tool.propose({point:[0,0,5],snap:'FACE'});tool.confirm();assert.equal(tool.getState().result.meters,5);
  tool.clear();assert.equal(tool.getState().points.length,0);assert.equal(tool.getState().result,null);
});

test('millimeter geometry converts once, while missing units and invalid sparse points never create trusted numbers',()=>{
  let binding={status:'MISSING',unit:null};
  const tool=createViewerPointMeasurement({getUnit:()=>binding});
  assert.throws(()=>tool.propose({point:[,2,3],snap:'FACE'}),/finite/);
  tool.propose({point:[0,0,0],snap:'FACE'});tool.confirm();
  tool.propose({point:[3000,4000,12000],snap:'FACE'});tool.confirm();
  assert.equal(tool.getState().result.status,'UNIT_UNAVAILABLE');assert.equal(tool.getState().result.meters,null);
  binding={status:'BOUND',unit:{metersPerUnit:.001}};
  assert.equal(tool.getState().result.meters,13);
  tool.dispose();assert.throws(()=>tool.propose({point:[0,0,0],snap:'FACE'}),/disposed/);
});
