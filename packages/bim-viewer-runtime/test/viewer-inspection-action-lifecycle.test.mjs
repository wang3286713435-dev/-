import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerFloorFilter } from '../src/viewer-floor-filter.mjs';
import {PerspectiveCamera,Vector3} from 'three';
import {captureCameraPose,hasCameraPoseChanged} from '../src/viewer-camera-pose.mjs';
const poseDependencies=()=>{const fallback=new PerspectiveCamera();return{camera:fallback,lastSubmittedCameraPose:null,hasCameraPoseChanged,captureCameraPose:(camera,target)=>captureCameraPose(camera?.quaternion?camera:fallback,target??new Vector3())};};
import { createComponentInteractions } from '../src/viewer-component-interactions.mjs';
import { NativeSelectionController } from '../src/native-selection-controller.mjs';
import { buildSemanticComponentIndex, resolveSemanticSelection } from '../src/viewer-selection.mjs';
import { createViewerToolState } from '../src/viewer-tool-state.mjs';

const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const section = (start, end) => {
  const first = source.indexOf(start);
  const last = source.indexOf(end, first + start.length);
  assert.ok(first >= 0 && last > first, `runtime section exists: ${start}`);
  return source.slice(first, last);
};
const deferred = () => {
  let resolve;
  const promise = new Promise((done) => { resolve = done; });
  return { promise, resolve };
};
const flush = async () => { for (let count = 0; count < 12; count += 1) await Promise.resolve(); };

function focusHarness({ initialPrecision = true, setLodMode, readBounds,
  metadataReady = Promise.resolve({}), admission = { allowed: true, code: 'PRECISION_CANDIDATE_ADMITTED' }, nativeController = null,
  onReveal=()=>{},onFocus=()=>{},focusEnvironment={} }) {
  const animations = [];
  const context = vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,...poseDependencies(),geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},

    model: { setLodMode }, componentPanels:{},
    LodMode: { ALL_VISIBLE: 'ALL_VISIBLE', DEFAULT: 'DEFAULT' },
    fragmentsRefresh: { force: async () => {} },
    displayTransforms: { refresh() {}, animate: (target) => animations.push(target) },
    displayedBounds: { read: readBounds },
    focusController: { cancel() {}, focus:onFocus },
    hiddenLocalIds: new Set(), status: {},
    requestAnimationFrame: (callback) => queueMicrotask(callback),
    initialPrecision, initialNativeExplosion: nativeController,
    readNativeComponentBounds: readBounds,
    modelMetadataReady: metadataReady,
    evaluatePrecisionAdmission: () => admission,
    activeViewerRequest: { fragmentSizeBytes: 10 },
    actualFragmentBytes: 10, geometryLocalIds: new Set([11, 12]),
    document: { documentElement: { dataset: {} } },
    beginComponentAction: () => context.runtime.cancelComponentFocus(),
    ...focusEnvironment,
  });
  context.revealFocusedMobileCanvas=onReveal;
  vm.runInContext(`
    let viewerDisposed = false, nativeExplosion = initialNativeExplosion;
    let precisionMode = initialPrecision, precisionDesired = initialPrecision;
    let geometryModeVersion = 0, geometryModeQueue = Promise.resolve();
    let focusGeneration = 0, focusPreparationCount = 0, focusDestination = null;
    let explosion = 0, explosionTarget = 0, explosionRequest = 0;
    ${section('async function setPrecisionGeometry(', '\nasync function viewerRequest(')}
    ${section('async function animateExplosion(', '\nfunction exactCategoryPattern(')}
    globalThis.runtime = { setPrecisionGeometry, cancelComponentFocus, focusComponent, animateExplosion,
      get precision() { return { current: precisionMode, desired: precisionDesired, preparing: focusPreparationCount }; } };
  `, context);
  return { ...context.runtime, animations, getPrecision: () => context.runtime.precision };
}

