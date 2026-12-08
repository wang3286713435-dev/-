import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

function createFormHarness() {
  const source = readFileSync(new URL('./TemporaryWorkspaceCreateForm.vue', import.meta.url), 'utf8');
  const script = /<script setup lang="ts">([\s\S]*?)<\/script>/.exec(source)?.[1];
  assert.ok(script, 'exercise the real component script');
  const escapeBinding = /@keydown\.esc(\.prevent)?="([A-Za-z_$][\w$]*)"/.exec(source);
  assert.ok(escapeBinding, 'exercise the actual Escape handler and template modifiers');
  const emitted: unknown[][] = [];
  const mounted: (() => void)[] = [];
  const props = { busy: false, errorMessage: null as string | null };
  const context = {
    defineProps: () => props,
    defineEmits: () => (...args: unknown[]) => emitted.push(args),
    ref: <T>(value: T) => ({ value }),
    computed: <T>(read: () => T) => ({ get value() { return read(); } }),
    useId: () => 'temporary-workspace-test',
    onMounted: (callback: () => void) => mounted.push(callback),
    nextTick: (callback?: () => void) => Promise.resolve().then(callback),
    __formTest: undefined as unknown
  };
  const compiled = ts.transpile(script, { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext })
    .replace(/^import .* from ['"]vue['"];?\s*$/gm, '')
    .replace(/^export\s*\{\s*\};?\s*$/gm, '');
  runInNewContext(`${compiled}\nglobalThis.__formTest = {
    name, submitForm,
    cancelForm: typeof cancelForm === 'function' ? cancelForm : undefined,
    nameInput: typeof nameInput === 'undefined' ? undefined : nameInput,
    fieldError: typeof fieldError === 'undefined' ? undefined : fieldError,
    escapeHandler: ${escapeBinding[2]}
  };`, context);
  const form = context.__formTest as {
    name: { value: string };
    submitForm(): void;
    cancelForm?: () => void;
    nameInput?: { value: { focus(options?: unknown): void } | null };
    fieldError?: { value: string };
    escapeHandler(event: { isComposing: boolean; keyCode: number; preventDefault(): void }): void;
  };
  function dispatchEscape(input: { isComposing?: boolean; keyCode?: number } = {}) {
    const event = {
      key: 'Escape',
      isComposing: input.isComposing ?? false,
      keyCode: input.keyCode ?? 27,
      defaultPrevented: false,
      preventDefault() { this.defaultPrevented = true; }
    };
    if (escapeBinding![1]) event.preventDefault();
    form.escapeHandler(event);
    return event;
  }
  return { source, props, form, emitted, mounted, dispatchEscape, flush: () => Promise.resolve().then(() => {}) };
}

test('submits only the trimmed display name without creating platform identity', () => {
  const harness = createFormHarness();
  harness.form.name.value = '  临时演示项目  ';
  harness.form.submitForm();
  assert.deepEqual(harness.emitted, [['submit', '临时演示项目']]);
});

test('a blank name stays in the form with a local validation error and no submit', () => {
  const harness = createFormHarness();
  harness.form.name.value = '   ';
  harness.form.submitForm();
  assert.deepEqual(harness.emitted, []);
  assert.equal(harness.form.fieldError?.value, '请输入项目名称。');
});

test('server busy state rejects a second submission without clearing the input', () => {
  const harness = createFormHarness();
  harness.form.name.value = '演示项目';
  harness.props.busy = true;
  harness.form.submitForm();
  assert.deepEqual(harness.emitted, []);
  assert.equal(harness.form.name.value, '演示项目');
});

test('rapid duplicate submits emit once before the parent busy prop can update', () => {
  const harness = createFormHarness();
  harness.form.name.value = '演示项目';
  harness.form.submitForm();
  harness.form.submitForm();
  assert.deepEqual(harness.emitted, [['submit', '演示项目']]);
});

test('a completed failure keeps the entered name and permits a later retry', async () => {
  const harness = createFormHarness();
  harness.form.name.value = '  演示项目  ';
  harness.form.submitForm();
  harness.props.busy = true;
  await harness.flush();
  harness.form.submitForm();
  harness.props.busy = false;
  harness.props.errorMessage = '创建失败，请重试。';
  harness.form.submitForm();
  assert.equal(harness.form.name.value, '  演示项目  ');
  assert.deepEqual(harness.emitted, [['submit', '演示项目'], ['submit', '演示项目']]);
});

test('cancels only while idle so an in-flight creation is not silently dismissed', () => {
  const harness = createFormHarness();
  assert.equal(typeof harness.form.cancelForm, 'function');
  harness.props.busy = true;
  harness.form.cancelForm!();
  assert.deepEqual(harness.emitted, []);
  harness.props.busy = false;
  harness.form.cancelForm!();
  assert.deepEqual(harness.emitted, [['cancel']]);
});

test('mounting focuses the name input after the next DOM tick without scrolling', async () => {
  const harness = createFormHarness();
  assert.equal(harness.mounted.length, 1);
  assert.ok(harness.form.nameInput);
  let focusOptions: unknown = null;
  harness.form.nameInput.value = { focus(options) { focusOptions = options; } };
  harness.mounted[0]!();
  assert.equal(focusOptions, null);
  await harness.flush();
  assert.equal((focusOptions as { preventScroll?: boolean } | null)?.preventScroll, true);
});

test('renders an inline labelled form with field errors, busy feedback and keyboard cancellation', () => {
  const { source } = createFormHarness();
  assert.match(source, /<section[^>]*:aria-labelledby="titleId"/);
  assert.match(source, /<h2 :id="titleId">添加临时项目<\/h2>/);
  assert.match(source, /<form[\s\S]*?novalidate[\s\S]*?:aria-busy="formBusy"[\s\S]*?@submit\.prevent="submitForm"/);
  assert.match(source, /<label :for="nameId">项目名称<\/label>/);
  assert.match(source, /<input[\s\S]*?ref="nameInput"[\s\S]*?:id="nameId"[\s\S]*?required[\s\S]*?:disabled="formBusy"[\s\S]*?:aria-describedby="descriptionIds"[\s\S]*?:aria-invalid="fieldError \? 'true' : undefined"/);
  assert.match(source, /<p v-if="fieldError" :id="errorId"[^>]*role="alert"/);
  assert.match(source, /<p v-if="errorMessage"[^>]*role="alert"/);
  assert.match(source, /<p v-if="formBusy"[^>]*role="status"/);
  assert.match(source, /@keydown\.esc="handleEscape"/);
  assert.doesNotMatch(source, /@keydown\.esc\.prevent/);
  assert.match(source, /type="button"[^>]*:disabled="formBusy"[^>]*@click="cancelForm"/);
  assert.doesNotMatch(source, /role="dialog"|aria-modal|maxlength|\bfetch\(|\brouter\b|Idempotency-Key|SUPER_ADMIN|EMPLOYEE/);
});

test('Escape while choosing a Chinese IME candidate neither prevents input nor dismisses the form', () => {
  const harness = createFormHarness();
  harness.form.name.value = '尚在输入项目名称';
  const event = harness.dispatchEscape({ isComposing: true });
  assert.deepEqual({ emitted: harness.emitted, defaultPrevented: event.defaultPrevented }, {
    emitted: [], defaultPrevented: false
  });
  assert.equal(harness.form.name.value, '尚在输入项目名称');
});

test('Safari legacy IME keyCode 229 is ignored even when isComposing is false', () => {
  const harness = createFormHarness();
  const event = harness.dispatchEscape({ keyCode: 229 });
  assert.deepEqual({ emitted: harness.emitted, defaultPrevented: event.defaultPrevented }, {
    emitted: [], defaultPrevented: false
  });
});

test('a normal Escape uses the wired handler to prevent default and cancel once', () => {
  const harness = createFormHarness();
  const event = harness.dispatchEscape();
  assert.deepEqual({ emitted: harness.emitted, defaultPrevented: event.defaultPrevented }, {
    emitted: [['cancel']], defaultPrevented: true
  });
});

test('Escape during server busy state neither prevents input nor cancels creation', () => {
  const harness = createFormHarness();
  harness.props.busy = true;
  const event = harness.dispatchEscape();
  assert.deepEqual({ emitted: harness.emitted, defaultPrevented: event.defaultPrevented }, {
    emitted: [], defaultPrevented: false
  });
});
