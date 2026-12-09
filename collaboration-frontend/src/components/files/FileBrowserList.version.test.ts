import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import ts from 'typescript';
import * as vue from 'vue';
import { compileScript, parse } from 'vue/compiler-sfc';
import { renderToString } from 'vue/server-renderer';
import * as resources from './file-browser-resource';
import * as sizes from './file-list';
import * as modelPreview from './file-model-preview-eligibility';

const source = readFileSync(new URL('./FileBrowserList.vue', import.meta.url), 'utf8');

function loadList(): vue.Component {
  const parsed = parse(source, { filename: 'FileBrowserList.vue' });
  assert.deepEqual(parsed.errors, []);
  const compiled = compileScript(parsed.descriptor, { id: 'file-browser-list-versions', inlineTemplate: true });
  const script = ts.transpileModule(compiled.content, {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 }
  }).outputText;
  const module = { exports: {} as { default: vue.Component } };
  const emptyComponent = { render: () => null };
  const dependencies: Record<string, unknown> = {
    vue,
    './FileManagerIcon.vue': { default: emptyComponent },
    './FileScanIndicator.vue': { default: emptyComponent },
    './file-browser-resource': resources,
    './file-list': sizes,
    './file-model-preview-eligibility': modelPreview
  };
  const localRequire = (name: string) => {
    assert.ok(name in dependencies, `unexpected file-list dependency: ${name}`);
    return dependencies[name];
  };
  new Function('require', 'module', 'exports', script)(localRequire, module, module.exports);
  return module.exports.default;
}

const workDirectory = {
  access: {
    resourceType: 'DIRECTORY', lifecycleState: 'ACTIVE', allowedActions: ['VIEW'],
    identity: { directoryId: 'dir-models' }
  },
  name: '模型', hasChildren: false, fileCount: null, totalSizeBytes: null
};

function file(name: string, versionLabel: string | null | undefined, isSearchMatch = false, currentRevisionNumber?: number | null) {
  return {
    access: {
      resourceType: 'FILE', lifecycleState: 'ACTIVE', storageState: 'AVAILABLE', allowedActions: ['VIEW'],
      rowVersion: 91, identity: { fileId: `file-${name}`, revisionId: 'opaque-proof-24', directoryId: 'dir-models' }
    },
    name, versionLabel, currentRevisionNumber, fileKind: 'DOCUMENT', mimeType: 'application/pdf', sizeBytes: 12, updatedAt: null,
    ...(isSearchMatch ? { searchMatch: { type: 'NAME', value: name }, locationLabel: '模型' } : {})
  };
}

async function renderList(files: ReturnType<typeof file>[], selectionMode = false): Promise<string> {
  return renderToString(vue.createSSRApp(loadList(), {
    directories: [workDirectory], files, selectedKey: null, actionKey: null, selectionMode,
    selectedKeys: [], modelPreviewEnabled: false
  }));
}

test('ordinary and search file rows display the actual version before type, while folders and missing labels do not invent a version', async () => {
  const html = await renderList([
    file('普通.pdf', 'V5'), file('搜索.pdf', 'V12', true), file('缺失.pdf', null), file('空白.pdf', '   ')
  ], true);
  assert.match(html, /<span>选择<\/span><span>名称<\/span><span>版本<\/span><span>类型<\/span>/);
  const rows = [...html.matchAll(/<li\b[^>]*>[\s\S]*?<\/li>/g)].map(([row]) => row);
  assert.equal(rows.length, 5);
  for (const [index, expected] of ['不适用', 'V5', 'V12', '未提供', '未提供'].entries()) {
    const row = rows[index]!;
    const version = row.match(/data-label="版本"[\s\S]*?data-label="类型"/)?.[0];
    assert.ok(version, `row ${index} must have a version cell before the type cell`);
    assert.ok(version.includes(expected), `row ${index} must show ${expected}`);
    assert.doesNotMatch(version, /V91|opaque-proof/);
  }
  assert.ok(rows[2]!.includes('文件名：搜索.pdf'));
});

