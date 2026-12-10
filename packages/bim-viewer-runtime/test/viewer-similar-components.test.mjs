import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerComponentData } from '../src/viewer-component-data.mjs';
import { createFederatedComponentData } from '../src/viewer-federation-data.mjs';

const index = components => ({ schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID', components });
const component = (localId, sourceStableId, ifcClass) => ({ localId, sourceStableId, ifcClass, name: '相同名字不能决定相似类别' });
const floor = (localId, name, members) => ({ localId, sourceStableId: `floor-${localId}`, ifcClass: 'IfcBuildingStorey', name,
  children: members.map(record => ({ ...record, children: [] })) });

test('similar slabs include every semantic part only within the selected floor, excluding walls in the broad architecture category', () => {
  const a = component(1, 'slab-a', 'IfcSlab'), aPart = component(2, 'slab-a', 'IfcSlab');
  const b = component(3, 'slab-b', 'IfcSlab'), otherFloor = component(4, 'slab-c', 'IfcSlab');
  const wall = component(5, 'wall', 'IfcWall');
  const data = createViewerComponentData({ componentIndex: index([a, aPart, b, otherFloor, wall]),
    geometryLocalIds: new Set([1, 2, 3, 4, 5]),
    relations: { schemaVersion: 'bim-lw-relations/1', spatialTree: [floor(101, 'B1', [a, b, wall]), floor(102, 'B2', [otherFloor])] } });
  const floorId = data.floorOptions.find(option => option.name === 'B1').id;
  assert.equal(typeof data.getSimilarGroup, 'function');
  const group = data.getSimilarGroup('slab-a', { floorId });
  assert.deepEqual(group.stableIds, ['slab-a', 'slab-b']);
  assert.deepEqual(group.localIds, [1, 2, 3]);
  assert.equal(group.componentCount, 2);
  assert.equal(group.label, '楼板');
  assert.equal(typeof group.key, 'string');
  assert(Object.isFrozen(group));
});

test('federated peers keep equal source GUIDs separate while honoring a shared real IFC floor', () => {
  const make = key => {
    const first = component(1, 'same-guid', 'IfcSlab'), part = component(2, 'same-guid', 'IfcSlab');
    const peer = component(3, 'slab-b', 'IfcSlab'), other = component(4, 'slab-c', 'IfcSlab');
    return { key, name: key, request: { revisionId: `revision-${key}`, allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'] },
      geometryIds: [1, 2, 3, 4], componentIndex: index([first, part, peer, other]),
      relations: { schemaVersion: 'bim-lw-relations/1', spatialTree: [{ localId: 100, sourceStableId: 'same-building',
        ifcClass: 'IfcBuilding', name: '同一建筑', children: [floor(101, 'B1', [first, peer]), floor(102, 'B2', [other])] }] } };
  };
  const data = createFederatedComponentData({ members: [make('A'), make('S')],
    model: { toRuntimeId: (key, id) => (key === 'A' ? 1000 : 2000) + id } });
  const sharedFloor = data.floorOptions.find(option => option.name === 'B1');
  assert.equal(sharedFloor.matchEvidence, 'IFC_BUILDING_AND_STOREY_GUID');
  const group = data.getSimilarGroup(JSON.stringify(['A', 'same-guid']), { floorId: sharedFloor.id });
  assert.deepEqual(group.stableIds, [JSON.stringify(['A', 'same-guid']), JSON.stringify(['A', 'slab-b'])]);
  assert.deepEqual(group.localIds, [1001, 1002, 1003]);
  assert.equal(group.componentCount, 2);
  assert.notEqual(group.key, data.getSimilarGroup(JSON.stringify(['S', 'same-guid']), { floorId: sharedFloor.id }).key);
  assert.equal(data.getSimilarGroup('same-guid', { floorId: sharedFloor.id }), null);
});

test('sprinklers never hide non-sprinkler fire terminals with the same effective IFC class', () => {
  const data = createViewerComponentData({ componentIndex: index([
    { ...component(1, 'sprinkler-a', 'IfcFireSuppressionTerminal'), typePredefinedType: 'SPRINKLER' },
    { ...component(2, 'sprinkler-b', 'IfcFlowTerminal'), ifcTypeClass: 'IfcFireSuppressionTerminalType', typePredefinedType: 'SPRINKLER' },
    { ...component(3, 'hydrant', 'IfcFireSuppressionTerminal'), typePredefinedType: 'FIREHYDRANT' },
  ]) });
  const sprinkler = data.getSimilarGroup('sprinkler-a');
  assert.deepEqual(sprinkler.localIds, [1, 2]);
  assert.equal(sprinkler.label, '喷头');
  const hydrant = data.getSimilarGroup('hydrant');
  assert.deepEqual(hydrant.localIds, [3]);
  assert.notEqual(sprinkler.key, hydrant.key);
});

test('unknown or out-of-floor targets cannot create a bulk group, while standard-case walls join walls', () => {
  const wall = component(1, 'wall', 'IfcWall'), standard = component(2, 'standard-wall', 'IfcWallStandardCase');
  const unknown = component(3, 'unknown', 'IfcUnknownThing'), other = component(4, 'other-wall', 'IfcWall');
  const data = createViewerComponentData({ componentIndex: index([wall, standard, unknown, other]),
    relations: { schemaVersion: 'bim-lw-relations/1', spatialTree: [floor(101, 'B1', [wall, standard, unknown]), floor(102, 'B2', [other])] } });
  const floorId = data.floorOptions.find(option => option.name === 'B1').id;
  assert.equal(data.getSimilarGroup('unknown'), null);
  assert.equal(data.getSimilarGroup('absent'), null);
  assert.equal(data.getSimilarGroup('other-wall', { floorId }), null);
  const group = data.getSimilarGroup('standard-wall', { floorId });
  assert.deepEqual(group.localIds, [1, 2]);
  assert.equal(group.componentCount, 2);
  assert.equal(group.label, '墙');
  assert.equal(group.key, data.getSimilarGroup('wall', { floorId }).key);
});
