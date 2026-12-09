import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const require = createRequire(resolve(root, 'frontend/package.json'));
const { parse, compileScript } = require('vue/compiler-sfc');
const ts = require('typescript');
const vue = require('vue');
const { renderToString } = require('vue/server-renderer');

function load(filename) {
  let source = readFileSync(filename, 'utf8');
  if (filename.endsWith('.vue')) {
    const { descriptor, errors } = parse(source, { filename });
    assert.deepEqual(errors, []);
    source = compileScript(descriptor, { id: 'scan-test', inlineTemplate: true }).content;
  }
  const compiled = ts.transpileModule(source, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} };
  const localRequire = (specifier) => {
    if (specifier === '@zhuoyu/file-manager-ui/content-safety') {
      return load(resolve(root, 'packages/file-manager-ui/src/content-safety.ts'));
    }
    if (specifier.startsWith('.')) {
      return load(resolve(dirname(filename), /\.(vue|ts)$/.test(specifier) ? specifier : `${specifier}.ts`));
    }
    return require(specifier);
  };
  new Function('require', 'module', 'exports', compiled)(localRequire, module, module.exports);
  return module.exports;
}

const paths = [
  'frontend/src/modules/data-steward/components/FileScanIndicator.vue',
  'collaboration-frontend/src/components/files/FileScanIndicator.vue'
];

for (const path of paths) {
  test(`${path}: real rendered markup only presents NOT_SCANNED and keeps the control enabled`, async () => {
    const Component = load(resolve(root, path)).default;
    for (const state of ['NOT_SCANNED', 'SAFE', 'REJECTED', 'UNKNOWN', undefined]) {
      const app = vue.createSSRApp(Component, { file: { contentSafety: { scanState: state } } });
      // Inspect our Element tooltip wiring without relying on DOM positioning in SSR.
      app.component('ElTooltip', {
        props: ['trigger', 'content', 'placement', 'showAfter'],
        setup(props, { slots }) {
          assert.deepEqual(props.trigger, ['hover', 'focus']);
          assert.equal(props.content, '未完成安全扫描，请注意文件安全');
          return () => slots.default?.();
        }
      });
      const html = await renderToString(app);
      assert.equal(html.includes('aria-label="未完成安全扫描，请注意文件安全"'), state === 'NOT_SCANNED');
      assert.doesNotMatch(html, /disabled|role="alert"/);
      if (state === 'NOT_SCANNED') {
        assert.match(html, /<button[^>]*type="button"/);
        assert.match(html, /<svg[^>]*aria-hidden="true"/);
      }
    }
  });
}

test('collaboration reminder supports focus, Escape dismissal, and does not activate its file row', async () => {
  const Component = load(resolve(root, paths[1])).default;
  const node = (type, text = '') => ({ type, text, children: [], props: {}, parent: null });
  const renderer = vue.createRenderer({
    createElement: node,
    createText: (text) => node('#text', text),
    createComment: (text) => node('#comment', text),
    setText: (el, text) => { el.text = text; },
    setElementText: (el, text) => { el.text = text; },
    patchProp: (el, key, _previous, value) => { el.props[key] = value; },
    insert: (el, parent, anchor) => {
      el.parent = parent;
      const index = parent.children.indexOf(anchor);
      parent.children.splice(index < 0 ? parent.children.length : index, 0, el);
    },
    remove: (el) => { el.parent.children.splice(el.parent.children.indexOf(el), 1); },
    parentNode: (el) => el.parent,
    nextSibling: () => null
  });
  const container = node('root');
  renderer.createApp(Component, { file: { access: { contentSafety: { scanState: 'NOT_SCANNED' } } } }).mount(container);
  const wrapper = container.children.find((el) => el.type === 'span');
  const button = wrapper.children.find((el) => el.type === 'button');
  const tooltip = () => wrapper.children.find((el) => el.props.class === 'file-scan-tooltip');
  assert.ok(tooltip());
  let stopped = 0;
  for (const event of ['onClick', 'onDblclick', 'onPointerdown']) {
    button.props[event]({ stopPropagation: () => { stopped++; } });
  }
  assert.equal(stopped, 3);
  button.props.onKeydown({ key: 'Escape', stopPropagation() {} });
  await vue.nextTick();
  assert.equal(tooltip(), undefined);
  button.props.onFocus();
  await vue.nextTick();
  assert.equal(tooltip()?.text, '未完成安全扫描，请注意文件安全');
  const source = readFileSync(resolve(root, paths[1]), 'utf8');
  assert.match(source, /:focus-within\s+\.file-scan-tooltip/);
  assert.match(source, /:focus-visible/);
});
