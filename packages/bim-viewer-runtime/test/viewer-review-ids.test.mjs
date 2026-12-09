import test from 'node:test';import assert from 'node:assert/strict';
import {createViewerReviewOperationId} from '../src/viewer-review-ids.mjs';
test('LAN browser without randomUUID still creates versioned operation IDs from secure random bytes',()=>{
 const id=createViewerReviewOperationId({getRandomValues:value=>{value.fill(255);return value;}});assert.equal(id,'ffffffff-ffff-4fff-bfff-ffffffffffff');
 assert.throws(()=>createViewerReviewOperationId({}),/随机/);
});
