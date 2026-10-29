import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const componentSource = readFileSync(
  new URL('./AssetProjectFileBrowser.vue', import.meta.url),
  'utf8'
);

test('defines fail-closed write policies for object files, logical directories and batches', () => {
  assert.match(
    componentSource,
    /const NON_OBJECT_WRITE_MESSAGE = '未对象化文件仅可下载';/
  );
  assert.match(
    componentSource,
    /function isObjectStoredLogicalFile\(file: CatalogFile\)/
  );
  assert.match(
    componentSource,
    /\(file\.storageState \|\| ''\)\.toUpperCase\(\) === 'OBJECT_STORED'/
  );
  assert.doesNotMatch(componentSource, /file\.accessSource[\s\S]*?!== 'LEGACY_NAS'/);
  assert.match(
    componentSource,
    /function isLogicalDirectoryPath\(path: string\)/
  );
  assert.match(
    componentSource,
    /directory\?\.physicalDirectory === false/
  );
  assert.match(
    componentSource,
    /function entryActionDisabledReason\([\s\S]*?action: CatalogFileAction[\s\S]*?\)/
  );
  assert.match(
    componentSource,
    /function batchActionDisabledReason\([\s\S]*?action: CatalogFileAction[\s\S]*?\)/
  );
});

test('routes toolbar, context-menu, direct and batch writes through entry-aware policies', () => {
  assert.match(
    componentSource,
    /:disabled="!selectedEntries\.length \|\| Boolean\(batchMoveDisabledReason\) \|\| nasBusy"/
  );
  assert.match(
    componentSource,
    /:disabled="!selectedEntries\.length \|\| Boolean\(batchQuarantineDisabledReason\) \|\| nasBusy"/
  );
  assert.match(
    componentSource,
    /const batchMoveDisabledReason = computed\(\(\) => batchActionDisabledReason\(selectedEntries\.value, 'MOVE'\)\);/
  );
  assert.match(
    componentSource,
    /const batchQuarantineDisabledReason = computed\(\(\) => batchActionDisabledReason\(selectedEntries\.value, 'TRASH'\)\);/
  );
  assert.match(
    componentSource,
    /const moveReason = batchActionDisabledReason\(entries, 'MOVE'\);/
  );
  assert.match(
    componentSource,
    /const trashReason = batchActionDisabledReason\(entries, 'TRASH'\);/
  );

  assert.ok(
    (componentSource.match(/fileWriteDisabledReason\(row, '(?:RENAME|MOVE)'\)/g) ?? []).length >= 2,
    'rename and move must both guard the file before prompting'
  );
  assert.match(componentSource, /fileWriteDisabledReason\(row, 'TRASH'\)/);
  assert.ok(
    (componentSource.match(/directoryWriteDisabledReason\(entry\.path, '(?:RENAME|MOVE)'\)/g) ?? []).length >= 2,
    'rename and move must both guard the directory before prompting'
  );
  assert.match(componentSource, /directoryWriteDisabledReason\(entry\.path, 'TRASH'\)/);
  assert.match(
    componentSource,
    /const reason = batchActionDisabledReason\(entries, 'MOVE'\);/
  );
  assert.match(
    componentSource,
    /const reason = batchActionDisabledReason\(entries, 'TRASH'\);/
  );
  assert.ok(
    /confirmNasOperation\('批量移动',[\s\S]*?, true\);/.test(componentSource),
    'batch move confirmation must stay in logical-ledger mode'
  );
  assert.ok(
    /confirmNasOperation\('批量移入回收站',[\s\S]*?, true\);/.test(componentSource),
    'batch quarantine confirmation must stay in logical-ledger mode'
  );
});

test('uses server capabilities for projected targets while keeping projected sources immutable', () => {
  assert.doesNotMatch(componentSource, /const hasNasWriteRole = computed/);
  assert.match(
    componentSource,
    /const canUploadObject = computed\(\(\) =>[\s\S]*?nasTrialStatus\.value\?\.canUploadObject[\s\S]*?isRegisteredDirectoryTarget\(activeDir\.value\)\s*\);/
  );
  const canUploadBlock = componentSource.slice(
    componentSource.indexOf('const canUploadObject = computed'),
    componentSource.indexOf('const canAdminNasProjectTrial = computed')
  );
  assert.doesNotMatch(canUploadBlock, /objectPrimaryReady/);
  assert.match(componentSource, /function isRegisteredDirectoryTarget\(path: string\)/);
  assert.match(
    componentSource,
    /if \(!isRegisteredDirectoryTarget\(normalized\)\) \{\s*return DIRECTORY_TARGET_UNAVAILABLE_MESSAGE;\s*\}/
  );
  assert.match(
    componentSource,
    /function directoryWriteDisabledReason\(path: string, action: CatalogFileAction\) \{[\s\S]*?!isLogicalDirectoryPath\(path\)[\s\S]*?PROJECTED_DIRECTORY_IMMUTABLE_MESSAGE/
  );
  const directoryActionBlock = componentSource.slice(
    componentSource.indexOf('function directoryActionDisabledReason'),
    componentSource.indexOf('function isObjectStoredLogicalFile')
  );
  assert.doesNotMatch(directoryActionBlock, /objectPrimaryReady/);
  assert.doesNotMatch(componentSource, /\['DELIVERY_ENGINEER', 'PROJECT_ADMIN'\]/);
  assert.match(
    componentSource,
    /function mergePhysicalDirectoryState\([\s\S]*?return null;/
  );
  assert.match(
    componentSource,
    /physicalDirectory: mergePhysicalDirectoryState\(previous\?\.physicalDirectory, item\.physicalDirectory\)/
  );
  assert.match(
    componentSource,
    /physicalDirectory: null/
  );
});

test('does not trust navigation-only directory rows as logical write evidence', () => {
  assert.ok(
    /const nextDirectories = \(await fetchCatalogDirectories\(requestProjectId\)\)\.map\(\(directory\) => \(\{[\s\S]*?physicalDirectory: null[\s\S]*?\}\)\);/.test(componentSource),
    'the broad catalog directory list must be downgraded to unknown mode'
  );
  assert.ok(
    /const checkedDirectory = normalizeProjectDirectoryPath\(nasTrialStatus\.value\?\.checkedDirectory \|\| ''\);[\s\S]*?normalized === checkedDirectory[\s\S]*?writeMode === 'OBJECT_PRIMARY_LOGICAL'[\s\S]*?logicalDirectoryId != null/.test(componentSource),
    'the active directory must use the current write-status response as logical evidence'
  );
});

test('clears write evidence on project changes and ignores stale status responses', () => {
  assert.ok(
    /function initializeBrowserState\(\) \{[\s\S]*?directories\.value = \[\];[\s\S]*?nasTrialStatus\.value = null;/.test(componentSource),
    'project changes must clear cached directory modes and write status'
  );
  assert.match(componentSource, /let nasTrialRequestId = 0;/);
  assert.ok(
    /const requestId = \+\+nasTrialRequestId;[\s\S]*?const projectId = props\.projectId;[\s\S]*?requestId === nasTrialRequestId && projectId === props\.projectId/.test(componentSource),
    'only the latest status response for the current project may be applied'
  );
});