test('a focus waits for final ALL_VISIBLE after an already-running DEFAULT restoration', async () => {
  const restoration = deferred();
  let applied = 'ALL_VISIBLE';
  const inspectedModes = [];
  const runtime = focusHarness({
    setLodMode: async (mode) => {
      if (mode === 'DEFAULT') await restoration.promise;
      applied = mode;
    },
    readBounds: async () => { inspectedModes.push(applied); return null; },
  });
  const restoring = runtime.setPrecisionGeometry(false);
  await flush();
  const focusing = runtime.focusComponent({ stableId: 'B', localIds: [12] });
  await flush();
  assert.deepEqual(inspectedModes, [], 'no bounds may be read while an old DEFAULT transition is unresolved');
  restoration.resolve();
  await restoring;
  await focusing;
  assert.deepEqual(inspectedModes, ['ALL_VISIBLE']);
});

test('mobile focus closes panels and settles its final status layout before starting the camera animation',async()=>{
  const events=[],value={toArray:()=>[0,0,0]};
  const status={set textContent(text){if(text.startsWith('已定位'))events.push('final-status');}};
  const runtime=focusHarness({initialPrecision:false,nativeController:{isBusy:()=>false},
    readBounds:async()=>({bounds:{min:[0,0,0],max:[1,1,1]}}),onReveal:()=>events.push('reveal'),onFocus:()=>events.push('focus'),
    focusEnvironment:{status,mobileViewport:()=>true,model:{box:{min:value,max:value}},camera:{position:value,up:value,fov:42},controls:{target:value},
      componentPanels:{},wrap:{clientWidth:390,clientHeight:600},window:{matchMedia:()=>({matches:false})},
      computeComponentFocus:()=>({position:[1,1,1],target:[.5,.5,.5]}),
      requestAnimationFrame:callback=>{events.push('layout-frame');queueMicrotask(callback);}}});
  await runtime.focusComponent({stableId:'A',localIds:[11]});
  assert(events.includes('focus'));
  assert(events.indexOf('reveal')<events.indexOf('layout-frame'),'closing a mobile panel must not resize a running focus');
  assert(events.indexOf('final-status')<events.indexOf('layout-frame'),'a status wrap must settle before fitting');
  assert.equal(events.filter(value=>value==='layout-frame').length,2,'allow ResizeObserver to finish before the camera takes ownership');
});

test('unknown or over-budget precision data cannot enter ALL_VISIBLE while ordinary DEFAULT still works', async () => {
  const modes = [];
  const runtime = focusHarness({ initialPrecision: false,
    admission: { allowed: false, code: 'PRECISION_CANDIDATE_LIMIT_EXCEEDED' },
    setLodMode: async (mode) => modes.push(mode),
    readBounds: async () => { assert.fail('denied precision must not read all geometry'); },
  });
  await runtime.focusComponent({ stableId: 'B', localIds: [12] });
  await flush();
  assert.equal(modes.includes('ALL_VISIBLE'), false);
  assert.equal(await runtime.setPrecisionGeometry(false), true);
  assert.equal(modes.at(-1), 'DEFAULT');
});

test('native exploded focus uses selected SDK world boxes without requesting ALL_VISIBLE admission', async () => {
  const modes = [], calls = [];
  const runtime = focusHarness({ initialPrecision: false,
    nativeController: { isBusy: () => false },
    admission: { allowed: false, code: 'PRECISION_CANDIDATE_LIMIT_EXCEEDED' },
    setLodMode: async mode => modes.push(mode),
    readBounds: async ({localIds}) => { calls.push(localIds); return null; },
  });
  await runtime.focusComponent({stableId:'B',localIds:[12]});
  assert.deepEqual(calls, [[12]]);
  assert.equal(modes.includes('ALL_VISIBLE'),false);
});

