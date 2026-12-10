import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { renderViewerShell } from '../src/viewer-shell.mjs';
import { buildSharedViewer } from '../scripts/build-shared.mjs';

const testDir = dirname(fileURLToPath(import.meta.url));
const runtimeRoot = resolve(testDir, '..');

function makeDomStub() {
  const byId = new Map();
  const byClass = new Map();
  const makeNode = (id, cls = '') => ({
    id,
    className: cls,
    textContent: '',
    title: '',
  });
  const root = {
    _html: '',
    set innerHTML(html) {
      this._html = html;
      byId.clear();
      byClass.clear();
      for (const match of html.matchAll(/id="([^"]+)"/g)) {
        byId.set(match[1], makeNode(match[1]));
      }
      for (const match of html.matchAll(/class="([^"]+)"/g)) {
        for (const cls of match[1].split(/\s+/)) {
          if (!byClass.has(cls)) byClass.set(cls, makeNode('', cls));
        }
      }
    },
    get innerHTML() { return this._html; },
    querySelector(selector) {
      if (selector.startsWith('#')) return byId.get(selector.slice(1)) ?? null;
      if (selector.startsWith('.')) return byClass.get(selector.slice(1)) ?? null;
      return null;
    },
  };
  return root;
}

test('renderViewerShell includes subtle brand logo, clean default header, and preserves quality selector + title tooltip', () => {
  const root = makeDomStub();
  const longTitle = '深圳中能高重复频率X射线自由电子激光项目 · 高频束流测试大厅结构与24-25轴多专业叠图测试超长项目名称_20261209_v0.4.0';
  renderViewerShell(root, { sample: true, title: longTitle, showLevelOrbitHint: true });
  assert.match(root.innerHTML, /id="viewer-quality"/);
  assert.match(root.innerHTML, /id="viewer-quality-status"/);
  assert.match(root.innerHTML, /class="model-brand__logo"/);
  assert.match(root.innerHTML, /src="data:image\/png;base64,/);
  assert.match(root.innerHTML, /<p class="model-kicker" hidden><\/p>/);
  assert.doesNotMatch(root.innerHTML, /独立模型预览|工程模型 · 固定版本|按 IFC 构件类型着色，只调整当前浏览器/);
  assert.equal(root.querySelector('#model-title').textContent, longTitle);
  assert.equal(root.querySelector('#model-title').title, longTitle);
});

test('viewer-toolbar.css protects header account button and view cube under long project names', () => {
  const css = readFileSync(join(runtimeRoot, 'src/viewer-toolbar.css'), 'utf8');
  assert.match(css, /grid-template-columns:\s*minmax\(0,\s*1fr\)\s+auto\s+auto/);
  assert.match(css, /\.model-header\s+#model-title\s*\{[\s\S]*text-overflow:\s*ellipsis;[\s\S]*white-space:\s*nowrap;/);
  assert.match(css, /\.model-header\s*>\s*\.viewer-account-button\s*\{\s*grid-column:\s*3;/);
  assert.match(css, /grid-template-columns:\s*minmax\(0,\s*1fr\)\s+44px/);
});

test('federation partial failure warning banner and transient retry wiring are present', () => {
  const mainJs = readFileSync(join(runtimeRoot, 'src/main.js'), 'utf8');
  const fedCss = readFileSync(join(runtimeRoot, 'src/viewer-federation.css'), 'utf8');
  assert.match(mainJs, /id='federation-partial-warning'/);
  assert.match(mainJs, /function syncFederationPartialWarning\(/);
  assert.match(mainJs, /async function retryFailedFederationMembers\(/);
  assert.match(mainJs, /网络波动，正在自动重试/);
  assert.match(fedCss, /\.viewer-federation-warning\s*\{/);
});

test('unified shared build input check passes with pinned worker SHA', async () => {
  const info = await buildSharedViewer({ checkInputs: true });
  assert.equal(info.runtimeVersion, '0.4.0');
  assert.equal(info.workerSha256, 'b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b');
});
