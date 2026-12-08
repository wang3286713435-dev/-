import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import { computed, nextTick, ref, shallowReactive, shallowRef, watch } from 'vue';

import { formatFileSize } from './file-list';

const source = readFileSync(new URL('./FileUploadDialog.vue', import.meta.url), 'utf8');

function dialog(modelUploadFormats?: readonly string[], initialFiles: readonly File[] = []) {
  const script = /<script setup lang="ts">([\s\S]*?)<\/script>/.exec(source)![1]!;
  const props = shallowReactive({ targetName: '模型文件', tasks: [], running: false, paused: false, errorMessage: null, modelUploadFormats, initialFiles, confirmResetKey: 0 });
  const submissions: File[][] = [];
  const context = {
    defineProps: () => props,
    defineEmits: () => (event: string, files: File[]) => {
      if (event === 'start') submissions.push(files);
    },
    ref, shallowRef, computed, watch, formatFileSize,
    onMounted: () => {}, onBeforeUnmount: () => {}, useId: () => 'test',
    __dialogTest: undefined as unknown
  };
  const compiled = ts.transpile(script, { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext })
    .replace(/^import .* from ['"][^'"]+['"];?\s*$/gm, '')
    .replace(/^export\s*\{\s*};?\s*$/gm, '');
  runInNewContext(`${compiled}\nglobalThis.__dialogTest = {
    supportedModelFormats, selectedFiles,
    removeSelected: typeof removeSelected === 'function' ? removeSelected : undefined,
    confirmSelection: typeof confirmSelection === 'function' ? confirmSelection : undefined
  };`, context);
  return { ...(context.__dialogTest as {
    supportedModelFormats: { value: string[] };
    selectedFiles: { value: File[] };
    removeSelected(index: number): void;
    confirmSelection(): void;
  }), props, submissions };
}

test('temporary upload guidance shows only supported model formats and distinguishes saving from lightweight conversion', () => {
  assert.match(source, /modelUploadFormats\?: readonly string\[\]/);
  assert.match(source, /modelUploadLoading\?: boolean/);
  assert.deepEqual(Array.from(dialog(['IFC', 'OBJ', 'RVT', 'OBJ']).supportedModelFormats.value), ['IFC', 'OBJ']);
  assert.deepEqual(Array.from(dialog().supportedModelFormats.value), []);
  assert.match(source, /v-if="supportedModelFormats.length > 0"[\s\S]*?role="status"/);
  assert.match(source, /OBJ 仅存档/);
  assert.match(source, /上传完成不代表已轻量化/);
  assert.match(source, /modelUploadLoading[\s\S]*?role="status"/);
  assert.doesNotMatch(source, /Worker|submitModel|prepareModelIdentity/);
});

test('native file pickers remain keyboard reachable and each progress bar names its file', () => {
  assert.doesNotMatch(source, /\.file-upload-picker input\s*\{[^}]*display:\s*none/);
  assert.match(source, /\.file-upload-picker label:focus-within/);
  assert.match(source, /<progress[^>]*:aria-label="`\$\{task.name\} 上传进度`"/);
  assert.match(source, /min-height:\s*44px/);
});

test('dropped file names and sizes are reviewed individually; removing one then confirming emits only the two retained File objects once', () => {
  const first = new File(['aa'], '园区 总图.pdf');
  const middle = new File(['bbb'], '不上传的文件.docx');
  const last = new File(['cccc'], '<图层> 2026.part.ifc');
  const view = dialog(undefined, [first, middle, last]);

  assert.deepEqual(Array.from(view.selectedFiles.value), [first, middle, last]);
  assert.equal(view.submissions.length, 0);
  assert.match(source, /v-for="\(file, index\) in selectedFiles"[\s\S]*?\{\{ file.name \}\}[\s\S]*?\{\{ formatFileSize\(file.size\) \}\}/);
  view.removeSelected(1);
  assert.equal(view.submissions.length, 0);
  view.confirmSelection();
  view.confirmSelection();
  assert.equal(view.submissions.length, 1);
  assert.equal(view.submissions[0]!.length, 2);
  assert.equal(view.submissions[0]![0], first);
  assert.equal(view.submissions[0]![1], last);
});

test('a rejected enqueue lets the same draft be corrected and confirmed again', async () => {
  const retained = new File(['x'], '原始文件.pdf');
  const removed = new File(['y'], '误选.pdf');
  const view = dialog(undefined, [retained, removed]);
  view.confirmSelection();
  view.props.confirmResetKey += 1;
  await nextTick();
  view.removeSelected(1);
  view.confirmSelection();
  assert.equal(view.submissions.length, 2);
  assert.deepEqual(Array.from(view.submissions[1]!), [retained]);
});
