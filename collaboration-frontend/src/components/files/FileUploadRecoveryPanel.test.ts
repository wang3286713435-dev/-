import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { parse, compileScript } from 'vue/compiler-sfc';
import { renderToString } from 'vue/server-renderer';
import * as recoveryView from './file-upload-recovery-view';

function component() {
  const source = readFileSync(new URL('./FileUploadRecoveryPanel.vue', import.meta.url), 'utf8');
  const parsed = parse(source, { filename: 'FileUploadRecoveryPanel.vue' });
  assert.deepEqual(parsed.errors, []);
  const compiled = compileScript(parsed.descriptor, { id: 'recovery-panel-test', inlineTemplate: true });
  const javascript = ts.transpileModule(compiled.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const localRequire = (name: string) => {
    if (name === 'vue') return vue;
    if (name === './file-upload-recovery-view') return recoveryView;
    throw new Error(`unexpected recovery panel dependency: ${name}`);
  };
  new Function('require', 'module', 'exports', javascript)(localRequire, module, module.exports);
  return module.exports.default;
}

function props() {
  return {
    sessionId: 'original-session',
    entries: [{
      entryOrdinal: 7, originalName: '现场模型.ifc', relativePath: '模型/现场模型.ifc',
      sizeBytes: 12, receivedParts: 2, partCount: 3, verifiable: true
    }],
    busy: false,
    errorMessage: null as string | null
  };
}

function handlers(value = props()) {
  const source = readFileSync(new URL('./FileUploadRecoveryPanel.vue', import.meta.url), 'utf8');
  const script = parse(source).descriptor.scriptSetup!.content;
  const emitted: unknown[][] = [];
  const watchers: Array<() => void> = [];
  const context = {
    defineProps: () => value,
    defineEmits: () => (...args: unknown[]) => emitted.push(args),
    useId: () => 'recovery-script-test',
    ref: <T>(initial: T) => ({ value: initial }),
    computed: <T>(read: () => T) => ({ get value() { return read(); } }),
    nextTick: (callback: () => void) => Promise.resolve().then(callback),
    watch: (read: () => unknown, callback: (value: unknown) => void, options?: { immediate?: boolean }) => {
      watchers.push(() => callback(read()));
      if (options?.immediate) callback(read());
    },
    createUploadRecoverySelectionModel: recoveryView.createUploadRecoverySelectionModel,
    __panelTest: undefined as unknown
  };
  const javascript = ts.transpileModule(script, {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 }
  }).outputText.replace(/^import[\s\S]*?;\s*$/gm, '').replace(/^export\s*\{\s*};?\s*$/gm, '');
  runInNewContext(`${javascript}\nglobalThis.__panelTest = {
    pickOriginalFile: typeof pickOriginalFile === 'function' ? pickOriginalFile : undefined,
    submitRecovery: typeof submitRecovery === 'function' ? submitRecovery : undefined,
    closeRecovery: typeof closeRecovery === 'function' ? closeRecovery : undefined,
    readSelection: () => selectionView.value
  };`, context);
  return {
    emitted, value,
    updateScope: () => watchers.forEach(callback => callback()),
    api: context.__panelTest as {
      pickOriginalFile?: (ordinal: number, event: Event) => void;
      submitRecovery?: () => void;
      closeRecovery?: () => void;
      readSelection: () => recoveryView.RecoverySelectionView;
    }
  };
}

test('renders an inline named recovery region with a labelled original-file picker and stored-part progress', async () => {
  const html = await renderToString(vue.createSSRApp(component(), props()));
  assert.match(html, /继续未完成上传/);
  assert.match(html, /<section[^>]+aria-labelledby=/);
  assert.match(html, /已接收\s*2\s*\/\s*3\s*个分片/);
  assert.match(html, /选择原文件/);
  const label = /<label[^>]*for="([^"]+)"[^>]*>[^<]*选择原文件/.exec(html);
  assert.ok(label, 'the original-file picker has a visible label');
  assert.match(html, new RegExp(`<input[^>]*id="${label[1]}"[^>]*type="file"`));
  assert.doesNotMatch(html, /role="dialog"|aria-modal/);
  assert.doesNotMatch(html, /original-session/);
});

