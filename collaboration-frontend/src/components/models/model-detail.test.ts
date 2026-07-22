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

test('current READY viewer stays independent from the selected history revision', () => {
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(page, /nextModel\.currentReadyRevisionId/);
  assert.match(page, /const viewerRevisionId = ref<number \| null>\(null\)/);
  assert.match(page, /const viewerRevision = computed/);
  assert.match(page, /:revision="viewerRevision"/);
  assert.match(page, /viewerRevisionId\.value\s*=\s*currentReady\?\.revisionId\s*\?\?\s*null/);
  assert.doesNotMatch(page, /viewerRevisionId\.value\s*=.*(?:latestUploadedRevisionId|revisions\.value\[0\])/);
  const selectRevision = page.match(/function selectRevision[\s\S]*?\n}/)?.[0] ?? '';
  assert.doesNotMatch(selectRevision, /viewerRequestId|viewerLoading|viewerRevisionId|viewerTicket/);
  const openViewer = page.slice(
    page.indexOf('async function openViewer'),
    page.indexOf('async function downloadRevision')
  );
  assert.doesNotMatch(openViewer, /selectedRevisionId/);
  assert.match(openViewer, /requestId !== viewerRequestId/);
  assert.match(openViewer, /projectId\.value !== requestedProjectId/);
  assert.match(openViewer, /modelId\.value !== requestedModelId/);
  assert.match(openViewer, /workspaceSession\.value\?\.token !== requestedSessionToken/);
  assert.match(page, /listModelVersions\(session, requestedModelId\)/);
  assert.match(page, /revision\.status !== 'READY'/);
  assert.match(page, /revision\.status !== 'FAILED'/);
});

test('viewer identity and Glandar tag are bound to revisionId instead of viewer task id', () => {
  const panel = source('./ModelViewerPanel.vue');
  const viewer = source('../GlandarCollaborationViewer.vue');
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(panel, /:revision-id="revision\.revisionId"/);
  assert.match(viewer, /props\.revisionId\s*\?\?\s*props\.bootstrap\.jobId/);
  assert.match(viewer, /tag:\s*`collab-revision-\$\{viewerIdentity\}`/);
  assert.match(page, /:key="`revision-\$\{viewerRevision\.revisionId\}`"/);
});

test('Glandar viewer host is keyboard focusable and has an accessible name', () => {
  const viewer = source('../GlandarCollaborationViewer.vue');

  assert.match(viewer, /class="viewer-shell"[\s\S]*role="region"/);
  assert.match(viewer, /tabindex="0"/);
  assert.match(viewer, /:aria-label="viewerAccessibleName"/);
  assert.match(viewer, /const viewerAccessibleName = computed/);
  assert.match(viewer, /\.viewer-shell:focus-visible/);
});

test('disposed Viewer instances cannot publish a late error into a newer revision', () => {
  const viewer = source('../GlandarCollaborationViewer.vue');
  const panel = source('./ModelViewerPanel.vue');
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(viewer, /let disposed = false/);
  assert.match(viewer, /onBeforeUnmount\(\(\) => \{[\s\S]*disposed = true/);
  assert.match(viewer, /if \(disposed\) return/);
  assert.match(panel, /\$emit\('failed', revision\.revisionId, \$event\)/);
  assert.match(page, /function handleViewerFailure\(revisionId: number, message: string\)/);
  assert.match(page, /revisionId !== viewerRevisionId\.value \|\| viewerLoading\.value/);
  assert.match(page, /viewerTicket\.value = ticket;[\s\S]*viewerError\.value = ''/);
});

test('a failed history Viewer ticket leaves the current working Viewer available', () => {
  const page = source('../../views/ProjectModelDetailView.vue');

  assert.match(page, /viewerRevisionId\.value !== requestedRevisionId/);
  assert.match(page, /viewerRevisionId\.value !== requestedRevisionId[\s\S]*actionFeedbackTone\.value = 'error'/);
  assert.match(page, /actionFeedback\.value = friendlyCollaborationError\(error\)/);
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
  assert.match(page, /activeProjectSessionWasReplaced/);
  assert.match(page, /nextModel\.modelId !== requestedModelId/);
  assert.match(page, /requestId !== loadRequestId/);
  assert.match(page, /onBeforeUnmount/);
  assert.match(page, /isWorkspaceSessionInvalid/);
});

test('revision actions freeze project model revision and session before accepting a response', () => {
  const page = source('../../views/ProjectModelDetailView.vue');
  const download = page.slice(
    page.indexOf('async function downloadRevision'),
    page.indexOf('async function retryRevision')
  );
  const retry = page.slice(
    page.indexOf('async function retryRevision'),
    page.indexOf('async function appendRevisionNote')
  );
  const note = page.slice(
    page.indexOf('async function appendRevisionNote'),
    page.indexOf('function handleWorkspaceFailure')
  );

  assert.match(page, /type RevisionActionTarget = \{/);
  assert.match(page, /target\.projectId === projectId\.value/);
  assert.match(page, /target\.modelId === modelId\.value/);
  assert.match(page, /target\.revisionId === selectedRevisionId\.value/);
  assert.match(page, /target\.sessionToken === workspaceSession\.value\?\.token/);
  assert.match(page, /function selectRevision[\s\S]*?actionRequestId \+= 1/);
  for (const action of [download, retry, note]) {
    assert.match(action, /beginRevisionAction\(revision, session\)/);
    assert.match(action, /isCurrentRevisionAction\(target\)/);
    assert.match(action, /target\.modelId, target\.revisionId/);
    assert.match(action, /activeProjectSessionWasReplaced\(window\.sessionStorage, session\)/);
  }
});

test('revision note clears only after parent success and exposes failures as alerts', () => {
  const actions = source('./ModelVersionActions.vue');
  const page = source('../../views/ProjectModelDetailView.vue');
  const submitNote = actions.match(/function submitNote[\s\S]*?\n}/)?.[0] ?? '';

  assert.match(actions, /noteSaveVersion:\s*number/);
  assert.match(actions, /watch\(\(\) => props\.noteSaveVersion/);
  assert.doesNotMatch(submitNote, /note\.value\s*=\s*['"]['"]/);
  assert.match(actions, /:role="feedbackTone === 'error' \? 'alert' : 'status'"/);
  assert.match(page, /:note-save-version="noteSaveVersion"/);
  assert.match(page, /noteSaveVersion\.value \+= 1/);
  assert.match(page, /actionFeedbackTone\.value = 'error'/);
});
