import type {
  CollaborationCsrfToken,
  CollaborationProjectSession,
  CollaborationProjectSessionInput
} from '@/types/collaboration';
import { ApiError } from './api';

export type {
  CollaborationProjectSession,
  CollaborationProjectSessionInput
} from '@/types/collaboration';

export const ACTIVE_WORKSPACE_SESSION_KEY = 'zhuoyu:collaboration:workspace:active';

export function projectSessionKey(projectId: number): string {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) {
    throw new Error('projectId must be a positive integer');
  }
  return ACTIVE_WORKSPACE_SESSION_KEY;
}

export type CollaborationSessionStorage = Pick<Storage, 'getItem' | 'setItem'> & {
  removeItem?: (key: string) => unknown;
};

let activeCsrf: CollaborationCsrfToken | null = null;

export function setCollaborationCsrf(csrf: CollaborationCsrfToken): void {
  activeCsrf = { ...csrf };
}

export function getCollaborationCsrf(now = Date.now()): CollaborationCsrfToken | null {
  const expiresAt = activeCsrf && typeof activeCsrf.expiresAt === 'string'
    ? Date.parse(activeCsrf.expiresAt)
    : Number.NaN;
  if (
    !activeCsrf
    || typeof activeCsrf.csrfToken !== 'string'
    || activeCsrf.csrfToken.length === 0
    || !Number.isFinite(expiresAt)
    || expiresAt <= now
  ) {
    activeCsrf = null;
    return null;
  }
  return { ...activeCsrf };
}

export function clearCollaborationCsrf(): void {
  activeCsrf = null;
}

export function clearActiveProjectSession(storage: CollaborationSessionStorage): void {
  storage.removeItem?.(ACTIVE_WORKSPACE_SESSION_KEY);
}

const INVALID_WORKSPACE_CODES = new Set([
  'COLLABORATION_SESSION_INVALID',
  'COLLABORATION_LOBBY_SESSION_INVALID',
  'COLLABORATION_WEB_SESSION_INVALID',
  'COLLAB_SESSION_EXPIRED',
  'COLLAB_SESSION_STALE',
  'COLLAB_PROJECT_CONTEXT_MISMATCH',
  'COLLAB_VIEWER_CONTEXT_MISMATCH'
]);

export function isWorkspaceSessionInvalid(error: unknown): boolean {
  return error instanceof ApiError && INVALID_WORKSPACE_CODES.has(error.code);
}

export function saveProjectSession(
  storage: CollaborationSessionStorage,
  session: CollaborationProjectSessionInput
): void {
  storage.setItem(projectSessionKey(session.projectId), JSON.stringify({
    projectId: session.projectId,
    expiresAt: session.expiresAt,
    projectName: session.projectName,
    roleCode: session.roleCode,
    roleName: session.roleName,
    targetPath: session.targetPath
  }));
}

export function readProjectSession(
  storage: CollaborationSessionStorage,
  projectId: number,
  now = Date.now()
): CollaborationProjectSession | null {
  const key = projectSessionKey(projectId);
  const serialized = storage.getItem(key);
  if (!serialized) return null;

  try {
    const value = JSON.parse(serialized) as Partial<CollaborationProjectSession>;
    const valid =
      value.projectId === projectId &&
      typeof value.projectName === 'string' &&
      typeof value.roleCode === 'string' &&
      typeof value.roleName === 'string' &&
      typeof value.targetPath === 'string' &&
      typeof value.expiresAt === 'string' &&
      Date.parse(value.expiresAt) > now;
    if (!valid) {
      storage.removeItem?.(key);
      return null;
    }
    const workspace: CollaborationProjectSession = {
      projectId: value.projectId as number,
      projectName: value.projectName as string,
      roleCode: value.roleCode as string,
      roleName: value.roleName as string,
      targetPath: value.targetPath as string,
      expiresAt: value.expiresAt as string
    };
    storage.setItem(key, JSON.stringify(workspace));
    return workspace;
  } catch {
    storage.removeItem?.(key);
    return null;
  }
}
