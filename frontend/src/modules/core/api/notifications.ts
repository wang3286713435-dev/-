import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';

export interface NotificationItem {
  id: number;
  notificationCode: string;
  type: string;
  severity: 'INFO' | 'WARNING' | 'CRITICAL';
  title: string;
  message: string;
  sourceModule: string;
  actionLabel: string | null;
  actionUrl: string | null;
  active: boolean;
  read: boolean;
  createdAt: string;
  updatedAt: string;
  readAt: string | null;
  resolvedAt: string | null;
}

export interface NotificationListResponse {
  items: NotificationItem[];
  unreadCount: number;
}

export interface NotificationUnreadCountResponse {
  unreadCount: number;
}

export async function fetchNotifications(params?: { unreadOnly?: boolean; limit?: number }) {
  const { data } = await http.get<ApiResponse<NotificationListResponse>>('/api/core/notifications', {
    params: {
      unreadOnly: params?.unreadOnly ?? false,
      limit: params?.limit ?? 20
    }
  });
  return data.data;
}

export async function fetchNotificationUnreadCount() {
  const { data } = await http.get<ApiResponse<NotificationUnreadCountResponse>>('/api/core/notifications/unread-count');
  return data.data;
}

export async function markNotificationRead(notificationId: number) {
  await http.patch<ApiResponse<void>>(`/api/core/notifications/${notificationId}:read`);
}

export async function markAllNotificationsRead() {
  await http.patch<ApiResponse<void>>('/api/core/notifications:read-all');
}
