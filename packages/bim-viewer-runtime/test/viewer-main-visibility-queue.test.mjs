import {installDisplayOpacityHarness} from './fixtures/display-opacity-harness.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerToolState } from '../src/viewer-tool-state.mjs';
import { partitionIsolation } from '../src/viewer-visibility.mjs';
import { createViewerFloorFilter } from '../src/viewer-floor-filter.mjs';
import { getViewerSelectionToolTarget } from '../src/viewer-similar-selection.mjs';
const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const section = (start, end) => source.slice(source.indexOf(start), source.indexOf(end, source.indexOf(start) + start.length));
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };
const flush = async () => { for (let i = 0; i < 12; i++) await Promise.resolve(); };

function visibilityHarness({ initialHidden = [], deferredRefresh = false } = {}) {
  const gate = deferred(), refreshGate = deferred(), calls = [], handlers = new Map();
  if (!deferredRefresh) refreshGate.resolve();
  const nodes = new Map();
  const node = name => {
    if (!nodes.has(name)) nodes.set(name, { disabled: false, addEventListener: (_, callback) => handlers.set(name, callback), setAttribute() {} });
    return nodes.get(name);
  };
  const componentTools = createViewerToolState({ revisionKey: 'p/m/r', geometryIds: [11, 12] });
  componentTools.setManualHidden(initialHidden);
  const model = { visible: new Map([[11, !initialHidden.includes(11)], [12, !initialHidden.includes(12)]]),
    async setVisible(ids, value) { calls.push(['write-start', ids, value]); await gate.promise; ids.forEach(id => this.visible.set(id, value)); calls.push(['write-finished']); },
    async resetVisible() { calls.push(['reset-start']); await gate.promise; this.visible.set(11, true); this.visible.set(12, true); calls.push(['reset-finished']); },
    onViewUpdated: { remove() {} },
  };
  const context = vm.createContext({levelOrbit:null,similarSelectionTask:null,reviewMeasurements:null,getViewerSelectionToolTarget,componentLabel:id=>String(id),refreshInteractiveAppearance:async()=>{},wrapInteractiveExplosion:async basis=>basis,geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,modelOpacityDirty:false,applyPendingModelOpacity:async()=>{},
 displayVersion:0,componentInteractions:null,window:{clearTimeout(){}},sectionAppearanceTimer:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},
 console, model, calls, document: { documentElement: { dataset: {} }, querySelector: node },
    // Single-model queues have no federation owner or member-panel barrier.
    federatedModel: null, federationPanel: null, federationRetrying: false,
    viewCube: {setEnabled(value){context.cubeEnabled=value;}},roamControls:null,loading:{hidden:true},
    hideButton: node('hide'), controls: { enabled: true }, status: {}, hiddenLocalIds: new Set(initialHidden), componentTools,
    activeViewerRequest: { projectId: 'p', modelId: 'm', revisionId: 'r', allowedActions: ['VIEW_MODEL'] },
    componentData: null, syncSelectionMenu() {}, syncToolOverlay() {}, emitViewerState() {},
    axisDimensions: { show() { calls.push(['dimensions-show']); }, clear() { calls.push(['dimensions-clear']); } },
    readToolBounds: async () => ({ min: [0, 0, 0], max: [1, 1, 1] }),
    offsetFor: () => [0, 0, 0],
    sectionTools: { setEnabled() {}, remove() {}, move() {}, flip() {}, setHelpersVisible() {} },
    toolOverlay: { setBusy() {} }, ghostIsolation: { settled: async () => {}, setTarget: async ids => calls.push(['ghost', ids]) },
    on: (target, type, callback) => target.addEventListener(type, callback),
    geometryLocalIds: new Set([11, 12]), componentPanels: { setHiddenLocalIds() {} }, viewerStyle: { palette: { COVERING: '#aaa' } },
    invalidatePendingScreenPick() {}, cancelComponentFocus() {}, tapGuard: { cancelAll() {} },
    cancelLineSection:null,stopSectionOrbitMotion(){},
    preparationFrame: { clear() {}, capture() { calls.push(['capture']); } },
    fragmentsRefresh: { async force() { calls.push(['refresh-start']); await refreshGate.promise; calls.push(['refresh']); } },
    partitionIsolation,
    inspectSelection() {}, renderLoop: { request() {}, restart() {} }, explodeSlider: {}, explodeValue: {},
    applyModelMaterialStyle: async () => { calls.push(['style']); },
    applySelectionResult: async () => { calls.push(['selection']); }, focusComponent: async () => { calls.push(['focus']); },
  });
  installDisplayOpacityHarness(context);
 vm.runInContext(`let selectedComponent={stableId:'A',localIds:[11],pickedLocalId:11}, viewerDisposed=false, actionGeneration=0;
    let explosionBusy=false,nativeExplosion={isBusy:()=>explosionBusy},selectionController={queue:Promise.resolve(),clear:async()=>true};
    let groupPaintQueue=Promise.resolve(),groupVisibilityQueue=Promise.resolve(),geometryModeQueue=Promise.resolve(),toolQueue=Promise.resolve();
    let dimensionBounds=null;
    let modelViewRenderListener=null,displayTransforms=null,gpuPicker=null,displayedBounds=null,explosion=0;
    let coveringDepthController={apply:async()=>calls.push(['covering']),scanCurrentMaterials(){}};
    function beginComponentAction(){return ++actionGeneration;}
    async function animateExplosion(){calls.push(['zero-request']);await setNativeExplosionBusy(true);calls.push(['zero-applied']);}
    ${section('function toolRevisionKey(', '\nfunction emitViewerState(')}
    ${section('async function applyEffectiveVisibility(', '\nfunction modelToolBounds(')}
    ${section('async function applyComponentGroupAction(', '\nasync function retryComponentTree(')}
    ${section('async function setNativeExplosionBusy(', '\nasync function playNativeExplosionTransition(')}
    ${section('async function revealTreeComponent(', '\nfunction beginComponentAction(')}
    ${section("document.querySelector('#restore').addEventListener", "colorsToggle.addEventListener('click'")}
    globalThis.busy=setNativeExplosionBusy;globalThis.reveal=revealTreeComponent;
    globalThis.queueDone=()=>groupVisibilityQueue;globalThis.newIntent=()=>++actionGeneration;
    globalThis.dispatch=dispatchToolCommand;globalThis.groupAction=applyComponentGroupAction;
    globalThis.select=(id)=>{selectedComponent={stableId:id===11?'A':'B',localIds:[id],pickedLocalId:id};};
    globalThis.selection=()=>selectedComponent;
    globalThis.replaceClear=clear=>{selectionController.clear=clear;};
    globalThis.floorChange=event=>applyFloorFilterChange(event);
  `, context);
  return { context, model, gate, refreshGate, calls, handlers, componentTools };
}

