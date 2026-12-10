import assert from 'node:assert/strict';
import test from 'node:test';
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import vm from 'node:vm';
import { prepareViewerWorkerBlob } from '../src/viewer-sdk-worker-compat.mjs';

const require = createRequire(new URL('../../../workers/bim-fragments-worker/viewer-preview/package.json', import.meta.url));
const worker = await readFile(require.resolve('@thatopen/fragments/worker'), 'utf8');
const originalSha = 'b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b';
const classText = (source, name) => {
  const value = source.match(new RegExp(`class ${name} \\{[\\s\\S]*?\\n\\}`))?.[0];
  assert(value, `Pinned worker must contain ${name}`);
  return value;
};
function loadControllers(source) {
  const code = `${source.slice(0,source.indexOf('var __accessCheck'))}
    ${source.match(/const limitOf2Bytes = \d+;/)[0]}
    ${source.match(/var RenderedFaces = [\s\S]*?\}\)\(RenderedFaces \|\| \{\}\);/)[0]}
    const MultiThreadingRequestClass={CREATE_MATERIAL:0};
    ${['BitUtils','ItemConfigController','MaterialUtils','VirtualMaterialController'].map(name=>classText(source,name)).join('\n')}
    ({VirtualMaterialController,ItemConfigController,MaterialUtils});`;
  return vm.runInNewContext(code);
}
function exerciseOpacityCycles(source, rounds = 12) {
  const {VirtualMaterialController,ItemConfigController}=loadControllers(source);
  const controller=new VirtualMaterialController('real-worker-vm',()=>{}),items=new ItemConfigController(11601);
  controller.transfer([{color:{r:1,g:1,b:1},opacity:1,renderedFaces:0}]);
  for(let round=0;round<rounds;round++) {
    const opacity=round%2 ? .06 : .72;
    const ids=controller.transfer(Array.from({length:11601},()=>({opacity,transparent:true,preserveOriginalMaterial:true,_explicitProps:['opacity','transparent']})));
    ids.forEach((id,index)=>items.setHighlight(index,id));
  }
  return controller;
}

test('real pinned Worker: 11601-owner opacity cycles stop consuming a material ID per owner', async()=>{
  assert.throws(()=>exerciseOpacityCycles(worker),/Memory overflow/);
  const result=await prepareViewerWorkerBlob(new Blob([worker],{type:'text/javascript'}));
  assert.equal(result.sourceSha256,originalSha);
  const controller=exerciseOpacityCycles(await result.blob.text());
  assert.equal(controller._list.length,3,'One source definition plus only two distinct complete opacity overrides should be registered');
});

test('complete heterogeneous definitions stay distinct while recursive object key order is stable', async()=>{
  const prepared=await prepareViewerWorkerBlob(new Blob([worker])),{VirtualMaterialController,MaterialUtils}=loadControllers(await prepared.blob.text());
  const controller=new VirtualMaterialController('complete-definitions',()=>{});
  const base={preserveOriginalMaterial:true,opacity:.72,transparent:true,color:{r:1,g:.5,b:0},renderedFaces:0,depthTest:true,depthWrite:true,customId:'a',_explicitProps:['opacity','transparent']};
  const variants=[base,
    {...base,depthTest:false},{...base,depthWrite:false},{...base,customId:'b'},
    {...base,_explicitProps:['opacity']},{...base,transparent:false},
    {...base,renderedFaces:1},{...base,opacity:.06},{...base,color:{r:0,g:.5,b:0}},
    {...base,metadata:{nested:{left:1,right:2}}},
    {...base,metadata:{nested:{left:1,right:3}}},
    {...base,extra:undefined},{...base,extra:null},
    {...base,extra:[1,2]},{...base,extra:[2,1]},
    {...base,extra:0},{...base,extra:-0},{...base,extra:NaN},{...base,extra:Infinity},
  ];
  assert(MaterialUtils.isSame(base,variants[1]),'The SDK comparison ignores depthTest; it is insufficient for this cache');
  const ids=controller.transfer(variants);
  assert.equal(new Set(ids).size,variants.length,'Every actual definition difference must retain a separate override');
  const reordered={metadata:{nested:{right:2,left:1}},...Object.fromEntries(Object.entries(base).reverse())};
  assert.equal(controller.transfer([reordered])[0],ids[9]);
  assert.equal(controller._list.length,variants.length);
  const second=new VirtualMaterialController('separate-controller',()=>{});
  assert.equal(second.transfer([base])[0],0,'IDs are local to each controller');
});

