import {createRealSdkGeometryFixture} from './exploded-picking-fixture.mjs';
import {createFederatedModel} from '../../src/viewer-federation-model.mjs';

/** The SDK's shared seq FINISH fence can precede another source's last tile
 * UPDATE. A pair of update(true) calls is not a per-source draw commit barrier.
 * Keep pumping real SDK updates and reading real tile materials until the caller
 * observes its complete draw state. setImmediate only yields to worker messages;
 * there is no timing-based sleep, synthetic material edit or mutation retry.
 */
export async function waitForFederationNativeDrawState({fragments,read,isReady,timeoutMs=5000}){
 let stopped=false,last,timer;
 const observed=(async()=>{
  while(!stopped){
   await fragments.update(true);
   if(stopped)return;
   last=await read();
   if(stopped)return;
   if(isReady(last))return last;
   await new Promise(resolve=>setImmediate(resolve));
  }
 })();
 const timeout=new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error('Native draw state did not commit before timeout: '+JSON.stringify(last))),timeoutMs);});
 try{return await Promise.race([observed,timeout]);}finally{stopped=true;clearTimeout(timer);}
}

export async function createFederationNativeStage(){
 const {createRequire}=await import('node:module'),{pathToFileURL}=await import('node:url'),{Worker}=await import('node:worker_threads');
 const require=createRequire(new URL('../../package.json',import.meta.url));
 const sdk=await import(pathToFileURL(require.resolve('@thatopen/fragments').replace(/index\.cjs$/,'index.mjs')));
 const oldWorker=Object.getOwnPropertyDescriptor(globalThis,'Worker'),oldWindow=Object.getOwnPropertyDescriptor(globalThis,'window'),workers=[];
 globalThis.window={innerWidth:900,innerHeight:560,devicePixelRatio:1,screen:{width:900,height:560}};
 globalThis.Worker=class{constructor(url){this.worker=new Worker(new URL('data:text/javascript,'+encodeURIComponent("import {parentPort,workerData} from 'node:worker_threads';await import(workerData.url);parentPort.on('message',data=>globalThis.onmessage({data}));")),{workerData:{url:String(url)},execArgv:[]});workers.push(this.worker);}postMessage(...args){this.worker.postMessage(...args);}terminate(){return this.worker.terminate();}};
 const fragments=new sdk.FragmentsModels(pathToFileURL(require.resolve('@thatopen/fragments/worker')).href,{maxWorkers:2});fragments.settings.autoCoordinate=false;fragments.settings.maxUpdateRate=0;fragments.settings.graphicsQuality=1;
 const {PerspectiveCamera}=await import('three');const camera=new PerspectiveCamera(42,900/560,.01,1000);camera.position.set(5,8,20);camera.lookAt(5,1,0);camera.updateMatrixWorld(true);
 const inputs=[await createRealSdkGeometryFixture(),await createRealSdkGeometryFixture({dimensions:[4,1,2]})];let facade;
 const close=async()=>{facade?.dispose();try{await fragments.dispose();}finally{await Promise.all(workers.map(worker=>worker.terminate()));for(const source of inputs)source.model.dispose();if(oldWorker)Object.defineProperty(globalThis,'Worker',oldWorker);else delete globalThis.Worker;if(oldWindow)Object.defineProperty(globalThis,'window',oldWindow);else delete globalThis.window;}};
 try{
  const a=await fragments.load(inputs[0].bytes.slice(),{modelId:'A',camera}),b=await fragments.load(inputs[1].bytes.slice(),{modelId:'B',camera});b.object.position.x=10;
  facade=await createFederatedModel({fragments,members:[{key:'A',name:'建筑',model:a,sourceBytes:inputs[0].bytes},{key:'B',name:'机电',model:b,sourceBytes:inputs[1].bytes}],modelId:'combined'});
  await a.setLodMode(sdk.LodMode.ALL_VISIBLE);await b.setLodMode(sdk.LodMode.ALL_VISIBLE);await fragments.update(true);await fragments.update(true);
  return {a,b,facade,fragments,camera,close,sdk};
 }catch(error){await close();throw error;}
}
