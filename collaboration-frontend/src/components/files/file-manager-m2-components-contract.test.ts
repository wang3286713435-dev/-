import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(name: string): string {
  return readFileSync(new URL(`./${name}`, import.meta.url), 'utf8');
}

test('Office preview controls use controlled eligibility, captured historical metadata and an announced waiting state', () => {
  assert.match(source('FileBrowserList.vue'), /fileBrowserCanPreview\(file\)/);
  assert.match(source('FileDetailPanel.vue'), /v-if="fileBrowserCanPreview\(file\)"/);
  assert.match(source('FileDetailPanel.vue'), /:can-preview="fileBrowserActions\(file\)\.includes\('PREVIEW'\)"/);
  assert.match(source('FileVersionTimeline.vue'), /isControlledPreviewSupported\(version\.contentType, version\.originalName\)/);
  assert.match(source('FileManagerWorkspace.vue'), /v-if="statusMessage"[\s\S]*?role="status"/);
});

test('version timeline exposes fixed-version preview, download, switch and ordinary upload controls', () => {
  const content = source('FileVersionTimeline.vue');
  for (const event of ['previewVersion', 'downloadVersion', 'switchVersion', 'uploadVersion']) {
    assert.match(content, new RegExp(event));
  }
  assert.match(content, /version\.current/);
  assert.match(content, /type="file"/);
  assert.match(content, /min-height:\s*44px/);
});

test('selection toolbar exposes current-page selection and only common batch actions', () => {
  const content = source('FileSelectionToolbar.vue');
  assert.match(content, /selectedCount/);
  assert.match(content, /commonActions/);
  assert.match(content, /selectPage/);
  assert.match(content, /clear/);
  assert.match(content, /batch/);
  assert.match(content, /ZIP/);
});

test('top bar activity queue exposes long-task progress, item failures, cancel and ready ZIP download', () => {
  const content = source('../models/WorkspaceIfcActivity.vue');
  assert.match(content, /task\.completedItems/);
  assert.match(content, /task\.failures/);
  assert.match(content, /cancelLongTask/);
  assert.match(content, /downloadZipTask/);
  assert.match(content, /SUCCEEDED/);
  assert.match(content, /下载压缩包/);
});

test('batch result dialog renders every item outcome instead of claiming all-or-nothing success', () => {
  const content = source('FileBatchResultDialog.vue');
  assert.match(content, /result\.items/);
  assert.match(content, /item\.errorCode/);
  assert.match(content, /item\.message/);
  assert.match(content, /role="dialog"/);
});

test('NAS_READ_ONLY status and read-only current-file preview/download stay separate from objectified actions', () => {
  const list = source('FileBrowserList.vue');
  const detail = source('FileDetailPanel.vue');
  const detailComposable = source('composables/useFileDetailAndPreview.ts');

  assert.match(list, /NAS 只读/);
  assert.match(list, /fileBrowserReadOnlyNasActions\(file\)\.includes\('PREVIEW'\)/);
  assert.match(list, /fileBrowserReadOnlyNasActions\(file\)\.includes\('DOWNLOAD'\)/);
  assert.match(detail, /NAS 只读（未对象化）/);
  assert.match(detail, /fileBrowserReadOnlyNasActions\(file\)\.includes\('PREVIEW'\)/);
  assert.match(detail, /fileBrowserReadOnlyNasActions\(file\)\.includes\('DOWNLOAD'\)/);
  assert.match(detail, /:can-download="fileBrowserActions\(file\)\.includes\('DOWNLOAD'\)"/);
  assert.match(detail, /:can-upload="fileBrowserAvailability\(file\) === 'AVAILABLE'/);
  assert.match(detail, /:can-switch="fileBrowserAvailability\(file\) === 'AVAILABLE'/);
  assert.match(detailComposable, /currentNasFilePreviewPath\(workspace, fileId\)/);
  assert.match(detailComposable, /currentNasFileDownloadPath\(options\.getWorkspace\(\), fileId\)/);
});
