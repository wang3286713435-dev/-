import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerComponentData } from '../src/viewer-component-data.mjs';

test('a tree cannot manufacture a geometry identity absent from the loaded fixed model', () => {
  const data = createViewerComponentData({ componentIndex: {
    schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID',
    components: [{ localId: 1, sourceStableId: 'known', ifcClass: 'IfcWall' },
      { localId: 2, sourceStableId: 'foreign', ifcClass: 'IfcWall' }],
  }, geometryLocalIds: new Set([1]) });
  assert.equal(data.getComponent('known')?.localIds[0], 1);
  assert.equal(data.getComponent('foreign'), null);
});

const componentIndex = (components) => ({
  schemaVersion: 'bim-lw-component-index/1',
  sourceSystem: 'IFC_GLOBAL_ID',
  components,
});

test('real spatial names and parent paths remain distinct for components with duplicate display names', () => {
  const data = createViewerComponentData({
    componentIndex: componentIndex([
      { localId: 1, sourceStableId: 'wall-a', ifcClass: 'IfcWall' },
      { localId: 2, sourceStableId: 'wall-b', ifcClass: 'IfcWall' },
    ]),
    relations: { schemaVersion: 'bim-lw-relations/1', spatialTree: [{
      localId: 100, sourceStableId: 'building-guid', ifcClass: 'IfcBuilding', name: '办公楼',
      children: [
        { localId: 1, sourceStableId: 'wall-a', ifcClass: 'IfcWall', name: '同名墙', children: [] },
        { localId: 2, sourceStableId: 'wall-b', ifcClass: 'IfcWall', name: '同名墙', children: [] },
      ],
    }] },
    modelMetadata: { schemaVersion: 'bim-lw-model-metadata/1', lengthUnit: 'MILLI_METRE' },
  });
  assert.equal(data.state, 'spatial');
  const root = data.roots[0];
  assert.equal(root.name, '办公楼');
  assert.deepEqual(data.getChildren(root.nodeId).items.map((node) => node.stableId), ['wall-a', 'wall-b']);
  assert.equal(data.getComponent('wall-a').name, '同名墙');
  assert.deepEqual(data.ancestors('wall-b').map((node) => node.name), ['办公楼']);
  assert.equal(data.getComponent('wall-a').units.modelLengthUnit, 'MILLI_METRE');
  assert.equal(data.getComponent('wall-a').identifiers.sourceStableId, 'wall-a');
});

test('one semantic component retains every geometry local ID without inventing issued codes', () => {
  const input = componentIndex([
    { localId: 2, sourceStableId: 'wall-guid', ifcClass: 'IfcWall' },
    { localId: 1, sourceStableId: 'wall-guid', ifcClass: 'IfcWall' },
  ]);
  const before = JSON.stringify(input);
  const data = createViewerComponentData({ componentIndex: input });
  assert.deepEqual(data.getComponent('wall-guid').localIds, [1, 2]);
  assert.equal(data.resolveLocalId(2).stableId, 'wall-guid');
  assert.equal(data.getComponent('wall-guid').workerComponentCode, null);
  assert.equal(data.getComponent('wall-guid').filePlatformCode, null);
  assert.equal(data.getComponent('wall-guid').name, null);
  assert.equal(JSON.stringify(input), before);
});

test('cyclic and unknown spatial references degrade to honest type groups without ghost components', () => {
  const cycle = { localId: 100, ifcClass: 'IfcBuilding', name: '循环', children: [] };
  cycle.children.push(cycle, { localId: 999, sourceStableId: 'unknown', ifcClass: 'IfcWall', children: [] });
  const data = createViewerComponentData({
    componentIndex: componentIndex([{ localId: 1, sourceStableId: 'wall-a', ifcClass: 'IfcWall' }]),
    relations: { schemaVersion: 'bim-lw-relations/1', spatialTree: [cycle] },
  });
  assert.equal(data.state, 'type-groups');
  assert.equal(data.roots[0].name, 'IfcWall');
  assert.equal(data.roots[0].source, 'IFC_TYPE_GROUP');
  assert.deepEqual(data.getChildren(data.roots[0].nodeId).items.map((node) => node.stableId), ['wall-a']);
  assert.equal(data.resolveLocalId(999), null);
  assert.ok(data.diagnostics.includes('SPATIAL_CYCLE'));
  assert.ok(data.diagnostics.includes('SPATIAL_UNKNOWN_REFERENCE'));
});

