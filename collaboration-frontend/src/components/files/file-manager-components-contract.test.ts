import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('the scan reminder is read-only, keyboard dismissible and separate from file activation', () => {
  const indicator = readFileSync(new URL('./FileScanIndicator.vue', import.meta.url), 'utf8');
  const icon = readFileSync(new URL('./FileManagerIcon.vue', import.meta.url), 'utf8');
  const list = readFileSync(new URL('./FileBrowserList.vue', import.meta.url), 'utf8');
  const details = readFileSync(new URL('./FileDetailPanel.vue', import.meta.url), 'utf8');
  assert.match(indicator, /v-if="hasUnfinishedContentScan\(file\)"/);
  assert.match(indicator, /@keydown\.esc\.stop="dismissed = true"/);
  assert.match(indicator, /@click\.stop/);
  assert.match(indicator, /@dblclick\.stop/);
  assert.match(icon, /name === 'scan-pending'/);
  assert.match(list, /<FileScanIndicator :file="file" \/>/);
  assert.match(details, /<FileScanIndicator :file="file" \/>/);
  assert.doesNotMatch(indicator, /emit\(|fetch\(|allowedActions|download|preview-ticket/);
});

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

test('directory navigator expands a branch on double click without preloading the whole tree', () => {
  const source = readFileSync(
    new URL('./FileDirectoryNavigator.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /@dblclick="handleDirectoryDoubleClick\(row\)"/);
  assert.match(
    source,
    /function handleDirectoryDoubleClick\([\s\S]*if \(!row\.hasChildren\) return;[\s\S]*emit\('expand', row\)/
  );
});

test('file browser toolbar fixes search to the whole project and keeps controlled page sizes', () => {
  const source = readFileSync(
    new URL('./FileBrowserToolbar.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /@submit\.prevent="emit\(['"]search['"]\)"/);
  assert.match(source, /搜索文件名、文件 ID 或平台编码/);
  assert.match(source, /全项目/);
  assert.doesNotMatch(source, /aria-label="搜索范围"/);
  assert.doesNotMatch(source, /value="CURRENT"/);
  assert.doesNotMatch(source, /value="DESCENDANTS"/);
  assert.match(source, /value="25"/);
  assert.match(source, /value="50"/);
  assert.match(source, /value="100"/);
  assert.match(source, /aria-label="打开文件目录"/);
  assert.match(source, /class="toolbar-filter-row"/);
  assert.match(source, /grid-template-columns:\s*minmax\(0,\s*1fr\) auto 44px/);
  assert.doesNotMatch(source, /grid-template-columns:\s*minmax\(220px/);
});

test('project file manager always sends non-empty searches to project scope', () => {
  const source = readFileSync(
    new URL('./composables/useFileBrowserState.ts', import.meta.url),
    'utf8'
  );

  assert.match(
    source,
    /controller\.search\(keywordDraft\.value,\s*'PROJECT',\s*fileKind\.value\)/
  );
  assert.doesNotMatch(source, /ref<FileSearchScope>/);
  assert.match(
    source,
    /file\.searchMatch[\s\S]*controller\.revealSearchResult\(file\)/
  );
});

test('mobile file toolbar keeps commands before search and filters', () => {
  const source = readFileSync(
    new URL('./FileBrowserToolbar.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /@media\s*\(max-width:\s*640px\)/);
  assert.match(source, /\.toolbar-command-row\s*\{\s*grid-row:\s*1/s);
  assert.match(source, /\.directory-drawer-button\s*\{[^}]*grid-row:\s*2/s);
  assert.match(source, /\.file-search-field\s*\{[^}]*grid-row:\s*2/s);
  assert.match(source, /\.toolbar-icon-button\s*\{[^}]*grid-row:\s*2/s);
  assert.match(source, /\.toolbar-search-button\s*\{[^}]*grid-row:\s*3/s);
  assert.match(source, /\.toolbar-filter-row\s*\{[^}]*grid-row:\s*4/s);
});

test('file browser list keeps unavailable files visible and exposes only authorized actions', () => {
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
  assert.doesNotMatch(source, /gap:\s*10px;\s*padding:\s*10px/);
  assert.doesNotMatch(source, /\.file-browser-row\s*\{[^}]*border-radius:\s*10px/s);
  assert.doesNotMatch(source, /storageUri|objectKey|bucket|checksum|NAS[\\/\\\\]/i);
});

test('project search rows explain the authoritative match and full project location', () => {
  const source = readFileSync(
    new URL('./FileBrowserList.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /file\.searchMatch/);
  assert.match(source, /file\.locationLabel/);
  assert.match(source, /PLATFORM_ASSET_CODE:\s*'平台编码'/);
  assert.match(source, /FILE_ID:\s*'文件 ID'/);
  assert.match(source, /class="file-browser-search-location"/);
  assert.match(source, /class="file-browser-search-match"/);
  assert.doesNotMatch(source, /storageUri|objectKey|bucket|checksum|NAS[\/\\]/i);
});

test('desktop list uses single-select highlight, double-open, and one permission-filtered context menu', () => {
  const source = readFileSync(new URL('./FileBrowserList.vue', import.meta.url), 'utf8');
  const menu = readFileSync(new URL('./FileContextMenu.vue', import.meta.url), 'utf8');
  const highlightSource = source.slice(
    source.indexOf('function highlightResource('),
    source.indexOf('function activateResource(')
  );
  const contextMenuSource = source.slice(
    source.indexOf('function openContextMenu('),
    source.indexOf('function openTriggerContextMenu(')
  );

  assert.match(source, /@click="highlightResource\(directory, \$event\)"/);
  assert.match(source, /@click="highlightResource\(file, \$event\)"/);
  assert.doesNotMatch(highlightSource, /emit\('selectFile'/, 'single click must only highlight row, never auto-open detail');
  assert.match(source, /@dblclick="activateResource\(directory\)"/);
  assert.match(source, /@dblclick="activateResource\(file\)"/);
  assert.match(source, /@contextmenu\.prevent="openContextMenu\(directory, \$event\)"/);
  assert.match(source, /@contextmenu\.prevent="openContextMenu\(file, \$event\)"/);
  assert.match(source, /event\.key === 'ContextMenu'/);
  assert.match(source, /event\.shiftKey && event\.key === 'F10'/);
  assert.match(source, /<FileContextMenu/);
  assert.match(menu, /class="file-context-menu"/);
  assert.match(menu, /@keydown="handleKeydown"/);
  assert.match(menu, /\['ArrowDown', 'ArrowUp', 'Home', 'End'\]\.includes\(event\.key\)/);
  assert.doesNotMatch(contextMenuSource, /emit\('selectFile'/);
  assert.match(source, /id: 'details', kind: 'DETAILS', label: '详情'/);
  assert.match(source, /item\.kind === 'DETAILS'[\s\S]*emit\('selectFile'/);
});

test('IFC model activation has one explicit event for double click and Enter', () => {
  const source = readFileSync(
    new URL('./FileBrowserList.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /modelPreviewEnabled:\s*boolean/);
  assert.match(source, /openModelPreview:\s*\[file:\s*FileBrowserFile\]/);
  assert.match(source, /isIfcModelPreviewCandidate\(file\)/);
  assert.match(source, /event\.key === 'Enter'/);
  assert.match(source, /activateResource\(resource\)/);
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
  assert.match(source, /fileBrowserCanPreview\(file\)/);
  assert.match(source, /emit\(['"]preview['"]/);
  assert.match(source, /emit\(['"]download['"]/);
  assert.match(source, /aria-label="关闭文件详情"/);
  assert.doesNotMatch(source, /版本历史|操作记录|storageUri|objectKey|bucket|checksum/i);
  assert.match(source, /min-height:\s*44px/);
});

test('file details render only an exact current-revision thumbnail and no generic placeholder', () => {
  const source = readFileSync(
    new URL('./FileDetailPanel.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /v-if="file\.thumbnail && \(thumbnailSrc \|\| thumbnailLoading\)"/);
  assert.match(source, /:src="thumbnailSrc"/);
  assert.match(source, /:alt="`\$\{file\.name\} 缩略图`"/);
  assert.match(source, /@error="emit\('thumbnailError'\)"/);
  assert.doesNotMatch(source, /默认缩略图|暂无缩略图|占位图/);
});

test('file manager workspace composes a resizable two-pane browser with on-demand detail', () => {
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
  assert.match(source, /v-if="selectedFile"[\s\S]*<FileDetailPanel/);
  assert.match(source, /<FileManagerDrawer/);
  assert.match(source, /panel-class="directory-drawer"/);
  assert.match(source, /panel-class="detail-drawer"/);
  assert.match(source, /:inert="drawerOpen/);
  assert.match(source, /v-else-if="detailDrawerOpen/);
  assert.match(source, /role="separator"/);
  assert.match(source, /aria-label="调整目录宽度"/);
  assert.match(source, /@pointerdown="startDirectoryResize"/);
  assert.match(source, /@pointercancel="stopDirectoryResize"/);
  assert.match(source, /@dblclick="resetDirectoryWidth"/);
  assert.match(source, /@keydown\.left\.prevent="nudgeDirectoryWidth\(-24\)"/);
  assert.match(source, /:aria-valuenow="directoryPaneWidth"/);
  assert.match(source, /:aria-valuemax="directoryPaneMaximum"/);
  assert.match(source, /layoutWidth\.value = layoutRef\.value\?\.clientWidth \?\? 0/);
  assert.match(source, /--file-directory-pane-width/);
  assert.doesNotMatch(source, /grid-template-columns:\s*240px minmax\(0,\s*1fr\) 280px/);
  assert.match(source, /@media\s*\(max-width:\s*960px\)/);
  assert.match(source, /@media\s*\(max-width:\s*760px\)/);
  assert.match(
    source,
    /@media\s*\(min-width:\s*1181px\)[\s\S]*\.file-manager-layout\s*\{[^}]*height:\s*calc\(100dvh - 40px\)/s
  );
  assert.match(source, /overflow-x:\s*hidden/);
  assert.doesNotMatch(source, /<main/);
});

test('file manager reports initial, background, and slow loading without looking frozen', () => {
  const source = readFileSync(
    new URL('./FileManagerWorkspace.vue', import.meta.url),
    'utf8'
  );

  assert.match(source, /class="file-manager-progress"/);
  assert.match(source, /正在读取当前目录/);
  assert.match(source, /加载时间较长，仍在继续/);
  assert.match(source, /window\.setTimeout\([\s\S]*8000/);
  assert.match(source, /aria-live="polite"/);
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
