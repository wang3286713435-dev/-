// Generated from the backend OpenAPI document. Do not edit by hand.

export const DIRECT_CONVERSATION_STATES = ['AVAILABLE', 'SELF', 'REQUESTER_CHAT_FORBIDDEN', 'TARGET_CHAT_UNAVAILABLE', 'EXTERNAL', 'MEMBER_DISABLED'] as const;
export type DirectConversationState = (typeof DIRECT_CONVERSATION_STATES)[number];

export interface CollaborationProjectMemberDirectoryEntry {
  memberId: number;
  userId: number;
  displayName: string;
  phoneMasked: string | null;
  memberType: string;
  unitId: number | null;
  unitName: string | null;
  roleIds: number[];
  roleNames: string[];
  status: string;
  authVersion: number;
  directConversationState: DirectConversationState;
  directConversationTargetId: string | null;
  isCurrentUser: boolean;
}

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

export const MOBILE_MESSAGING_ERROR_CODES = ['MOBILE_MESSAGING_SESSION_EXPIRED', 'MOBILE_MESSAGING_ACCOUNT_DISABLED', 'MOBILE_MESSAGING_PROJECT_ACCESS_REVOKED', 'MOBILE_MESSAGING_PROJECT_INACTIVE', 'MOBILE_MESSAGING_VIEW_FORBIDDEN', 'MOBILE_MESSAGING_SEND_FORBIDDEN', 'MOBILE_MESSAGING_CONVERSATION_UNAVAILABLE', 'MOBILE_MESSAGING_MEMBER_UNAVAILABLE', 'MOBILE_MESSAGING_RATE_LIMITED', 'MOBILE_MESSAGING_IDEMPOTENCY_CONFLICT', 'MOBILE_MESSAGING_CURSOR_INVALID', 'MOBILE_MESSAGING_NOTIFICATION_UNAVAILABLE'] as const;
export type MobileMessagingErrorCode = (typeof MOBILE_MESSAGING_ERROR_CODES)[number];

export const MOBILE_NOTIFICATION_DELIVERY_STATES = ['DISABLED', 'NOT_BOUND', 'READY', 'UNAVAILABLE'] as const;
export type MobileNotificationDeliveryState = (typeof MOBILE_NOTIFICATION_DELIVERY_STATES)[number];

export interface MobileMessagingProjectSummary {
  projectId: string;
  projectCode: string;
  projectName: string;
}

export interface MobileMessagingInboxItem {
  project: MobileMessagingProjectSummary;
  conversation: ConversationSummary;
}

export interface MobileMessagingInboxResponse {
  items: MobileMessagingInboxItem[];
  nextCursor: string | null;
  incrementalCursor: string | null;
  hasMore: boolean;
}

export interface MobileMessagingProjectUnreadSummary {
  project: MobileMessagingProjectSummary;
  unreadCount: number;
  mentionCount: number;
}

export interface MobileMessagingUnreadSummaryResponse {
  unreadCount: number;
  mentionCount: number;
  projects: MobileMessagingProjectUnreadSummary[];
}

export interface MobileMessagingMentionItem {
  project: MobileMessagingProjectSummary;
  message: Message;
}

export interface MobileMessagingMentionPage {
  items: MobileMessagingMentionItem[];
  olderCursor: string | null;
  incrementalCursor: string | null;
  hasOlder: boolean;
  hasMore: boolean;
}

export interface MobileMessagingNotificationPreferenceRequest {
  enabled: boolean;
}

export interface MobileMessagingNotificationStatus {
  enabled: boolean;
  deliveryState: MobileNotificationDeliveryState;
  reasonCode: string | null;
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
