import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(relativePath: string): string {
  return readFileSync(new URL(relativePath, import.meta.url), 'utf8');
}

test('version timeline traces version, uploader, time, remark and processing result', () => {
  const timeline = source('./ModelVersionTimeline.vue');
  const assetTypes = source('../../types/assets.ts');

  for (const field of [
    'revision.versionLabel',
    'revision.uploadedBy',
    'revision.uploadedAt',
    'revision.remark',
    'revision.status',
    'revision.failureMessage'
  ]) {
    assert.match(timeline, new RegExp(field.replace('.', '\\.')));
  }
  assert.match(timeline, /@media \(max-width:\s*640px\)/);
  assert.doesNotMatch(timeline, /overflow-x:\s*(?:auto|scroll)/);
  assert.match(timeline, /revision\.uploadedBy == null \? '历史导入' : '项目成员'/);
  assert.doesNotMatch(timeline, /`成员 \$\{uploadedBy\}`/);
  assert.match(assetTypes, /uploadedByName\?: string \| null/);
  assert.match(timeline, /revision\.uploadedByName/);
});

test('V2 model detail binds the Viewer to the selected immutable revision without write actions', () => {
  const page = source('../../views/ProjectModelDetailView.vue');
  const viewer = source('./BimLwV2Viewer.vue');

  assert.match(page, /nextModel\.currentReadyRevisionId/);
  assert.match(page, /getProjectModel\(workspace, requestedModelId\)/);
  assert.match(page, /listModelVersions\(workspace, requestedModelId\)/);
  assert.match(page, /<BimLwV2Viewer/);
  assert.match(viewer, /readReleasedEmployeeViewer\(props.workspace.projectId\)/);
  assert.match(source('../../lib/employee-viewer-release-input.ts'), /https:\/\/viewer\.zhuoyusmart\.top\/employee-viewer\//);
  assert.match(source('../../lib/employee-viewer-release-input.ts'), /connectViewerFrame/);
  assert.match(viewer, /sandbox="allow-scripts allow-same-origin"/);
  assert.doesNotMatch(viewer, /bim-viewer\.html[?#]/);
  assert.match(page, /:revision="selectedRevision"/);
  assert.doesNotMatch(page, /ModelViewerPanel|ModelVersionActions/);
  assert.doesNotMatch(page, /createModelViewerTicket|createModelDownloadTicket/);
  assert.doesNotMatch(page, /retryModelVersionProcessing|addModelRevisionNote/);
  assert.doesNotMatch(page, /activeProjectSessionWasReplaced|\.token\b|sessionToken|workspaceToken/);
});

test('dormant Viewer components remain revision-bound while Gate A page does not mount them', () => {
  const panel = source('./ModelViewerPanel.vue');
  const viewer = source('../GlandarCollaborationViewer.vue');
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(panel, /:revision-id="revision\.revisionId"/);
  assert.match(viewer, /props\.revisionId\s*\?\?\s*props\.bootstrap\.jobId/);
  assert.match(viewer, /tag:\s*`collab-revision-\$\{viewerIdentity\}`/);
  assert.doesNotMatch(page, /ModelViewerPanel|GlandarCollaborationViewer/);
});

test('Glandar viewer host is keyboard focusable and has an accessible name', () => {
  const viewer = source('../GlandarCollaborationViewer.vue');

  assert.match(viewer, /class="viewer-shell"[\s\S]*role="region"/);
  assert.match(viewer, /tabindex="0"/);
  assert.match(viewer, /:aria-label="viewerAccessibleName"/);
  assert.match(viewer, /const viewerAccessibleName = computed/);
  assert.match(viewer, /\.viewer-shell:focus-visible/);
});

test('dormant Viewer components still ignore late failures after disposal', () => {
  const viewer = source('../GlandarCollaborationViewer.vue');
  const panel = source('./ModelViewerPanel.vue');
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(viewer, /let disposed = false/);
  assert.match(viewer, /onBeforeUnmount\(\(\) => \{[\s\S]*disposed = true/);
  assert.match(viewer, /if \(disposed\) return/);
  assert.match(panel, /\$emit\('failed', revision\.revisionId, \$event\)/);
  assert.doesNotMatch(page, /handleViewerFailure|viewerTicket|viewerLoading/);
});

test('V2 model page delegates session failure handling to its isolated Viewer component', () => {
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(page, /import BimLwV2Viewer/);
  assert.match(page, /VITE_ENABLE_BIM_LW_V2_VIEWER/);
  assert.match(page, /v-if="bimLwV2ViewerEnabled && selectedRevision && workspaceSession"/);
  assert.doesNotMatch(page, /openViewer|createModelViewerTicket|viewerRevisionId/);
});

test('model detail avoids technical copy, duplicate project lock copy and colored timeline stripes', () => {
  const page = source('../../views/ProjectModelDetailView.vue');
  const panel = source('./ModelViewerPanel.vue');
  const timeline = source('./ModelVersionTimeline.vue');
  const actions = source('./ModelVersionActions.vue');
  const upload = source('./ModelUploadDialog.vue');
  const modelList = source('./ModelList.vue');
  const models = source('../../views/ProjectModelsView.vue');
  const files = source('../../views/ProjectFilesView.vue');
  const legacyBim = source('../../views/ProjectBimView.vue');

  assert.doesNotMatch(page, /验证项目权限|已锁定当前项目/);
  assert.doesNotMatch(panel, /安全模型会话/);
  assert.doesNotMatch(timeline, /version-card__line/);
  assert.doesNotMatch(timeline, /grid-template-columns:\s*3px/);
  assert.doesNotMatch(`${timeline}\n${actions}`, /--zy-text(?:-muted)?/);
  for (const ui of [upload, modelList, models, files, legacyBim]) {
    assert.doesNotMatch(ui, /逻辑模型|项目上下文加载失败|安全会话|受控暂存区|不可变版本|服务端分配标识|建立安全模型会话/);
  }
});

test('revision actions expose only valid view, download, retry and append-note operations', () => {
  const actions = source('./ModelVersionActions.vue');

  assert.match(actions, /revision\.status === 'READY'/);
  assert.match(actions, /revision\.status === 'FAILED'/);
  assert.match(actions, /emit\('retry'/);
  assert.match(actions, /emit\('download'/);
  assert.match(actions, /emit\('view'/);
  assert.match(actions, /emit\('add-note'/);
  assert.match(actions, /min-height:\s*44px/);
  assert.doesNotMatch(actions, /window\.confirm|confirm\(/);
});

test('detail page keeps workspace, project, model and late-response boundaries', () => {
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(page, /useProjectWorkspace\(\)/);
  assert.match(page, /nextModel\.modelId !== requestedModelId/);
  assert.match(page, /requestId !== loadRequestId/);
  assert.match(page, /projectId\.value !== requestedProjectId/);
  assert.match(page, /modelId\.value !== requestedModelId/);
  assert.match(page, /onBeforeUnmount/);
  assert.match(page, /isWorkspaceSessionInvalid/);
  assert.doesNotMatch(page, /activeProjectSessionWasReplaced|\.token\b|sessionToken|workspaceToken/);
});

test('Gate A page cannot invoke revision download retry or note commands', () => {
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.doesNotMatch(page, /ModelVersionActions/);
  assert.doesNotMatch(page, /downloadRevision|retryRevision|appendRevisionNote/);
  assert.doesNotMatch(page, /createModelDownloadTicket|retryModelVersionProcessing|addModelRevisionNote/);
});

test('dormant revision action component retains note safety but Gate A does not mount it', () => {
  const actions = source('./ModelVersionActions.vue');
  const page = source('../../views/ProjectModelDetailView.vue');
  const submitNote = actions.match(/function submitNote[\s\S]*?\n}/)?.[0] ?? '';

  assert.match(actions, /noteSaveVersion:\s*number/);
  assert.match(actions, /watch\(\(\) => props\.noteSaveVersion/);
  assert.doesNotMatch(submitNote, /note\.value\s*=\s*['"]['"]/);
  assert.match(actions, /:role="feedbackTone === 'error' \? 'alert' : 'status'"/);
  assert.doesNotMatch(page, /ModelVersionActions|noteSaveVersion|actionFeedbackTone/);
});
