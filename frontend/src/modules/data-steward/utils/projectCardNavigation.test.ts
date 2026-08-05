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

  assert.match(page, /@click="openProjectFiles\(project\)"/);
  assert.match(page, /@keyup\.enter="openProjectFiles\(project\)"/);
  assert.match(page, /@contextmenu\.prevent="openProject\(project\)"/);
  assert.match(page, /@keydown\.shift\.f10\.prevent="openProject\(project\)"/);
  assert.match(page, /aria-label="查看项目详情"[\s\S]*@click\.stop="openProject\(project\)"/);
});
