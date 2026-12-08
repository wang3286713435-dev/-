import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const viewerEntries = await Promise.all([
  readFile(new URL('../../../frontend/bim-viewer.html', import.meta.url), 'utf8'),
  readFile(
    new URL('../../../collaboration-frontend/bim-viewer.html', import.meta.url),
    'utf8'
  ),
]);
const viewerStyles = await readFile(
  new URL('../src/style.css', import.meta.url),
  'utf8'
);
const hostComponents = await Promise.all([
  readFile(
    new URL(
      '../../../frontend/src/modules/visualization/components/BimLwV2Viewer.vue',
      import.meta.url
    ),
    'utf8'
  ),
  readFile(
    new URL(
      '../../../collaboration-frontend/src/components/models/BimLwV2Viewer.vue',
      import.meta.url
    ),
    'utf8'
  ),
]);

test('every Viewer entry is a pure model surface without a second platform shell', () => {
  for (const source of viewerEntries) {
    assert.match(source, /class="viewer-card"/);
    assert.match(source, /class="toolbar"/);
    assert.match(source, /class="stage-wrap"/);
    assert.match(source, /id="stage"/);
    assert.match(source, /id="status"/);

    assert.doesNotMatch(source, /class="rail"/);
    assert.doesNotMatch(source, /class="logo"/);
    assert.doesNotMatch(source, /class="rail-label"/);
    assert.doesNotMatch(source, /class="topbar"/);
    assert.doesNotMatch(source, /class="facts"/);
    assert.doesNotMatch(source, /class="footnote"/);
    assert.doesNotMatch(source, /<h1[\s>]/);
    assert.doesNotMatch(source, /返回(?:项目|平台|DataHub)/);
  }

  assert.equal(viewerEntries[0], viewerEntries[1]);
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

test('every Viewer entry exposes a bottom loading strip with real determinate or indeterminate progress', () => {
  for (const source of viewerEntries) {
    assert.match(source, /id="viewer-progress"[^>]*role="status"/);
    assert.match(source, /id="progress-phase"/);
    assert.match(source, /id="progress"/);
    assert.match(source, /<progress[^>]*id="progress-bar"[^>]*max="10000"/);
  }
  assert.match(
    viewerStyles,
    /\.viewer-progress-strip\s*\{[^}]*position:\s*absolute[^}]*bottom:\s*0/s
  );
  assert.match(viewerStyles, /@media \(prefers-reduced-motion:\s*reduce\)/);
});

test('each platform host embeds the dedicated Viewer directly without nesting another platform page', () => {
  const [datahubHost, collabHost] = hostComponents;
  for (const source of hostComponents) {
    assert.match(source, /<iframe[\s\S]*?:src="viewerUrl"/);
    assert.match(source, /viewerProgressConnection\?\.close\(\)/);

    assert.doesNotMatch(source, /WorkspaceShell|AppLayout/);
    assert.doesNotMatch(source, /\/data-steward\/|\/p\/\$\{[^}]+\}\/models/);
    assert.doesNotMatch(source, /bim-viewer\.html[?#]/);
  }

  assert.match(datahubHost, /connectViewerFrame/);
  assert.match(datahubHost, /targetOrigin:\s*viewerOrigin/);
  assert.match(datahubHost, /onProgress:\s*\(progress\)/);
  assert.match(datahubHost, /viewer\.zhuoyusmart\.top/);

  assert.match(collabHost, /attestedViewerEndpoint/);
  assert.match(collabHost, /pending\.endpoint\.connect/);
  assert.match(collabHost, /targetOrigin:\s*pending\.endpoint\.origin/);
  assert.match(collabHost, /onProgress/);
  assert.match(collabHost, /readReleasedEmployeeViewer/);
  assert.match(collabHost, /sandbox="allow-scripts allow-same-origin"/);
});
