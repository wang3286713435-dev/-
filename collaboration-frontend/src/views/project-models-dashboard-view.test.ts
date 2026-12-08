import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import ts from 'typescript';

const source = readFileSync(new URL('./ProjectModelsView.vue', import.meta.url), 'utf8');

test('the project model page uses only the backend inventory, not operational dashboard reads or writes', () => {
  assert.match(source, /<ProjectModelFilesInventory/);
  assert.match(source, /readProjectModelFileInventory/);
  assert.match(source, /inventoryController\.openProject\(requestedProjectId\)/);
  assert.match(source, /inventoryController\.setFilters\(query, ''\)/);
  assert.match(source, /inventoryController\.loadMore\(\)/);
  assert.doesNotMatch(source, /BimLwProjectDashboard|readProjectBimLwDashboard|updateProjectBimLwAutomationPolicy|prioritizeFileModelPreview|retryFileModelPreview/);
  assert.doesNotMatch(source, /listProjectModels|listProjectEngineeringTree|estimatedProgress|fakeProgress/);
});

test('existing overlay is collapsed and only available for the current authorized BIM workspace and paired receiver', () => {
  assert.match(source, /<ProjectOverlayWorkspace\s+v-if="overlayOpen && overlayWorkspace && overlayReceiver"\s+:workspace="overlayWorkspace"\s+:attested-receiver="overlayReceiver"/);
  assert.match(source, /const overlayOpen = ref\(false\)/);
  assert.match(source, /:aria-expanded="overlayOpen"/);
  assert.match(source, /const ProjectOverlayWorkspace = defineAsyncComponent/);
  assert.match(source, /useProjectOverlayReceiver\(/);
  const guard = source.match(/const overlayWorkspace = computed\(\(\) => \{([\s\S]*?)\n\}\);/)?.[1] ?? '';
  assert.match(guard, /canViewModels\.value && pageState\.value === 'ready'/);
  assert.match(guard, /context\.value\?\.projectId === projectId\.value/);
  assert.match(guard, /session\?\.projectId === projectId\.value/);
  assert.match(guard, /Date\.parse\(session\.expiresAt\) > Date\.now\(\)/);
  assert.doesNotMatch(source, /VITE_BIM_VIEWER_ORIGIN|VIEWER_BOOTSTRAP_ACK/);
});

test('the real page selector defaults only the existing 844 overlay to the common employee release and preserves explicit injection', () => {
  const setup = source.split('<script setup lang="ts">')[1]!.split('</script>')[0]!;
  const ast = ts.createSourceFile('models.ts', setup, ts.ScriptTarget.Latest, true);
  const selector = ast.statements.filter(ts.isVariableStatement).flatMap(s => [...s.declarationList.declarations])
    .find(d => d.name.getText(ast) === 'overlayReceiver')?.initializer?.getText(ast);
  assert.ok(selector);
  const released = {frameUrl:'sealed employee receiver'};
  const paired = {frameUrl:'explicit paired receiver'};
  const select = (projectId: number | null, injected?: {value: object | null} | null) => {
    const value = runInNewContext(selector, {
      computed: (f: () => unknown) => ({get value() {return f();}}),
      useProjectOverlayReceiver: (fallback?: unknown) => injected !== undefined ? injected : fallback,
      overlayWorkspace: {value:projectId === null ? null : {projectId}},
      readReleasedEmployeeViewer(id: number, mode: string) {
        assert.equal(mode, 'overlay');
        return id === 844 ? released : null;
      },
    });
    // The real template requires both a current authorized workspace and a receiver.
    return projectId === null ? null : value?.value ?? null;
  };
  assert.equal(select(844), released);
  assert.equal(select(971), null);
  assert.equal(select(844, null), null);
  assert.equal(select(971, {value:paired}), paired);
  assert.equal(select(844, {value:paired}), paired);
  assert.equal(select(844, {value:null}), null);
  assert.equal(select(null, {value:paired}), null);
});
