import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { createViewerFragments } from '../src/viewer-fragments-factory.mjs';
const require=createRequire(new URL('../package.json',import.meta.url));
const {FragmentsModels}=require('@thatopen/fragments');

test('the shared mobile/desktop factory constructs the actual pinned SDK within its legal worker range', async()=>{
  const sdk=createViewerFragments(FragmentsModels,'blob:local-regression-test');
  assert.ok(sdk instanceof FragmentsModels);
  await sdk.dispose();
});

test('the real pinned SDK receives a disposable Viewer-owned cache budget without changing its workers',async()=>{
 const sdk=createViewerFragments(FragmentsModels,'blob:budget-test',{getGpuCacheBytesPerWorker:()=>33554432});
 assert(sdk.viewerMemoryBudget);assert.equal(sdk.viewerMemoryBudget.getState().bytesPerWorker,33554432);
 const budget=sdk.viewerMemoryBudget;await sdk.dispose();assert.equal(budget.getState().status,'DISPOSED');
});

test('a real SDK constructor failure leaves a visible error and retry instead of an indefinite loader', async()=>{
  const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
  const section=(start,end)=>source.slice(source.indexOf(start),source.indexOf(end,source.indexOf(start)));
  const elements=new Map([['#retry',{hidden:true}],['#loading-title',{textContent:''}]]);
  const classes=new Set();
  const context=vm.createContext({
    // The SDK and runtime share one Error realm in the browser.
    Error,viewerDisposed:false,viewerAbort:new AbortController(),AbortController,viewerProgressState:{generation:1},
    reviewMeasurements:null,initialScenePrepared:Promise.resolve(false),finishInitialScene:null,
    createViewerLoadProgressState:(generation)=>({generation}),
    loading:{hidden:true,classList:{add:(name)=>classes.add(name),remove:(name)=>classes.delete(name)}},
    progressPhase:{hidden:false},progress:{textContent:''},status:{textContent:''},
    document:{querySelector:(id)=>elements.get(id),documentElement:{dataset:{}}},
    reportViewerProgress:()=>{},releaseModel:async()=>{},assertActive:()=>{},renderLoop:{resume(){}},
    init:async()=>new FragmentsModels('blob:constructor-failure',{maxWorkers:1}),
  });
  vm.runInContext(`let initializing=false;${section('function showError(', '\nasync function releaseModel(')}${section('async function start(', '\nasync function dispose(')}globalThis.run=start;`,context);
  await context.run();
  assert.equal(context.loading.hidden,false);
  assert.equal(classes.has('is-error'),true);
  assert.equal(elements.get('#retry').hidden,false);
  assert.equal(elements.get('#loading-title').textContent,'模型暂时无法打开');
  assert.match(context.progress.textContent,/maxWorkers.*>= 2/);
  assert.equal(context.status.textContent,'模型未载入，可重试');
});

test('retry resumes drawing only after the old scene has been released',async()=>{
 const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8'),events=[],measurementContexts=[];
 let attempts=0,modelReady=false;
 const first=source.indexOf('async function start('),last=source.indexOf('\nasync function dispose(',first);
 const context=vm.createContext({viewerDisposed:false,AbortController,viewerAbort:new AbortController(),viewerProgressState:{generation:1},createViewerLoadProgressState:g=>({generation:g}),
  reviewMeasurements:{setMode(){},cancelPending(){},syncContext(){measurementContexts.push({ready:modelReady&&context.loading.hidden,initializing:context.isInitializing()});}},
  initialScenePrepared:Promise.resolve(false),finishInitialScene:null,
  loading:{hidden:false,classList:{remove(){}}},document:{querySelector:()=>({})},progressPhase:{},status:{},
  releaseModel:async()=>{modelReady=false;events.push('released');},renderLoop:{resume:()=>events.push('draw-enabled')},assertActive(){},
  init:async()=>{assert.equal(events.at(-1),'draw-enabled','new rendering must be available after resource cleanup');events.push('init');
   if(++attempts===1)throw new Error('first model initialization failed');modelReady=true;context.loading.hidden=true;},
  showError:error=>{assert.match(error.message,/first model initialization failed/);events.push('show-error');}});
 vm.runInContext('let initializing=false;'+source.slice(first,last)+'\nglobalThis.run=start;globalThis.isInitializing=()=>initializing;',context);
 await context.run();
 assert.deepEqual(events,['released','draw-enabled','init','show-error','released']);
 assert.deepEqual(measurementContexts,[{ready:false,initializing:true},{ready:false,initializing:false}],
  'failed initialization must resynchronize the measurement tools after loading ownership is released');
 await context.run();
 assert.deepEqual(events,['released','draw-enabled','init','show-error','released','released','draw-enabled','init']);
 assert.deepEqual(measurementContexts,[{ready:false,initializing:true},{ready:false,initializing:false},{ready:false,initializing:true},{ready:true,initializing:false}],
  'a successful retry must enable the measurement context after the new model is ready and initializing is false');
});
