// Generated from the backend OpenAPI document. Do not edit by hand.

export const COLLABORATION_MESSAGE_TYPES = ['TEXT'] as const;
export type CollaborationMessageType = (typeof COLLABORATION_MESSAGE_TYPES)[number];

export const COLLABORATION_CONVERSATION_TYPES = ['PROJECT_DISCUSSION', 'DIRECT'] as const;
export type CollaborationConversationType = (typeof COLLABORATION_CONVERSATION_TYPES)[number];

export interface MemberSummary {
  memberId: string;
  displayName: string;
}

export interface Message {
  messageId: string;
  conversationId: string;
  sender: MemberSummary;
  type: CollaborationMessageType;
  text: string;
  sequence: string;
  mentionedMemberIds: string[];
  createdAt: string;
}

export interface ConversationSummary {
  conversationId: string;
  type: CollaborationConversationType;
  title: string;
  counterpart: MemberSummary | null;
  lastMessage: Message | null;
  unreadCount: number;
  mentionCount: number;
  lastSequence: string;
}

export interface ConversationListResponse {
  projectId: number;
  items: ConversationSummary[];
  nextCursor: string | null;
  incrementalCursor: string | null;
  hasMore: boolean;
}

export interface DirectConversationRequest {
  memberId: string;
}

export interface DirectConversationResponse {
  projectId: number;
  conversation: ConversationSummary;
}

export interface SendMessageRequest {
  clientMessageKey: string;
  type: 'TEXT';
  text: string;
  mentionedMemberIds: string[];
}

export interface SendMessageResponse {
  projectId: number;
  conversationId: string;
  clientMessageKey: string;
  deduplicated: boolean;
  message: Message;
}

export interface MessagePage {
  projectId: number;
  conversationId: string;
  items: Message[];
  olderCursor: string | null;
  incrementalCursor: string | null;
  hasOlder: boolean;
  hasMore: boolean;
}

export interface ReadPositionRequest {
  lastReadMessageId: string;
}

export interface ReadPositionResponse {
  projectId: number;
  conversationId: string;
  lastReadMessageId: string;
  lastReadSequence: string;
  readAt: string;
}

export interface UnreadSummaryResponse {
  projectId: number;
  unreadCount: number;
  mentionCount: number;
}

export interface MentionPage {
  projectId: number;
  items: Message[];
  olderCursor: string | null;
  incrementalCursor: string | null;
  hasOlder: boolean;
  hasMore: boolean;
}

export interface MentionCandidateListResponse {
  projectId: number;
  items: MemberSummary[];
}

export interface AuditTarget {
  type: string;
  id: string;
}

export interface AuditEvent {
  traceId: string | null;
  actor: string;
  action: string;
  result: string;
  target: AuditTarget;
  occurredAt: string;
}

export interface AuditEventPage {
  projectId: number;
  items: AuditEvent[];
  nextCursor: string | null;
  hasMore: boolean;
}
