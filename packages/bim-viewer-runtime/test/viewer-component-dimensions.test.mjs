import test from 'node:test';
import assert from 'node:assert/strict';
import {Matrix4,Vector3} from 'three';
import {readComponentDimensionBounds,buildComponentDimensionLabels} from '../src/viewer-component-dimensions.mjs';

test('dimensions use exact vertices in the component frame rather than the inflated world box',async()=>{
  const transform=new Matrix4().makeRotationY(Math.PI/4).setPosition(10,2,3);
  const part={localId:7,positions:new Float32Array([0,0,0,.6,0,0,0,1,0,0,0,.35,.6,1,.35]),transform};
  const model={object:{matrixWorld:new Matrix4(),updateWorldMatrix(){}},
    getMergedBox(){throw Error('A conservative locator box is not a measurement');},
    async getItemsGeometry(ids,lod){assert.deepEqual(ids,[7]);assert.equal(lod,0);return [[part]];}};
  const bounds=await readComponentDimensionBounds({model,localIds:[7],geometryLocalIds:new Set([7])});
  bounds.max.forEach((v,i)=>assert(Math.abs(v-[.6,1,.35][i])<1e-6));
  assert.deepEqual(bounds.min,[0,0,0]);
  const direction=new Vector3(bounds.frame[0],bounds.frame[1],bounds.frame[2]);
  assert(direction.distanceTo(new Vector3(Math.SQRT1_2,0,-Math.SQRT1_2))<1e-6);
});

test('source fields follow their matching geometric axes and conflicting full height never labels a shorter segment',()=>{
  const detail={groups:[{name:'尺寸标注',items:[{name:'长度',value:'78.0824441088957'},{name:'宽度',value:'600'},{name:'高度',value:'1000'}]},
    {name:'Pset_FlowSegmentDuctSegment',items:[{name:'Length',value:'349.999999999996'}]}]};
  const result=buildComponentDimensionLabels({bounds:{min:[0,0,0],max:[.078082,.6,.35],frame:new Matrix4().toArray()},
    unit:{symbol:'m',metersPerUnit:1},detail,metadata:{ifcSchema:'IFC2X3',lengthUnit:'MILLI_METRE'}});
  assert.match(result.axes.x,/长度 78\.0824 mm/);assert.match(result.axes.y,/宽度 600 mm/);
  assert.match(result.axes.z,/Length 350 mm/);assert.doesNotMatch(result.axes.z,/1000/);
  assert.match(result.note,/高度 1000 mm/);assert.match(result.note,/当前几何/);
});

test('a stale selected mesh read cannot return measurements for a replaced model',async()=>{
  let finish,current=true;const pending=new Promise(resolve=>{finish=resolve;});
  const model={object:{matrixWorld:new Matrix4(),updateWorldMatrix(){}},getItemsGeometry:()=>pending};
  const reading=readComponentDimensionBounds({model,localIds:[7],geometryLocalIds:new Set([7]),isCurrent:()=>current});
  current=false;finish([[{localId:7,positions:new Float32Array([0,0,0,1,1,1]),transform:new Matrix4()}]]);
  await assert.rejects(reading,/构件已变化/);
});
