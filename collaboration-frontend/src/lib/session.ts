import type {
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

type SessionStorageLike = Pick<Storage, 'getItem' | 'setItem'> & {
  removeItem?: (key: string) => unknown;
};

export function clearActiveProjectSession(storage: SessionStorageLike): void {
  storage.removeItem?.(ACTIVE_WORKSPACE_SESSION_KEY);
}

const INVALID_WORKSPACE_CODES = new Set([
  'COLLABORATION_SESSION_INVALID',
  'COLLAB_SESSION_EXPIRED',
  'COLLAB_SESSION_STALE',
  'COLLAB_PROJECT_CONTEXT_MISMATCH',
  'COLLAB_VIEWER_CONTEXT_MISMATCH'
]);

export function isWorkspaceSessionInvalid(error: unknown): boolean {
  return error instanceof ApiError && INVALID_WORKSPACE_CODES.has(error.code);
}

export function activeProjectSessionWasReplaced(
  storage: SessionStorageLike,
  expected: Pick<CollaborationProjectSession, 'projectId' | 'token'>
): boolean {
  const serialized = storage.getItem(ACTIVE_WORKSPACE_SESSION_KEY);
  if (!serialized) return false;

  try {
    const value = JSON.parse(serialized) as Partial<CollaborationProjectSession>;
    return value.projectId !== expected.projectId || value.token !== expected.token;
  } catch {
    return false;
  }
}

export function saveProjectSession(
  storage: SessionStorageLike,
  session: CollaborationProjectSessionInput
): void {
  const token = session.token || session.sessionToken || '';
  storage.setItem(projectSessionKey(session.projectId), JSON.stringify({
    projectId: session.projectId,
    token,
    expiresAt: session.expiresAt,
    projectName: session.projectName,
    roleCode: session.roleCode,
    roleName: session.roleName,
    targetPath: session.targetPath
  }));
}

export function readProjectSession(
  storage: SessionStorageLike,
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
      typeof value.token === 'string' &&
      value.token.length > 0 &&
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
    return {
      ...(value as Omit<CollaborationProjectSession, 'sessionToken'>),
      sessionToken: value.token as string
    };
  } catch {
    storage.removeItem?.(key);
    return null;
  }
}
