import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('Gate A project files view reads metadata without calling legacy content tickets', () => {
  const source = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');

  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /listProjectFiles\(workspace\)/);
  assert.match(source, /hasProjectPermission\([^)]*['"]FILE['"],\s*['"]VIEW['"]\)/s);
  assert.match(source, /isWorkspaceSessionInvalid/);
  assert.match(source, /:can-preview="false"/);
  assert.match(source, /:can-download="false"/);
  assert.match(source, /:bim-ready="false"/);
  assert.doesNotMatch(source, /createFilePreviewTicket|createFileDownloadTicket/);
  assert.doesNotMatch(source, /activeProjectSessionWasReplaced|\.token\b|sessionToken|workspaceToken/);
  assert.match(source, /FileFilters/);
  assert.match(source, /FileList/);
  assert.match(source, /loading|forbidden|expired|error/);
  assert.doesNotMatch(source, /\b(?:storageUri|objectKey|bucket|checksum|NAS)\b/i);
});

test('Gate A unified directory browser keeps metadata but strips content actions', () => {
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
  assert.match(candidate, /readOnlyPage/);
  assert.match(candidate, /stripGateAContentActions/);
  assert.doesNotMatch(candidate, /issueUnifiedFileAccessTicket/);
  assert.doesNotMatch(candidate, /@preview=|@download=/);
  assert.doesNotMatch(candidate, /workspace\.token|sessionToken|workspaceToken/);
  assert.match(adapter, /files-v2\/root/);
  assert.match(adapter, /files-v2\/search/);
  assert.match(adapter, /files-v2\/directories/);
  assert.match(adapter, /files-v2\/files/);
  assert.doesNotMatch(adapter, /\.slice\(/);
});
