import { ApiError } from './api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const LOGIN_SESSION_CODES = new Set([
  'COLLABORATION_LOBBY_SESSION_INVALID',
  'COLLABORATION_WEB_SESSION_INVALID',
  'CORE_AUTH_SESSION_EXPIRED'
]);

const WORKSPACE_EXPIRED_CODES = new Set([
  'COLLAB_SESSION_EXPIRED',
  'COLLABORATION_SESSION_INVALID'
]);

/** Only an explicit employee-login session failure permits local login recovery. */
export function requiresCollaborationLogin(error: unknown): boolean {
  return error instanceof ApiError
    && (error.status === 0 || error.status === 401)
    && LOGIN_SESSION_CODES.has(error.code);
}

/** Workspace expiry can recover silently via :enter while the lobby session stays alive. */
export function isRecoverableWorkspaceExpiry(error: unknown): boolean {
  return error instanceof ApiError
    && (error.status === 0 || error.status === 401)
    && WORKSPACE_EXPIRED_CODES.has(error.code);
}

export function buildCollaborationLoginLocation(
  currentPath: unknown
): { name: 'login'; query: { returnTo: string } } {
  const parsed = parseCollaborationReturnTarget(currentPath);
  return {
    name: 'login',
    query: { returnTo: parsed.ok ? parsed.value.path : '/projects' }
  };
}

export type CollaborationReturnTarget = Readonly<{
  path: string;
  projectId: number | null;
}>;

export type CollaborationReturnTargetResult =
  | { ok: true; value: CollaborationReturnTarget }
  | { ok: false; code: 'RETURN_TARGET_INVALID' };

/** This parses a local route, not a URL, credential or project authorization. */
export function parseCollaborationReturnTarget(value: unknown): CollaborationReturnTargetResult {
  if (value === '/projects') {
    return { ok: true, value: { path: value, projectId: null } };
  }
  if (typeof value === 'string' && value.length <= 512) {
    const match = /^\/p\/([1-9]\d*)\/(?:overview|files|team|messages|resources|models|models\/([1-9]\d*)(?:\/viewer\/([1-9]\d*))?|files\/[A-Za-z0-9_-]{1,200}\/model-preview)$/.exec(value);
    const projectId = match ? Number(match[1]) : Number.NaN;
    if (Number.isSafeInteger(projectId) && projectId > 0
      && match?.slice(2).every(id => id === undefined || Number.isSafeInteger(Number(id)))) {
      return { ok: true, value: { path: value, projectId } };
    }
  }
  return { ok: false, code: 'RETURN_TARGET_INVALID' };
}

export type PreparedCollaborationLoginReturn =
  | { ok: true; value: { path: string; workspace: ActiveCollaborationWorkspace | null } }
  | { ok: false; error: { code: 'PROJECT_REENTRY_FAILED'; cause: unknown } };

/** A company login is not itself authority to reuse an old project's binding. */
export async function prepareCollaborationLoginReturn(
  rawTarget: unknown,
  enterProject: (projectId: number) => Promise<ActiveCollaborationWorkspace>
): Promise<PreparedCollaborationLoginReturn> {
  const parsed = parseCollaborationReturnTarget(rawTarget);
  const target = parsed.ok ? parsed.value : { path: '/projects', projectId: null };
  if (target.projectId === null) return { ok: true, value: { path: target.path, workspace: null } };
  try {
    const workspace = await enterProject(target.projectId);
    if (!workspace || workspace.projectId !== target.projectId) {
      throw new ApiError('COLLAB_RESPONSE_INVALID', '服务返回的项目与登录返回目标不一致。');
    }
    if (![workspace.projectName, workspace.roleCode, workspace.roleName, workspace.targetPath]
      .every(value => typeof value === 'string' && value.trim().length > 0)
      || typeof workspace.expiresAt !== 'string'
      || !(Date.parse(workspace.expiresAt) > Date.now())) {
      throw new ApiError('COLLAB_RESPONSE_INVALID', '服务返回的项目会话信息无效，请从项目大厅重新进入。');
    }
    return { ok: true, value: { path: target.path, workspace } };
  } catch (cause) {
    return { ok: false, error: { code: 'PROJECT_REENTRY_FAILED', cause } };
  }
}
