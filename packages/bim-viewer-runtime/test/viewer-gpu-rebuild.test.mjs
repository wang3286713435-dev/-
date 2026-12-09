import test from 'node:test';
import assert from 'node:assert/strict';
import {Group,PerspectiveCamera} from 'three';
import {rebuildViewerGpuModels} from '../src/viewer-gpu-rebuild.mjs';

test('graphics reset rebuilds each native model from retained bytes in the same worker manager and preserves placement',async()=>{
 const camera=new PerspectiveCamera(),events=[],bytes=new Uint8Array([4,5,6]),object=new Group();object.position.set(120,-3,9);object.updateMatrix();
 const source={key:'A',bytes,model:{modelId:'A-id',object,camera,graphicsQuality:.2,threadGroup:undefined}};
 const list=new Map([['A-id',source.model]]),manager={models:{list},async disposeModel(id){events.push('dispose');list.delete(id);},async load(data,options){assert.notEqual(data,bytes);assert.deepEqual([...data],[4,5,6]);assert.equal(options.camera,camera);events.push('load-cached');const model={modelId:options.modelId,object:new Group()};list.set(model.modelId,model);return model;}};
 let adopted;
 await rebuildViewerGpuModels({manager,sources:[source],adopt:async(row,next)=>{assert.equal(row,source);adopted=next;events.push('adopt');}});
 assert.deepEqual(events,['dispose','load-cached','adopt']);assert.deepEqual(adopted.object.position.toArray(),[120,-3,9]);assert.equal(adopted.graphicsQuality,.2);assert.deepEqual([...bytes],[4,5,6]);assert.equal(list.get('A-id'),adopted);
});

test('a cancelled recovery cannot load or adopt a replacement after its old source is released',async()=>{
 const controller=new AbortController(),object=new Group(),model={modelId:'A',object,camera:new PerspectiveCamera()};let loads=0,adopts=0;
 const manager={models:{list:new Map([['A',model]])},async disposeModel(){controller.abort();},async load(){loads++;}};
 await assert.rejects(rebuildViewerGpuModels({manager,sources:[{model,bytes:new Uint8Array([1])}],signal:controller.signal,adopt:async()=>adopts++}),{name:'AbortError'});
 assert.equal(loads,0);assert.equal(adopts,0);
});
