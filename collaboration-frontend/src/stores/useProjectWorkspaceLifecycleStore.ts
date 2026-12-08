import { readonly, shallowRef } from 'vue';

import type {
  CollaborationProjectContext,
  CollaborationProjectSession
} from '@/types/collaboration';

export type ProjectWorkspaceLifecycle = {
  projectId: number;
  sessionKey: string;
  permissions: readonly string[];
  workspace: CollaborationProjectSession;
};

export function createProjectWorkspaceLifecycleStore() {
  const active = shallowRef<ProjectWorkspaceLifecycle | null>(null);
  let generation = 0;

  function begin(): number {
    generation += 1;
    active.value = null;
    return generation;
  }

  function publish(
    expectedGeneration: number,
    workspace: CollaborationProjectSession,
    context: CollaborationProjectContext
  ): void {
    if (expectedGeneration !== generation || workspace.projectId !== context.projectId) return;
    active.value = {
      projectId: workspace.projectId,
      sessionKey: [
        workspace.projectId,
        workspace.roleCode,
        `generation-${expectedGeneration}`
      ].map(encodeURIComponent).join(':'),
      permissions: Object.freeze([...(context.permissions ?? [])]),
      workspace: Object.freeze({ ...workspace })
    };
  }

  function release(expectedGeneration: number): void {
    if (expectedGeneration !== generation) return;
    generation += 1;
    active.value = null;
  }

  return { active: readonly(active), begin, publish, release };
}

export const projectWorkspaceLifecycleStore = createProjectWorkspaceLifecycleStore();
