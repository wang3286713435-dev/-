import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';
import { computed, ref, shallowReactive } from 'vue';

const source = readFileSync(new URL('./FileManagerWorkspace.vue', import.meta.url), 'utf8');

function dropHarness() {
  const handlers = /const fileDropActive[\s\S]+?(?=const DIRECTORY_WIDTH_STORAGE_KEY)/.exec(source)?.[0];
  assert(handlers);
  const props = shallowReactive({ canUpload: true, loading: false, query: { keyword: '' } });
  const emitted: Array<[string, unknown]> = [];
  const context = { props, ref, computed, emit: (name: string, detail: unknown) => emitted.push([name, detail]), drop: undefined as unknown };
  runInNewContext(`${ts.transpile(handlers, { target: ts.ScriptTarget.ES2022 })}\nglobalThis.drop = dropWorkspaceFiles;`, context);
  return { props, emitted, drop: context.drop as (event: ReturnType<typeof fileDrop>) => void };
}

function fileDrop(files: File[], items: Array<{ kind: string; getAsFile: () => File | null; webkitGetAsEntry?: () => {isDirectory: boolean} }> = []) {
  return { dataTransfer: { types: ['Files'], files, items }, defaultPrevented: false,
    preventDefault() { this.defaultPrevented = true; } };
}

test('a root drop passes the original browser File objects, blocks search and never silently drops a folder', () => {
  assert.match(source, /<section[\s\S]+?@drop="dropWorkspaceFiles"/);
  const { props, emitted, drop } = dropHarness();
  const first = new File(['x'], '第一份.pdf');
  const second = new File(['y'], '第二份.pdf');
  const input = fileDrop([first, second]);
  drop(input);
  assert.equal(input.defaultPrevented, true);
  assert.equal(emitted[0]?.[0], 'dropFiles');
  const captured = emitted[0]?.[1] as File[];
  assert.equal(captured[0], first);
  assert.equal(captured[1], second);
  props.query = { keyword: '查找' };
  drop(fileDrop([first]));
  assert.equal(emitted[1]?.[0], 'dropRejected');
  props.query = { keyword: '' };
  drop(fileDrop([first], [{ kind: 'file', getAsFile: () => first, webkitGetAsEntry: () => ({ isDirectory: true }) }]));
  assert.equal(emitted[2]?.[0], 'dropRejected');
  assert.equal(emitted.length, 3);
});
