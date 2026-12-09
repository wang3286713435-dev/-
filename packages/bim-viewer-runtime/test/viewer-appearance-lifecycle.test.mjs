import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import vm from 'node:vm';
const source=await readFile(new URL('../src/main.js',import.meta.url),'utf8');
const start=source.indexOf('function coveringPriorityLocalIds('),end=source.indexOf('\nasync function applyModelMaterialStyle(',start);
test('mixed-alpha coverings never enter the opacity=1 depth-priority override',()=>{
 const context=vm.createContext({verifiedMaterialOpacity:{skippedMixedIds:[12]},viewerRelationIndex:{prioritizedCoveringIds:new Set([11,12,13])}});
 vm.runInContext(source.slice(start,end)+'\nglobalThis.ids=coveringPriorityLocalIds();',context);
 assert.deepEqual([...context.ids],[11,13]);
});
