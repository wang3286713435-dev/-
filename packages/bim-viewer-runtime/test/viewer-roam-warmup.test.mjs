import test from 'node:test';
import assert from 'node:assert/strict';
import {Scene,PerspectiveCamera} from 'three';
import {createViewerRoamWarmup} from '../src/viewer-roam-warmup.mjs';

test('surround GPU preparation restores the visible render target and never owns model assets',async()=>{
  const scene=new Scene(),camera=new PerspectiveCamera(),previous={name:'original'},calls=[];let target=previous,disposed=0,deleted=0;
  const gl={SYNC_GPU_COMMANDS_COMPLETE:1,ALREADY_SIGNALED:2,CONDITION_SATISFIED:3,WAIT_FAILED:4,fenceSync:()=>({}),flush(){},clientWaitSync:()=>3,deleteSync(){deleted++;}};
  const renderer={async compileAsync(s,c){assert.equal(s,scene);assert.equal(c,camera);calls.push('compile');},getRenderTarget:()=>target,setRenderTarget(value){target=value;if(value!==previous){assert.equal(value.width,1);assert.equal(value.height,1);value.addEventListener('dispose',()=>disposed++);}},render(s,c){assert.equal(s,scene);assert.equal(c,camera);assert.notEqual(target,previous);calls.push('render');},getContext:()=>gl};
  const warmup=createViewerRoamWarmup({renderer,scene,requestRender(){calls.push('visible-frame');}});
  assert.equal(await warmup.prepare(camera,()=>true),true);assert.equal(target,previous);assert.equal(disposed,1);assert.equal(deleted,1);assert.deepEqual(calls,['render','visible-frame']);warmup.dispose();
});

test('cancelling preparation does not claim already submitted GPU commands have finished',async()=>{
  const scene=new Scene(),camera=new PerspectiveCamera(),previous={},gl={SYNC_GPU_COMMANDS_COMPLETE:1,ALREADY_SIGNALED:2,CONDITION_SATISFIED:3,WAIT_FAILED:4,fenceSync:()=>({}),flush(){},clientWaitSync:()=>signalled?3:5,deleteSync(){deleted++;}};let target=previous,deleted=0,signalled=false;
  const renderer={compileAsync:async()=>{},getRenderTarget:()=>target,setRenderTarget:value=>{target=value;},render(){},getContext:()=>gl};
  const warmup=createViewerRoamWarmup({renderer,scene});
  try{
    const pending=warmup.prepare(camera);warmup.cancel();
    assert.equal(await pending,false);assert.equal(target,previous);assert.equal(deleted,0);
    let drained=false;
    const draining=warmup.drain().then(result=>{drained=true;return result;});
    await Promise.resolve();assert.equal(drained,false);
    signalled=true;assert.equal(await draining,true);assert.equal(deleted,1);
  }finally{warmup.dispose();}
  assert.equal(deleted,1);
});

test('roaming warmup uses the bounded draw instead of an uncancellable whole-scene shader compile poll',async()=>{
 const scene=new Scene(),camera=new PerspectiveCamera();let target=null,draws=0;
 const renderer={compileAsync(){throw new Error('An uncancellable shader sweep must not run during tool switching');},getRenderTarget:()=>target,setRenderTarget:value=>{target=value;},render(){draws++;},getContext:()=>({})};
 const warmup=createViewerRoamWarmup({renderer,scene});assert.equal(await warmup.prepare(camera),true);assert.equal(draws,1);assert.equal(target,null);warmup.dispose();
});

test('a submitted frame can be fenced without drawing the scene again',async()=>{
  const scene=new Scene();
  let draws=0,fences=0,deleted=0,signalled=false;
  const gl={SYNC_GPU_COMMANDS_COMPLETE:1,ALREADY_SIGNALED:2,CONDITION_SATISFIED:3,WAIT_FAILED:4,
    fenceSync(){fences++;return {};},flush(){},clientWaitSync:()=>signalled?3:5,deleteSync(){deleted++;}};
  const renderer={render(){draws++;},getContext:()=>gl};
  const warmup=createViewerRoamWarmup({renderer,scene});
  try{
    assert.equal(await warmup.drain(),true);
    assert.equal(fences,0);
    const draining=warmup.drain({includeSubmittedFrame:true});
    assert.equal(fences,1);assert.equal(draws,0);assert.equal(deleted,0);
    signalled=true;assert.equal(await draining,true);assert.equal(deleted,1);
  }finally{warmup.dispose();}
});

test('context loss releases pending fences immediately and never reports ready',async()=>{
  const scene=new Scene(),camera=new PerspectiveCamera();
  let lost=false,deleted=0,target=null;
  const gl={SYNC_GPU_COMMANDS_COMPLETE:1,ALREADY_SIGNALED:2,CONDITION_SATISFIED:3,WAIT_FAILED:4,
    isContextLost:()=>lost,fenceSync:()=>({}),flush(){},clientWaitSync:()=>5,deleteSync(){deleted++;}};
  const renderer={render(){},getContext:()=>gl,getRenderTarget:()=>target,setRenderTarget(value){target=value;}};
  const warmup=createViewerRoamWarmup({renderer,scene});
  try{
    const preparation=warmup.prepare(camera);
    lost=true;
    assert.equal(await warmup.drain(),false);
    assert.equal(deleted,1);
    assert.equal(await preparation,false);
  }finally{warmup.dispose();}
  assert.equal(deleted,1);
});
