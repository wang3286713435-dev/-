import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';
import { validateCollaborationLaunchUrl } from '@/modules/core/utils/collaborationLaunch';

export interface CollaborationLaunchTicket {
  launchUrl: string;
  expiresAt: string;
}

const collaborationOrigin = import.meta.env.VITE_COLLABORATION_ORIGIN
  || 'https://collab.zhuoyusmart.top';

export async function issueCollaborationLaunchTicket(projectId: number) {
  const { data } = await http.post<ApiResponse<CollaborationLaunchTicket>>(
    `/api/core/projects/${projectId}/collaboration-launch-tickets`,
    {
      target: 'HOME'
    }
  );
  const ticket = data.data;
  if (!ticket?.launchUrl || !ticket.expiresAt) {
    throw new Error('协同平台未返回完整的一次性入口');
  }
  return {
    ...ticket,
    launchUrl: validateCollaborationLaunchUrl(
      ticket.launchUrl,
      collaborationOrigin,
      import.meta.env.DEV
    ).toString()
  };
}

export async function issueCollaborationMessageLaunchTicket(
  projectId: number,
  conversationId: string
) {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) {
    throw new Error('消息所属项目无效');
  }
  const normalizedConversationId = conversationId.trim();
  if (!/^cnv_[0-9a-f]{32}$/.test(normalizedConversationId)) {
    throw new Error('消息会话标识无效');
  }
  const { data } = await http.post<ApiResponse<CollaborationLaunchTicket>>(
    `/api/core/projects/${projectId}/collaboration-launch-tickets`,
    {
      target: 'MESSAGES',
      conversationId: normalizedConversationId
    }
  );
  const ticket = data.data;
  if (!ticket?.launchUrl || !ticket.expiresAt) {
    throw new Error('协同平台未返回完整的一次性消息入口');
  }
  return {
    ...ticket,
    launchUrl: validateCollaborationLaunchUrl(
      ticket.launchUrl,
      collaborationOrigin,
      import.meta.env.DEV
    ).toString()
  };
}
