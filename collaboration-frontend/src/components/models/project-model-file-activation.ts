import type { ModelFileInventoryItem } from '@zhuoyu/platform-contracts';
import { reactive, shallowRef } from 'vue';
import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { getInventoryModelPreviewAction } from './project-model-file-inventory-controller';

type QueueScope = { workspace: ActiveCollaborationWorkspace; items: readonly ModelFileInventoryItem[] };
type QueueNotice = { kind: 'status' | 'error'; message: string };
export type InventoryModelQueueStatus = 'submitting' | 'queued' | 'running' | 'ready';

type ModelActivationPort = {
  currentScope(action?: 'activate'): QueueScope | null;
  openReady(workspace: ActiveCollaborationWorkspace, fileId: string, revisionId: string): void;
  submit(workspace: ActiveCollaborationWorkspace, fileId: string, revisionId: string): Promise<ValidFileModelPreviewResult>;
  refresh(projectId: number, accepted: boolean): void;
  friendlyError(error: unknown): string;
  expireWorkspace?(error: unknown): boolean;
};

const rejectionByState: Partial<Record<NonNullable<ValidFileModelPreviewResult['state']>, string>> = {
  FAILED: '已有轻量化任务失败，请在队列中查看。',
  QUEUE_PAUSED: '当前项目的轻量化队列已暂停。',
  WORKER_UNAVAILABLE: '当前项目没有可用的轻量化服务。',
  SOURCE_NOT_READY: '原文件尚未就绪，请刷新模型列表后重试。',
  UNSUPPORTED: '当前文件不符合 IFC 轻量化要求。'
};

export function createProjectModelFileActivation(port: ModelActivationPort) {
  const notice = shallowRef<QueueNotice | null>(null);
  const requests = reactive(new Map<string, InventoryModelQueueStatus>());
  let generation = 0;
  const requestKey = (projectId: number, fileId: string, revisionId: string) => JSON.stringify([projectId, fileId, revisionId]);

  function activate(item: ModelFileInventoryItem): void | Promise<void> {
    const scope = port.currentScope('activate');
    if (!scope || !(Date.parse(scope.workspace.expiresAt) > Date.now())) return;
    const { workspace } = scope;
    const projectId = workspace.projectId;
    const { fileId, revisionId } = item.file.access.identity;
    if (!fileId || !revisionId) return;
    const selected = getInventoryModelPreviewAction(item, projectId);
    if (!selected) return;
    const current = scope.items.find(({ file: { access: { identity } } }) =>
      identity.fileId === fileId && identity.revisionId === revisionId);
    if (!current || getInventoryModelPreviewAction(current, projectId)?.intent !== selected.intent) return;
    if (selected.intent === 'OPEN') {
      port.openReady(workspace, fileId, revisionId);
      return;
    }
    return submit(workspace, fileId, revisionId, current.file.name);
  }

  async function submit(workspace: ActiveCollaborationWorkspace, fileId: string, revisionId: string, name: string): Promise<void> {
    const projectId = workspace.projectId;
    const key = requestKey(projectId, fileId, revisionId);
    if (requests.has(key)) return;
    const submittedAtGeneration = generation;
    const current = () => {
      const scope = port.currentScope();
      if (generation !== submittedAtGeneration || scope?.workspace !== workspace
        || !(Date.parse(workspace.expiresAt) > Date.now())) return false;
      const latest = scope.items.find(item => item.file.access.identity.fileId === fileId);
      return !latest || (latest.file.access.identity.revisionId === revisionId
        && latest.file.access.allowedActions.includes('VIEW')
        && latest.file.access.contentSafety?.scanState !== 'REJECTED');
    };
    requests.set(key, 'submitting');
    notice.value = null;
    try {
      const result = await port.submit(workspace, fileId, revisionId);
      if (!current()) return;
      if (result.projectId !== String(projectId) || result.fileId !== fileId
        || (result.sourceRevisionId !== revisionId
          && !(result.sourceRevisionId == null && (result.state === 'SOURCE_NOT_READY' || result.state === 'UNSUPPORTED')))) {
        throw new ApiError('BIM_LW_SOURCE_CHANGED', '文件版本已变化，请刷新后重新选择。', '', undefined, 409);
      }
      if ((result.state === 'QUEUED' || result.state === 'RUNNING') && result.jobId?.trim()) {
        requests.set(key, result.state === 'QUEUED' ? 'queued' : 'running');
        notice.value = { kind: 'status', message: `「${name}」${result.state === 'QUEUED' ? '已加入轻量化队列' : '正在轻量化'}。` };
        port.refresh(projectId, true);
      } else if (result.state === 'READY' && result.allowedActions.includes('VIEW_MODEL')) {
        requests.set(key, 'ready');
        notice.value = { kind: 'status', message: `「${name}」的当前版本已有预览，请刷新后打开。` };
        port.refresh(projectId, false);
      } else {
        const rejection = result.state ? rejectionByState[result.state] : undefined;
        notice.value = { kind: 'error', message: `「${name}」：${rejection ?? '未能确认入队，请重试。'}` };
      }
    } catch (error) {
      if (!current() || port.expireWorkspace?.(error)) return;
      notice.value = { kind: 'error', message: `「${name}」：未能确认入队。${port.friendlyError(error)}` };
      if (error instanceof ApiError && error.code === 'BIM_LW_SOURCE_CHANGED') port.refresh(projectId, false);
    } finally {
      if (generation === submittedAtGeneration && requests.get(key) === 'submitting') requests.delete(key);
    }
  }

  function rowStatus(item: ModelFileInventoryItem): InventoryModelQueueStatus | undefined {
    const scope = port.currentScope();
    if (!scope) return;
    const { workspace: { projectId } } = scope;
    const { fileId, revisionId } = item.file.access.identity;
    if (fileId && revisionId && getInventoryModelPreviewAction(item, projectId)?.intent === 'REQUEST') {
      return requests.get(requestKey(projectId, fileId, revisionId));
    }
  }

  function reset(): void {
    generation += 1;
    requests.clear();
    notice.value = null;
  }

  return { activate, rowStatus, notice, reset };
}
