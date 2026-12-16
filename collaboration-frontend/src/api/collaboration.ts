import { ApiError } from '@/lib/api';
import {
  isRecoverableWorkspaceExpiry,
  requiresCollaborationLogin
} from '@/lib/collaboration-login-recovery';
import { collaborationRequest } from './client';
import { exchangeLaunchId as exchangeLaunchIdRequest } from './auth';
import type { CollaborationProjectSession } from '@/lib/session';
import type {
  CollaborationProjectContext,
  ProjectInvitationResult,
  ViewerSessionBootstrap
} from '@/types/collaboration';

export type {
  CollaborationProjectContext,
  ProjectInvitationResult,
  ProjectReadyModel,
  ViewerSessionBootstrap
} from '@/types/collaboration';

export async function exchangeLaunchId(launchId: string): Promise<CollaborationProjectSession> {
  const workspace = await exchangeLaunchIdRequest(launchId);
  return {
    projectId: workspace.projectId,
    projectName: workspace.projectName,
    roleCode: workspace.roleCode,
    roleName: workspace.roleName,
    targetPath: workspace.targetPath,
    expiresAt: workspace.expiresAt
  };
}

export function fetchProjectContext(
  projectId: number
): Promise<CollaborationProjectContext> {
  return collaborationRequest(
    `/api/collaboration/projects/${projectId}/context`
  );
}

export function createViewerSession(
  projectId: number,
  jobId: number
): Promise<ViewerSessionBootstrap> {
  return collaborationRequest(`/api/collaboration/projects/${projectId}/viewer-sessions`, {
    method: 'POST',
    body: { jobId }
  });
}

export function createProjectInvitation(
  projectId: number,
  jobId: number,
  phone: string
): Promise<ProjectInvitationResult> {
  return collaborationRequest(`/api/collaboration/projects/${projectId}/invitations`, {
    method: 'POST',
    body: {
      phoneNumber: phone,
      provider: 'WECHAT_MINIPROGRAM',
      target: 'BIM',
      jobId
    }
  });
}

export function friendlyCollaborationError(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status >= 500) {
      return '协同服务暂时不可用，请稍后重试。';
    }
    if (error.status === 403) {
      return '你无权执行此操作，如有疑问请联系管理员。';
    }
    if (requiresCollaborationLogin(error)) {
      return '登录状态已失效，请在协同平台重新登录。';
    }
    if (isRecoverableWorkspaceExpiry(error)) {
      return '项目工作区会话已过期，请重新进入项目。';
    }
    if (error.code === 'COLLAB_SESSION_STALE') {
      return '项目成员或权限已变化，请在项目大厅重新进入。';
    }
    if (/FORBIDDEN|MEMBER|ACCESS|REMOVED/.test(error.code)) {
      return '你已无权访问该项目，如有疑问请联系项目负责人。';
    }
    return error.message || '协同服务暂时不可用。';
  }
  if (error instanceof TypeError) {
    return '网络连接失败，请检查网络后重试。';
  }
  return error instanceof Error ? error.message : '协同服务暂时不可用。';
}
