import test from 'node:test';
import assert from 'node:assert/strict';
import {Box3,Frustum,Matrix4,PerspectiveCamera,Vector3} from 'three';
import {createViewerRoamStreaming} from '../src/viewer-roam-streaming.mjs';

test('surround coverage keeps every viewing direction resident and only refreshes after real travel',async()=>{
  const camera=new PerspectiveCamera(42,1,.01,1000);camera.position.set(0,2,0);camera.lookAt(0,2,-1);
  const models=[0,1].map(()=>({camera,useCamera(value){this.camera=value;},setLodMode(){throw Error('No global all-visible override');}}));let updates=0;
  const stream=createViewerRoamStreaming({camera,getModels:()=>models,getBounds:()=>new Box3(new Vector3(-50,-10,-50),new Vector3(50,20,50)),getMetersPerUnit:()=>1,refresh:async()=>{updates++;}});
  const position=camera.position.clone(),rotation=camera.quaternion.clone();await stream.start();
  assert(camera.position.equals(position));assert(camera.quaternion.equals(rotation));assert.equal(updates,1);
  const proxy=models[0].camera;assert.notEqual(proxy,camera);assert.equal(models[1].camera,proxy);assert.equal(proxy.fov,42);
  const frustum=new Frustum().setFromProjectionMatrix(new Matrix4().multiplyMatrices(proxy.projectionMatrix,proxy.matrixWorldInverse));
  for(const direction of [[1,0,0],[-1,0,0],[0,1,0],[0,-1,0],[0,0,1],[0,0,-1]])assert(frustum.containsPoint(new Vector3(...direction).multiplyScalar(20).add(camera.position)));
  camera.lookAt(0,2,1);assert.equal(stream.sync(),false);await stream.settled();assert.equal(updates,1,'turning cannot evict and rebuild source tiles');
  camera.position.x+=3;assert.equal(stream.sync(),true);await stream.settled();assert.equal(updates,2);assert.equal(stream.getState().status,'READY');
  await stream.stop();assert(models.every(m=>m.camera===camera));assert.equal(stream.getState().active,false);stream.dispose();
});

test('exiting during preparation restores source cameras immediately and fences late completion',async()=>{
  const camera=new PerspectiveCamera(),model={camera,useCamera(value){this.camera=value;}};let finishPrepare,beganPrepare,cancelled=0;const changes=[];
  const preparationStarted=new Promise(resolve=>{beganPrepare=resolve;});
  const stream=createViewerRoamStreaming({camera,getModels:()=>[model],getBounds:()=>new Box3(new Vector3(-10,-10,-10),new Vector3(10,10,10)),getMetersPerUnit:()=>1,refresh:async()=>{},
    prepare:()=>new Promise(resolve=>{finishPrepare=resolve;beganPrepare();}),cancelPrepare(){cancelled++;finishPrepare?.(false);},onChange:s=>changes.push(s.status)});
  const preparing=stream.start();await preparationStarted;assert(finishPrepare);assert.notEqual(model.camera,camera);
  await stream.stop();assert.equal(model.camera,camera);await preparing;assert.equal(cancelled,1);assert.equal(stream.getState().status,'IDLE');assert(!changes.includes('READY'));stream.dispose();
});

test('a shared refresh fence cannot finish GPU preparation while any source model is still busy',async()=>{
  const camera=new PerspectiveCamera(),model={camera,isBusy:true,useCamera(value){this.camera=value;}};let prepared=0;
  const stream=createViewerRoamStreaming({camera,getModels:()=>[model],getBounds:()=>new Box3(new Vector3(-10,-10,-10),new Vector3(10,10,10)),getMetersPerUnit:()=>1,refresh:async()=>{},prepare:async()=>{prepared++;return true;}});
  const pending=stream.start();for(let i=0;i<5;i++)await Promise.resolve();assert.equal(prepared,0);
  model.isBusy=false;await pending;assert.equal(prepared,1);assert.equal(stream.getState().status,'READY');await stream.stop();stream.dispose();
});

test('roaming keeps distant model regions visible using native distance LOD instead of a room-sized cutoff',async()=>{
 const camera=new PerspectiveCamera(42,1,.01,1000);camera.position.set(0,2,0);const model={camera,useCamera(value){this.camera=value;}};
 const bounds=new Box3(new Vector3(-200,-20,-200),new Vector3(200,20,200));
 const stream=createViewerRoamStreaming({camera,getModels:()=>[model],getBounds:()=>bounds,getMetersPerUnit:()=>1,getCoverageRadiusMeters:()=>16,getLodFieldOfView:()=>100,refresh:async()=>{}});
 await stream.start();assert(stream.getState().coverageRadiusMeters>=200);
 const frustum=new Frustum().setFromProjectionMatrix(new Matrix4().multiplyMatrices(model.camera.projectionMatrix,model.camera.matrixWorldInverse));
 for(const d of [[1,0,0],[-1,0,0],[0,1,0],[0,-1,0],[0,0,1],[0,0,-1]])assert(frustum.containsPoint(camera.position.clone().add(new Vector3(...d).multiplyScalar(12))));
 assert(frustum.containsPoint(new Vector3(150,2,0)),'the preloading region cannot cut off distant parts of the same building');
 assert.equal(model.camera.fov,100,'the SDK uses the wider reference FOV to simplify distant geometry');
 assert.equal(camera.fov,42,'the displayed perspective is not changed');
 camera.position.set(400,2,0);stream.sync();await stream.settled();assert(model.camera.coverageRadius>=216,'an overview camera outside the building still covers its nearest model region');
 await stream.stop();stream.dispose();
});

