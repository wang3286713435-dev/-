import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import { renderToString } from 'vue/server-renderer';

const members = [{ modelId: '101', revisionId: '201', modelName: '机电', originalName: '设备机电.ifc',
  revisionLabel: 'R1', artifactSetDigest: 'a'.repeat(64), componentCount: 2, readyAt: '2026-11-20T00:00:01Z' },
{ modelId: '102', revisionId: '202', modelName: '结构', originalName: '结构.ifc',
  revisionLabel: 'R3', artifactSetDigest: 'b'.repeat(64), componentCount: 2, readyAt: '2026-11-20T00:00:02Z' }];

async function render({ selected = members, ...overrides }: Record<string, unknown> = {}) {
  const source = readFileSync(new URL('./ProjectOverlayPicker.vue', import.meta.url), 'utf8');
  const script = compileScript(parse(source).descriptor, { id: 'overlay-picker', inlineTemplate: true });
  const code = ts.transpileModule(script.content,
    { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  new Function('require', 'module', 'exports', code)((id: string) => { assert.equal(id, 'vue'); return vue; }, module, module.exports);
  return renderToString(vue.createSSRApp(module.exports.default, {
    state: { projectId: 844, items: members, selected, reference: (selected as typeof members)[0] ?? null,
      nextCursor: null, loading: false, preparing: false, error: null, ...overrides }
  }));
}

test('renders accessible fixed revisions, selected reference, and one explicit overlay action', async () => {
  const html = await render();
  assert.match(html, /<h2[^>]*>多模型叠图<\/h2>/);
  assert.equal(html.match(/type="checkbox"/g)?.length, 2);
  assert.equal(html.match(/type="checkbox"[^>]* checked(?:[\s>])/g)?.length, 2);
  assert.match(html, /设备机电\.ifc/);
  assert.match(html, /R1/);
  assert.match(html, /R3/);
  assert.match(html, />参考模型</);
  assert.match(html, /<button(?=[^>]*class="primary-button")(?![^>]*\bdisabled)[^>]*>在 Viewer 中叠图/);
});

test('one selected model cannot prepare and the reason is visible', async () => {
  const html = await render({ selected: [members[0]] });
  assert.match(html, /同一项目的 2–12 个已就绪模型/);
  assert.match(html, /<button(?=[^>]*class="primary-button")(?=[^>]*\bdisabled)[^>]*>在 Viewer 中叠图/);
});

test('loading and error states remain separately announced and never pretend models are ready', async () => {
  const loading = await render({ items: [], selected: [], loading: true });
  assert.match(loading, /aria-busy="true"/);
  assert.match(loading, /正在读取项目可预览模型/);
  assert.doesNotMatch(loading, /type="checkbox"/);
  const error = await render({ items: [], selected: [], error: '无法读取项目的已就绪模型，请重试' });
  assert.match(error, /role="alert">无法读取项目的已就绪模型，请重试/);
  assert.match(error, /重读模型列表/);
  assert.doesNotMatch(error, /暂无可选模型/);
});

test('a pending page read does not leave already displayed checkboxes actionable', async () => {
  const html = await render({ loading: true, nextCursor: 'opaque-next-page' });
  assert.match(html, /<fieldset[^>]*\bdisabled(?:\s|>)/);
  assert.match(html, /读取中…/);
});
