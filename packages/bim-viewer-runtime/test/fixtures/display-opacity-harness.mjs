import vm from 'node:vm';
import {readFileSync} from 'node:fs';
import {resolveItemDisplayOpacity} from '../../src/viewer-colors.mjs';
const source=readFileSync(new URL('../../src/main.js',import.meta.url),'utf8');
const start=source.indexOf('function displayOpacityForLocalId('),end=source.indexOf('\nasync function applyGhostIsolation(',start);
/** Existing VM slices now depend on the shared alpha helpers. Install the real
 * helpers and explicit empty UI/source fixtures, without replacing assertions. */
export function installDisplayOpacityHarness(context) {
  context.resolveItemDisplayOpacity=resolveItemDisplayOpacity;
  context.categoryIndex??={};context.categoryIndex.itemToGroup??=new Map();
  for(const [group,ids]of context.categoryIndex.groups??[])for(const id of ids)context.categoryIndex.itemToGroup.set(id,group);
  context.geometryLocalIds??=new Set(context.verifiedMaterialOpacity?.sourceOpacityGroups?.flatMap(g=>g.localIds)??[]);
  context.colorPanel??={querySelectorAll:()=>[]};
  context.componentTools??=context.ghostIsolation?.target?{find:kind=>kind==='isolate'&&context.ghostIsolation.target()?{target:{localIds:context.ghostIsolation.target()}}:null}:null;
  context.selectedComponent??=null;context.selectionController??=null;
  vm.runInContext(source.slice(start,end),context);
}