test('explosion busy barrier waits for a pending shared component Hide write and its hidden-ID commit', async () => {
  const h = visibilityHarness();
  const hiding = h.context.dispatch({ type: 'hide' }); await flush();
  let busySettled = false;
  const busy = h.context.busy(true).then(() => { busySettled = true; }); await flush();
  assert.equal(busySettled, false, 'Editor must not start before the pending Hide RPC/hidden set commits');
  assert.equal(h.context.cubeEnabled,false,'direction inputs are disabled while explosion owns camera input');
  assert.equal(h.calls.some(([type]) => type === 'capture'), false);
  h.gate.resolve(); await Promise.all([hiding, busy]);
  assert.deepEqual([...h.context.hiddenLocalIds], [11]);
  assert.equal(h.model.visible.get(11), false);
  assert.ok(h.calls.findIndex(([type]) => type === 'capture') > h.calls.findIndex(([type]) => type === 'write-finished'));
});

test('floor selection changes the real scene and clearing it retains a manual hide', async () => {
  const h=visibilityHarness({initialHidden:[11]});h.gate.resolve();
  const data={floorOptions:[{id:'f1',name:'F1'}],getFloorLocalIds:()=>[11]};h.context.componentData=data;
  assert.equal(await h.context.floorChange({floorId:'f1',data}),true);
  assert.equal(h.model.visible.get(11),false,'manual owner still hides the floor member');
  assert.equal(h.model.visible.get(12),false,'another floor is hidden in the SDK scene');
  assert.equal(await h.context.floorChange({floorId:'',data}),true);
  assert.equal(h.model.visible.get(11),false,'clearing a floor must not remove a manual hide');
  assert.equal(h.model.visible.get(12),true);
});

test('a rapid floor change repairs SDK writes made by the superseded floor', async () => {
  const h=visibilityHarness();
  const data={floorOptions:[{id:'f1',name:'F1'},{id:'f2',name:'F2'}],getFloorLocalIds:id=>id==='f1'?[11]:[12]};h.context.componentData=data;
  const first=h.context.floorChange({floorId:'f1',data});await flush();
  const second=h.context.floorChange({floorId:'f2',data});await flush();
  h.gate.resolve();await Promise.all([first,second]);
  assert.equal(h.model.visible.get(11),false);assert.equal(h.model.visible.get(12),true);
  assert.deepEqual([...h.context.hiddenLocalIds],[11]);
});

test('a newer valid component selection cannot cancel the independent floor visibility commit', async () => {
  const h=visibilityHarness(),clearing=deferred();h.gate.resolve();h.context.select(12);
  const data={floorOptions:[{id:'f1',name:'F1'}],getFloorLocalIds:()=>[11]};h.context.componentData=data;
  h.context.replaceClear(()=>clearing.promise);
  const filtering=h.context.floorChange({floorId:'f1',data});await flush();
  h.context.select(11);clearing.resolve(false);
  assert.equal(await filtering,true);
  assert.equal(h.model.visible.get(12),false,'the old outside-floor selection does not retain its geometry');
  assert.equal(h.context.selection().localIds[0],11,'the newer inside-floor selection is retained');
});