test('tree and search pages enforce bounded results and reject a foreign component-index schema', () => {
  const entries = Array.from({ length: 450 }, (_, offset) => ({
    localId: offset + 1, sourceStableId: `guid-${offset}`, ifcClass: 'IfcPipeSegment',
  }));
  const data = createViewerComponentData({ componentIndex: componentIndex(entries) });
  const page = data.getChildren(data.roots[0].nodeId, { offset: 200, limit: 100_000 });
  assert.equal(page.items.length, 200);
  assert.equal(page.total, 450);
  assert.equal(page.nextOffset, 400);
  assert.equal(page.hasMore, true);
  assert.equal(data.search('IfcPipeSegment', { limit: 100_000 }).items.length, 200);
  assert.equal(data.search('guid-449').items[0].stableId, 'guid-449');
  assert.equal(data.getChildren('unknown-node').total, 0);
  const invalid = createViewerComponentData({ componentIndex: { ...componentIndex(entries), sourceSystem: 'FOREIGN' } });
  assert.equal(invalid.resolveLocalId(1), null);
  assert.ok(invalid.diagnostics.includes('COMPONENT_INDEX_UNSUPPORTED'));
});

test('repeated ancestor identities and mismatched stable references cannot manufacture a hierarchy or rename a real component', () => {
  const data = createViewerComponentData({
    componentIndex: componentIndex([{ localId: 1, sourceStableId: 'wall-a', ifcClass: 'IfcWall' }]),
    relations: { schemaVersion: 'bim-lw-relations/1', spatialTree: [{
      localId: 100, ifcClass: 'IfcBuilding', name: '真实建筑', sourceStableId: 'building-guid',
      children: [{ localId: 100, ifcClass: 'IfcBuilding', name: '伪造循环', children: [
        { localId: 1, sourceStableId: 'wall-a', ifcClass: 'IfcWall', name: '循环下的名称', children: [] },
      ] }, { localId: 1, sourceStableId: 'wrong-guid', ifcClass: 'IfcWall', name: '错误名称', children: [] }],
    }] },
  });
  assert.ok(data.diagnostics.includes('SPATIAL_CYCLE'));
  assert.ok(data.diagnostics.includes('SPATIAL_UNKNOWN_REFERENCE'));
  assert.equal(data.getComponent('wall-a').name, null);
  assert.equal(data.state, 'type-groups');
});

test('async search yields to the event loop and preserves the complete paged result', async () => {
  const entries = Array.from({ length: 2500 }, (_, index) => ({
    localId: index + 1, sourceStableId: `wall-${index}`, ifcClass: 'IfcWall',
  }));
  const data = createViewerComponentData({ componentIndex: componentIndex(entries) });
  let eventLoopWasAvailable = false;
  const tick = setTimeout(() => { eventLoopWasAvailable = true; }, 0);
  const reply = await data.searchAsync('IfcWall', { offset: 2400, limit: 200 });
  clearTimeout(tick);
  assert.equal(eventLoopWasAvailable, true);
  assert.equal(reply.total, 2500);
  assert.equal(reply.items.length, 100);
  assert.equal(reply.items[0].stableId, 'wall-2400');
  assert.equal(reply.hasMore, false);
  assert.equal(reply.nextOffset, null);
});

test('async scans are cancelled by abort, replacement queries and explicit cache release', async () => {
  const entries = Array.from({ length: 2500 }, (_, index) => ({
    localId: index + 1, sourceStableId: `wall-${index}`, ifcClass: 'IfcWall',
  }));
  const data = createViewerComponentData({ componentIndex: componentIndex(entries) });
  const controller = new AbortController();
  const aborted = data.searchAsync('IfcWall', { signal: controller.signal });
  controller.abort();
  assert.equal(await aborted, null);
  const stale = data.searchAsync('IfcWall');
  const current = data.searchAsync('wall-2499');
  assert.equal(await stale, null);
  assert.equal((await current).total, 1);
  const released = data.searchAsync('IfcWall');
  data.clearSearch();
  assert.equal(await released, null);
  assert.equal((await data.searchAsync('not-present')).total, 0);
});

