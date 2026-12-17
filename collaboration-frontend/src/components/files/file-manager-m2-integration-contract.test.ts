import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(name: string): string {
  return readFileSync(new URL(`./${name}`, import.meta.url), 'utf8');
}

test('Office preview waits on a captured fixed revision while current and historical downloads retain unified decisions', () => {
  const detail = source('composables/useFileDetailAndPreview.ts');
  assert.match(detail, /import \{ waitForOfficePreview \} from '\.\.\/office-preview-wait'/);
  assert.match(detail, /const revisionId = file\.access\.identity\.revisionId/);
  assert.match(detail, /canRetry: Boolean\(revisionId\)/);
  assert.match(detail, /issueUnifiedFileRevisionAccessTicket\(workspace, fileId, revisionId, 'PREVIEW'\)/);
  assert.match(detail, /function retryOfficePreview[\s\S]*?retryUnifiedFileOfficePreview\(workspace, target\.fileId, target\.revisionId\)/);
  const fixedDownload = detail.slice(detail.indexOf('async function downloadVersion'), detail.indexOf('async function retryOfficePreview'));
  assert.match(fixedDownload, /downloads\.value\.request\([\s\S]*?requestRevisionId:\s*version\.revisionId/);
  assert.doesNotMatch(fixedDownload, /versionBusy|issueUnifiedFileRevisionAccessTicket/);
  const owner = source('../../views/ProjectFileTransferView.vue');
  assert.match(owner, /issueCollaborationFileDownloadDecision\(\s*workspace,\s*target\.fileId,\s*target\.requestRevisionId \?\? null,\s*idempotencyKey/);
  assert.match(detail, /dispatchFileReadAction\('PREVIEW'/);
});

test('production file page wires versions, explicit selection, batch, ZIP and unified long tasks', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  const detail = source('composables/useFileDetailAndPreview.ts');
  const commands = source('composables/useFileCommandsAndTrash.ts');
  const activity = source('../models/WorkspaceIfcActivity.vue');
  const workspace = source('FileManagerWorkspace.vue');
  assert.match(candidate, /FileBatchCommandDialog/);
  assert.match(candidate, /FileBatchResultDialog/);
  assert.doesNotMatch(candidate, /FileLongTaskDrawer/);
  assert.match(candidate, /scopedTransfers\.value\?\.longTasks\?\.add\(task\)/);
  assert.match(detail, /UnifiedFileVersionUploadController/);
  assert.match(detail, /switchCurrentVersion/);
  assert.match(detail, /issueUnifiedFileRevisionAccessTicket/);
  assert.match(commands, /FileSelectionController/);
  assert.match(commands, /prepareZip/);
  assert.match(activity, /cancelLongTask/);
  assert.match(activity, /downloadZipTask/);
  assert.match(workspace, /FileSelectionToolbar/);
  assert.match(workspace, /selection-mode/);
  assert.match(workspace, /upload-version/);
  assert.match(workspace, /preview-version/);
});

test('directory copy is a real long task and is not rejected by the old M1 guard', () => {
  const commands = source('composables/useFileCommandsAndTrash.ts');
  assert.match(commands, /options\.commandPort\.copyDirectory/);
  assert.match(commands, /options\.onLongTaskCreated\(task, false\)/);
  assert.doesNotMatch(
    commands,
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
    'composables/useFileBrowserState.ts',
    'composables/useFileDetailAndPreview.ts',
    'composables/useFileCommandsAndTrash.ts',
    'composables/useTemporaryLightweight.ts',
    'file-selection-state.ts',
    'file-long-task-controller.ts',
    'upload/file-version-upload-controller.ts'
  ].map(source).join('\n');
  assert.doesNotMatch(files, /SELECT\s+.+\s+FROM|jdbc:|minio:\/\/|objectKey|bucketName/i);
  assert.match(files, /\/api\/collaboration|commandPort|controller/);
});

test('temporary model upload is scoped to the live workspace and preserves folder authorization and ordinary uploads', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  const browser = source('composables/useFileBrowserState.ts');
  const temp = source('composables/useTemporaryLightweight.ts');
  assert.match(temp, /new TemporaryModelUploadPolicy\(createTemporaryWorkspaceApi\(\)\)/);
  assert.match(candidate, /watch\([\s\S]*?props\.workspace[\s\S]*?tempLightweight\.resetAndLoadForWorkspace\(workspace\)[\s\S]*?flush: 'sync'/);
  assert.match(candidate, /onBeforeUnmount[\s\S]*?tempLightweight\.dispose\(\)/);
  assert.match(temp, /async function resetAndLoadForWorkspace[\s\S]*?options\.getWorkspace\(\) !== workspace[\s\S]*?AUTH_REQUIRED[\s\S]*?options\.onSessionInvalid/);
  assert.match(browser, /function captureUploadTarget[\s\S]*?directory\.allowedActions\.includes\('UPLOAD'\)/);
  assert.match(candidate, /function enqueueFiles[\s\S]*?browser\.captureUploadTarget\(\)[\s\S]*?scopedTransfers\.value\?\.uploads\.enqueue\([\s\S]*?expectedTargetRowVersion: target\.rowVersion[\s\S]*?modelGrant: tempLightweight\.grantFor\(target\.workspace\)/);
  assert.match(source('../../views/ProjectFileTransferView.vue'), /access\.identity\.directoryId === draft\.targetDirectoryId[\s\S]*?access\.rowVersion === draft\.expectedTargetRowVersion && access\.allowedActions\.includes\('UPLOAD'\)/);
  assert.doesNotMatch(candidate, /FileUploadDialog|uploadController\.start|fetch\([^)]*upload/);
});

test('temporary upload capability is rechecked on both workspace-reference and project-ID changes', () => {
  const candidate = source('UnifiedProjectFilesCandidate.vue');
  assert.match(candidate, /watch\(\s*\(\) => \[props\.workspace, props\.workspace\.projectId\] as const,\s*\(\[workspace\]\)/);
});