test('a floor selected during explosion applies once the render model busy barrier ends', async () => {
  const h=visibilityHarness();h.gate.resolve();await h.context.busy(true);
  const data={floorOptions:[{id:'f1',name:'F1'}],getFloorLocalIds:()=>[11]};h.context.componentData=data;
  await h.context.floorChange({floorId:'f1',data});
  assert.equal(h.model.visible.get(12),true,'no SDK visibility mutation during native rebind');
  await h.context.busy(false);await h.context.queueDone();
  assert.equal(h.model.visible.get(12),false);assert.equal(h.model.visible.get(11),true);
});

test('restore all releases manual hides while the selected floor remains effective', async () => {
  const h=visibilityHarness({initialHidden:[11]});h.gate.resolve();
  const data={floorOptions:[{id:'f1',name:'F1'}],getFloorLocalIds:()=>[11]};h.context.componentData=data;
  await h.context.floorChange({floorId:'f1',data});await h.handlers.get('#restore')();
  assert.equal(h.model.visible.get(11),true);assert.equal(h.model.visible.get(12),false);
  assert.equal(h.context.floorSceneFilter.getState().floorId,'f1');
  assert.deepEqual(h.componentTools.manualHiddenIds(),[]);
});

test('explosion busy barrier waits for both halves of directory group Isolate before rebinding', async () => {
  const h = visibilityHarness({ initialHidden: [11] });
  const isolating = h.context.groupAction({ action: 'isolate', localIds: [11], name: 'A group' }); await flush();
  let busySettled = false;
  const busy = h.context.busy(true).then(() => { busySettled = true; }); await flush();
  assert.equal(busySettled, false, 'pending Isolate writes must settle before target preparation');
  h.gate.resolve(); await Promise.all([isolating, busy]);
  assert.deepEqual([...h.context.hiddenLocalIds], [12]);
  assert.equal(h.model.visible.get(11), true); assert.equal(h.model.visible.get(12), false);
  assert.equal(h.calls.filter(([type]) => type === 'write-finished').length, 2);
  assert.equal(h.calls.at(-1)[0], 'capture');
});

test('explosion busy barrier waits for a detail Reveal write and hidden-ID deletion', async () => {
  const h = visibilityHarness({ initialHidden: [11] });
  const revealing = h.context.reveal({ localIds: [11] }); await flush();
  let busySettled = false;
  const busy = h.context.busy(true).then(() => { busySettled = true; }); await flush();
  assert.equal(busySettled, false, 'Reveal cannot be replayed as still hidden on the next model');
  h.gate.resolve(); await Promise.all([revealing, busy]);
  assert.deepEqual([...h.context.hiddenLocalIds], []); assert.equal(h.model.visible.get(11), true);
  assert.ok(h.calls.findIndex(([type]) => type === 'selection') < h.calls.findIndex(([type]) => type === 'capture'));
});

test('Restore commits visibility and style before explosion, with native zero outside the visibility barrier', { timeout: 1000 }, async () => {
  const h = visibilityHarness({ initialHidden: [11] });
  const restoring = h.handlers.get('#restore')(); await flush();
  let busySettled = false;
  const busy = h.context.busy(true).then(() => { busySettled = true; }); await flush();
  assert.equal(busySettled, false, 'Restore visibility/style must be included in the same rebind barrier');
  h.gate.resolve(); await Promise.all([restoring, busy]);
  assert.deepEqual([...h.context.hiddenLocalIds], []); assert.equal(h.model.visible.get(11), true);
  assert.ok(h.calls.findIndex(([type]) => type === 'capture') > h.calls.findIndex(([type]) => type === 'style'));
  assert.ok(h.calls.some(([type]) => type === 'zero-applied'), 'awaiting the busy barrier from native zero must not await its own queue entry');
});

test('shared component Hide drains the native display update before the old frame can be captured', { timeout: 1000 }, async () => {
  const h = visibilityHarness({ deferredRefresh: true });
  const hiding = h.context.dispatch({ type: 'hide' }); await flush();
  let busySettled = false;
  const busy = h.context.busy(true).then(() => { busySettled = true; });
  h.gate.resolve(); await flush();
  assert.equal(h.model.visible.get(11), false, 'the native visibility write has already completed');
  assert.deepEqual([...h.context.hiddenLocalIds], [11], 'the hidden-ID commit precedes tile refresh');
  assert(h.calls.some(([type]) => type === 'refresh-start'), 'the actual shared command reached the deferred refresh');
  assert.equal(busySettled, false, 'Editor rebind must also await tile refresh after the visibility RPC settles');
  assert.equal(h.calls.some(([type]) => type === 'capture'), false, 'the old frame cannot be captured while refresh is pending');
  h.refreshGate.resolve(); await Promise.all([hiding, busy]);
  const write = h.calls.findIndex(([type]) => type === 'write-finished');
  const refresh = h.calls.findIndex(([type]) => type === 'refresh');
  const capture = h.calls.findIndex(([type]) => type === 'capture');
  assert.ok(refresh > write && capture > refresh, 'snapshot preparation must show the completed Hide, after tile updates drain');
});

