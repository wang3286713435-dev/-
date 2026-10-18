/**
 * Gate B messaging types come only from the backend-generated platform contract.
 * This file is a compatibility barrel for collaboration-frontend imports.
 */
export type {
  ConversationListResponse,
  ConversationSummary,
  DirectConversationRequest,
  DirectConversationResponse,
  MemberSummary,
  MentionCandidateListResponse,
  MentionPage,
  Message,
  MessagePage,
  ReadPositionRequest,
  ReadPositionResponse,
  UnreadSummaryResponse,
  SendMessageRequest,
  SendMessageResponse
} from '@zhuoyu/platform-contracts';

import type {
  ConversationListResponse,
  ConversationSummary,
  DirectConversationRequest,
  MemberSummary,
  MentionCandidateListResponse,
  MentionPage,
  Message,
  MessagePage,
  ReadPositionRequest,
  ReadPositionResponse,
  UnreadSummaryResponse,
  SendMessageRequest,
  SendMessageResponse
} from '@zhuoyu/platform-contracts';

export type CollaborationConversationType = ConversationSummary['type'];
export type CollaborationConversationSummary = ConversationSummary;
export type CollaborationConversationList = ConversationListResponse;
export type CollaborationMessage = Message;
export type CollaborationMessagePage = MessagePage;
export type CollaborationMessageMention = MemberSummary;
export type CollaborationMentionCandidate = MemberSummary;
export type CollaborationMentionCandidateList = MentionCandidateListResponse;
export type CollaborationMentionInboxPage = MentionPage;
export type SendCollaborationMessageRequest = SendMessageRequest;
export type SendCollaborationMessageResult = SendMessageResponse;
export type MarkConversationReadRequest = ReadPositionRequest;
export type CollaborationReadPosition = ReadPositionResponse;
export type CollaborationUnreadSummary = UnreadSummaryResponse;
export type StartDirectConversationRequest = DirectConversationRequest;