test('show and focus restores only the hidden component then focuses its current displayed geometry', async () => {
  const calls = [];
  const componentTools = createViewerToolState({ revisionKey: 'p/m/r', geometryIds: [11, 12] });
  componentTools.setManualHidden([12]);
  const context = vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,...poseDependencies(),geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},

    nativeExplosion: null, groupVisibilityQueue: Promise.resolve(),
    componentTools, componentPanels: { setHiddenLocalIds() {} }, syncToolOverlay() {},
    model: { setVisible: async (ids, visible) => calls.push(['visible', ...ids, visible]) },
    hiddenLocalIds: new Set([12]), fragmentsRefresh: { force: async () => {} },
    beginComponentAction: () => 1, actionGeneration: 1, viewerDisposed: false,
    applySelectionResult: async ({ localId }) => calls.push(['select', localId]),
    focusComponent: async (component) => calls.push(['focus', ...component.localIds]),
  });
  vm.runInContext(`${section('async function applyEffectiveVisibility(', '\nasync function applyGhostIsolation(')}
    ${section('async function revealTreeComponent(', '\nfunction beginComponentAction(')}
    globalThis.reveal = revealTreeComponent;`, context);
  await context.reveal({ stableId: 'B', localIds: [12] });
  assert.deepEqual(calls, [['visible', 12, true], ['select', 12], ['focus', 12]]);
  assert.equal(context.hiddenLocalIds.has(12), false);
});

function actionHarness(selectionController, { realInspection = false, query = async () => null, pick,
  readBounds = async () => ({ min: [0, 0, 0], max: [1, 1, 1] }) } = {}) {
  const handlers = {};
  const details = [];
  const loading = {};
  const errors = [];
  const menus = [];
  let reopenCount = 0;
  const context = vm.createContext({reviewMeasurements:null,reviewRestoring:false,floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,...poseDependencies(),geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},

    // This harness exercises the legacy single-model path.
    federatedModel: null, federatedProperties: null,
    selectionController, handlers, details, resolveSemanticSelection,
    toolOverlay: { setSelection: selection => menus.push(selection) },
    toolAnchors: new Map(), toolWorldOffsets: new Map(), readToolBounds: readBounds,
    emitViewerState() {},
    semanticComponentIndex: buildSemanticComponentIndex({ schemaVersion: 'bim-lw-component-index/1',
      components: [{ localId: 11, sourceStableId: 'A' }, { localId: 12, sourceStableId: 'B' }] }),
    on: (target, type, listener) => target.addEventListener(type, listener),
    canvas: { addEventListener: (event, handler) => { handlers[event] = handler; } },
    controls: { addEventListener: (event, handler) => { handlers[`controls:${event}`] = handler; } },
    selectionGuard: { invalidate() {} }, componentInteractions: { cancel() {} }, tapGuard: { down() {} },
    propertiesClient: { cancel() {}, query },
    componentPanels: { reopenDetails() { reopenCount += 1; return true; }, select() {}, setDetail: (detail) => details.push(detail),
      setLoading: (kind, value) => { loading[kind] = value; },
      setError: (kind, message) => errors.push({ kind, message }) },
    componentData: { resolveLocalId: (id) => ({ stableId: 'A', pickedLocalId: id, localIds: [id] }) },
    hiddenLocalIds: new Set(), ensureProperties: async () => {},
    activeViewerRequest: { allowedActions: ['VIEW_COMPONENT_PROPERTIES'], properties: 'bound-properties' },
    coveringDepthController: { scanCurrentMaterials() {} }, renderLoop: { request() {} },
    status: {}, hideButton: {}, document: { documentElement: { dataset: {} } },
    categoryIndex: { itemToGroup: new Map() }, viewerStyle: { selectionColor: '#FFD400' },
    groupLabel: (group) => group,
    inspectSelection: (selection) => details.push(selection?.stableId ?? null),
    cancelComponentFocus() {}, syncDynamicCameraClipping() {},
    fragmentsRefresh: { update: async () => {} },
    model: {}, displayTransforms: { animate() {} }, setPrecisionGeometry: async () => true,
  });
  vm.runInContext(`
    let viewerDisposed = false, nativeExplosion = null, actionGeneration = 1, inspectionGeneration = 1, selectionAnchorGeneration = 0;
    let inspectionPending = false, displayVersion = 0, applyingFocus = false;
    let explosionBusy=false,sectionDragging=false,cancelLineSection=null,sectionCameraResetting=false;
    let explosionRequest = 0, explosionTarget = 0, explosion = 0, precisionMode = true;
    let precisionDesired = true, focusPreparationCount = 0, focusDestination = null;
    let selectedComponent = { stableId: 'A', localIds: [11], pickedLocalId: 11 };
    ${section('function currentToolTarget(', '\nfunction emitViewerState(')}
    ${section('function offsetFor(', '\nasync function readToolBounds(')}
    ${section('async function syncSelectionMenu(', '\nfunction syncToolOverlay(')}
    ${section('function beginComponentAction(', '\nasync function focusTreeComponent(')}
    ${realInspection ? section('async function inspectSelection(', '\nasync function selectTreeComponent(') : ''}
    ${section('async function animateExplosion(', '\nfunction exactCategoryPattern(')}
    ${section('async function applySelectionResult(', '\nasync function selectAt(')}
    ${section("on(canvas, 'pointerdown'", "\non(canvas, 'pointermove'")}
    ${section("on(canvas, 'wheel'", "\non(window, 'resize'")}
    globalThis.onDisplayChange = ({ progress }) => {
      ${section('    onChange: ({ progress }) => {', '\n    } });').replace('    onChange: ({ progress }) => {', '')}
    };
    globalThis.runtime = { applySelectionResult, animateExplosion, inspectSelection, beginComponentAction, handlers,
      displayChanged: onDisplayChange,
      setApplyingFocus(value) { applyingFocus = value; },
      get selection() { return selectedComponent; },
      get generation() { return actionGeneration; },
      get displayVersion() { return displayVersion; } };
  `, context);
  if (pick) context.componentInteractions = createComponentInteractions({
    pick, resolveLocalId: (id) => resolveSemanticSelection(context.semanticComponentIndex, id),
    getVersion: () => context.runtime.displayVersion,
    onSelect: (component) => context.runtime.applySelectionResult(component ? { localId: component.pickedLocalId } : null, context.runtime.generation),
    onFocus: async () => {},
  });
  return { ...context.runtime, details, loading, errors, menus, getSelection: () => context.runtime.selection, getReopenCount: () => reopenCount,
    click: async (point = {}) => { context.runtime.beginComponentAction(); return context.componentInteractions.click(point); } };
}

