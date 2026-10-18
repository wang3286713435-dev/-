import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('project files view always mounts the unified directory manager', () => {
  const source = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');

  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /hasProjectPermission\([^)]*['"]FILE['"],\s*['"]VIEW['"]\)/s);
  assert.match(source, /@session-invalid="expireCurrentWorkspace\(\$event\)"/);
  assert.match(source, /clearActiveProjectSession/);
  assert.match(source, /:bim-ready="false"/);
  assert.match(source, /layout-mode="file-workspace"/);
  assert.match(source, /UnifiedProjectFilesCandidate/);
  assert.doesNotMatch(source, /VITE_COLLAB_UNIFIED_FILE_MANAGER/);
  assert.doesNotMatch(source, /listProjectFiles|FileFilters|FileList|filterProjectFiles/);
  assert.doesNotMatch(source, /activeProjectSessionWasReplaced|\.token\b|sessionToken|workspaceToken/);
  assert.match(source, /loading|forbidden|expired|error/);
  assert.doesNotMatch(source, /\b(?:storageUri|objectKey|bucket|checksum|NAS)\b/i);
});

test('unified directory browser keeps metadata and uses the trusted download session', () => {
  const view = readFileSync(
    new URL('../../views/ProjectFilesView.vue', import.meta.url),
    'utf8'
  );
  const candidate = readFileSync(
    new URL('./UnifiedProjectFilesCandidate.vue', import.meta.url),
    'utf8'
  );
  const adapter = readFileSync(
    new URL('../../api/unified-file-browser-read-port.ts', import.meta.url),
    'utf8'
  );

  assert.doesNotMatch(view, /VITE_COLLAB_UNIFIED_FILE_MANAGER/);
  assert.match(view, /UnifiedProjectFilesCandidate/);
  assert.match(candidate, /createUnifiedFileBrowserReadPort\(\)/);
  assert.match(candidate, /createUnifiedFileCommandPort\(\)/);
  assert.match(candidate, /readUnifiedFileDetail/);
  assert.match(candidate, /issueUnifiedFileThumbnailTicket/);
  assert.match(candidate, /thumbnailSrc/);
  assert.match(candidate, /const thumbnail = file\.thumbnail/);
  assert.match(candidate, /UnifiedFileUploadController/);
  assert.match(candidate, /UnifiedFileChangePoller/);
  assert.match(candidate, /commandPort\.readChanges\(workspace, cursor, 100\)/);
  assert.match(candidate, /document\.visibilityState !== 'hidden'/);
  assert.match(candidate, /FileCommandDialog/);
  assert.match(candidate, /FileTrashDrawer/);
  assert.match(candidate, /resetCommandState\(\)/);
  assert.match(candidate, /fileBrowserActions\(resource as FileBrowserFile\)\.includes\(action\)/);
  assert.match(candidate, /access\.projectId !== String\(props\.workspace\.projectId\)/);
  assert.match(candidate, /access\.resourceType !== 'DIRECTORY'/);
  assert.match(candidate, /isCommandCurrent\(generation, projectId\)[\s\S]*?loadTrash\(true\)/);
  assert.match(candidate, /function resetTrashState\(\)/);
  assert.doesNotMatch(candidate, /keepDeliveredContentActions/);
  assert.match(candidate, /issueCollaborationFileDeliveryDownloadSession/);
  assert.match(candidate, /@download="downloadFile"/);
  assert.match(candidate, /fileDeliveryDownloadRetryKeys/);
  assert.doesNotMatch(candidate, /workspace\.token|sessionToken|workspaceToken/);
  assert.match(adapter, /files-v2\/root/);
  assert.match(adapter, /files-v2\/search/);
  assert.match(adapter, /files-v2\/directories/);
  assert.match(adapter, /files-v2\/files/);
  assert.doesNotMatch(adapter, /\.slice\(/);
});
