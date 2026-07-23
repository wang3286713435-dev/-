import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('project files view uses the fixed workspace, exact permissions and controlled access tickets', () => {
  const source = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');

  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /listProjectFiles\(session\)/);
  assert.match(source, /createFilePreviewTicket\(session,\s*file\.fileId\)/);
  assert.match(source, /createFileDownloadTicket\(session,\s*file\.fileId\)/);
  assert.match(source, /hasProjectPermission\([^)]*['"]FILE['"],\s*['"]VIEW['"]\)/s);
  assert.match(source, /hasProjectPermission\([^)]*['"]FILE['"],\s*['"]PREVIEW['"]\)/s);
  assert.match(source, /hasProjectPermission\([^)]*['"]FILE['"],\s*['"]DOWNLOAD['"]\)/s);
  assert.match(source, /activeProjectSessionWasReplaced/);
  assert.match(source, /isWorkspaceSessionInvalid/);
  assert.match(source, /collaborationAssetContentUrl\(ticket\.handle\)/);
  assert.match(source, /window\.location\.assign\(contentUrl\)/);
  assert.match(source, /downloadAnchor\.click\(\)/);
  assert.match(source, /FileFilters/);
  assert.match(source, /FileList/);
  assert.match(source, /loading|forbidden|expired|error/);
  assert.doesNotMatch(source, /\b(?:storageUri|objectKey|bucket|checksum|NAS)\b/i);
});

test('FM-1 real directory browser is isolated behind an explicit candidate flag', () => {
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

  assert.match(view, /VITE_COLLAB_UNIFIED_FILE_MANAGER === 'true'/);
  assert.match(view, /UnifiedProjectFilesCandidate/);
  assert.match(candidate, /createUnifiedFileBrowserReadPort\(\)/);
  assert.match(candidate, /readUnifiedFileDetail/);
  assert.match(candidate, /issueUnifiedFileAccessTicket/);
  assert.match(candidate, /@preview="previewFile"/);
  assert.match(candidate, /@download="downloadFile"/);
  assert.match(adapter, /files-v2\/root/);
  assert.match(adapter, /files-v2\/search/);
  assert.match(adapter, /files-v2\/directories/);
  assert.match(adapter, /files-v2\/files/);
  assert.match(adapter, /preview-tickets/);
  assert.match(adapter, /download-tickets/);
  assert.doesNotMatch(adapter, /\.slice\(/);
});
