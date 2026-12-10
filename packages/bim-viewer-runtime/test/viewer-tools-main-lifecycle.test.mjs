import {installDisplayOpacityHarness} from './fixtures/display-opacity-harness.mjs';
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { createViewerFloorFilter } from '../src/viewer-floor-filter.mjs';
import { createViewerToolState } from '../src/viewer-tool-state.mjs';
import { createGhostIsolationController } from '../src/viewer-ghost-isolation.mjs';
import { Vector2 } from 'three';
import { buildSemanticComponentIndex, resolveSemanticSelection } from '../src/viewer-selection.mjs';

const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const section = (start, end) => {
  const first = source.indexOf(start), last = source.indexOf(end, first + start.length);
  assert.ok(first >= 0 && last > first, `Runtime section exists: ${start}`);
  return source.slice(first, last);
};
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const flush = async () => { for (let index = 0; index < 12; index++) await Promise.resolve(); };

function harness() {
  let failVisibility = false;
  const writes = [];
  const makeModel = name => ({ name, visible: new Map([[11, true], [12, true]]),
    async setVisible(ids, value) {
      writes.push([name, 'visible', [...ids], value]);
      if (failVisibility) throw new Error('Visibility RPC failed');
      for (const id of ids) this.visible.set(id, value);
    },
    async setOpacity(ids, alpha) { writes.push([name, 'opacity', [...ids], alpha]); },
  });
  const makeTools = revisionKey => createViewerToolState({ revisionKey, geometryIds: [11, 12] });
  const context = vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,refreshInteractiveAppearance:async()=>{},wrapInteractiveExplosion:async basis=>basis,geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},

    federatedModel: null, viewerStyle: {opacity:1},
    model: makeModel('old'), componentTools: makeTools('p/m/r'), viewerDisposed: false,
    activeViewerRequest: { projectId: 'p', modelId: 'm', revisionId: 'r', allowedActions: ['VIEW_MODEL'] },
    selectedComponent: { stableId: 'A', pickedLocalId: 11, localIds: [11] }, componentData: null,
    toolQueue: Promise.resolve(), groupVisibilityQueue: Promise.resolve(), hiddenLocalIds: new Set(),
    nativeExplosion: null, selectionController: { clear: async () => true },
    componentPanels: { setHiddenLocalIds() {} }, hideButton: {}, status: { textContent: 'old' },
    readToolBounds: async () => ({ min: [0, 0, 0], max: [1, 1, 1] }),
    offsetFor: () => [0, 0, 0], dimensionBounds: null,
    axisDimensions: { show() {}, clear() {} }, sectionTools: { remove() {}, move() {}, flip() {}, setHelpersVisible() {} },
    fragmentsRefresh: { force: async () => {} },
    inspectSelection() {}, syncSelectionMenu() {}, syncToolOverlay() {}, emitViewerState() {},
  });
  const makeGhost = () => createGhostIsolationController({ getModel: () => context.model,
    geometryIds: [11, 12], sourceOpacityGroups: [{ opacity: 1, localIds: [11, 12] }] });
  context.ghostIsolation = makeGhost();
  installDisplayOpacityHarness(context);
 vm.runInContext(`${section('function toolRevisionKey(', '\nfunction emitViewerState(')}
    ${section('async function applyEffectiveVisibility(', '\nfunction modelToolBounds(')}
    globalThis.dispatch = dispatchToolCommand; globalThis.applyVisibility = applyEffectiveVisibility;`, context);
  return { context, writes, makeModel, makeTools, makeGhost, setFailVisibility(value) { failVisibility = value; } };
}

function clippingHarness(force) {
  const calls = [];
  const context = vm.createContext({floorSceneFilter:createViewerFloorFilter(),floorFilterPending:false,geometryUnitBinding:{unit:null},bindGeometryUnit:()=>({unit:null}),closeTools(){},mobileViewport:()=>false,revealFocusedMobileCanvas(){},canvas:{},
 displayVersion:0,componentInteractions:null,scheduleSectionAppearance(){},clearSectionContours(){},sectionCaps:{clear(){}},sectionContours:{clear(){}},

    clipRefreshVersion: 0, clipRefreshRunning: false, clipRefreshOwner: null, clipRefreshPromise: Promise.resolve(), viewerDisposed: false,
    fragmentsRefresh: { force }, status: {}, nativeExplosion: null, explosion: 0,
    model: { raycast: async () => { calls.push('raycast'); return { localId: 11 }; } },
    camera: {}, canvas: {}, THREE: { Vector2 }, gpuPicker: null,
  });
  installDisplayOpacityHarness(context);
 vm.runInContext(`${section('function scheduleClipRefresh(', '\nfunction toolRevisionKey(')}
    globalThis.schedule = scheduleClipRefresh;
    globalThis.pick = ({${section('    pick: async (point) => {', '\n    resolveLocalId:')}}).pick;`, context);
  return { context, calls };
}

