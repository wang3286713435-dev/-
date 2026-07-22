import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function componentSource(name: string): string {
  return readFileSync(new URL(`./${name}.vue`, import.meta.url), 'utf8');
}

function viewSource(name: string): string {
  return readFileSync(new URL(`../../views/${name}.vue`, import.meta.url), 'utf8');
}

test('engineering node selector hides an empty or ROOT-only tree and keeps stable business-node ids', () => {
  const source = componentSource('EngineeringNodeSelect');

  assert.match(source, /const selectableNodes = computed/);
  assert.match(source, /node\.code\.toUpperCase\(\) !== 'ROOT'/);
  assert.match(source, /v-if="selectableNodes\.length > 0"/);
  assert.match(source, /:value="node\.id"/);
  assert.match(source, /\{\{ node\.pathLabel \}\}/);
  assert.match(source, /<label[^>]*for="model-engineering-node"/);
  assert.match(source, /min-height:\s*44px/);
});

test('model filters expose labelled keyword and archive controls with a clear action', () => {
  const source = componentSource('ModelFilters');

  assert.match(source, /<label[^>]*for="project-model-keyword"/);
  assert.match(source, /id="project-model-keyword"/);
  assert.match(source, /<label[^>]*for="project-model-archive-filter"/);
  assert.match(source, /id="project-model-archive-filter"/);
  assert.match(source, /value="active"/);
  assert.match(source, /value="archived"/);
  assert.match(source, /value="all"/);
  assert.match(source, /\{\{ resultCount \}\}/);
  assert.match(source, />\s*\u6e05\u9664\u7b5b\u9009\s*</);
  assert.match(source, /min-height:\s*44px/);
  assert.match(source, /@media \(max-width:\s*640px\)/);
});

test('model list keeps current-ready and latest-uploaded revisions distinct and separates version upload', () => {
  const source = componentSource('ModelList');

  assert.match(source, /model\.currentReadyRevisionId/);
  assert.match(source, /model\.latestUploadedRevisionId/);
  assert.match(source, /latestUploadedRevisionId !== model\.currentReadyRevisionId/);
  assert.match(source, />\s*\u4e0a\u4f20\u65b0\u7248\u672c\s*</);
  assert.match(source, /emit\('upload-version',\s*model\)/);
  assert.match(source, /v-if="canUploadVersion && !model\.archived"/);
  assert.match(source, /`\/p\/\$\{projectId\}\/models\/\$\{model\.modelId\}`/);
  assert.match(source, /model\.sectionNodeId/);
  assert.match(source, /min-height:\s*44px/);
  assert.match(source, /@media \(max-width:\s*640px\)/);
  assert.doesNotMatch(source, /storageUri|objectKey|bucket|checksum|jobId/i);
});

test('upload dialog sends new models and new versions through separate frozen API commands', () => {
  const source = componentSource('ModelUploadDialog');

  assert.match(source, /mode:\s*'new' \| 'version'/);
  assert.match(source, /v-if="mode === 'new'"/);
  assert.match(source, /<EngineeringNodeSelect/);
  assert.match(source, /targetModel\.modelName/);
  assert.match(source, /prepareNewModelUpload\(submission\.workspace/);
  assert.match(source, /modelName:\s*modelName\.value\.trim\(\)/);
  assert.match(source, /sectionNodeId:\s*sectionNodeId\.value/);
  assert.match(source, /prepareModelVersionUpload\(\s*submission\.workspace,\s*submission\.targetModel\.modelId,\s*sharedRequest\s*\)/s);
  assert.match(source, /uploadModelContent\(/);
  assert.match(source, /finalizeModelUpload\(/);
  assert.match(source, /@submit\.prevent="submitUpload"/);
  assert.match(source, /const submissionWorkspace[^=]*= \{ \.\.\.props\.workspace \}/);
  assert.match(source, /workspace:\s*submissionWorkspace/);
  assert.match(source, /resolveUpload\([\s\S]*submission\)/);
  assert.match(source, /finalizeModelUpload\(\s*submissionWorkspace,/s);
});

test('upload dialog reports honest phases, recovers a known session and exposes local retry errors', () => {
  const source = componentSource('ModelUploadDialog');

  for (const label of ['\u51c6\u5907\u4e0a\u4f20', '\u4f20\u8f93\u6a21\u578b\u6587\u4ef6', '\u521b\u5efa\u6a21\u578b\u7248\u672c']) {
    assert.match(source, new RegExp(label));
  }
  assert.match(source, /type UploadPhase = 'preparing' \| 'transferring' \| 'finalizing' \| 'complete'/);
  assert.match(source, /getModelUpload\(submission\.workspace,\s*prepared\.uploadSessionId\)/s);
  assert.match(source, /upload\.status === 'FINALIZED'/);
  assert.match(source, /upload\.status === 'UPLOADED'/);
  assert.match(source, />\s*\u91cd\u8bd5\u4e0a\u4f20\s*</);
  assert.match(source, /role="alert"/);
  assert.match(source, /dialog\.value\?\.showModal\(\)/);
  assert.match(source, /opener\?\.focus\(\)/);
  assert.doesNotMatch(source, /uploadPercent|bytesUploaded|loadedBytes|progressValue/);
});

test('project models view joins real project models and engineering tree behind workspace permissions', () => {
  const source = viewSource('ProjectModelsView');

  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /Promise\.all\(\[\s*listProjectModels\(session\),\s*listProjectEngineeringTree\(session\)\s*\]\)/s);
  for (const action of ['VIEW', 'CREATE', 'UPLOAD_VERSION']) {
    assert.match(
      source,
      new RegExp(`hasProjectPermission\\([^)]*['"]BIM['"],\\s*['"]${action}['"]\\)`, 's')
    );
  }
  assert.match(source, /activeProjectSessionWasReplaced/);
  assert.match(source, /isWorkspaceSessionInvalid/);
  assert.match(source, /requestId !== loadRequestId/);
  assert.match(source, /uploadIntent\.value = null;[\s\S]*if \(pageState\.value === 'ready'\)/);
  assert.match(source, /<ModelFilters/);
  assert.match(source, /<ModelList/);
  assert.match(source, /<ModelUploadDialog/);
  assert.match(source, /:engineering-nodes="engineeringTree"/);
  assert.match(source, /mode:\s*'new'/);
  assert.match(source, /mode:\s*'version'/);
  assert.match(source, /archiveFilter/);
  assert.match(source, /@media \(max-width:\s*640px\)/);
  assert.doesNotMatch(source, /localStorage|storageUri|objectKey|bucket|checksum/i);
});

test('retry replaces a consumed PREPARED ticket and compares allowed content types case-insensitively', () => {
  const source = componentSource('ModelUploadDialog');

  assert.match(
    source,
    /if \(upload\.status === 'PREPARED'\) \{\s*prepared = await prepareUpload\(sharedRequest, submission\);\s*preparedUpload\.value = prepared;/s
  );
  assert.match(source, /contentType\.trim\(\)\.toLowerCase\(\)/);
  assert.match(source, /prepared\.allowedContentTypes\.map\(\(allowedType\) => allowedType\.trim\(\)\.toLowerCase\(\)\)/);
  assert.match(source, /if \(upload\.status === 'UPLOADED'\)/);
});
