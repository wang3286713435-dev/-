import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(name: string): string {
  return readFileSync(new URL(`./${name}`, import.meta.url), 'utf8');
}

test('Office preview waits on a captured fixed revision while current and historical downloads retain unified decisions', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  assert.match(candidate, /import \{ waitForOfficePreview \} from '\.\/office-preview-wait'/);
  assert.match(candidate, /const revisionId = file\.access\.identity\.revisionId/);
  assert.match(candidate, /canRetry: Boolean\(revisionId\)/);
  assert.match(candidate, /issueUnifiedFileRevisionAccessTicket\(workspace, fileId, revisionId, 'PREVIEW'\)/);
  assert.match(candidate, /function retryOfficePreview[\s\S]*?retryUnifiedFileOfficePreview\(workspace, target\.fileId, target\.revisionId\)/);
  const fixedDownload = candidate.slice(candidate.indexOf('async function downloadVersion'), candidate.indexOf('async function openFixedVersion'));
  assert.match(fixedDownload, /downloads\.value\.request\([\s\S]*?requestRevisionId:\s*version\.revisionId/);
  assert.doesNotMatch(fixedDownload, /versionBusy|openFixedVersion|issueUnifiedFileRevisionAccessTicket/);
  const owner = source('../../views/ProjectFileTransferView.vue');
  assert.match(owner, /issueCollaborationFileDownloadDecision\(\s*workspace,\s*target\.fileId,\s*target\.requestRevisionId \?\? null,\s*idempotencyKey/);
  assert.match(candidate, /dispatchFileReadAction\(\s*'PREVIEW'/);
});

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

test('temporary model upload is scoped to the live workspace and preserves folder authorization and ordinary uploads', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  assert.match(candidate, /new TemporaryModelUploadPolicy\(createTemporaryWorkspaceApi\(\)\)/);
  assert.match(candidate, /watch\([\s\S]*?props\.workspace[\s\S]*?loadTemporaryModelUploadPolicy\(workspace\)[\s\S]*?flush: 'sync'/);
  assert.match(candidate, /onBeforeUnmount[\s\S]*?temporaryModelUploadPolicy\.dispose\(\)/);
  assert.match(candidate, /:model-upload-formats="modelUploadFormats"/);
  assert.match(candidate, /async function loadTemporaryModelUploadPolicy[\s\S]*?props\.workspace !== workspace[\s\S]*?AUTH_REQUIRED[\s\S]*?emit\('sessionInvalid'/);
  assert.match(candidate, /function sameUploadTarget[\s\S]*?canUpload\.value[\s\S]*?access\.identity\.directoryId === target\.directoryId && access\.rowVersion === target\.rowVersion/);
  assert.match(candidate, /function startUpload[\s\S]*?!sameUploadTarget\(\)[\s\S]*?temporaryModelUploadPolicy\.grantFor\(workspace\)[\s\S]*?expectedTargetRowVersion: target\.rowVersion, files, modelGrant/);
  assert.match(source('../../views/ProjectFileTransferView.vue'), /access\.identity\.directoryId === draft\.targetDirectoryId[\s\S]*?access\.rowVersion === draft\.expectedTargetRowVersion && access\.allowedActions\.includes\('UPLOAD'\)/);
  assert.match(candidate, /function runUpload[\s\S]*?workspace !== props\.workspace[\s\S]*?isWorkspaceSessionInvalid\(error\)/);
  assert.doesNotMatch(candidate, /uploadController\.start[\s\S]{0,350}roleCode|fetch\([^)]*upload/);
});

test('temporary upload capability is rechecked on both workspace-reference and project-ID changes', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  assert.match(candidate, /watch\(\s*\(\) => \[props\.workspace, props\.workspace\.projectId\] as const,\s*\(\[workspace\]\)/);
});
