import type { TemporaryWorkspaceEmployee } from '@zhuoyu/platform-contracts';
import type { TemporaryWorkspaceApi, TemporaryWorkspaceError, TemporaryWorkspaceResult } from '@/api/temporary-workspaces';

export function createTemporaryWorkspaceMembersController(
  port: Pick<TemporaryWorkspaceApi, 'members' | 'candidates' | 'setMember'>
) {
  let generation = 0;
  let searchVersion = 0;
  const state = {
    projectId: null as number | null,
    canManage: false,
    loading: false,
    ready: false,
    error: null as TemporaryWorkspaceError | null,
    members: [] as TemporaryWorkspaceEmployee[],
    candidates: [] as TemporaryWorkspaceEmployee[],
    searching: false,
    query: '',
    mutatingUserId: null as number | null
  };
  return {
    get state() { return state; },
    async openProject(projectId: number, canManage: boolean): Promise<boolean> {
      const requestGeneration = ++generation;
      searchVersion += 1;
      state.projectId = projectId;
      state.canManage = canManage;
      state.loading = true;
      state.ready = false;
      state.error = null;
      state.members = [];
      state.candidates = [];
      state.searching = false;
      state.query = '';
      state.mutatingUserId = null;
      const result = await invoke(() => port.members(projectId));
      if (requestGeneration !== generation) return false;
      if (result.ok) {
        state.members = result.value;
        state.ready = true;
      } else state.error = result.error;
      state.loading = false;
      return true;
    },
    async search(query: string): Promise<boolean> {
      if (!state.canManage || !state.ready || state.loading || state.projectId === null || state.mutatingUserId !== null) return false;
      const requestGeneration = generation;
      const requestVersion = ++searchVersion;
      state.query = query.trim();
      state.searching = true;
      state.candidates = [];
      state.error = null;
      const queryValue = state.query;
      const result = await invoke(() => port.candidates({ query: queryValue, limit: 30 }));
      if (requestGeneration !== generation || requestVersion !== searchVersion) return false;
      if (result.ok) {
        const assigned = new Set(state.members.map((member) => member.userId));
        state.candidates = result.value.filter((employee) => !assigned.has(employee.userId));
      } else state.error = result.error;
      state.searching = false;
      return true;
    },
    async assign(userId: number): Promise<boolean> {
      const projectId = state.projectId;
      if (!state.canManage || !state.ready || state.loading || projectId === null || state.mutatingUserId !== null
        || state.members.some((member) => member.userId === userId)
        || !state.candidates.some((employee) => employee.userId === userId)) return false;
      state.mutatingUserId = userId;
      const requestGeneration = generation;
      searchVersion += 1;
      state.searching = false;
      state.error = null;
      const result = await invoke(() => port.setMember({ projectId, userId, assigned: true }));
      if (requestGeneration !== generation) return false;
      if (result.ok) {
        state.members = result.value;
        const assigned = new Set(state.members.map((member) => member.userId));
        state.candidates = state.candidates.filter((employee) => !assigned.has(employee.userId));
      } else state.error = result.error;
      state.mutatingUserId = null;
      return true;
    },
    async remove(userId: number): Promise<boolean> {
      const projectId = state.projectId;
      if (!state.canManage || !state.ready || state.loading || projectId === null || state.mutatingUserId !== null
        || !state.members.some((member) => member.userId === userId)) return false;
      state.mutatingUserId = userId;
      const requestGeneration = generation;
      searchVersion += 1;
      state.searching = false;
      state.error = null;
      const result = await invoke(() => port.setMember({ projectId, userId, assigned: false }));
      if (requestGeneration !== generation) return false;
      if (result.ok) state.members = result.value;
      else state.error = result.error;
      state.mutatingUserId = null;
      return true;
    },
    closeCandidates(): void {
      searchVersion += 1;
      state.searching = false;
      state.query = '';
      state.candidates = [];
      state.error = null;
    },
    dispose(): void {
      generation += 1;
      searchVersion += 1;
      state.projectId = null;
      state.canManage = false;
      state.loading = false;
      state.ready = false;
      state.error = null;
      state.members = [];
      state.candidates = [];
      state.searching = false;
      state.query = '';
      state.mutatingUserId = null;
    }
  };
}

async function invoke<T>(work: () => Promise<TemporaryWorkspaceResult<T>>): Promise<TemporaryWorkspaceResult<T>> {
  try {
    return await work();
  } catch {
    return { ok: false, error: { code: 'UNAVAILABLE', message: '成员服务暂时不可用，请重试。', recoverable: true } };
  }
}

export type TemporaryWorkspaceMembersState = ReturnType<typeof createTemporaryWorkspaceMembersController>['state'];
