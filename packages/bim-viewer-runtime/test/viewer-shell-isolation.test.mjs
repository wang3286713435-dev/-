import assert from 'node:assert/strict';
import { existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const collabViewerEntry = await readFile(
  new URL('../../../collaboration-frontend/bim-viewer.html', import.meta.url),
  'utf8'
);
const viewerStyles = await readFile(
  new URL('../src/style.css', import.meta.url),
  'utf8'
);
const collabHost = await readFile(
  new URL(
    '../../../collaboration-frontend/src/components/models/BimLwV2Viewer.vue',
    import.meta.url
  ),
  'utf8'
);

test('DataHub no longer ships a BIM Viewer shell or visualization module', () => {
  assert.equal(
    existsSync(new URL('../../../frontend/bim-viewer.html', import.meta.url)),
    false
  );
  assert.equal(
    existsSync(new URL('../../../frontend/src/modules/visualization', import.meta.url)),
    false
  );
});

test('the Collab Viewer entry is a pure model surface without a second platform shell', () => {
  assert.match(collabViewerEntry, /class="viewer-card"/);
  assert.match(collabViewerEntry, /class="toolbar"/);
  assert.match(collabViewerEntry, /class="stage-wrap"/);
  assert.match(collabViewerEntry, /id="stage"/);
  assert.match(collabViewerEntry, /id="status"/);

  assert.doesNotMatch(collabViewerEntry, /class="rail"/);
  assert.doesNotMatch(collabViewerEntry, /class="logo"/);
  assert.doesNotMatch(collabViewerEntry, /class="rail-label"/);
  assert.doesNotMatch(collabViewerEntry, /class="topbar"/);
  assert.doesNotMatch(collabViewerEntry, /class="facts"/);
  assert.doesNotMatch(collabViewerEntry, /class="footnote"/);
  assert.doesNotMatch(collabViewerEntry, /<h1[\s>]/);
  assert.doesNotMatch(collabViewerEntry, /返回(?:项目|平台|DataHub)/);
});

test('the pure Viewer surface fills its iframe without reserving space for removed chrome', () => {
  assert.match(
    viewerStyles,
    /#app\s*\{[^}]*display:\s*block[^}]*height:\s*100%/s
  );
  assert.match(
    viewerStyles,
    /\.viewer-card\s*\{[^}]*height:\s*100%[^}]*border:\s*0[^}]*border-radius:\s*0[^}]*box-shadow:\s*none/s
  );
  assert.match(viewerStyles, /\.viewer-metadata\s*\{[^}]*clip-path:\s*inset\(50%\)/s);

  assert.doesNotMatch(viewerStyles, /\.(?:rail|logo|rail-line|rail-label)\s*\{/);
  assert.doesNotMatch(viewerStyles, /\.(?:shell|topbar|facts|footnote)\s*\{/);
});

test('the Collab Viewer entry exposes a bottom loading strip with real determinate or indeterminate progress', () => {
  assert.match(collabViewerEntry, /id="viewer-progress"[^>]*role="status"/);
  assert.match(collabViewerEntry, /id="progress-phase"/);
  assert.match(collabViewerEntry, /id="progress"/);
  assert.match(collabViewerEntry, /<progress[^>]*id="progress-bar"[^>]*max="10000"/);
  assert.match(
    viewerStyles,
    /\.viewer-progress-strip\s*\{[^}]*position:\s*absolute[^}]*bottom:\s*0/s
  );
  assert.match(viewerStyles, /@media \(prefers-reduced-motion:\s*reduce\)/);
});

test('the Collab platform host embeds the dedicated Viewer directly without nesting another platform page', () => {
  assert.match(collabHost, /<iframe[\s\S]*?:src="viewerUrl"/);
  assert.match(collabHost, /viewerProgressConnection\?\.close\(\)/);

  assert.doesNotMatch(collabHost, /WorkspaceShell|AppLayout/);
  assert.doesNotMatch(collabHost, /\/data-steward\/|\/p\/\$\{[^}]+\}\/models/);
  assert.doesNotMatch(collabHost, /bim-viewer\.html[?#]/);

  assert.match(collabHost, /attestedViewerEndpoint/);
  assert.match(collabHost, /pending\.endpoint\.connect/);
  assert.match(collabHost, /targetOrigin:\s*pending\.endpoint\.origin/);
  assert.match(collabHost, /onProgress/);
  assert.match(collabHost, /readReleasedEmployeeViewer/);
  assert.match(collabHost, /sandbox="allow-scripts allow-same-origin"/);
});
