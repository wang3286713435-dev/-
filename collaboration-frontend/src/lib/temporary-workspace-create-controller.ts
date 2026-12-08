import type { TemporaryWorkspace, TemporaryWorkspaceCapabilities, TemporaryWorkspaceCreateResult } from '@zhuoyu/platform-contracts';
import type { TemporaryWorkspaceResult } from '@/api/temporary-workspaces';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

export function canCreateTemporaryWorkspace(value: TemporaryWorkspaceCapabilities | null): boolean {
  return value?.identity === 'SUPER_ADMIN' && value.canCreateTemporaryWorkspace === true;
}

interface TemporaryWorkspaceCreatePort {
  create(input: { name: string; idempotencyKey: string }): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>>;
  enter(projectId: number): Promise<ActiveCollaborationWorkspace>;
  createIdempotencyKey(): string;
}

export type TemporaryWorkspaceCreateOutcome =
  | { kind: 'entered'; workspace: ActiveCollaborationWorkspace }
  | { kind: 'create-failed'; error: Extract<TemporaryWorkspaceResult<never>, { ok: false }>['error'] }
  | { kind: 'enter-failed'; projectId: number; cause: unknown }
  | { kind: 'ignored' | 'stale' };

export interface TemporaryWorkspaceCreateState {
  isOpen: boolean;
  busy: boolean;
  errorMessage: string;
  createdWorkspace: TemporaryWorkspace | null;
}

export function createTemporaryWorkspaceCreateController(port: TemporaryWorkspaceCreatePort) {
  let state: TemporaryWorkspaceCreateState = { isOpen: false, busy: false, errorMessage: '', createdWorkspace: null };
  let intent: { name: string; key: string } | null = null;
  let generation = 0;
  return {
    get state(): Readonly<TemporaryWorkspaceCreateState> { return { ...state }; },
    begin(): boolean {
      if (state.busy) return false;
      generation++;
      intent = null;
      state = { isOpen: true, busy: false, errorMessage: '', createdWorkspace: null };
      return true;
    },
    async submit(rawName: string): Promise<TemporaryWorkspaceCreateOutcome> {
      const requestGeneration = generation;
      const name = rawName.trim();
      if (!state.isOpen || state.busy || !name) return { kind: 'ignored' };
      if (intent?.name !== name) {
        intent = { name, key: port.createIdempotencyKey() };
        state = { ...state, createdWorkspace: null };
      }
      state = { ...state, busy: true, errorMessage: '' };
      let createdWorkspace = state.createdWorkspace;
      if (!createdWorkspace) {
        const created = await port.create({ name, idempotencyKey: intent.key });
        if (requestGeneration !== generation) return { kind: 'stale' };
        if (!created.ok) {
          state = { ...state, busy: false, errorMessage: created.error.message };
          return { kind: 'create-failed', error: created.error };
        }
        createdWorkspace = { ...created.value.workspace };
        state = { ...state, createdWorkspace };
      }
      const projectId = createdWorkspace.projectId;
      try {
        const workspace = await port.enter(projectId);
        if (requestGeneration !== generation) return { kind: 'stale' };
        if (!workspace || workspace.projectId !== projectId
          || ![workspace.projectName, workspace.roleCode, workspace.roleName, workspace.targetPath]
            .every((value) => typeof value === 'string' && value.trim())
          || typeof workspace.expiresAt !== 'string' || !(Date.parse(workspace.expiresAt) > Date.now())) {
          throw new Error('服务返回的项目会话与新建项目不一致。');
        }
        state = { ...state, busy: false };
        return { kind: 'entered', workspace };
      } catch (cause) {
        if (requestGeneration !== generation) return { kind: 'stale' };
        state = { ...state, busy: false, errorMessage: '项目已创建，但进入失败。请刷新项目列表后重新进入。' };
        return { kind: 'enter-failed', projectId, cause };
      }
    },
    dispose(): void {
      generation++;
      intent = null;
      state = { isOpen: false, busy: false, errorMessage: '', createdWorkspace: null };
    }
  };
}