test('failed Hide close retains its owner so the same X can retry visibility restoration', async () => {
  const h = harness();
  assert.equal(await h.context.dispatch({ type: 'hide' }), true);
  const owner = h.context.componentTools.find('hide');
  assert.equal(h.context.model.visible.get(11), false);
  h.setFailVisibility(true);
  assert.equal(await h.context.dispatch({ type: 'close', id: owner.id }), false);
  assert.ok(h.context.componentTools.get(owner.id), 'a failed close must retain the owner and its retryable tool identity');
  assert.deepEqual(h.context.componentTools.hiddenIds(), [11]);
  h.setFailVisibility(false);
  assert.equal(await h.context.dispatch({ type: 'close', id: owner.id }), true);
  assert.equal(h.context.componentTools.get(owner.id), null);
  assert.equal(h.context.model.visible.get(11), true);
});

test('a rejected bounds request from the old revision cannot overwrite the new model status', async () => {
  const h = harness(), pendingBounds = deferred();
  h.context.readToolBounds = () => pendingBounds.promise;
  const oldCommand = h.context.dispatch({ type: 'dimensions' }); await flush();
  h.context.componentTools.dispose(); h.context.ghostIsolation.dispose();
  h.context.componentTools = h.makeTools('p/m/r2'); h.context.model = h.makeModel('new');
  h.context.activeViewerRequest = { ...h.context.activeViewerRequest, revisionId: 'r2' };
  h.context.ghostIsolation = h.makeGhost(); h.context.status.textContent = '新模型已就绪';
  pendingBounds.reject(new Error('旧模型已释放'));
  assert.equal(await oldCommand, false);
  assert.equal(h.context.status.textContent, '新模型已就绪');
  assert.equal(h.context.componentTools.list().length, 0);
  assert.equal(h.writes.length, 0);
});

test('screen picking waits for every coalesced clipping revision and both forced refresh rounds', async () => {
  const rounds = Array.from({ length: 4 }, deferred); let count = 0;
  const h = clippingHarness(() => rounds[count++].promise);
  h.context.schedule(); await flush();
  const picking = h.context.pick({ clientX: 2, clientY: 3 });
  h.context.schedule();
  for (let index = 0; index < 3; index++) {
    rounds[index].resolve(); await flush();
    assert.equal(h.calls.length, 0, 'raycast cannot run while a newer clipping refresh is pending');
  }
  rounds[3].resolve();
  assert.equal((await picking).localId, 11); assert.equal(count, 4);
  assert.deepEqual(h.calls, ['raycast']);
});

test('a pending old-model clip refresh cannot swallow the first clip update of its replacement', async () => {
  const oldRound = deferred(); let oldCalls = 0, newCalls = 0;
  const h = clippingHarness(() => ++oldCalls === 1 ? oldRound.promise : Promise.resolve());
  h.context.schedule(); await flush();
  h.context.fragmentsRefresh = { force: async () => { newCalls++; } };
  h.context.schedule();
  const picking = h.context.pick({ clientX: 2, clientY: 3 });
  oldRound.resolve(); await picking; await flush();
  assert.ok(newCalls >= 2, 'new-model clipping must drain on the new refresh adapter before public raycast');
  assert.deepEqual(h.calls, ['raycast']);
});

test('a late old-model visibility write cannot commit IDs or write its second half onto the new model', async () => {
  const h = harness(), pending = deferred(), oldModel = h.context.model;
  h.context.hiddenLocalIds.add(12); oldModel.visible.set(12, false);
  h.context.componentTools.activate('hide', { key: 'A', localIds: [11] });
  oldModel.setVisible = async (ids, value) => { h.writes.push(['old', 'visible', [...ids], value]); await pending.promise; };
  const applying = h.context.applyVisibility(); await flush();
  h.context.componentTools.dispose(); h.context.componentTools = h.makeTools('p/m/r2');
  h.context.componentTools.setManualHidden([12]); h.context.model = h.makeModel('new');
  h.context.model.visible.set(12, false); h.context.hiddenLocalIds = new Set([12]);
  pending.resolve(); assert.equal(await applying, false);
  assert.deepEqual([...h.context.hiddenLocalIds], [12]);
  assert.deepEqual([...h.context.model.visible], [[11, true], [12, false]]);
  assert.ok(h.writes.every(([name]) => name === 'old'));
  assert.equal(h.writes.length, 1, 'the stale show-12 half is never sent after the hide-11 await');
});

