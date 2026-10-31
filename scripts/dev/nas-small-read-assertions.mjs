import assert from 'node:assert/strict';

export function assertPartialRead(status,headers,actual,expected,offset,length){
  assert(Number.isSafeInteger(offset)&&offset>=0);
  assert(Number.isSafeInteger(length)&&length>0&&offset+length<=expected.length);
  assert.equal(status,206,'Range status');
  assert.equal(headers.get('content-range'),`bytes ${offset}-${offset+length-1}/${expected.length}`,'Content-Range');
  assert.equal(headers.get('content-length'),String(length),'Range Content-Length');
  assert.equal(actual.length,length,'Range body length');
  assert.deepEqual(actual,expected.subarray(offset,offset+length),'Range bytes');
}
