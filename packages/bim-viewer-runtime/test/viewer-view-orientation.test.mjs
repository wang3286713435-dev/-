import test from 'node:test';
import assert from 'node:assert/strict';
import {computeViewerOrientationView} from '../src/viewer-view-orientation.mjs';

test('orientation changes preserve the current target and zoom across six faces and diagonal views',()=>{
  const target=[14,-8,22],position=[34,12,42],distance=Math.hypot(...position.map((value,i)=>value-target[i]));
  for(const direction of [[0,0,1],[0,0,-1],[1,0,0],[-1,0,0],[0,1,0],[0,-1,0],[1,1,-1]]){
    const view=computeViewerOrientationView({position,target,direction});
    assert.deepEqual(view.target,target);
    assert(Math.abs(Math.hypot(...view.position.map((value,i)=>value-target[i]))-distance)<1e-10);
    assert(view.position.every(Number.isFinite));
    assert.notEqual(view.target,target,'caller state stays immutable');
  }
});

test('top and bottom keep a deterministic non-singular Y-up orbit and invalid inputs do not move the camera',()=>{
  for(const sign of [1,-1]){
    const view=computeViewerOrientationView({position:[0,0,10],target:[0,0,0],direction:[0,sign,0]});
    assert.equal(view.direction[0],0);assert(view.direction[2]>0);
    assert(Math.abs(view.direction[1]-sign)<1e-10);
  }
  for(const input of [undefined,{}, {position:[0,0,0],target:[0,0,0],direction:[1,0,0]},
    {position:[1,0,0],target:[0,0,0],direction:[0,0,0]},
    {position:[Infinity,0,0],target:[0,0,0],direction:[1,0,0]}])assert.equal(computeViewerOrientationView(input),null);
});
