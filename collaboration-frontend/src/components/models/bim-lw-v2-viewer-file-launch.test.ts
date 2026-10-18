import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(
  new URL('./BimLwV2Viewer.vue', import.meta.url),
  'utf8'
);

test('file preview consumes a pre-issued launch once and can reissue one replacement', () => {
  assert.match(source, /initialLaunch\?:\s*ViewerLaunch/);
  assert.match(source, /reissueLaunch\?:\s*\(\)\s*=>\s*Promise<ViewerLaunch>/);
  assert.match(source, /consumedInitialLaunchCode/);
  assert.match(source, /exchangeViewerLaunchWithSingleRecovery/);
  assert.match(source, /createBimLwV2ViewerLaunch/);
  assert.match(source, /launch\.modelId/);
  assert.match(source, /launch\.revisionId/);
});

test('fullscreen presentation removes the nested viewer card header and fills its route', () => {
  assert.match(source, /presentation\?:\s*'CARD'\s*\|\s*'FULLSCREEN'/);
  assert.match(source, /v-if="presentation !== 'FULLSCREEN'"/);
  assert.match(source, /bim-v2-viewer--fullscreen/);
  assert.match(source, /height:\s*100%/);
});