test('page reads reuse one search scan and resolve only the requested child slice', async () => {
  const entries = Array.from({ length: 2500 }, (_, index) => ({
    localId: index + 1, sourceStableId: `wall-${index}`, ifcClass: 'IfcWall',
  }));
  const data = createViewerComponentData({ componentIndex: componentIndex(entries) });
  await data.searchAsync('IfcWall');
  const originalLower = String.prototype.toLocaleLowerCase;
  let folded = 0;
  String.prototype.toLocaleLowerCase = function (...args) {
    folded++;
    return Reflect.apply(originalLower, this, args);
  };
  try {
    assert.equal(data.search('IfcWall', { offset: 200 }).total, 2500);
    assert.equal((await data.searchAsync('IfcWall', { offset: 2400 })).total, 2500);
    assert.equal(folded, 2, 'only normalize the two query strings, not the entire model again');
  } finally {
    String.prototype.toLocaleLowerCase = originalLower;
  }
  const originalGet = Map.prototype.get;
  let reads = 0;
  Map.prototype.get = function (...args) {
    reads++;
    return Reflect.apply(originalGet, this, args);
  };
  try {
    const reply = data.getChildren(data.roots[0].nodeId, { offset: 2400, limit: 200 });
    assert.equal(reply.items.length, 100);
    assert.equal(reads, 101, 'read the child ID list once and only resolve the 100 requested nodes');
  } finally {
    Map.prototype.get = originalGet;
  }
});

test('one semantic component with many geometry IDs cannot bypass the async work budget', async () => {
  const entries = Array.from({ length: 5000 }, (_, index) => ({
    localId: index + 1, sourceStableId: 'one-wall', ifcClass: 'IfcWall',
  }));
  const data = createViewerComponentData({ componentIndex: componentIndex(entries) });
  let eventLoopWasAvailable = false;
  const tick = setTimeout(() => { eventLoopWasAvailable = true; }, 0);
  const result = await data.searchAsync('not-present');
  clearTimeout(tick);
  assert.equal(eventLoopWasAvailable, true);
  assert.equal(result.total, 0);
});

test('category browsing uses verified type facts while original IFC identity and real floor paths remain intact',()=>{
 const data=createViewerComponentData({componentIndex:componentIndex([{localId:11,sourceStableId:'pipe',ifcClass:'IfcFlowSegment',name:'构件11'}]),
  relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[{localId:100,ifcClass:'IfcBuildingStorey',name:'地下二层',children:[{localId:11,sourceStableId:'pipe',ifcClass:'IfcFlowSegment',name:'构件11',children:[]}]}]},
  engineeringClassification:{byLocalId:new Map([[11,{typeId:101,typeGlobalId:'type-guid',typeName:'商业给水管',resolvedIfcTypeClass:'IfcPipeSegmentType',systemIds:[501]}]]),
   unresolvedByLocalId:new Map(),typesById:new Map([[101,{typeId:101,typeGlobalId:'type-guid',typeName:'商业给水管',familyName:'圆形管道',ifcTypeClass:'IfcPipeSegmentType'}]]),
   systemsById:new Map([[501,{systemId:501,systemGlobalId:'system-guid',systemName:'真实给水系统'}]])}});
 const view=data.getBrowseView();assert.equal(view.state,'category-types');
 assert.deepEqual(view.getRoots().items.map(n=>n.name),['管道']);
 assert.deepEqual(view.ancestors('pipe').map(n=>n.name),['管道','圆形管道 · 商业给水管']);
 assert.equal(data.getComponent('pipe').ifcClass,'IfcFlowSegment');assert.equal(data.getComponent('pipe').stableId,'pipe');
 assert.deepEqual(data.ancestors('pipe').map(n=>n.name),['地下二层']);
 assert.equal(data.floorOptions[0].name,'地下二层');assert.equal(data.systemOptions[0].name,'真实给水系统');
 assert.equal(data.getBrowseView({floorId:data.floorOptions[0].id,systemId:501}).getRoots().items[0].componentCount,1);
});

