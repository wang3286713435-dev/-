import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(
  new URL('./ProjectFileModelPreviewView.vue', import.meta.url),
  'utf8'
);

test('file model preview is a pure fullscreen route without the collaboration sidebar', () => {
  assert.doesNotMatch(source, /WorkspaceShell/);
  assert.match(source, /class="file-model-preview-page"/);
  assert.match(source, /presentation="FULLSCREEN"/);
  assert.match(source, /返回文件目录/);
});

test('the route opens once, polls only in the controller and exposes explicit retry', () => {
  assert.match(source, /openFileModelPreview/);
  assert.match(source, /readFileModelPreviewStatus/);
  assert.match(source, /retryFileModelPreview/);
  assert.match(source, /controller\.retry\(\)/);
  assert.match(source, /document\.visibilityState/);
  assert.doesNotMatch(source, /setInterval/);
});

test('QUEUED and RUNNING render the shared truthful conversion progress strip', () => {
  assert.match(source, /import BimProgressStrip/);
  assert.match(source, /<BimProgressStrip/);
  assert.match(source, /v-if="isProcessing && controller\.result"/);
  assert.match(source, /:progress="controller\.result"/);
  assert.doesNotMatch(source, /estimatedProgress|fakeProgress|Math\.random/);
});

test('READY consumes the one-time launch and can securely reissue it for recovery', () => {
  assert.match(source, /controller\.result\.viewerLaunch/);
  assert.match(source, /:initial-launch="controller\.result\.viewerLaunch"/);
  assert.match(source, /:reissue-launch="reissueViewerLaunch"/);
  assert.match(source, /async function reissueViewerLaunch\(\): Promise<ViewerLaunch>/);
  assert.match(source, /result\.state !== 'READY' \|\| !result\.viewerLaunch/);
  assert.doesNotMatch(source, /launchCode.*route|route.*launchCode/s);
});

test('membership revocation expires the workspace and stops background polling', () => {
  assert.match(source, /isWorkspaceSessionInvalid\(error\)/);
  assert.match(source, /clearActiveProjectSession\(window\.sessionStorage\)/);
  assert.match(source, /controller\.dispose\(\)/);
  assert.match(source, /pageState\.value = 'expired'/);
});

test('only a file-manager launch may navigate back through browser history', () => {
  assert.match(source, /if \(returnState\.value && window\.history\.length > 1\)/);
  assert.match(source, /name: 'project-files'/);
});

test('a lightweight dashboard launch returns to the project dashboard', () => {
  assert.match(source, /route\.query\.from === 'models'/);
  assert.match(source, /返回轻量化模型/);
  assert.match(source, /name: 'project-models'/);
});