test('busy recovery announces progress and disables the native file form and actions', async () => {
  const html = await renderToString(vue.createSSRApp(component(), {
    ...props(), busy: true, statusMessage: '正在核对原文件校验值。'
  }));
  assert.match(html, /aria-busy="true"/);
  assert.match(html, /<fieldset[^>]*disabled/);
  assert.match(html, /role="status"[^>]*>正在核对原文件校验值。/);
  assert.match(html, /<button[^>]*type="submit"[^>]*disabled/);
  assert.match(html, /暂不恢复/);
});

test('an unverifiable source explains the block and disables its picker without offering a fresh upload', async () => {
  const value = props();
  value.entries[0]!.verifiable = false;
  const html = await renderToString(vue.createSSRApp(component(), value));
  assert.match(html, /缺少原始校验信息，暂不能精确续传/);
  assert.match(html, /<input[^>]*type="file"[^>]*disabled/);
  assert.match(html, /<button[^>]*type="submit"[^>]*disabled/);
  assert.match(html, /已接收的分片会继续保留/);
  assert.doesNotMatch(html, /重新上传|创建新上传/);
});

test('native selection emits the original File and explicit ordinal once for parent verification', () => {
  const panel = handlers();
  const file = new File(['model-source'], '现场模型.ifc');
  assert.equal(typeof panel.api.pickOriginalFile, 'function');
  assert.equal(typeof panel.api.submitRecovery, 'function');
  panel.api.pickOriginalFile!(7, { target: { files: [file] } } as unknown as Event);
  panel.api.submitRecovery!();
  panel.api.submitRecovery!();
  assert.equal(panel.emitted.length, 1);
  assert.equal(panel.emitted[0]?.[0], 'continue');
  const selections = panel.emitted[0]?.[1] as recoveryView.RecoveryFileSelection[];
  assert.equal(selections.length, 1);
  assert.equal(selections[0]?.entryOrdinal, 7);
  assert.strictEqual(selections[0]?.file, file);
});

test('closing recovery emits only close and is blocked while verification is busy', () => {
  const panel = handlers();
  assert.equal(typeof panel.api.closeRecovery, 'function');
  panel.value.busy = true;
  panel.api.closeRecovery!();
  assert.deepEqual(panel.emitted, []);
  panel.value.busy = false;
  panel.api.closeRecovery!();
  assert.deepEqual(panel.emitted, [['close']]);
});

test('verification errors are escaped, announced inline and associated with the original-file input', async () => {
  const html = await renderToString(vue.createSSRApp(component(), {
    ...props(), errorMessage: '原文件不匹配 <script>unsafe()</script>'
  }));
  const error = /<p[^>]*id="([^"]+)"[^>]*role="alert"[^>]*>([\s\S]*?)<\/p>/.exec(html);
  assert.ok(error, 'verification failure is shown inline as an alert');
  assert.match(error[2]!, /原文件不匹配 &lt;script&gt;/);
  assert.match(html, new RegExp(`<input[^>]*aria-describedby="[^"]*${error[1]}[^"]*"`));
  assert.doesNotMatch(html, /<script>unsafe/);
});

test('an invalid recovery scope explains the block without rendering ambiguous file inputs', async () => {
  const value = props();
  value.entries.push({ ...value.entries[0]! });
  const html = await renderToString(vue.createSSRApp(component(), value));
  assert.match(html, /原上传信息不完整，暂不能精确续传/);
  assert.doesNotMatch(html, /<input/);
  assert.match(html, /<button[^>]*type="submit"[^>]*disabled/);
});

test('the panel keeps a selected file through busy updates, but resets it when the recovery session changes', () => {
  const panel = handlers();
  const file = new File(['model-source'], '现场模型.ifc');
  panel.api.pickOriginalFile!(7, { target: { files: [file] } } as unknown as Event);
  panel.value.busy = true;
  panel.updateScope();
  panel.api.pickOriginalFile!(7, { target: { files: [] } } as unknown as Event);
  panel.api.submitRecovery!();
  assert.strictEqual(panel.api.readSelection().selections[0]?.file, file);
  assert.deepEqual(panel.emitted, []);
  panel.value.busy = false;
  panel.value.sessionId = 'another-session';
  panel.updateScope();
  assert.equal(panel.api.readSelection().selections.length, 0);
  assert.equal(panel.api.readSelection().canContinue, false);
});

test('the disabled continue action has a visible next step and closing does not imply cancelling the original upload', async () => {
  const html = await renderToString(vue.createSSRApp(component(), props()));
  assert.match(html, /还需选择\s*1\s*个原文件/);
  assert.match(html, /暂不恢复不会取消原上传/);
});