test('the optional floor browser retains spatial paths and filters without changing the default category view',()=>{
 const data=createViewerComponentData({componentIndex:componentIndex([{localId:11,sourceStableId:'a',ifcClass:'IfcPipeSegment'},{localId:12,sourceStableId:'b',ifcClass:'IfcPipeSegment'}]),
  relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[{localId:100,ifcClass:'IfcBuilding',name:'真实建筑',children:[
   {localId:101,ifcClass:'IfcBuildingStorey',name:'B1',children:[{localId:11,sourceStableId:'a',ifcClass:'IfcPipeSegment',children:[]}]},
   {localId:102,ifcClass:'IfcBuildingStorey',name:'B2',children:[{localId:12,sourceStableId:'b',ifcClass:'IfcPipeSegment',children:[]}]},
  ]}]}});
 const floor=data.floorOptions.find(f=>f.name==='B1');
 const spatial=data.getBrowseView({mode:'spatial',floorId:floor.id});
 assert.equal(spatial.getRoots().items[0].name,'真实建筑');
 assert.deepEqual(spatial.groupLocalIds(spatial.getRoots().items[0].nodeId),[11]);
 assert.deepEqual(spatial.ancestors('a').map(n=>n.name),['真实建筑','B1']);
 assert.equal(spatial.hasComponent('b'),false);
 assert.equal(data.getBrowseView().getRoots().items[0].name,'管道');
});

test('floor membership exposes real building/storey identities and complete geometry without changing the browse view', () => {
 const index=componentIndex([{localId:1,sourceStableId:'wall-a',ifcClass:'IfcWall'},{localId:2,sourceStableId:'wall-a',ifcClass:'IfcWall'},
  {localId:3,sourceStableId:'unassigned',ifcClass:'IfcPipeSegment'}]);
 const relations={schemaVersion:'bim-lw-relations/1',spatialTree:[{localId:100,sourceStableId:'building-guid',ifcClass:'IfcBuilding',name:'办公楼',children:[
  {localId:101,sourceStableId:'storey-guid',ifcClass:'IfcBuildingStorey',name:'F3',children:[{localId:1,sourceStableId:'wall-a',ifcClass:'IfcWall',children:[]}]},
 ]}]};
 const before=JSON.stringify(relations),data=createViewerComponentData({componentIndex:index,relations,geometryLocalIds:new Set([1,2,3,4])});
 const floor=data.floorOptions[0],view=data.getBrowseView();
 assert.deepEqual(floor.spatialIdentity,{buildingGuid:'building-guid',storeyGuid:'storey-guid',source:'IFC_RELATIONS'});
 assert.deepEqual(data.getFloorLocalIds(floor.id),[1,2]);
 assert.deepEqual(data.getFloorLocalIds('unassigned'),[3,4]);
 assert.deepEqual(data.getFloorLocalIds(''),[1,2,3,4]);
 assert.deepEqual(data.getFloorLocalIds('foreign-floor'),[]);
 assert.equal(data.getBrowseView(),view,'membership must not replace the displayed tree/search view');
 assert.equal(JSON.stringify(relations),before);assert(Object.isFrozen(data.getFloorLocalIds(floor.id)));
});

test('loaded geometry missing a semantic record remains explicitly unassigned rather than assigned to a guessed floor',()=>{
 const data=createViewerComponentData({componentIndex:componentIndex([{localId:1,sourceStableId:'wall',ifcClass:'IfcWall'}]),geometryLocalIds:new Set([1,99]),
  relations:{schemaVersion:'bim-lw-relations/1',spatialTree:[{localId:10,sourceStableId:'building',ifcClass:'IfcBuilding',children:[
   {localId:11,sourceStableId:'floor',ifcClass:'IfcBuildingStorey',name:'F3',children:[{localId:1,sourceStableId:'wall',ifcClass:'IfcWall',children:[]}]},
  ]}]}});
 assert.equal(data.hasUnassignedFloor,true);assert.deepEqual(data.getFloorLocalIds('unassigned'),[99]);
 assert.deepEqual(data.getFloorLocalIds(data.floorOptions[0].id),[1]);assert.equal(data.resolveLocalId(99),null);
});
