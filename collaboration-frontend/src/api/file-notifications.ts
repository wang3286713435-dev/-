import { z } from 'zod';
import {
  collaborationFileNotificationReadPath,
  collaborationFileNotificationsPath,
  collaborationFileNotificationsUnreadCountPath,
  type CollaborationFileNotificationItem,
  type CollaborationFileNotificationPage,
  type CollaborationFileNotificationUnreadCount
} from '@zhuoyu/platform-contracts';
import { collaborationRequest } from './client';

const notificationId = z.string().regex(/^[1-9]\d{0,18}$/);
const unreadCount = z.number().int().nonnegative().max(Number.MAX_SAFE_INTEGER);
const notification = z.object({
  id: notificationId,
  title: z.string(),
  message: z.string(),
  createdAt: z.string().datetime({ offset: true }),
  readAt: z.string().datetime({ offset: true }).nullable()
}) satisfies z.ZodType<CollaborationFileNotificationItem>;
const inbox = z.object({
  items: z.array(notification),
  unreadCount
}) satisfies z.ZodType<CollaborationFileNotificationPage>;
const unreadCountResponse = z.object({
  unreadCount
}) satisfies z.ZodType<CollaborationFileNotificationUnreadCount>;
export type FileNotification = CollaborationFileNotificationItem;

function validProjectId(projectId: number): string {
  if (!Number.isSafeInteger(projectId) || projectId < 1) throw new Error('项目编号无效');
  return String(projectId);
}

export function createFileNotificationsApi(fetcher: typeof fetch = globalThis.fetch) {
  return {
    async count(projectId: number, signal: AbortSignal): Promise<number> {
      const result = await collaborationRequest<unknown>(
        collaborationFileNotificationsUnreadCountPath(validProjectId(projectId)),
        { signal },
        fetcher
      );
      return unreadCountResponse.parse(result).unreadCount;
    },
    async list(projectId: number, unreadOnly: boolean, signal: AbortSignal): Promise<CollaborationFileNotificationPage> {
      const path = collaborationFileNotificationsPath(validProjectId(projectId))
        + '?limit=20'
        + (unreadOnly ? '&unreadOnly=true' : '');
      return inbox.parse(await collaborationRequest<unknown>(path, { signal }, fetcher));
    },
    async markRead(projectId: number, id: string, signal: AbortSignal): Promise<void> {
      const path = collaborationFileNotificationReadPath(validProjectId(projectId), notificationId.parse(id));
      await collaborationRequest<null>(path, { method: 'PATCH', csrf: 'required', signal }, fetcher);
    }
  };
}
