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
    /const NON_OBJECT_WRITE_MESSAGE = '未对象化文件仅可治理，不能修改';/
  );
  assert.match(
    componentSource,
    /function isObjectStoredLogicalFile\(file: CatalogFile\)/
  );
  assert.match(
    componentSource,
    /\(file\.storageState \|\| ''\)\.toUpperCase\(\) === 'OBJECT_STORED'/
  );
  assert.match(
    componentSource,
    /\(file\.accessSource \|\| ''\)\.toUpperCase\(\) !== 'LEGACY_NAS'/
  );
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
    /function entryWriteDisabledReason\(entry: BrowserEntry, requireAdmin: boolean\)/
  );
  assert.match(
    componentSource,
    /function batchWriteDisabledReason\(entries: BrowserEntry\[], requireAdmin: boolean\)/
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
    /const batchMoveDisabledReason = computed\(\(\) => batchWriteDisabledReason\(selectedEntries\.value, false\)\);/
  );
  assert.match(
    componentSource,
    /const batchQuarantineDisabledReason = computed\(\(\) => batchWriteDisabledReason\(selectedEntries\.value, true\)\);/
  );
  assert.match(
    componentSource,
    /const writeReason = entries\.length > 1\s+\? batchWriteDisabledReason\(entries, false\)\s+: entryWriteDisabledReason\(entries\[0\], false\);/
  );
  assert.match(
    componentSource,
    /const adminReason = entries\.length > 1\s+\? batchWriteDisabledReason\(entries, true\)\s+: entryWriteDisabledReason\(entries\[0\], true\);/
  );

  assert.ok(
    (componentSource.match(/fileWriteDisabledReason\(row, false\)/g) ?? []).length >= 2,
    'rename and move must both guard the file before prompting'
  );
  assert.match(componentSource, /fileWriteDisabledReason\(row, true\)/);
  assert.ok(
    (componentSource.match(/directoryWriteDisabledReason\(entry\.path, false\)/g) ?? []).length >= 2,
    'rename and move must both guard the directory before prompting'
  );
  assert.match(componentSource, /directoryWriteDisabledReason\(entry\.path, true\)/);
  assert.match(
    componentSource,
    /const reason = batchWriteDisabledReason\(entries, false\);/
  );
  assert.match(
    componentSource,
    /const reason = batchWriteDisabledReason\(entries, true\);/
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

test('blocks physical or unknown source and target directories before any write API call', () => {
  assert.match(
    componentSource,
    /const canUploadObject = computed\(\(\) =>[\s\S]*?isLogicalDirectoryPath\(activeDir\.value\)\s*\);/
  );
  assert.match(
    componentSource,
    /if \(!isLogicalDirectoryPath\(normalized\)\) \{\s*return NON_LOGICAL_DIRECTORY_WRITE_MESSAGE;\s*\}/
  );
  assert.match(
    componentSource,
    /\.filter\(\(item\) => item\.physicalDirectory === false\)/
  );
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
    /const nextDirectories = \(await fetchCatalogDirectories\(props\.projectId\)\)\.map\(\(directory\) => \(\{[\s\S]*?physicalDirectory: null[\s\S]*?\}\)\);/.test(componentSource),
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