test('stored version labels outrank current ordinals and listing-only ordinals never invent stored labels', async () => {
  const html = await renderList([
    file('复制件.pdf', '  V7  ', false, 1), file('当前版本.pdf', null, false, 2),
    file('搜索复制件.pdf', undefined, true, 1), file('空标签.pdf', '  ', true, 3),
    file('零序号.pdf', null, false, 0), file('小数序号.pdf', null, false, 1.25),
    file('超限序号.pdf', undefined, false, Number.MAX_SAFE_INTEGER + 1)
  ]);
  const rows = [...html.matchAll(/<li\b[^>]*>[\s\S]*?<\/li>/g)].map(([row]) => row);
  for (const [index, expected] of ['V7', '第 2 版', '第 1 版', '第 3 版', '未提供', '未提供', '未提供'].entries()) {
    const version = rows[index + 1]?.match(/data-label="版本"[\s\S]*?data-label="类型"/)?.[0] ?? '';
    assert.ok(version.includes(expected), `row ${index + 1} must show ${expected}`);
    assert.doesNotMatch(version, /V1\b|V2\b|V91|opaque-proof/);
  }
  assert.doesNotMatch(rows[1]!, /第 1 版/);
});

test('version columns keep desktop track alignment and do not force the desktop grid onto narrow selection rows', () => {
  const { styles } = parse(source).descriptor;
  const css = styles[0]!.content;
  const desktopTracks = css.match(/--file-browser-data-columns:\s*([^;]+);/)?.[1] ?? '';
  const trackMinimums = [...desktopTracks.matchAll(/minmax\((\d+)px,/g)].map((track) => Number(track[1]));
  assert.equal(trackMinimums.length, 6, 'desktop must align all six data/action columns');
  assert.match(css, /grid-template-columns:\s*var\(--file-browser-data-columns\);/);
  assert.match(css, /grid-template-columns:\s*44px var\(--file-browser-data-columns\);/);
  const gap = Number(css.match(/\.file-browser-list__head,\s*\.file-browser-row\s*\{[^}]*gap:\s*(\d+)px;/)?.[1]);
  const minimum = trackMinimums.reduce((sum, value) => sum + value, 0);
  assert.ok(minimum + gap * 5 + 28 <= 570, 'desktop grid must not exceed the old minimum row width');
  assert.ok(minimum + gap * 6 + 44 + 28 <= 626, 'selection grid must not exceed the old minimum row width');
  assert.match(css, /@media \(max-width: 760px\)[\s\S]*?\.file-browser-row,\s*\.file-browser-row\.has-selection\s*\{[^}]*grid-template-columns:\s*repeat\(4, minmax\(0, 1fr\)\)/);
  assert.match(css, /@media \(max-width: 430px\)[\s\S]*?\.file-browser-row,\s*\.file-browser-row\.has-selection\s*\{[^}]*grid-template-columns:\s*repeat\(2, minmax\(0, 1fr\)\)/);
});

test('NAS_READ_ONLY rows render read-only status and current-file preview/download buttons without unavailable styling', async () => {
  const nasReadOnly = {
    access: {
      projectId: '503',
      resourceType: 'FILE',
      lifecycleState: 'ACTIVE',
      storageState: 'NAS_READ_ONLY',
      availabilityReason: 'AVAILABLE',
      allowedActions: ['VIEW', 'PREVIEW', 'DOWNLOAD'],
      rowVersion: 0,
      identity: {
        directoryId: 'dir-models',
        parentId: null,
        fileId: 'file-nas-ro',
        revisionId: null,
        trashEntryId: null,
        copyTaskId: null,
        zipTaskId: null,
        uploadSessionId: null
      }
    },
    name: '只读档案.pdf',
    versionLabel: null,
    currentRevisionNumber: null,
    fileKind: 'DOCUMENT',
    mimeType: 'application/pdf',
    sizeBytes: 512,
    updatedAt: null
  };
  const html = await renderList([nasReadOnly as unknown as ReturnType<typeof file>]);
  const rows = [...html.matchAll(/<li\b[^>]*>[\s\S]*?<\/li>/g)].map(([row]) => row);
  const row = rows[1]!;
  assert.doesNotMatch(row, /is-unavailable/);
  assert.match(row, /NAS 只读（未对象化）/);
  assert.match(row, />预览<\/button>/);
  assert.match(row, />下载<\/button>/);
  assert.doesNotMatch(row, /暂无可用操作/);
});
