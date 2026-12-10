import test from 'node:test';
import assert from 'node:assert/strict';
import { createViewerCategoryTree } from '../src/viewer-category-tree.mjs';
const component=(stableId,localId,ifcClass,type={})=>({stableId,localIds:[localId],ifcClass,name:'实例名字不能用于猜类别',type});
test('default model tree is category then source type identity then component, never merging identical type names',()=>{
 const tree=createViewerCategoryTree({components:[
  component('pipe-a',11,'IfcFlowSegment',{globalId:'type-a',sourceId:101,name:'商业给水管',ifcClass:'IfcPipeSegmentType'}),
  component('pipe-b',12,'IfcFlowSegment',{globalId:'type-b',sourceId:102,name:'商业给水管',ifcClass:'IfcPipeSegmentType'}),
  component('sprinkler',13,'IfcFlowTerminal',{globalId:'sprinkler-type',sourceId:103,name:'ELO-231',ifcClass:'IfcFireSuppressionTerminalType',predefinedType:'SPRINKLER'}),
  component('space',14,'IfcSpace'),component('unknown-flow',15,'IfcFlowSegment'),
 ]});
 const view=tree.getView();const roots=view.getRoots().items;
 assert.deepEqual(roots.map(n=>n.name),['管道','喷头','房间','未分类构件']);
 const pipe=roots[0];assert.equal(pipe.componentCount,2);
 const types=view.getChildren(pipe.nodeId).items;assert.equal(types.length,2);
 assert.notEqual(types[0].nodeId,types[1].nodeId);assert.match(types[0].name,/商业给水管/);
 assert.deepEqual(view.getChildren(types[0].nodeId).items.map(n=>n.stableId),['pipe-a']);
 assert.deepEqual(view.groupLocalIds(pipe.nodeId),[11,12]);
 assert.equal(view.getChildren(roots[2].nodeId).items[0].name,'未知类型（模型未提供类型名）');
 assert.equal(roots.some(n=>n.name==='电缆桥架'),false);
});

test('floor/system filters scope group counts and actions to real members without fabricating empty categories',()=>{
 const a={...component('pipe-a',11,'IfcPipeSegment'),floorIds:['floor-a'],systemIds:[501]},
  b={...component('pipe-b',12,'IfcPipeSegment'),floorIds:['floor-b'],systemIds:[502]},
  c={...component('space',13,'IfcSpace'),floorIds:['floor-a'],systemIds:[]};
 const tree=createViewerCategoryTree({components:[a,b,c]});
 const view=tree.getView({floorId:'floor-a',systemId:501});
 assert.deepEqual(view.getRoots().items.map(n=>[n.name,n.componentCount]),[['管道',1]]);
 assert.deepEqual(view.groupLocalIds(view.getRoots().items[0].nodeId),[11]);
 const unassigned=tree.getView({systemId:'unassigned'});
 assert.deepEqual(unassigned.getRoots().items.map(n=>n.name),['房间']);
 assert.equal(tree.getView({floorId:'foreign-floor'}).getRoots().total,0);
});

test('category search matches true type/family names, preserves parent paths, and yields/cancels large scans',async()=>{
 const entries=Array.from({length:2500},(_,i)=>component(`p-${i}`,i+1,'IfcFlowSegment',{globalId:'type-a',sourceId:101,name:'商业给水管',familyName:'圆形管道',ifcClass:'IfcPipeSegmentType'}));
 const view=createViewerCategoryTree({components:entries}).getView();
 let ticked=false;setTimeout(()=>{ticked=true},0);
 const result=await view.searchAsync('商业给水管',{offset:2400,limit:200});
 assert.equal(ticked,true);assert.equal(result.total,2500);assert.equal(result.items.length,100);
 assert.deepEqual(view.ancestors(result.items[0].stableId,{query:'商业给水管'}).map(n=>n.name),['管道','圆形管道 · 商业给水管']);
 assert.equal(view.search('圆形管道').total,2500);
 const controller=new AbortController();const stale=view.searchAsync('missing',{signal:controller.signal});controller.abort();assert.equal(await stale,null);
});

test('type rows display only the real family and type names, retaining separate identities for duplicate full labels',()=>{
 const tree=createViewerCategoryTree({components:[component('a',11,'IfcFlowFitting',{globalId:'a',sourceId:101,name:'标准',familyName:'变径弯头 - 螺纹',ifcClass:'IfcPipeFittingType'}),component('b',12,'IfcFlowFitting',{globalId:'b',sourceId:102,name:'标准',familyName:'变径弯头 - 螺纹',ifcClass:'IfcPipeFittingType'})]}).getView();
 const types=tree.getChildren(tree.getRoots().items[0].nodeId).items;
 assert.equal(types[0].name,'变径弯头 - 螺纹 · 标准 #101');assert.equal(types[1].name,'变径弯头 - 螺纹 · 标准 #102');
 assert.equal(types.some(type=>type.name.includes('DN')),false,'no inferred specification may be invented from geometry or instance names');
});
