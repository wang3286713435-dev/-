import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';

export type CollaborationConversationType = 'PROJECT_DISCUSSION' | 'DIRECT';

export interface MessageMemberSummary {
  memberId: string;
  displayName: string;
}

export interface MessageSummary {
  messageId: string;
  conversationId: string;
  sender: MessageMemberSummary;
  type: 'TEXT';
  text: string;
  sequence: string;
  mentionedMemberIds: string[];
  createdAt: string;
}

export interface ConversationSummary {
  conversationId: string;
  type: CollaborationConversationType;
  title: string;
  counterpart: MessageMemberSummary | null;
  lastMessage: MessageSummary | null;
  unreadCount: number;
  mentionCount: number;
  lastSequence: string;
}

export interface CrossProjectMessageItem {
  project: {
    projectId: number;
    projectCode: string;
    projectName: string;
  };
  conversation: ConversationSummary;
}

export interface CrossProjectMessageInbox {
  items: CrossProjectMessageItem[];
  nextCursor: string | null;
  hasMore: boolean;
}

export interface CrossProjectMessageUnreadSummary {
  unreadCount: number;
  mentionCount: number;
}

export async function fetchCrossProjectMessages(params?: {
  cursor?: string | null;
  limit?: number;
}) {
  const limit = Math.min(Math.max(Math.trunc(params?.limit ?? 20), 1), 100);
  const { data } = await http.get<ApiResponse<CrossProjectMessageInbox>>(
    '/api/core/collaboration/messages/inbox',
    {
      params: {
        cursor: params?.cursor || undefined,
        limit
      }
    }
  );
  return data.data;
}

export async function fetchCrossProjectMessageUnreadSummary() {
  const { data } = await http.get<ApiResponse<CrossProjectMessageUnreadSummary>>(
    '/api/core/collaboration/messages/unread-summary'
  );
  return data.data;
}
