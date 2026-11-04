import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import vm from 'node:vm';
import ts from 'typescript';
import { computed, ref } from 'vue';
import { parse } from 'vue/compiler-sfc';
import type { InitializationStatus } from '@/modules/master-data/api/masterData';

const page = readFileSync(new URL('../pages/AssetProjectDetailPage.vue', import.meta.url), 'utf8');
const script = parse(page).descriptor.scriptSetup!.content;
const ast = ts.createSourceFile('project-page.ts', script, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS);

function display(status: InitializationStatus | null) {
  const names = new Set(['masterDataReady', 'masterDataSectionReady', 'masterDataNodeTypesReady',
    'masterDataCompletion', 'masterDataSteps', 'masterDataBlockers']);
  const declarations = ast.statements.filter((statement): statement is ts.VariableStatement =>
    ts.isVariableStatement(statement) && statement.declarationList.declarations.some(declaration =>
      ts.isIdentifier(declaration.name) && names.has(declaration.name.text)));
  const source = declarations.map(statement => statement.getText(ast)).join('\n');
  const compiled = ts.transpileModule(`${source}\nJSON.stringify({completion:masterDataCompletion.value,
    steps:masterDataSteps.value,blockers:masterDataBlockers.value});`,
  { compilerOptions: { target: ts.ScriptTarget.ES2020, module: ts.ModuleKind.ESNext } }).outputText;
  return JSON.parse(vm.runInNewContext(compiled, { computed, initializationStatus: ref(status) })) as {
    completion: number;
    steps: Array<{ status: string; done: boolean; current: boolean }>;
    blockers: Array<{ value: string }>;
  };
}

function readyResponse(): InitializationStatus {
  return { projectId: 4, currentStep: 'READY', ready: true, blockers: [], warnings: [], nextActions: [],
    standardStatus: { projectId: 4, hasSectionTree: true, hasNodeTypes: true, nodeTypesLocked: true,
      sectionNodeCount: 3, nodeTypeCount: 2, hasDeliverableDefinitions: true, hasDeliverableTypes: true,
      hasDeliverableAttributes: true, hasDirectoryTemplates: true, deliverableStandardReady: true,
      deliverableDefinitionCount: 1, deliverableTypeCount: 1, deliverableAttributeCount: 1, directoryTemplateCount: 1 } };
}

test('the real ready DTO completes all master-data steps without legacy response fields', () => {
  const result = display(readyResponse());
  assert.equal(result.completion, 100);
  assert.deepEqual(result.steps.map(step => step.done), [true, true, true, true]);
  assert.deepEqual(result.steps.map(step => step.status), ['已完成', '已锁定', '已配置', '可用于交付']);
  assert.deepEqual(result.blockers.map(blocker => blocker.value), ['0', '0', '0']);
  assert.doesNotMatch(page, /sectionStatus|nodeTypeStatus/);
});

test('node types require both actual node types and their lock before the step is done', () => {
  for (const [hasNodeTypes, nodeTypesLocked] of [[true, false], [false, true], [false, false]]) {
    const status = readyResponse();
    status.ready = false;
    Object.assign(status.standardStatus, { hasNodeTypes, nodeTypesLocked, deliverableStandardReady: false });
    const result = display(status);
    assert.equal(result.completion, 25);
    assert.equal(result.steps[1]!.done, false);
    assert.equal(result.steps[1]!.current, true);
    assert.equal(result.blockers[1]!.value, '需锁定');
  }
});

test('an unavailable initialization response does not invent completed steps', () => {
  const result = display(null);
  assert.equal(result.completion, 0);
  assert.ok(result.steps.every(step => !step.done));
  assert.deepEqual(result.blockers.map(blocker => blocker.value), ['需确认', '需锁定', '需配置']);
});
