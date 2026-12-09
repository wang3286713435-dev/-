import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerTreeSourceLoader } from '../src/viewer-tree-source-loader.mjs';
import { createEmployeeTreeDiagnostics } from '../src/viewer-employee-tree-diagnostics.mjs';

const main = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const section = (start, end) => main.slice(main.indexOf(start), main.indexOf(end, main.indexOf(start)));
const index = { schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID', components: [] };
const relations = { schemaVersion: 'bim-lw-relations/1', relations: [], spatialTree: [] };
const handle = letter => '/api/collaboration/projects/842/bim-lw/viewer-session/artifacts/bimart_' + letter.repeat(64) + '/content';
const json = value => new Response(JSON.stringify(value));
const hang = () => new Promise(() => {});
function fixture(fetchArtifact) {
  const request = { surface: 'collaboration', session: 'bimsession_fixture', projectId: '842',
    modelId: '79', revisionId: '116068', allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'],
    componentIndex: handle('a'), relations: handle('b') };
  const dataset = {}, treeSourceLoader = createViewerTreeSourceLoader({ fetchArtifact, timeoutMs: 12 });
  const context = vm.createContext({ isSample: false, viewerDisposed: false, activeViewerRequest: request,
    treeSourceLoader, employeeTreeReadState: createEmployeeTreeDiagnostics(dataset), viewerAbort: new AbortController() });
  vm.runInContext(section('async function loadComponentSources(', '\nfunction setComponentData(')
    + '\nglobalThis.load = loadComponentSources;', context);
  return { request, dataset, context, treeSourceLoader };
}

test('the employee manual retry of RELATIONS reuses the parsed index instead of timing it out on a second GET', async () => {
  const reads = [];
  const { request, dataset, context } = fixture(async url => {
    reads.push(url);
    if (url === request.componentIndex) return reads.filter(v => v === url).length === 1 ? json(index) : hang();
    return reads.filter(v => v === url).length === 1 ? hang() : json(relations);
  });
  const first = await context.load(request);
  assert.deepEqual(first.errors, ['RELATIONS_TIMEOUT']);
  assert.deepEqual(JSON.parse(dataset.employeeTreeDiagnostics), [{slot:'RELATIONS',category:'TIMEOUT'}]);
  const recovered = await context.load(request, { retry: true });
  assert.deepEqual(recovered.errors, []);
  assert.equal(recovered.componentIndex, first.componentIndex);
  assert.deepEqual(recovered.relations, relations);
  assert.deepEqual(reads, [request.componentIndex, request.relations, request.relations]);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
});

test('a revoked or expired session on the remaining slot discards its old companion, even if it was previously valid', async () => {
  for (const status of [401, 403, 404, 409, 410]) {
    let round = 0;
    const calls = [];
    const { request, context } = fixture(async url => {
      calls.push(url);
      if (url === request.relations) return json(relations);
      return round === 0 ? hang() : round === 1 ? new Response(null, { status }) : json(index);
    });
    assert.deepEqual((await context.load(request)).errors, ['COMPONENT_INDEX_TIMEOUT']);
    round++;
    const denied = await context.load(request, {retry:true});
    assert.deepEqual(denied.errors, [`COMPONENT_INDEX_HTTP_${status}`]);
    assert.equal(denied.relations, null);
    assert.equal(denied.componentIndex, null);
    round++;
    assert.deepEqual((await context.load(request, {retry:true})).errors, []);
    assert.deepEqual(calls, [request.componentIndex, request.relations, request.componentIndex, request.componentIndex, request.relations]);
  }
});

test('dropping the directory grant before manual retry performs no GET and discards the retained slot', async () => {
  const calls = [];
  const {request, context} = fixture(async url => {
    calls.push(url);
    return url === request.componentIndex ? json(index) : hang();
  });
  await context.load(request);
  request.allowedActions = ['VIEW_MODEL'];
  const denied = await context.load(request, {retry:true});
  assert.equal(denied.componentIndex, null);
  assert.equal(denied.relations, null);
  assert.ok(denied.errors.length > 0);
  assert.deepEqual(calls, [request.componentIndex, request.relations]);
});

test('the real manual-retry handler republishes the recovered index, relations and covering priority after adopting semantic groups', async () => {
  const calls = [];
  const { request, dataset, context } = fixture(async url => {
    calls.push(url);
    return url === request.componentIndex ? json(index) : calls.filter(x => x === url).length === 1 ? hang() : json(relations);
  });
  await context.load(request);
  let published = false, indexed = false, applied = false;
  Object.assign(context, { federatedModel:null, treeRetryInFlight:false, selectedComponent:null, toolWorldOffsets:new Map(),
    nativeExplosion:{isBusy:()=>false,async setSemanticGroups(){}}, geometryLocalIds:new Set(), status:{},
    document:{documentElement:{dataset:{}}}, buildSemanticComponentIndex:()=>({stableIdToLocalIds:new Map()}),
    componentPanels:{setLoading(){},setError(_slot, message){assert.fail(message);}},
    setComponentData(sources) { published = Boolean(sources.componentIndex && sources.relations && !sources.errors.length); },
    refreshTreeIndexDiagnostics(sources) { assert.ok(published); assert.deepEqual(sources.relations,relations); indexed = true; },
    coveringDepthController:{dispose(){}},
    createTreeCoveringController() { assert.ok(indexed); return {state:'READY',async apply(){applied = true;}}; },
    viewerStyle:{palette:{COVERING:'test-color'}},
  });
  vm.runInContext(section('async function retryComponentTree()', '\nfunction createPropertiesWorkerClient(')
    + '\nglobalThis.retryTree = retryComponentTree;', context);
  await context.retryTree();
  assert.equal(published, true);
  assert.equal(indexed, true);
  assert.equal(applied, true);
  assert.equal(context.document.documentElement.dataset.coveringDepthState, 'ready');
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
  assert.deepEqual(calls, [request.componentIndex, request.relations, request.relations]);
});

test('a different request, generation, project, model, revision, session, slot, actions or non-retry read cannot reuse a companion', async () => {
  const cases = [
    ({request}) => ({ ...request }), 
    ({request, context}) => { context.viewerAbort = new AbortController(); return request; },
    ...Object.entries({projectId:'843', modelId:'80', revisionId:'125107', session:'bimsession_new',
      componentIndex:handle('c'), relations:handle('d'), allowedActions:['VIEW_MODEL','VIEW_COMPONENT_LIST','VIEW_COMPONENT_PROPERTIES']})
      .map(([k,v]) => ({request}) => { request[k]=v; return request; }),
    ({request,treeSourceLoader}) => {treeSourceLoader.cancel();return request;},
    ({request,context}) => {context.viewerAbort.abort();context.viewerAbort=new AbortController();return request;},
  ];
  for (const change of cases) {
    let round = 0; const reads = [];
    const f = fixture(async url => {
      reads.push(url);
      if (url === f.request.componentIndex) return json(index);
      return round ? json(relations) : hang();
    });
    assert.deepEqual((await f.context.load(f.request)).errors,['RELATIONS_TIMEOUT']);
    round++;
    const next = change(f);
    const recovered = await f.context.load(next,{retry:true});
    assert.deepEqual(recovered.errors,[]);
    assert.deepEqual(reads.slice(2), [next.componentIndex, next.relations]);
  }
  let round = 0; const reads = [];
  const f = fixture(async url => {
    reads.push(url); return url === f.request.componentIndex ? json(index) : round ? json(relations) : hang();
  });
  await f.context.load(f.request); round++;
  await f.context.load(f.request);
  assert.equal(reads.length,4);
});

test('invalid, truncated and unsupported index payloads are not reused; even an apparently complete prefix has to reach EOF', async () => {
  for (const bad of [
    () => new Response('{"broken":'), () => new Response(Uint8Array.from([255])),
    () => json({ ...index, schemaVersion:'unknown' }), () => json({ ...index, sourceSystem:'other' }),
    () => json({ ...index, components:{} }),
    () => new Response(new ReadableStream({ start(c){ c.enqueue(new TextEncoder().encode(JSON.stringify(index))); },
      pull(){ return new Promise(()=>{}); } })),
  ]) {
    let round=0; const reads = [];
    const f=fixture(async url => {
      reads.push(url);
      return url===f.request.componentIndex ? round ? json(index) : bad() : round ? json(relations) : hang();
    });
    await f.context.load(f.request);round++;
    assert.deepEqual((await f.context.load(f.request,{retry:true})).errors,[]);
    assert.deepEqual(reads.slice(2),[f.request.componentIndex,f.request.relations]);
  }
});

test('cancel or dispose during the remaining read releases the partial result and ignores late completion', async () => {
  for(const stop of ['cancel','dispose','abort']){
    let round=0, finish; const reads=[];
    const f=fixture(async url=>{
      reads.push(url);
      if(url===f.request.componentIndex)return json(index);
      if(!round)return hang();
      if(round===1)return new Promise(resolve=>{finish=resolve;});
      return json(relations);
    });
    await f.context.load(f.request);round++;
    const pending=f.context.load(f.request,{retry:true});
    if(stop==='abort')f.context.viewerAbort.abort();else f.treeSourceLoader[stop]();
    finish(json(relations));
    assert.equal(await pending,null);round++;
    if(stop==='abort')f.context.viewerAbort=new AbortController();
    const next=await f.context.load(f.request,{retry:true});
    if(stop==='dispose')assert.equal(next,null);
    else {assert.deepEqual(next.errors,[]);assert.deepEqual(reads.slice(-2),[f.request.componentIndex,f.request.relations]);}
  }
});