async function pendingNativePaint() {
  const refresh = deferred();
  let blockNextRefresh = false;
  const native = new NativeSelectionController({
    model: { setColor: async () => {} },
    fragments: { update: async () => {
      if (blockNextRefresh) { blockNextRefresh = false; await refresh.promise; }
    } },
    resolveBaseColor: () => '#5B8DB8', createColor: (value) => value,
  });
  await native.select({ stableId: 'A', localIds: [11], color: '#FFD400' });
  blockNextRefresh = true;
  return { refresh, native };
}

test('wheel changes the view without rolling a resolved B highlight back to A', async () => {
  const { refresh, native } = await pendingNativePaint();
  const runtime = actionHarness(native);
  const painting = runtime.applySelectionResult({ localId: 12 }, 1);
  await flush();
  runtime.handlers.wheel();
  refresh.resolve();
  await painting;
  assert.equal(native.current.stableId, 'B');
  assert.equal(runtime.getSelection().stableId, 'B');
  await flush(); assert.equal(runtime.menus.at(-1).key, 'B');
});

test('passive controls damping preserves an already-resolved selection while its native paint settles', async () => {
  const { refresh, native } = await pendingNativePaint();
  const runtime = actionHarness(native);
  const painting = runtime.applySelectionResult({ localId: 12 }, 1);
  await flush();
  runtime.handlers['controls:change']();
  refresh.resolve(); await painting;
  assert.equal(native.current.stableId, 'B');
  assert.equal(runtime.getSelection().stableId, 'B');
});

