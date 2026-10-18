import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(name: string): string {
  return readFileSync(new URL(`./${name}`, import.meta.url), 'utf8');
}

test('production file page wires versions, explicit selection, batch, ZIP and long tasks', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  const workspace = source('FileManagerWorkspace.vue');
  for (const token of [
    'FileBatchCommandDialog',
    'FileBatchResultDialog',
    'FileLongTaskDrawer',
    'UnifiedFileVersionUploadController',
    'FileSelectionController',
    'prepareZip',
    'switchCurrentVersion',
    'issueUnifiedFileRevisionAccessTicket'
  ]) assert.match(candidate, new RegExp(token));
  assert.match(workspace, /FileSelectionToolbar/);
  assert.match(workspace, /selection-mode/);
  assert.match(workspace, /upload-version/);
  assert.match(workspace, /preview-version/);
});

test('directory copy is a real long task and is not rejected by the old M1 guard', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  assert.match(candidate, /commandPort\.copyDirectory/);
  assert.match(candidate, /addLongTask\(task\)/);
  assert.doesNotMatch(
    candidate,
    /resource\.access\.resourceType === 'DIRECTORY' && action === 'COPY'\) return/
  );
});

test('ordinary version UI never routes BIM source uploads through the file version endpoint', () => {
  const controller = source('upload/file-version-upload-controller.ts');
  assert.match(controller, /isModelSourceFile/);
  assert.match(controller, /BIM 模型版本必须在模型预览/);
  assert.match(controller, /prepareVersionUpload/);
});

test('no frontend path invents a second file ledger or a direct MinIO URL', () => {
  const files = [
    'UnifiedProjectFilesCandidate.vue',
    'file-selection-state.ts',
    'file-long-task-controller.ts',
    'upload/file-version-upload-controller.ts'
  ].map(source).join('\n');
  assert.doesNotMatch(files, /SELECT\s+.+\s+FROM|jdbc:|minio:\/\/|objectKey|bucketName/i);
  assert.match(files, /\/api\/collaboration|commandPort|controller/);
});