test('only the exact known Worker is patched; unknown and already prepared Blobs keep their identity', async()=>{
  const blob=new Blob([worker],{type:'text/javascript'}),prepared=await prepareViewerWorkerBlob(blob);
  assert.equal(prepared.status,'PATCHED_PRESERVE_ORIGINAL_MATERIAL_CACHE');
  assert.notEqual(prepared.blob,blob);assert.equal(prepared.blob.type,blob.type);
  assert.equal(await blob.text(),worker,'The input Blob is immutable');
  for(const unknown of[new Blob(['self.ready=true']),new Blob([worker+'\n']),prepared.blob,new Blob([])]) {
    const result=await prepareViewerWorkerBlob(unknown);
    assert.equal(result.blob,unknown);assert.equal(result.status,'UNPATCHED_UNKNOWN_WORKER');
    assert.match(result.sourceSha256,/^[a-f0-9]{64}$/);assert.notEqual(result.sourceSha256,originalSha);
  }
  const changed=await prepared.blob.text();
  const before=worker.slice(0,worker.indexOf('  checkMaterialExists(material, ids) {'));
  const after=worker.slice(worker.indexOf('    const count = this._list.length;',worker.indexOf('class VirtualMaterialController {')));
  assert(changed.startsWith(before));assert(changed.endsWith(after),'All source outside the single preserved-material branch stays unchanged');
});

test('the real rendering material composition preserves different source RGB and unoverridden source alpha', async()=>{
  const sdk=await readFile(require.resolve('@thatopen/fragments').replace(/index\.cjs$/,'index.mjs'),'utf8');
  const method=sdk.slice(sdk.indexOf('  getHighlightProps(highlightIndex, originalIndex, modelId) {'),sdk.indexOf('  getFromRequest(request) {'));
  assert(method.includes('const combined = { ...originalDefinition };'));
  const Composition=vm.runInNewContext(`class Composition {${method}};Composition`);
  const prepared=await prepareViewerWorkerBlob(new Blob([worker])),{VirtualMaterialController}=loadControllers(await prepared.blob.text());
  const controller=new VirtualMaterialController('source-materials',()=>{});
  const source=[{color:{r:1,g:1,b:1},opacity:.2,transparent:true},{color:{r:.2,g:.4,b:.9},opacity:.8,transparent:true}];
  const sourceIds=controller.transfer(source);
  const opacityOverride={preserveOriginalMaterial:true,opacity:.06,transparent:true,_explicitProps:['opacity','transparent']};
  const opacityIds=controller.transfer([opacityOverride,{...opacityOverride}]);
  assert.equal(opacityIds[0],opacityIds[1]);
  const colorOverride={preserveOriginalMaterial:true,color:{r:1,g:.8,b:0},_explicitProps:['color']};
  const colorIds=controller.transfer([colorOverride,{...colorOverride}]);assert.equal(colorIds[0],colorIds[1]);
  const composition=new Composition();composition._definitions=new Map([['source-materials',controller._list]]);
  sourceIds.forEach((sourceId,index)=>{
    const opacityResult=composition.getHighlightProps(opacityIds[index],sourceId,'source-materials');
    assert.equal(opacityResult.color,source[index].color);assert.equal(opacityResult.opacity,.06);
    const colorResult=composition.getHighlightProps(colorIds[index],sourceId,'source-materials');
    assert.equal(colorResult.opacity,source[index].opacity);assert.equal(colorResult.color,colorOverride.color);
  });
});

test('preserved cache hits avoid list scans; unsupported structures remain separate and the ordinary path is unchanged', async()=>{
  const prepared=await prepareViewerWorkerBlob(new Blob([worker])),{VirtualMaterialController}=loadControllers(await prepared.blob.text());
  const controller=new VirtualMaterialController('cache-cost',()=>{});
  const definition={preserveOriginalMaterial:true,opacity:.72,_explicitProps:['opacity']};
  const first=controller.transfer([definition])[0];
  controller._list=new Proxy(controller._list,{get(target,key,receiver){
    if(typeof key==='string' && /^\d+$/.test(key))throw new Error('Cache hit must not scan material entries');
    return Reflect.get(target,key,receiver);
  }});
  assert.equal(controller.transfer([{...definition}])[0],first);
  const unsupported=new VirtualMaterialController('unsupported',()=>{});
  const cyclic={...definition};cyclic.circular=cyclic;
  for(const value of[new Date(0),new Map([['a',1]]),cyclic]) {
    const materials=value===cyclic ? [value,value] : [{...definition,metadata:value},{...definition,metadata:value}];
    assert.equal(new Set(unsupported.transfer(materials)).size,2,'Unrepresentable cache keys fall back without merging');
  }
  const ordinary=new VirtualMaterialController('ordinary',()=>{});
  const ids=ordinary.transfer([{opacity:1,depthWrite:true},{opacity:1,depthWrite:false}]);
  assert.equal(ids[0],ids[1],'Original SDK comparison stays unchanged for non-preserved definitions');
});