test('component tools coexist and each close only releases its own effect and visibility ownership', async () => {
  const h = visibilityHarness(); h.gate.resolve();
  assert.equal(await h.context.dispatch({ type: 'hide' }), true);
  const hiddenTool = h.componentTools.find('hide');
  assert.equal(h.model.visible.get(11), false);
  h.context.select(12);
  assert.equal(await h.context.dispatch({ type: 'dimensions' }), true);
  assert.equal(await h.context.dispatch({ type: 'isolate' }), true);
  const dimensions = h.componentTools.find('dimensions'), isolation = h.componentTools.find('isolate');
  assert.equal(h.componentTools.list().length, 3);
  assert.deepEqual(h.componentTools.hiddenIds(), [11]);
  assert.deepEqual(h.calls.filter(([type]) => type === 'ghost').at(-1), ['ghost', [12]]);

  assert.equal(await h.context.dispatch({ type: 'close', id: dimensions.id }), true);
  assert.equal(h.calls.filter(([type]) => type === 'dimensions-clear').length, 1);
  assert.ok(h.componentTools.get(hiddenTool.id)); assert.ok(h.componentTools.get(isolation.id));
  assert.equal(h.model.visible.get(11), false);

  h.componentTools.setManualHidden([11]);
  assert.equal(await h.context.dispatch({ type: 'close', id: hiddenTool.id }), true);
  assert.equal(h.model.visible.get(11), false, 'closing tool Hide cannot undo the tree group owner of the same ID');
  assert.deepEqual(h.componentTools.hiddenIds(), [11]);
  assert.equal(await h.context.dispatch({ type: 'close', id: isolation.id }), true);
  assert.deepEqual(h.calls.filter(([type]) => type === 'ghost').at(-1), ['ghost', null]);
  assert.equal(h.componentTools.list().length, 0);
  assert.equal(h.model.visible.get(12), true);
});

test('Hide captures A before its queue runs without clearing a newer resolved selection B', async () => {
  const h = visibilityHarness();
  const hiding = h.context.dispatch({ type: 'hide' });
  h.context.select(12); await flush(); h.gate.resolve();
  assert.equal(await hiding, true);
  assert.deepEqual(h.componentTools.find('hide').target.localIds, [11]);
  assert.equal(h.context.selection().stableId, 'B');
  assert.equal(h.model.visible.get(11), false); assert.equal(h.model.visible.get(12), true);
});

test('a new tool command during native busy fails promptly and can be retried after the barrier settles', { timeout: 1000 }, async () => {
  const h = visibilityHarness();
  await h.context.busy(true);
  assert.equal(await h.context.dispatch({ type: 'hide' }), false);
  assert.equal(h.componentTools.list().length, 0);
  assert.match(h.context.status.textContent, /等待.*展开/);
  // Both queue aliases contain the rejected operation. A second busy barrier
  // must catch that rejection, rather than awaiting its own operation forever.
  await h.context.busy(true);
  await h.context.busy(false); h.gate.resolve();
  assert.equal(await h.context.dispatch({ type: 'hide' }), true);
  assert.equal(h.model.visible.get(11), false);
});

test('the actual visibility queue applies and clears a source/system mask without touching manual hides', async () => {
  const h = visibilityHarness({initialHidden: [11]});
  h.gate.resolve();
  const scope = 'system:["A",7]';
  const data = {
    sourceOptions: [{id: 'A'}], systemOptions: [{id: scope}],
    getBrowseView: () => ({componentCount: 1}),
    getBrowseFilterLocalIds: ({sourceKey, systemId}) => {
      assert.equal(sourceKey, 'A');
      assert.equal(systemId, scope);
      return [11];
    },
  };
  h.context.componentData = data;
  assert.equal(await h.context.floorChange({sourceKey: 'A', systemId: scope, data}), true);
  assert.equal(h.model.visible.get(12), false);
  assert.equal(h.model.visible.get(11), false);
  assert.match(h.context.status.textContent, /符合筛选 1 个构件/);
  assert.equal(await h.context.floorChange({data}), true);
  assert.equal(h.model.visible.get(12), true);
  assert.equal(h.model.visible.get(11), false);
});