test('normal-camera handoff joins repeated stops and waits for every source before allowing re-entry',async()=>{
  const camera=new PerspectiveCamera();
  const models=[0,1].map(()=>({camera,isBusy:false,useCamera(value){this.camera=value;}}));
  let refreshes=0,finishRoamRefresh,beginRoamRefresh;
  const roamRefreshStarted=new Promise(resolve=>{beginRoamRefresh=resolve;});
  const stream=createViewerRoamStreaming({camera,getModels:()=>models,
    getBounds:()=>new Box3(new Vector3(-10,-10,-10),new Vector3(10,10,10)),getMetersPerUnit:()=>1,
    refresh:async()=>{
      if(++refreshes===2){beginRoamRefresh();await new Promise(resolve=>{finishRoamRefresh=resolve;});}
      if(refreshes===3)models[1].isBusy=true;
    }});
  try{
    await stream.start();
    camera.position.x+=4;assert.equal(stream.sync(),true);await roamRefreshStarted;
    const stopped=stream.stop();assert.equal(stream.stop(),stopped);
    assert(models.every(model=>model.camera===camera));
    assert.equal(stream.getState().status,'EXITING');
    assert.throws(()=>stream.start(),/ordinary camera|普通视图/);
    let settled=false;const drained=stream.settled().then(()=>{settled=true;});
    await new Promise(resolve=>setImmediate(resolve));assert.equal(refreshes,2);
    finishRoamRefresh();await new Promise(resolve=>setImmediate(resolve));
    assert.equal(refreshes,3);assert.equal(settled,false);
    models[1].isBusy=false;
    assert.equal(await stopped,true);await drained;
    assert.equal(stream.getState().status,'IDLE');
  } finally {
    finishRoamRefresh?.();
    stream.dispose();
  }
});

test('a timed-out ordinary view blocks re-entry until explicit retry settles the same scene',async()=>{
  const camera=new PerspectiveCamera(),position=camera.position.clone();
  const model={camera,isBusy:false,useCamera(value){this.camera=value;}};
  const stream=createViewerRoamStreaming({camera,getModels:()=>[model],restoreTimeoutMs:250,
    getBounds:()=>new Box3(new Vector3(-10,-10,-10),new Vector3(10,10,10)),getMetersPerUnit:()=>1,refresh:async()=>{}});
  try{
    await stream.start();
    model.isBusy=true;
    assert.equal(await stream.stop(),false);
    assert.equal(stream.getState().status,'RESTORE_FAILED');
    await assert.rejects(stream.settled(),/普通视图恢复超时/);
    assert.throws(()=>stream.start(),/普通视图/);
    assert.equal(model.camera,camera);assert(camera.position.equals(position));
    model.isBusy=false;
    assert.equal(await stream.stop(),true);await stream.settled();
    assert.equal(stream.getState().status,'IDLE');
  }finally{stream.dispose();}
});

test('teardown cancels a stop handoff without letting late work own the next model',async()=>{
  const camera=new PerspectiveCamera();
  const makeModel=()=>({camera,useCamera(value){this.camera=value;}});
  let models=[makeModel()],refreshes=0,releaseOld,markStarted;
  const oldStarted=new Promise(resolve=>{markStarted=resolve;});
  const stream=createViewerRoamStreaming({camera,getModels:()=>models,
    getBounds:()=>new Box3(new Vector3(-10,-10,-10),new Vector3(10,10,10)),getMetersPerUnit:()=>1,
    refresh:async()=>{
      if(++refreshes===1){markStarted();await new Promise(resolve=>{releaseOld=resolve;});}
    }});
  try{
    const old=stream.start();await oldStarted;
    const stopped=stream.stop();
    await stream.stop({refreshView:false});assert.equal(await stopped,false);
    assert.equal(models[0].camera,camera);
    models=[makeModel()];
    const running=stream.start();
    await new Promise(resolve=>setImmediate(resolve));
    assert.equal(refreshes,2,'the prior model cannot hold the new model behind its abandoned work');
    releaseOld();await old;await running;
    assert.equal(stream.getState().status,'READY');
    assert.equal(refreshes,2);
  }finally{releaseOld?.();stream.dispose();}
});
