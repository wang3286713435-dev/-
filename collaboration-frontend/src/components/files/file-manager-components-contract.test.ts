import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('file breadcrumbs expose keyboard navigation and an explicit current location', () => {
  const source = readFileSync(
    new URL('./FileBreadcrumbs.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /<nav[^>]*aria-label="文件位置"/);
  assert.match(source, /aria-label="后退"/);
  assert.match(source, /aria-label="前进"/);
  assert.match(source, /aria-current="location"/);
  assert.match(source, /emit\(['"]navigate['"]/);
  assert.match(source, /min-height:\s*44px/);
});

test('directory navigator exposes a lazy expandable tree without loading hidden levels', () => {
  const source = readFileSync(
    new URL('./FileDirectoryNavigator.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /<aside[^>]*aria-label="文件目录"/);
  assert.match(source, /role="tree"/);
  assert.match(source, /role="treeitem"/);
  assert.match(source, /:aria-level=/);
  assert.match(source, /:aria-selected=/);
  assert.match(source, /aria-expanded=/);
  assert.match(source, /class="directory-expand"[\s\S]*tabindex="-1"/);
  assert.match(source, /@keydown="handleTreeKeydown/);
  assert.match(source, /event\.key === 'ArrowDown'/);
  assert.match(source, /event\.key === 'ArrowUp'/);
  assert.match(source, /event\.key === 'ArrowRight'/);
  assert.match(source, /event\.key === 'ArrowLeft'/);
  assert.match(source, /event\.key === 'Home'/);
  assert.match(source, /event\.key === 'End'/);
  assert.match(source, /visibleFileDirectories/);
  assert.match(source, /emit\(['"]expand['"]/);
  assert.match(source, /emit\(['"]open['"]/);
  assert.match(source, /min-height:\s*44px/);
  assert.match(source, /min-width:\s*44px/);
  assert.doesNotMatch(source, /storageUri|objectKey|bucket|NAS[\\/\\\\]/i);
});

test('file browser toolbar submits server search scope and controlled page sizes', () => {
  const source = readFileSync(
    new URL('./FileBrowserToolbar.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /@submit\.prevent="emit\(['"]search['"]\)"/);
  assert.match(source, /value="CURRENT"/);
  assert.match(source, /value="DESCENDANTS"/);
  assert.match(source, /value="PROJECT"/);
  assert.match(source, /value="25"/);
  assert.match(source, /value="50"/);
  assert.match(source, /value="100"/);
  assert.match(source, /aria-label="打开文件目录"/);
  assert.match(source, /class="toolbar-filter-row"/);
  assert.match(source, /grid-template-columns:\s*minmax\(0,\s*1fr\) auto 44px/);
  assert.match(source, /min-height:\s*44px/);
  assert.doesNotMatch(source, /grid-template-columns:\s*minmax\(220px/);
});

test('file browser list keeps unavailable files visible and exposes only read actions', () => {
  const source = readFileSync(
    new URL('./FileBrowserList.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /v-for="directory in directories"/);
  assert.match(source, /v-for="file in files"/);
  assert.match(source, /fileBrowserActions\(file\)/);
  assert.match(source, /未对象化/);
  assert.match(source, /文件暂不可用/);
  assert.match(source, /is-unavailable/);
  assert.match(source, /emit\(['"]openDirectory['"]/);
  assert.match(source, /emit\(['"]preview['"]/);
  assert.match(source, /emit\(['"]download['"]/);
  assert.match(source, /line-clamp:\s*2/);
  assert.match(source, /@media\s*\(max-width:\s*760px\)/);
  assert.match(source, /min-height:\s*44px/);
  assert.doesNotMatch(source, /gap:\s*10px;\s*padding:\s*10px/);
  assert.doesNotMatch(source, /\.file-browser-row\s*\{[^}]*border-radius:\s*10px/s);
  assert.doesNotMatch(source, /storageUri|objectKey|bucket|checksum|NAS[\\/\\\\]/i);
});

test('file pagination exposes bounded previous and next controls', () => {
  const source = readFileSync(
    new URL('./FilePagination.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /aria-label="文件分页"/);
  assert.match(source, />上一页</);
  assert.match(source, />下一页</);
  assert.match(source, /emit\(['"]page['"]/);
  assert.match(source, /pageCount/);
  assert.match(source, /min-height:\s*44px/);
});

test('file details show only known metadata and controlled read actions', () => {
  const source = readFileSync(
    new URL('./FileDetailPanel.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /file\.name/);
  assert.match(source, /file\.mimeType/);
  assert.match(source, /formatFileSize\(file\.sizeBytes\)/);
  assert.match(source, /fileBrowserActions\(file\)/);
  assert.match(source, /isInlinePreviewSupported\(file\.mimeType\)/);
  assert.match(source, /emit\(['"]preview['"]/);
  assert.match(source, /emit\(['"]download['"]/);
  assert.match(source, /aria-label="关闭文件详情"/);
  assert.doesNotMatch(source, /版本历史|操作记录|storageUri|objectKey|bucket|checksum/i);
  assert.match(source, /min-height:\s*44px/);
});

test('file manager workspace composes a responsive three-pane browser without horizontal overflow', () => {
  const source = readFileSync(
    new URL('./FileManagerWorkspace.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /class="file-manager-layout"/);
  assert.match(source, /<FileDirectoryNavigator/);
  assert.match(source, /<FileBreadcrumbs/);
  assert.match(source, /<FileBrowserToolbar/);
  assert.match(source, /<FileBrowserList/);
  assert.match(source, /<FilePagination/);
  assert.match(source, /<FileDetailPanel/);
  assert.match(source, /<FileManagerDrawer/);
  assert.match(source, /panel-class="directory-drawer"/);
  assert.match(source, /panel-class="detail-drawer"/);
  assert.match(source, /:inert="drawerOpen/);
  assert.match(source, /v-else-if="detailDrawerOpen/);
  assert.match(source, /grid-template-columns:\s*240px minmax\(0,\s*1fr\) 280px/);
  assert.match(source, /@media\s*\(max-width:\s*1390px\)/);
  assert.match(source, /@media\s*\(max-width:\s*760px\)/);
  assert.match(source, /overflow-x:\s*hidden/);
  assert.doesNotMatch(source, /<main/);
});

test('mobile file drawers trap focus, close on Escape and restore the opener', () => {
  const source = readFileSync(
    new URL('./FileManagerDrawer.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /role="dialog"/);
  assert.match(source, /aria-modal="true"/);
  assert.match(source, /:aria-labelledby="titleId"/);
  assert.match(source, /aria-label="关闭"/);
  assert.match(source, /event\.key === 'Escape'/);
  assert.match(source, /event\.key !== 'Tab'/);
  assert.match(source, /document\.activeElement/);
  assert.match(source, /focusableElements/);
  assert.match(source, /queueMicrotask/);
  assert.match(source, /min-height:\s*44px/);
});
