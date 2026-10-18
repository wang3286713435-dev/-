import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import { projectCardNavigationTarget } from './projectCardNavigation.ts';

test('routes a project-card click to the project file manager', () => {
  assert.deepEqual(projectCardNavigationTarget(503, 'FILES'), {
    name: 'data-steward-asset-detail',
    params: { projectId: 503 },
    query: { tab: 'files' }
  });
});

test('routes project-card detail actions to the project overview', () => {
  assert.deepEqual(projectCardNavigationTarget(503, 'DETAIL'), {
    name: 'data-steward-asset-detail',
    params: { projectId: 503 },
    query: { tab: 'dashboard' }
  });
});

test('rejects an invalid project identity before routing', () => {
  assert.throws(() => projectCardNavigationTarget(0, 'FILES'), /项目编号无效/);
});

test('keeps click, keyboard, context-menu and more-button actions wired to their intents', () => {
  const page = readFileSync(
    new URL('../pages/AssetCatalogPage.vue', import.meta.url),
    'utf8'
  );

  assert.match(page, /@click\.left="openProjectFiles\(project\)"/);
  assert.match(page, /@keyup\.enter="openProjectFiles\(project\)"/);
  assert.match(page, /@contextmenu\.stop\.prevent="openProjectMenu\(project, \$event\)"/);
  assert.match(page, /@keydown\.shift\.f10\.prevent="openProjectMenuFromKeyboard\(project, \$event\)"/);
  assert.match(page, /aria-label="打开项目操作菜单"[\s\S]*@click\.stop="openProjectMenu\(project, \$event\)"/);
});

test('project context menu exposes overview, contract and collaboration without navigating on right click', () => {
  const page = readFileSync(
    new URL('../pages/AssetCatalogPage.vue', import.meta.url),
    'utf8'
  );

  assert.match(page, /class="project-context-menu"/);
  assert.match(page, />\s*项目总览\s*</);
  assert.match(page, />\s*合同配置\s*</);
  assert.match(page, />\s*项目协同\s*</);
  assert.doesNotMatch(page, /@contextmenu\.stop\.prevent="openProject\(project\)"/);
});

test('project cards hide source and Feishu synchronization implementation tags', () => {
  const page = readFileSync(
    new URL('../pages/AssetCatalogPage.vue', import.meta.url),
    'utf8'
  );

  const cardTemplate = page.slice(0, page.indexOf('<el-dialog'));
  assert.doesNotMatch(cardTemplate, /飞书已同步/);
  assert.doesNotMatch(cardTemplate, /真实 NAS/);
  assert.match(cardTemplate, /governanceStage\(project\)\.label/);
});
