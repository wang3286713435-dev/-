import test from 'node:test';
import assert from 'node:assert/strict';
import {describeViewerLoadError, viewerHttpReadFailure, viewerLoadFailure} from '../src/viewer-load-recovery.mjs';

test('share expiration and authorization do not offer an ineffective retry',()=>{
 assert.equal(describeViewerLoadError(viewerHttpReadFailure(410)).kind,'expired');
 assert.equal(describeViewerLoadError(viewerHttpReadFailure(410)).action,null);
 assert.equal(describeViewerLoadError(viewerHttpReadFailure(403),{scope:'member'}).kind,'permission');
 assert.equal(describeViewerLoadError(viewerHttpReadFailure(403),{scope:'member'}).action,null);
 assert.equal(describeViewerLoadError(new AggregateError([viewerHttpReadFailure(410),viewerHttpReadFailure(410)])).kind,'expired');
});

test('temporary network and lost graphics present distinct actionable recovery without echoing transport details',()=>{
 const detailed=viewerLoadFailure('VIEWER_SYSTEM_READ_TIMEOUT','https://example.invalid/?share=secret');
 const systemError=describeViewerLoadError(detailed,{scope:'system'});
 assert.equal(systemError.kind,'timeout');
 assert.equal(systemError.action,'retry');
 assert.doesNotMatch(JSON.stringify(systemError),/secret|https/);
 assert.equal(describeViewerLoadError(viewerHttpReadFailure(503)).kind,'network');
 assert.equal(describeViewerLoadError(undefined,{graphicsLost:true}).action,'reload');
 assert.equal(describeViewerLoadError(undefined,{graphicsUnsupported:true}).action,null);
});

test('the model page distinguishes geometry waiting for headers from a stalled body without echoing a URL',()=>{
 const stalled={code:'GEOMETRY_DOWNLOAD_STALLED',reasonCode:'GEOMETRY_BODY_IDLE_TIMEOUT',message:'private-URL'};
 const headers={...stalled,reasonCode:'GEOMETRY_RESPONSE_TIMEOUT'};
 assert.match(describeViewerLoadError(stalled).message,/几何包.*停滞/);
 assert.match(describeViewerLoadError(headers).message,/几何包.*响应/);
 assert.equal(describeViewerLoadError(stalled).action,'retry');
 assert.doesNotMatch(JSON.stringify(describeViewerLoadError(stalled)),/private-URL/);
});
