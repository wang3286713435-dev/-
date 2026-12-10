import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import vm from 'node:vm';
import { buildSemanticComponentIndex } from '../src/viewer-selection.mjs';

const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const section = (start, end) => source.slice(source.indexOf(start), source.indexOf(end, source.indexOf(start) + start.length));

test('the actual native controller receives the current verified stable-component groups at creation', () => {
 const groups = new Map([['whole', [11, 12]]]); let options;
 const context = vm.createContext({ request: {}, fragments: {}, model: {}, buffer: new Uint8Array([1]), sourceModelId: 'source', camera: {},
  nativeExplosion: null, semanticComponentIndex: { stableIdToLocalIds: groups },
  setNativeExplosionBusy() {}, rebindNativeRenderModel() {}, createNativeExplosionController: value => { options = value; return {}; } });
 const start = source.indexOf('  nativeExplosion = request.federation ?');
 assert(start >= 0, 'native controller selection is present');
 vm.runInContext(source.slice(start, source.indexOf(';', start) + 1), context);
 assert.equal(options.semanticGroups, groups, 'render IDs must be grouped by the existing identity index');
});

test('tree retry adopts changed groups only after old-basis zero and then resolves selected geometry against the new map', async () => {
 const calls = [], sources = { componentIndex: { schemaVersion: 'bim-lw-component-index/1', components: [
  { localId: 11, sourceStableId: 'whole' }, { localId: 12, sourceStableId: 'whole' } ] } };
 let release; const gate = new Promise(resolve => { release = resolve; });
 const context = vm.createContext({ federatedModel: null, activeViewerRequest: {}, viewerDisposed: false, treeRetryInFlight: false, selectedComponent: { pickedLocalId: 12 },
  toolWorldOffsets:new Map(), geometryLocalIds: new Set([11, 12]), buildSemanticComponentIndex,
  componentPanels: { setLoading: () => {}, setError: () => {} }, loadComponentSources: async () => sources,
  nativeExplosion: { isBusy: () => false, getWorldOffsets:async()=>new Map(), async setSemanticGroups(groups, options) {
   assert.deepEqual(groups.get('whole'), [11, 12]); assert.equal(options.resetToZero, true);
   calls.push('zero-old-basis'); await gate; calls.push('groups-ready');
  } }, setComponentData: () => calls.push('set-new-index'), beginComponentAction: () => 7,
  applySelectionResult: async hit => { assert.equal(hit.localId, 12); calls.push('resolve-complete-selection'); },
  inspectSelection: () => calls.push('inspect-old'), status: {} });
 vm.runInContext(section('async function retryComponentTree(', '\nfunction createPropertiesWorkerClient(') + '\nglobalThis.retry=retryComponentTree;', context);
 const retry = context.retry(); for (let i = 0; i < 8; i++) await Promise.resolve();
 assert.deepEqual(calls, ['zero-old-basis'], 'new index and selection must not appear on the old explosion basis');
 const duplicate = context.retry(); for (let i = 0; i < 8; i++) await Promise.resolve();
 assert.deepEqual(calls, ['zero-old-basis'], 'a second retry must not race a pending basis update');
 release(); await retry;
 await duplicate;
 assert.deepEqual(calls, ['zero-old-basis', 'groups-ready', 'set-new-index', 'resolve-complete-selection']);
});

test('retry before native initialization leaves the loading state untouched and can be attempted after initialization', async () => {
 const calls = [];
 const context = vm.createContext({ federatedModel: null, activeViewerRequest: {}, viewerDisposed: false, treeRetryInFlight: false,
  nativeExplosion: null, status: {}, componentPanels: { setLoading: () => calls.push('loading') },
  loadComponentSources: async () => { calls.push('fetch'); return null; } });
 vm.runInContext(section('async function retryComponentTree(', '\nfunction createPropertiesWorkerClient(') + '\nglobalThis.retry=retryComponentTree;', context);
 await context.retry(); assert.deepEqual(calls, [], 'initialization must not strand the tree in a retry loading state');
 assert.equal(context.treeRetryInFlight, false);
 context.nativeExplosion = { isBusy: () => false };
 await context.retry(); assert.deepEqual(calls, ['loading', 'fetch']);
});
