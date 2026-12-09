import test from 'node:test';import assert from 'node:assert/strict';
import {viewerMeasurementCoordinates} from '../src/viewer-measurement-coordinates.mjs';
test('measurement drawing retains small gaps in large project coordinates',()=>{
 const value=viewerMeasurementCoordinates([[1e9,1e9,1e9],[1e9+2,1e9+3,1e9+4]]);
 assert.deepEqual(value.origin,[1e9,1e9,1e9]);assert.deepEqual(Array.from(value.relative),[0,0,0,2,3,4]);
});
