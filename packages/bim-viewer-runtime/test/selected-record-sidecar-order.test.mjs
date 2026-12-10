import assert from 'node:assert/strict';
import test from 'node:test';
import {detailFor} from '../src/viewer-component-properties-worker.mjs';
import {readSelectedFragmentPropertyRecords} from '../src/selected-fragment-properties.mjs';

test('native detail matches the existing worker even for unordered IDs, object-valued attributes and non-finite numbers',async()=>{
  const model={
    getGuidsByLocalIds:async ids=>ids.map(()=>'fixture'),
    getItemsData:async ids=>ids.map(id=>({_localId:{value:id},_category:{value:'IFCWALL'},Z:{value:{b:3,a:1}},A:{value:NaN}})),
    getRelations:async ids=>new Map(ids.map(id=>[id,{data:{}}]))
  };
  const {records}=await readSelectedFragmentPropertyRecords(model,{stableId:'fixture',localIds:[9,3]});
  const expected=[3,9].map(localId=>({localId,sourceStableId:'fixture',attributes:{A:null,Z:{a:1,b:3}},propertySets:[]}));
  assert.deepEqual(detailFor('fixture',records),detailFor('fixture',expected));
});
