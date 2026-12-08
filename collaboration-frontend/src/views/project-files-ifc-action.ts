import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';

type IfcFileSelection = { projectId: string; fileId: string; revisionId: string };
type IfcFileActionPorts = {
  isCurrent: () => boolean;
  readStatus: () => Promise<ValidFileModelPreviewResult>;
  submit: () => Promise<ValidFileModelPreviewResult>;
};

type IfcFileOutcome = { kind: 'queued' | 'running'; submitted: boolean }
  | { kind: 'ready' | 'unavailable' | 'paused' | 'unsupported' | 'failed' | 'not-ready' | 'forbidden' | 'changed' | 'stale' };

export async function activateFileBrowserIfc(
  selection: IfcFileSelection,
  ports: IfcFileActionPorts
): Promise<IfcFileOutcome> {
  if (!ports.isCurrent()) return { kind: 'stale' };
  const current = await ports.readStatus();
  if (!ports.isCurrent()) return { kind: 'stale' };
  if (firstSubmissionAllowed(selection, current)) {
    const submitted = await ports.submit();
    if (!ports.isCurrent()) return { kind: 'stale' };
    return interpret(selection, submitted, true);
  }
  return interpret(selection, current, false);
}

function firstSubmissionAllowed(selection: IfcFileSelection, status: ValidFileModelPreviewResult): boolean {
  // With this API an eligible source with no job still reads SOURCE_NOT_READY.
  // Only a same-revision, expressly grantable first submission may ask the
  // command to decide admission; the write endpoint rechecks physical source.
  return matchesSelection(selection, status)
    && status.state === 'SOURCE_NOT_READY' && !status.jobId
    && status.allowedActions.includes('VIEW_MODEL')
    && status.allowedActions.includes('SUBMIT_LIGHTWEIGHT');
}

function matchesSelection(selection: IfcFileSelection, status: ValidFileModelPreviewResult): boolean {
  return status.projectId === selection.projectId && status.fileId === selection.fileId
    && status.sourceRevisionId === selection.revisionId;
}

function interpret(
  selection: IfcFileSelection,
  status: ValidFileModelPreviewResult,
  submitted: boolean
): IfcFileOutcome {
  if (status.projectId !== selection.projectId || status.fileId !== selection.fileId
    || (status.sourceRevisionId != null && status.sourceRevisionId !== selection.revisionId)) return { kind: 'changed' };
  if (!status.allowedActions.includes('VIEW_MODEL')) return { kind: 'forbidden' };
  switch (status.state) {
    case 'READY':
      return matchesSelection(selection, status) ? { kind: 'ready' } : { kind: 'unavailable' };
    case 'QUEUED':
    case 'RUNNING':
      return matchesSelection(selection, status) && Boolean(status.jobId?.trim())
        ? { kind: status.state === 'QUEUED' ? 'queued' : 'running', submitted } : { kind: 'unavailable' };
    case 'FAILED': return { kind: 'failed' };
    case 'QUEUE_PAUSED': return { kind: 'paused' };
    case 'UNSUPPORTED': return { kind: 'unsupported' };
    case 'SOURCE_NOT_READY':
      return matchesSelection(selection, status) && !status.allowedActions.includes('SUBMIT_LIGHTWEIGHT')
        ? { kind: 'forbidden' } : { kind: 'not-ready' };
    default: return { kind: 'unavailable' };
  }
}
