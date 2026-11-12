import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { compileScript, parse } from 'vue/compiler-sfc';
import ts from 'typescript';
import * as Vue from 'vue';
import { createFileMaintenancePanel, maintenanceModeLabel } from '../../src/modules/data-steward/utils/fileMaintenancePanel';
import type { FileMaintenanceStatus } from '../../src/modules/data-steward/api/fileMaintenance';
const source = () => readFileSync(new URL('../../src/modules/data-steward/components/FileMaintenancePanel.vue', import.meta.url), 'utf8');
type Node = { type: string; text: string; props: Record<string, unknown>; children: Node[]; parent?: Node };
async function mounted(roles: string[], options: { mode?: FileMaintenanceStatus['work']['mode']; confirm?: boolean; confirmWait?: Promise<void> } = {}) {
  const { descriptor } = parse(source());
  const compiled = compileScript(descriptor, { id: 'maintenance-test', inlineTemplate: true });
  const code = ts.transpileModule(compiled.content, { compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.CommonJS } }).outputText;
  const calls: unknown[] = []; let version = 0;
  const auth = Vue.reactive({ currentUser: { systemRoleCodes: roles, userId: 1 } });
  const snapshot = (): FileMaintenanceStatus => ({ runId: `run-${++version}`, buildSha256: 'b'.repeat(64), work: { mode: options.mode ?? 'OPEN', rowVersion: version, activeWork: 0, activeByKind: {} } });
  const modules: Record<string, unknown> = { vue: Vue, '@/stores/auth': { useAuthStore: () => auth },
    '../utils/fileMaintenancePanel': { createFileMaintenancePanel, maintenanceModeLabel },
    '../api/fileMaintenance': { getFileMaintenance: async () => { calls.push('get'); return snapshot(); },
      changeFileMaintenance: async (action: string, command: unknown) => { calls.push({ action, command }); return { ...snapshot(), work: { mode: 'QUIESCENT', rowVersion: version, activeWork: 0, activeByKind: {} } }; } },
    'element-plus': { ElMessageBox: { confirm: async (message: string) => { calls.push({ confirm: message }); if (options.confirmWait) await options.confirmWait; if (options.confirm === false) throw new Error('cancel'); } } } };
  const exports: Record<string, unknown> = {};
  new Function('require', 'exports', code)((name: string) => { assert.ok(name in modules, name); return modules[name]; }, exports);
  const node = (type: string, text = ''): Node => ({ type, text, props: {}, children: [] });
  const renderer = Vue.createRenderer<Node, Node>({ createElement: type => node(type), createText: text => node('#text', text), createComment: text => node('#comment', text),
    setText: (n, text) => { n.text = text; }, setElementText: (n, text) => { n.text = text; n.children = []; },
    parentNode: n => n.parent ?? null, nextSibling: () => null, patchProp: (n, key, _old, value) => { n.props[key] = value; },
    insert: (child, parent, anchor) => { child.parent = parent; const at = anchor ? parent.children.indexOf(anchor) : -1; if (at < 0) parent.children.push(child); else parent.children.splice(at, 0, child); },
    remove: n => { if (n.parent) n.parent.children = n.parent.children.filter(x => x !== n); } });
  const app = renderer.createApp(exports.default as Vue.Component);
  app.component('ElButton', Vue.defineComponent({ inheritAttrs: false, setup(_props, { attrs, slots }) { return () => Vue.h('button', attrs, slots.default?.()); } }));
  const root = node('root'); app.mount(root);
  const settle = async () => { for (let i = 0; i < 6; i++) { await Promise.resolve(); await Vue.nextTick(); } };
  await settle();
  const all = (n = root): Node[] => [n, ...n.children.flatMap(child => all(child))];
  const text = (n: Node): string => n.text + n.children.map(text).join('');
  return { app, auth, root, calls, settle, all, text, button: (label: string) => all().find(n => n.type === 'button' && text(n).includes(label)) };
}
test('compiled real SFC is hidden for employees and performs no status request', async () => {
  const view = await mounted(['EMPLOYEE']);
  try { assert.equal(view.button('暂停'), undefined); assert.deepEqual(view.calls, []); }
  finally { view.app.unmount(); }
});
test('real SFC pause confirms impact and sends fresh identities, without displaying technical IDs', async () => {
  const view = await mounted(['SUPER_ADMIN']);
  try {
    const button = view.button('暂停文件处理'); assert.ok(button); assert.equal(button.props.disabled, false);
    await (button.props.onClick as () => Promise<void>)(); await view.settle();
    assert.equal(view.calls[0], 'get'); assert.match(JSON.stringify(view.calls[1]), /暂停新的文件访问和后台文件任务/);
    assert.match(JSON.stringify(view.calls[1]), /已有数据不会删除/); assert.equal(view.calls[2], 'get');
    assert.deepEqual(view.calls[3], { action: 'drain', command: { runId: 'run-2', buildSha256: 'b'.repeat(64), expectedVersion: 2 } });
    assert.doesNotMatch(view.text(view.root), /run-\d|bbbbbbbb|rowVersion|buildSha/);
  } finally { view.app.unmount(); }
});
test('real SFC confirmation cancellation does not issue POST and QUIESCENT enables resume', async () => {
  const view = await mounted(['SUPER_ADMIN'], { mode: 'QUIESCENT', confirm: false });
  try {
    assert.equal(view.button('暂停文件处理')?.props.disabled, true);
    const resume = view.button('恢复文件处理'); assert.ok(resume); assert.equal(resume.props.disabled, false);
    await (resume.props.onClick as () => Promise<void>)(); await view.settle();
    assert.equal(view.calls.length, 2); assert.match(JSON.stringify(view.calls[1]), /恢复/);
  } finally { view.app.unmount(); }
});
test('real SFC recovery mode has no allowed action and role revocation hides controls', async () => {
  const view = await mounted(['SUPER_ADMIN'], { mode: 'RECOVERY_REQUIRED' });
  try {
    assert.equal(view.button('暂停文件处理')?.props.disabled, true); assert.equal(view.button('恢复文件处理')?.props.disabled, true);
    assert.match(view.text(view.root), /不能直接恢复/);
    view.auth.currentUser.systemRoleCodes = ['EMPLOYEE']; await view.settle(); assert.equal(view.button('恢复文件处理'), undefined);
  } finally { view.app.unmount(); }
});
test('compiled overview does not expose disabled maintenance or legacy worker commands', () => {
  const page = readFileSync(new URL('../../src/modules/data-steward/pages/ObjectStorageOverviewPage.vue', import.meta.url), 'utf8');
  const ast = parse(page).descriptor.template?.ast;
  assert.ok(ast);
  const found: Record<string, string[][]> = { entry: [], panel: [] };
  function visit(node: unknown, parents: string[] = []) {
    if (!node || typeof node !== 'object') return;
    const n = node as { tag?: string; props?: Array<{ name?: string; exp?: { content?: string } }>; children?: unknown[]; content?: string };
    const conditions = (n.props ?? []).filter(p => ['if', 'else-if'].includes(p.name ?? '')).map(p => p.exp?.content ?? '');
    const chain = [...parents, ...conditions];
    if (n.tag === 'FileMaintenancePanel') found.panel.push(chain);
    if (n.tag === 'el-button' && (n.children ?? []).some(child => typeof child === 'object' && child !== null && Reflect.get(child, 'content') === '高级管理')) found.entry.push(chain);
    for (const child of n.children ?? []) visit(child, chain);
  }
  visit(ast);
  assert.deepEqual(found.entry, []);
  assert.deepEqual(found.panel, []);
  assert.doesNotMatch(page, /runAction\(|startStorageObjectificationAutopilot|pauseStorageObjectificationAutopilot|resumeStorageObjectificationAutopilot/);
});

test('changing administrator during confirmation cannot carry the old confirmation to a new identity', async () => {
  let finish!: () => void;
  const view = await mounted(['SUPER_ADMIN'], { confirmWait: new Promise<void>(resolve => { finish = resolve; }) });
  try {
    const button = view.button('暂停文件处理'); assert.ok(button);
    const pending = (button.props.onClick as () => Promise<void>)();
    view.auth.currentUser.userId = 2; await view.settle(); finish(); await pending; await view.settle();
    assert.equal(view.calls.length, 2);
  } finally { view.app.unmount(); }
});