test('a new pointer gesture preserves a resolved native highlight but invalidates an unresolved screen hit', async () => {
  const { refresh, native } = await pendingNativePaint();
  const runtime = actionHarness(native);
  const painting = runtime.applySelectionResult({ localId: 12 }, 1);
  await flush(); runtime.handlers.pointerdown({ pointerId: 1 });
  refresh.resolve(); await painting;
  assert.equal(native.current.stableId, 'B');
  assert.equal(runtime.getSelection().stableId, 'B');

  const hit = deferred();
  const pending = actionHarness(native, { pick: () => hit.promise });
  const picking = pending.click();
  pending.handlers.pointerdown({ pointerId: 2 });
  hit.resolve({ localId: 12 });
  assert.equal(await picking, false, 'a hit from before the next gesture must never be applied');
  assert.equal(pending.getSelection().stableId, 'A');
});

test('a valid short tap still selects B when passive damping changes the camera before its screen hit resolves', async () => {
  const hit = deferred();
  const selected = [];
  const runtime = actionHarness({ cancelPending() {}, async select(component) {
    selected.push(component.stableId); return { accepted: true, mode: 'NATIVE_COLOR' };
  } }, { pick: () => hit.promise });
  const picking = runtime.click();
  runtime.handlers['controls:change']();
  hit.resolve({ localId: 12 });
  assert.equal(await picking, true);
  assert.deepEqual(selected, ['B']);
  assert.equal(runtime.getSelection().stableId, 'B');
});

test('wheel invalidates an unresolved screen hit without resurrecting a previous selection', async () => {
  const hit = deferred();
  const runtime = actionHarness({ cancelPending() {}, async select() { assert.fail('stale hit must not paint'); } },
    { pick: () => hit.promise });
  const picking = runtime.click();
  runtime.handlers.wheel(); hit.resolve({ localId: 12 });
  assert.equal(await picking, false);
  assert.equal(runtime.getSelection().stableId, 'A');
});

test('an explosion request cancels an already-painting selection but preserves the stable one', async () => {
  const { refresh, native } = await pendingNativePaint();
  const runtime = actionHarness(native);
  const painting = runtime.applySelectionResult({ localId: 12 }, 1);
  await flush();
  await runtime.animateExplosion(0.5);
  refresh.resolve(); await painting;
  assert.equal(native.current.stableId, 'A');
  assert.equal(runtime.getSelection().stableId, 'A');
});

test('a later explosion frame also cancels selection started during its animation', async () => {
  const { refresh, native } = await pendingNativePaint();
  const runtime = actionHarness(native);
  const painting = runtime.applySelectionResult({ localId: 12 }, 1);
  await flush(); runtime.displayChanged({ progress: 0.25 });
  refresh.resolve(); await painting;
  assert.equal(native.current.stableId, 'A');
  assert.equal(runtime.getSelection().stableId, 'A');
});

test('display cancellation suppresses late details and settles their loading state without clearing stable selection', async () => {
  const response = deferred();
  const runtime = actionHarness({ cancelPending() {} }, {
    realInspection: true, query: () => response.promise,
  });
  const reading = runtime.inspectSelection({ stableId: 'A', pickedLocalId: 11, localIds: [11] });
  await flush();
  assert.equal(runtime.loading.detail, true);
  runtime.handlers.wheel();
  response.resolve({ detail: { stableId: 'A', name: 'obsolete detail' } });
  await reading;
  assert.deepEqual(runtime.details, []);
  assert.equal(runtime.loading.detail, false, 'cancelled properties must not leave a permanent spinner');
  assert.equal(runtime.getSelection().stableId, 'A');
  assert.equal(runtime.errors.at(-1).kind, 'detail');
});

test('focus-generated controls updates do not cancel its current selection or property request', async () => {
  const response = deferred();
  const runtime = actionHarness({ cancelPending() {} }, {
    realInspection: true, query: () => response.promise,
  });
  const reading = runtime.inspectSelection({ stableId: 'A', pickedLocalId: 11, localIds: [11] });
  await flush();
  runtime.setApplyingFocus(true);
  runtime.handlers['controls:change']();
  runtime.setApplyingFocus(false);
  response.resolve({ detail: { stableId: 'A', name: 'current detail' } });
  await reading;
  assert.equal(runtime.details[0].name, 'current detail');
  assert.equal(runtime.loading.detail, false);
  assert.equal(runtime.errors.length, 0);
  assert.equal(runtime.getSelection().stableId, 'A');
});

