import test from 'node:test';
import assert from 'node:assert/strict';
import {assertPartialRead} from './nas-small-read-assertions.mjs';

test('partial read checks the actual slice and exact Content-Range',()=>{
  const expected=Buffer.from('0123456789abcdef');
  const headers=new Headers({'Content-Range':'bytes 4-7/16','Content-Length':'4'});
  assertPartialRead(206,headers,expected.subarray(4,8),expected,4,4);
});

test('206 and the right length cannot hide corrupt slice bytes',()=>{
  const expected=Buffer.from('0123456789abcdef');
  const headers=new Headers({'Content-Range':'bytes 4-7/16','Content-Length':'4'});
  assert.throws(()=>assertPartialRead(206,headers,Buffer.from('xxxx'),expected,4,4),/Range bytes/);
});

test('correct bytes cannot hide a wrong Content-Range or full-response fallback',()=>{
  const expected=Buffer.from('0123456789abcdef');
  assert.throws(()=>assertPartialRead(206,new Headers({'Content-Range':'bytes 0-3/16','Content-Length':'4'}),
    expected.subarray(4,8),expected,4,4),/Content-Range/);
  assert.throws(()=>assertPartialRead(200,new Headers({'Content-Range':'bytes 4-7/16','Content-Length':'4'}),
    expected.subarray(4,8),expected,4,4),/Range status/);
});
