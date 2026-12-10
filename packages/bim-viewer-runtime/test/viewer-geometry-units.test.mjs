import test from 'node:test';
import assert from 'node:assert/strict';
import {bindGeometryUnit} from '../src/viewer-geometry-units.mjs';
test('a geometry-frame unit binds to actual fragment bytes instead of source IFC units',()=>{
 const sha='a'.repeat(64);
 const config={fragmentSha256:sha,symbol:'m',metersPerUnit:1,evidence:'CONVERTER_GEOMETRY_FRAME'};
 assert.deepEqual(bindGeometryUnit(config,{actualFragmentSha256:sha}),{status:'BOUND',unit:{symbol:'m',metersPerUnit:1},fragmentSha256:sha});
 assert.equal(bindGeometryUnit({...config,fragmentSha256:'b'.repeat(64)},{actualFragmentSha256:sha}).status,'BINDING_MISMATCH');
 assert.equal(bindGeometryUnit(undefined,{actualFragmentSha256:sha}).unit,null);
});
test('source-unit guesses and malformed or unbound descriptors remain uncalibrated',()=>{
 const sha='a'.repeat(64),base={fragmentSha256:sha,symbol:'mm',metersPerUnit:.001,evidence:'CONVERTER_GEOMETRY_FRAME'};
 for(const bad of [{...base,evidence:'IFC_SOURCE_UNIT'},{...base,symbol:'<invalid\n>'},{...base,metersPerUnit:0},{...base,metersPerUnit:Infinity},{...base,fragmentSha256:'old-model'}]) {
  const bound=bindGeometryUnit(bad,{actualFragmentSha256:sha});assert.equal(bound.status,'INVALID');assert.equal(bound.unit,null);
 }
 assert.equal(bindGeometryUnit(base,{}).status,'UNVERIFIED');
 const bound=bindGeometryUnit(base,{actualFragmentSha256:sha});base.symbol='m';base.metersPerUnit=1;
 assert.deepEqual(bound.unit,{symbol:'mm',metersPerUnit:.001});assert(Object.isFrozen(bound.unit));
});
test('byte binding hashes the loaded bytes, so a claimed digest cannot calibrate another file',async()=>{
 const {bindGeometryUnitToBytes}=await import('../src/viewer-geometry-units.mjs');
 const {createHash}=await import('node:crypto');const bytes=Uint8Array.from([1,2,3]);
 const descriptor={fragmentSha256:createHash('sha256').update(bytes).digest('hex'),symbol:'m',metersPerUnit:1,evidence:'CONVERTER_GEOMETRY_FRAME'};
 assert.equal(bindGeometryUnitToBytes(descriptor,bytes.buffer).status,'BOUND');
 assert.equal(bindGeometryUnitToBytes(descriptor,Uint8Array.from([1,2,4]).buffer).status,'BINDING_MISMATCH');
 assert.equal(bindGeometryUnitToBytes(undefined,null).status,'MISSING');
});
