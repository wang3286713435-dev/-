import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(name: string): string {
  return readFileSync(new URL(`./${name}`, import.meta.url), 'utf8');
}

test('toolbar exposes create, upload and recycle-bin commands as permission-driven controls', () => {
  const content = source('FileBrowserToolbar.vue');
  assert.match(content, /canCreateDirectory/);
  assert.match(content, /canUpload/);
  assert.match(content, /@click="emit\('createDirectory'\)"/);
  assert.match(content, /@click="emit\('upload'\)"/);
  assert.match(content, /@click="emit\('openTrash'\)"/);
  assert.match(content, /min-height:\s*44px/);
});

test('rows and detail expose only server-authorized file-management actions', () => {
  const list = source('FileBrowserList.vue');
  const detail = source('FileDetailPanel.vue');
  for (const action of ['RENAME', 'MOVE', 'COPY', 'TRASH']) {
    assert.match(list, new RegExp(action));
    assert.match(detail, new RegExp(action));
  }
  assert.match(list, /emit\('manage'/);
  assert.match(detail, /emit\('manage'/);
});

test('command dialog supports accessible naming and lazy target directory selection', () => {
  const content = source('FileCommandDialog.vue');
  assert.match(content, /role="dialog"/);
  assert.match(content, /aria-modal="true"/);
  assert.match(content, /FileDirectoryNavigator/);
  assert.match(content, /isDirectoryMoveTargetAllowed/);
  assert.match(content, /@keydown\.esc/);
  assert.match(content, /min-height:\s*44px/);
});

test('upload dialog exposes files, folders, progress, pause, resume and explicit conflict decisions', () => {
  const content = source('FileUploadDialog.vue');
  assert.match(content, /type="file"/);
  assert.match(content, /webkitdirectory/);
  assert.match(content, /@drop\.prevent="dropFiles"/);
  assert.match(content, /event\.dataTransfer\?\.files/);
  assert.match(content, /task\.progress/);
  assert.match(content, /emit\('pause'\)/);
  assert.match(content, /emit\('resume'\)/);
  assert.match(content, /emit\('retry'\)/);
  assert.match(content, /OVERWRITE/);
  assert.match(content, /SKIP/);
  assert.match(content, /min-height:\s*44px/);
});

test('recycle bin is restore-only and never offers permanent deletion', () => {
  const content = source('FileTrashDrawer.vue');
  assert.match(content, /恢复/);
  assert.match(content, /emit\('restore'/);
  assert.doesNotMatch(content, /purge|hardDelete|permanentDelete/i);
});
