import test from 'node:test';
import assert from 'node:assert/strict';
import { buildCategoryIndex, classifyIfcCategory, DEFAULT_PALETTE, DEFAULT_SELECTION_COLOR, resolveStoredViewerStyle } from '../src/viewer-colors.mjs';

const fact = (sourceIfcClass, resolvedIfcTypeClass, localId) => ({ localId, sourceIfcClass, resolvedIfcTypeClass,
  sourceStableId: `ifc-instance-${localId}`, typeId: localId + 100, relId: localId + 200 });

test('shared model defaults distinguish engineering disciplines while preserving an explicit selection color', () => {
  assert.deepEqual(Object.fromEntries(['DUCT', 'PIPE', 'ELECTRICAL', 'EQUIPMENT', 'COVERING', 'PROXY']
    .map(key => [key, DEFAULT_PALETTE[key]])), {
    DUCT: '#1677FF', PIPE: '#58C91E', ELECTRICAL: '#E000A8',
    EQUIPMENT: '#F07818', COVERING: '#00AFC5', PROXY: '#8754D8',
  });
  const selectedStyle = resolveStoredViewerStyle({ selectionColor: '#ffd500' });
  assert.equal(selectedStyle.selectionColor, '#FFD500');
  assert.equal(DEFAULT_SELECTION_COLOR, '#FFD400');
  assert.equal(resolveStoredViewerStyle(null).selectionColor, '#FFD400');
});

test('explicit IFC2X3 type relations refine generic flow instances into the shared Collab engineering groups', () => {
  const categories = { IfcFlowSegment: [1, 2, 3], IfcFlowFitting: [4], IfcFlowTerminal: [5],
    IfcBuildingElementProxy: [6], IfcSpace: [7] };
  const before = JSON.stringify(categories);
  const facts = new Map([
    [1, fact('IfcFlowSegment', 'IfcPipeSegmentType', 1)],
    [2, fact('IfcFlowSegment', 'IfcDuctSegmentType', 2)],
    [3, fact('IfcFlowSegment', 'IfcCableCarrierSegmentType', 3)],
    [4, fact('IfcFlowFitting', 'IfcPipeFittingType', 4)],
    [5, fact('IfcFlowTerminal', 'IfcAirTerminalType', 5)],
    [6, fact('IfcBuildingElementProxy', 'IfcBuildingElementProxyType', 6)],
  ]);
  const result = buildCategoryIndex(categories, new Set([1, 2, 3, 4, 5, 6, 7]), facts);
  assert.deepEqual(result.groups.get('PIPE'), [1, 4]);
  assert.deepEqual(result.groups.get('DUCT'), [2, 5]);
  assert.deepEqual(result.groups.get('ELECTRICAL'), [3]);
  assert.deepEqual(result.groups.get('PROXY'), [6]);
  assert.deepEqual(result.groups.get('OTHER'), [7]);
  assert.equal(JSON.stringify(categories), before, 'IFC category identity remains intact');
  assert.equal(DEFAULT_PALETTE.PIPE, '#58C91E');
  assert.equal(DEFAULT_PALETTE.DUCT, '#1677FF');
  assert.equal(DEFAULT_PALETTE.ELECTRICAL, '#E000A8');
});

test('explicit fire suppression terminal classes use the existing pipe palette without inventing a fire-system color', () => {
  assert.equal(classifyIfcCategory('IfcFireSuppressionTerminal'), 'PIPE');
  const result = buildCategoryIndex({ IfcFlowTerminal: [1] }, new Set([1]),
    new Map([[1, fact('IfcFlowTerminal', 'IfcFireSuppressionTerminalType', 1)]]));
  assert.equal(result.itemToGroup.get(1), 'PIPE');
  assert.equal(DEFAULT_PALETTE.PIPE, '#58C91E');
});

test('resolved engineering groups keep their exact type evidence while Proxy and unknown source classes stay neutral', () => {
  const pipe = fact('IfcFlowSegment', 'IfcPipeSegmentType', 1);
  const proxy = fact('IfcBuildingElementProxy', 'IfcPipeSegmentType', 2);
  const result = buildCategoryIndex({ IfcFlowSegment: [1, 3], IfcBuildingElementProxy: [2], IfcSpace: [4] },
    new Set([1, 2, 3, 4]), new Map([[1, pipe], [2, proxy]]));
  assert.deepEqual(result.engineeringEvidence.get(1), { ...pipe, resolvedEngineeringGroup: 'PIPE' });
  assert.equal(result.itemToGroup.get(2), 'PROXY', 'a Proxy class is not silently renamed or recolored as pipe');
  assert.equal(result.itemToGroup.get(3), 'OTHER', 'generic flow without type proof stays unresolved');
  assert.equal(result.itemToGroup.get(4), 'OTHER');
  assert.equal(result.engineeringEvidence.has(2), false);
  assert(Object.isFrozen(result.engineeringEvidence.get(1)));
});

test('saved old defaults migrate to the vivid palette without changing personal colors or original preference data',()=>{
 const current={paletteVersion:2,palette:{PIPE:'#6fa493',DUCT:'#5B8DB8',EQUIPMENT:'#123456'},selectionColor:'#ffd500'};
 const before=JSON.stringify(current),style=resolveStoredViewerStyle(current);
 assert.equal(style.palette.PIPE,'#58C91E');assert.equal(style.palette.DUCT,'#1677FF');
 assert.equal(style.palette.EQUIPMENT,'#123456');assert.equal(style.selectionColor,'#FFD500');
 assert.equal(style.paletteVersion,3);assert.equal(JSON.stringify(current),before);
});

test('the version marker preserves deliberate new choices while unversioned legacy palette defaults migrate',()=>{
 const explicit=resolveStoredViewerStyle({paletteVersion:3,palette:{PIPE:'#6FA493',DUCT:'#5B8DB8'},selectionColor:'#22aa77'});
 assert.equal(explicit.palette.PIPE,'#6FA493');assert.equal(explicit.palette.DUCT,'#5B8DB8');assert.equal(explicit.selectionColor,'#22AA77');
 const legacy={DUCT:'#5B8DB8',PIPE:'#6FA493',ELECTRICAL:'#B78D62',EQUIPMENT:'#7C88A5',ARCHITECTURE:'#9B8F7C',STRUCTURE:'#8A8074',COVERING:'#A89983',PROXY:'#8195A3',OTHER:'#8FA1B3'};
 assert.deepEqual(resolveStoredViewerStyle(null,legacy).palette,DEFAULT_PALETTE);
 assert.deepEqual(resolveStoredViewerStyle({palette:legacy}).palette,DEFAULT_PALETTE);
 assert.equal(resolveStoredViewerStyle(null,legacy).paletteVersion,3);
});
