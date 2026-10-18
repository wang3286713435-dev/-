import { ApiError } from '@/lib/api';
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
    if (error.code === 'COLLAB_SESSION_STALE') {
      return '权限已变化，请从项目管理平台重新进入。';
    }
    if (/EXPIRED|(?:LAUNCH|TICKET|SESSION).*(?:INVALID|USED)/.test(error.code)) {
      return '该入口或项目会话已失效，请从项目管理平台重新进入。';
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