test('cancelling a preparing focus restores DEFAULT after its late ALL_VISIBLE operation settles', async () => {
  const preparation = deferred();
  const modes = [];
  let boundReads = 0;
  const runtime = focusHarness({ initialPrecision: false,
    setLodMode: async (mode) => {
      if (mode === 'ALL_VISIBLE') await preparation.promise;
      modes.push(mode);
    },
    readBounds: async () => { boundReads += 1; return null; },
  });
  const focusing = runtime.focusComponent({ stableId: 'B', localIds: [12] });
  await flush(); runtime.cancelComponentFocus();
  preparation.resolve(); await focusing; await flush();
  assert.deepEqual(modes, ['ALL_VISIBLE', 'DEFAULT']);
  assert.equal(boundReads, 0);
  assert.equal(runtime.getPrecision().current, false);
  assert.equal(runtime.getPrecision().desired, false);
  assert.equal(runtime.getPrecision().preparing, 0);
});

test('a quick explosion return to zero supersedes a pending precision enable and restores DEFAULT', async () => {
  const preparation = deferred();
  const modes = [];
  const runtime = focusHarness({ initialPrecision: false,
    setLodMode: async (mode) => {
      if (mode === 'ALL_VISIBLE') await preparation.promise;
      modes.push(mode);
    }, readBounds: async () => null,
  });
  const exploding = runtime.animateExplosion(1);
  await flush();
  await runtime.animateExplosion(0);
  preparation.resolve(); await exploding; await flush();
  assert.deepEqual(runtime.animations, [0], 'old explosion cannot restart after a zero request');
  assert.deepEqual(modes, ['ALL_VISIBLE', 'DEFAULT']);
  assert.equal(runtime.getPrecision().current, false);
  assert.equal(runtime.getPrecision().desired, false);
});

test('a repeat selection for double-click focus preserves the stable component pending details', async () => {
  const response = deferred();
  const runtime = actionHarness({ cancelPending() {} }, {
    realInspection: true, query: () => response.promise,
  });
  const reading = runtime.inspectSelection({ stableId: 'A', pickedLocalId: 11, localIds: [11] });
  await flush();
  const generation = runtime.beginComponentAction();
  await runtime.applySelectionResult({ localId: 11 }, generation);
  response.resolve({ detail: { stableId: 'A', name: 'same component detail' } });
  await reading;
  assert.equal(runtime.details[0]?.name, 'same component detail');
  assert.equal(runtime.errors.length, 0);
});

test('same component reselection reopens details without repainting its existing material', async () => {
 const runtime=actionHarness({cancelPending(){},select:async()=>assert.fail('same semantic component must not repaint')});
 await runtime.applySelectionResult({localId:11},runtime.generation);
 assert.equal(runtime.getReopenCount(),1);
 assert.equal(runtime.getSelection().stableId,'A');
});

test('late A bounds cannot move the component menu back from a resolved and highlighted B', async () => {
  const oldBounds = deferred(); let reads = 0;
  const runtime = actionHarness({ cancelPending() {}, async select() { return { accepted: true, mode: 'NATIVE_COLOR' }; } },
    { readBounds: () => ++reads === 1 ? oldBounds.promise : Promise.resolve({ min: [2, 2, 2], max: [4, 4, 4] }) });
  await runtime.applySelectionResult({ localId: 11 }, runtime.generation);
  await runtime.applySelectionResult({ localId: 12 }, runtime.generation); await flush();
  assert.equal(runtime.menus.at(-1).key, 'B');
  oldBounds.resolve({ min: [-10, -10, -10], max: [-8, -8, -8] }); await flush();
  assert.equal(runtime.getSelection().stableId, 'B');
  assert.ok(runtime.menus.every(menu => menu.key === 'B'));
});