test('disposing an in-flight ghost controller stops remaining opacity groups from touching its replacement model', async () => {
  const h = harness(), pending = deferred();
  h.context.model.setOpacity = async (ids, alpha) => { h.writes.push(['old', 'opacity', [...ids], alpha]); await pending.promise; };
  const isolating = h.context.dispatch({ type: 'isolate' }); await flush();
  assert.equal(h.writes.length, 1, 'the first public opacity group is genuinely in flight');
  h.context.componentTools.dispose(); h.context.ghostIsolation.dispose();
  h.context.componentTools = h.makeTools('p/m/r2'); h.context.model = h.makeModel('new');
  h.context.activeViewerRequest = { ...h.context.activeViewerRequest, revisionId: 'r2' };
  h.context.ghostIsolation = h.makeGhost(); h.context.status.textContent = '新模型已就绪';
  pending.resolve(); assert.equal(await isolating, false);
  assert.equal(h.writes.length, 1, 'the remaining old-model alpha group is cancelled');
  assert.equal(h.context.componentTools.list().length, 0);
  assert.equal(h.context.ghostIsolation.target(), null);
  assert.equal(h.context.status.textContent, '新模型已就绪');
});

test('dimensions and Hide use every render ID of the resolved stable component and close independently', async () => {
  const h = harness(), reads = [];
  const index = buildSemanticComponentIndex({ schemaVersion: 'bim-lw-component-index/1',
    components: [{ localId: 11, sourceStableId: 'source-A' }, { localId: 12, sourceStableId: 'source-A' }] });
  h.context.selectedComponent = resolveSemanticSelection(index, 12);
  h.context.readToolBounds = async target => { reads.push([...target.localIds]); return { min: [0, 0, 0], max: [2, 2, 2] }; };
  assert.equal(await h.context.dispatch({ type: 'dimensions' }), true);
  assert.equal(await h.context.dispatch({ type: 'hide' }), true);
  assert.deepEqual(reads, [[11, 12]]);
  for (const entry of h.context.componentTools.list()) {
    assert.equal(entry.target.key, 'source-A'); assert.deepEqual(entry.target.localIds, [11, 12]);
    assert.equal(entry.target.pickedLocalId, 12);
  }
  assert.deepEqual([...h.context.model.visible], [[11, false], [12, false]]);
  const hide = h.context.componentTools.find('hide');
  assert.equal(await h.context.dispatch({ type: 'close', id: hide.id }), true);
  assert.deepEqual([...h.context.model.visible], [[11, true], [12, true]]);
  assert.equal(h.context.componentTools.find('dimensions').target.key, 'source-A');
});

test('queued dimension rollback restores bounds from its queue checkpoint instead of an earlier dispatch snapshot', async () => {
  const h = harness(), bReady = deferred();
  const aBounds = { min: [0, 0, 0], max: [1, 1, 1] };
  const bBounds = { min: [10, 10, 10], max: [11, 11, 11] };
  const cBounds = { min: [20, 20, 20], max: [21, 21, 21] };
  let displayed = null, reads = 0;
  h.context.readToolBounds = () => ++reads === 1 ? aBounds : reads === 2 ? bReady.promise : cBounds;
  h.context.axisDimensions.show = ({ bounds }) => { if (bounds === cBounds) throw new Error('C dimension presentation failed'); displayed = bounds; };
  assert.equal(await h.context.dispatch({ type: 'dimensions' }), true);
  h.context.selectedComponent = { stableId: 'B', localIds: [12], pickedLocalId: 12 };
  const b = h.context.dispatch({ type: 'dimensions' }); await flush();
  h.context.selectedComponent = { stableId: 'A', localIds: [11], pickedLocalId: 11 };
  const c = h.context.dispatch({ type: 'dimensions' });
  bReady.resolve(bBounds); assert.equal(await b, true); assert.equal(await c, false);
  assert.equal(h.context.componentTools.find('dimensions').target.key, 'B');
  assert.equal(h.context.dimensionBounds, bBounds);
  assert.equal(displayed, bBounds, 'the restored B owner must display B geometry rather than old A bounds');
});

test('Hide A cannot clear newer B details when its native clear is superseded during the await', async () => {
  const h = harness(), clear = deferred(), inspected = [];
  h.context.selectionController.clear = () => clear.promise;
  h.context.inspectSelection = value => inspected.push(value);
  const hiding = h.context.dispatch({ type: 'hide' }); await flush();
  h.context.selectedComponent = { stableId: 'B', localIds: [12], pickedLocalId: 12 };
  clear.resolve(false); assert.equal(await hiding, true);
  assert.equal(h.context.selectedComponent.stableId, 'B');
  assert.deepEqual(inspected, [], 'the old A command must not cancel or close the details for newer B');
  assert.equal(h.context.model.visible.get(11), false); assert.equal(h.context.model.visible.get(12), true);
});
