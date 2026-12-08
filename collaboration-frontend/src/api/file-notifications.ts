import { z } from 'zod';
import { collaborationRequest } from './client';

const notificationId = z.string().regex(/^[1-9]\d{0,18}$/);
const unreadCount = z.number().int().nonnegative().max(Number.MAX_SAFE_INTEGER);
const notification = z.object({
  id: notificationId,
  title: z.string(),
  message: z.string(),
  createdAt: z.string().datetime({ offset: true }),
  readAt: z.string().datetime({ offset: true }).nullable()
});
const inbox = z.object({ items: z.array(notification), unreadCount });
export type FileNotification = z.infer<typeof notification>;

function inboxPath(projectId: number): string {
  if (!Number.isSafeInteger(projectId) || projectId < 1) throw new Error('项目编号无效');
  return `/api/collaboration/projects/${projectId}/files-v2/notifications`;
}

export function createFileNotificationsApi(fetcher: typeof fetch = globalThis.fetch) {
  return {
    async count(projectId: number, signal: AbortSignal): Promise<number> {
      const result = await collaborationRequest<unknown>(inboxPath(projectId) + '/unread-count', { signal }, fetcher);
      return z.object({ unreadCount }).parse(result).unreadCount;
    },
    async list(projectId: number, unreadOnly: boolean, signal: AbortSignal) {
      const path = inboxPath(projectId) + '?limit=20' + (unreadOnly ? '&unreadOnly=true' : '');
      return inbox.parse(await collaborationRequest<unknown>(path, { signal }, fetcher));
    },
    async markRead(projectId: number, id: string, signal: AbortSignal): Promise<void> {
      const path = inboxPath(projectId) + '/' + notificationId.parse(id) + ':read';
      await collaborationRequest<null>(path, { method: 'PATCH', csrf: 'required', signal }, fetcher);
    }
  };
}
