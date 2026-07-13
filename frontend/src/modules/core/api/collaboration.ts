import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';
import { validateCollaborationLaunchUrl } from '@/modules/core/utils/collaborationLaunch';

export interface CollaborationLaunchTicket {
  launchUrl: string;
  expiresAt: string;
}

const collaborationOrigin = import.meta.env.VITE_COLLABORATION_ORIGIN
  || 'https://collab.zhuoyusmart.top';

export async function issueCollaborationLaunchTicket(projectId: number, jobId?: number) {
  const { data } = await http.post<ApiResponse<CollaborationLaunchTicket>>(
    `/api/core/projects/${projectId}/collaboration-launch-tickets`,
    {
      target: 'BIM',
      ...(jobId !== undefined ? { jobId } : {})
    }
  );
  const ticket = data.data;
  if (!ticket?.launchUrl || !ticket.expiresAt) {
    throw new Error('协同平台未返回完整的一次性入口');
  }
  return {
    ...ticket,
    launchUrl: validateCollaborationLaunchUrl(ticket.launchUrl, collaborationOrigin).toString()
  };
}
