import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';
import { ScriptTarget, transpileModule } from 'typescript';
import { activateFileBrowserIfc } from '../../views/project-files-ifc-action';

test('project files view always mounts the unified directory manager', () => {
  const source = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');

  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /hasProjectPermission\([^)]*['"]FILE['"],\s*['"]VIEW['"]\)/s);
  assert.match(source, /@session-invalid="expireCurrentWorkspace\(\$event\)"/);
  // Expiry cleanup belongs to the authoritative composable after revalidation.
  assert.match(source, /renewWorkspace/);
  assert.match(source, /:bim-ready="false"/);
  assert.match(source, /layout-mode="file-workspace"/);
  assert.match(source, /UnifiedProjectFilesCandidate/);
  assert.doesNotMatch(source, /VITE_COLLAB_UNIFIED_FILE_MANAGER/);
  assert.doesNotMatch(source, /listProjectFiles|FileFilters|FileList|filterProjectFiles/);
  assert.doesNotMatch(source, /activeProjectSessionWasReplaced|\.token\b|sessionToken|workspaceToken/);
  assert.match(source, /loading|forbidden|expired|error/);
  assert.doesNotMatch(source, /\b(?:storageUri|objectKey|bucket|checksum|NAS)\b/i);
});

test('unified directory browser keeps metadata and uses one download decision', () => {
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
  assert.match(candidate, /createUnifiedFileCommandPort\(undefined,\s*\{\s*runOperation: props\.runWorkspaceOperation/s);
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
  assert.match(candidate, /issueCollaborationFileDownloadDecision/);
  assert.match(candidate, /browserDownloadDecision/);
  assert.doesNotMatch(candidate, /issueCollaborationFileDeliveryDownloadSession/);
  assert.match(candidate, /@download="downloadFile"/);
  assert.match(candidate, /downloads\.value\.request/);
  const coordinator = readFileSync(new URL('./transfer-download.ts', import.meta.url), 'utf8');
  assert.match(coordinator, /this\.keys\.get\(id\) \?\?/);
  assert.match(coordinator, /CACHE_READY/);
  assert.doesNotMatch(candidate, /workspace\.token|sessionToken|workspaceToken/);
  assert.match(adapter, /files-v2\/root/);
  assert.match(adapter, /files-v2\/search/);
  assert.match(adapter, /files-v2\/directories/);
  assert.match(adapter, /files-v2\/files/);
  assert.doesNotMatch(adapter, /\.slice\(/);
});

test('file workspace passes its safe renewal runner to the mounted upload manager', () => {
  const view = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');
  const manager = readFileSync(new URL('./UnifiedProjectFilesCandidate.vue', import.meta.url), 'utf8');
  assert.match(view, /:run-workspace-operation="withWorkspaceOperation"/);
  assert.match(view, /renewWorkspace/);
  assert.match(view, /renewing/);
  assert.match(manager, /runWorkspaceOperation\??:/);
  assert.match(manager, /runOperation:\s*props\.runWorkspaceOperation/);
});

test('workspace rejection requests server revalidation before discarding the file view', () => {
  const view = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');
  const handler = view.slice(view.indexOf('function expireCurrentWorkspace'), view.indexOf('function openModelPreview'));
  assert.match(handler, /await renewWorkspace\(\)/);
  assert.doesNotMatch(handler, /workspaceSession\.value\s*=\s*null|context\.value\s*=\s*null|clearActiveProjectSession\(/);
});

test('the file page can recover an owned upload without opening a new prepare dialog', () => {
  const view = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');
  const manager = readFileSync(new URL('./UnifiedProjectFilesCandidate.vue', import.meta.url), 'utf8');
  assert.match(view, /parseUploadRecoverySessionId\(route\.query\.resumeUpload\)/);
  assert.match(view, /:resume-upload-session-id="resumeUploadSessionId"/);
  assert.match(manager, /FileUploadRecoveryPanel/);
  assert.match(manager, /readUploadRecoveryReceipt/);
  assert.match(manager, /uploadController\.recoverExisting\(/);
  assert.match(manager, /saveUploadRecoveryReceipt/);
  const handler = manager.slice(manager.indexOf('async function continueOriginalUpload'), manager.indexOf('function openUpload'));
  assert.doesNotMatch(handler, /\.prepareUpload\(|openUpload\(/);
  assert.match(handler, /uploadOpen\.value = true/);
});

test('a READY file from a non-pilot project reads its fixed revision and opens a separate read-only preview', async () => {
  const fileView = readFileSync(new URL('../../views/ProjectFilesView.vue', import.meta.url), 'utf8');
  const manager = readFileSync(new URL('./UnifiedProjectFilesCandidate.vue', import.meta.url), 'utf8');
  const runHandler = (source: string, next: string, context: object) => {
    const start = source.search(/(?:async )?function openModelPreview\(/);
    const end = source.indexOf(next, start);
    assert.ok(start >= 0 && end > start);
    return runInNewContext(`${transpileModule(source.slice(start, end), { compilerOptions: { target: ScriptTarget.ES2022 } }).outputText}\nopenModelPreview`, context);
  };
  const navigations: unknown[] = [];
  const project = 6109;
  const reads: unknown[] = [];
  const opens: unknown[] = [];
  const navigate = runHandler(fileView, '</script>', {
    projectId: { value: project }, pageState: { value: 'ready' }, canViewFiles: { value: true },
    context: { value: { projectId: project } }, getCollaborationAuthEpoch: () => 1, hasProjectPermission: () => true,
    workspaceSession: { value: { projectId: project, expiresAt: '2099-01-01' } },
    pendingFileModels: new Map(), fileActionScope: 0, fileActionAnnouncement: 0, fileModelStatus: {}, fileModelPreviewHref: {},
    withWorkspaceOperation: (op: () => unknown) => op(), activateFileBrowserIfc,
    readFileModelPreviewStatus: async (_workspace: unknown, fileId: string, _fetch: unknown, selection: {expectedSourceRevisionId: string}) => {
      reads.push([fileId, selection.expectedSourceRevisionId]);
      return { projectId: String(project), fileId, sourceRevisionId: selection.expectedSourceRevisionId, state: 'READY', allowedActions: ['VIEW_MODEL'] };
    },
    openFileModelPreview: () => assert.fail('READY must never be submitted'),
    window: { open: (...args: unknown[]) => opens.push(args) },
    router: { resolve: (route: object) => { navigations.push(JSON.parse(JSON.stringify(route))); return { href: '/fixed-preview' }; } },
  });
  let completed: Promise<void> | undefined;
  const error = { value: '' };
  const openFile = runHandler(manager, '\nasync function loadThumbnail', {
    props: { workspace: { projectId: project } }, modelPreviewEnabled: { value: true }, browserError: error,
    window: { sessionStorage: {}, scrollY: 0 },
    controller: { query: {}, page: { location: { directoryId: null, breadcrumbs: [] } } },
    saveFileModelPreviewReturnState: () => assert.fail('the original list stays open; do not leave a stale return location'),
    emit: (_event: string, ...selection: string[]) => { completed = navigate(...selection); },
  });
  const file = { name: 'draft.ifc', access: { projectId: String(project), identity: { fileId: 'lfh_file', revisionId: 'lrh_exact' } } };
  openFile(file);
  await completed;
  assert.deepEqual(reads, [['lfh_file', 'lrh_exact']]);
  assert.deepEqual(navigations, [{ name: 'project-file-model-preview', params: { projectId: project, fileId: 'lfh_file' },
    query: { expectedSourceRevisionId: 'lrh_exact', readyOnly: '1' } }]);
  assert.deepEqual(opens, [['/fixed-preview', '_blank', 'noopener,noreferrer']]);
  openFile({ ...file, access: { ...file.access, identity: { fileId: 'lfh_file', revisionId: null } } });
  assert.equal(navigations.length, 1);
  assert.match(error.value, /文件版本/);
});

test('file manager does not render a duplicate in-page transfer queue button alongside the top bar queue', () => {
  const manager = readFileSync(new URL('./UnifiedProjectFilesCandidate.vue', import.meta.url), 'utf8');
  assert.doesNotMatch(manager, /<ProjectTransferControls\b/);
  assert.match(manager, /transferScope\?\.directoryBinding/);
});
