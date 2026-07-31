import { collaborationRequest } from './client';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  CollaborationConversationList,
  DirectConversationResponse,
  CollaborationMentionCandidateList,
  CollaborationMentionInboxPage,
  CollaborationMessagePage,
  CollaborationReadPosition,
  CollaborationUnreadSummary,
  MarkConversationReadRequest,
  SendCollaborationMessageRequest,
  SendCollaborationMessageResult,
  StartDirectConversationRequest
} from '@/types/messages';

function projectMessagePath(
  workspace: ActiveCollaborationWorkspace,
  resource: string
): string {
  return `/api/collaboration/projects/${workspace.projectId}/${resource}`;
}

export function listProjectConversations(
  workspace: ActiveCollaborationWorkspace,
  options: {
    cursor?: string | null;
    afterCursor?: string | null;
    limit?: number;
    signal?: AbortSignal;
  } = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationConversationList> {
  if (options.cursor && options.afterCursor) {
    throw new Error('会话历史与增量不能同时查询');
  }
  const limit = normalizeLimit(options.limit, '会话分页大小无效');
  const query = new URLSearchParams();
  if (options.cursor) query.set('cursor', options.cursor);
  if (options.afterCursor) query.set('afterCursor', options.afterCursor);
  query.set('limit', String(limit));
  return collaborationRequest(
    projectMessagePath(workspace, `conversations?${query.toString()}`),
    { signal: options.signal },
    fetcher
  );
}

export function startDirectConversation(
  workspace: ActiveCollaborationWorkspace,
  request: StartDirectConversationRequest,
  options: { signal?: AbortSignal } = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<DirectConversationResponse> {
  return collaborationRequest(
    projectMessagePath(workspace, 'direct-conversations'),
    {
      method: 'POST',
      body: { memberId: requireOpaqueId(request.memberId, '成员标识无效') },
      signal: options.signal
    },
    fetcher
  );
}

export function getUnreadSummary(
  workspace: ActiveCollaborationWorkspace,
  options: { signal?: AbortSignal } = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationUnreadSummary> {
  return collaborationRequest(
    projectMessagePath(workspace, 'unread-summary'),
    { signal: options.signal },
    fetcher
  );
}

export type ListConversationMessagesOptions = {
  beforeCursor: string | null;
  afterCursor: string | null;
  limit?: number;
  signal?: AbortSignal;
};

export function listConversationMessages(
  workspace: ActiveCollaborationWorkspace,
  conversationId: string,
  options: ListConversationMessagesOptions,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationMessagePage> {
  const normalizedConversationId = requireOpaqueId(conversationId, '会话标识无效');
  if (options.beforeCursor && options.afterCursor) {
    throw new Error('历史消息与增量消息不能同时查询');
  }
  const limit = normalizeLimit(options.limit, '消息分页大小无效');
  const query = new URLSearchParams();
  if (options.beforeCursor) query.set('beforeCursor', options.beforeCursor);
  if (options.afterCursor) query.set('afterCursor', options.afterCursor);
  query.set('limit', String(limit));
  return collaborationRequest(
    projectMessagePath(
      workspace,
      `conversations/${normalizedConversationId}/messages?${query.toString()}`
    ),
    { signal: options.signal },
    fetcher
  );
}

export function sendConversationMessage(
  workspace: ActiveCollaborationWorkspace,
  conversationId: string,
  request: SendCollaborationMessageRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<SendCollaborationMessageResult> {
  const normalizedConversationId = requireOpaqueId(conversationId, '会话标识无效');
  const text = request.text.trim();
  if (!text || text.length > 4_000 || request.type !== 'TEXT') {
    throw new Error('消息内容无效');
  }
  const mentionedMemberIds = [...new Set(
    request.mentionedMemberIds.map((memberId) => requireOpaqueId(memberId, '成员标识无效'))
  )];
  return collaborationRequest(
    projectMessagePath(
      workspace,
      `conversations/${normalizedConversationId}/messages`
    ),
    {
      method: 'POST',
      body: {
        clientMessageKey: requireOpaqueId(
          request.clientMessageKey,
          '消息请求标识无效'
        ),
        type: 'TEXT',
        text,
        mentionedMemberIds
      }
    },
    fetcher
  );
}

export function markConversationRead(
  workspace: ActiveCollaborationWorkspace,
  conversationId: string,
  request: MarkConversationReadRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationReadPosition> {
  const normalizedConversationId = requireOpaqueId(conversationId, '会话标识无效');
  return collaborationRequest(
    projectMessagePath(
      workspace,
      `conversations/${normalizedConversationId}/read-position`
    ),
    {
      method: 'PUT',
      body: {
        lastReadMessageId: requireOpaqueId(
          request.lastReadMessageId,
          '消息标识无效'
        )
      }
    },
    fetcher
  );
}

export type ListMentionCandidatesOptions = {
  query?: string;
  limit?: number;
  signal?: AbortSignal;
};

export function listMentionCandidates(
  workspace: ActiveCollaborationWorkspace,
  options: ListMentionCandidatesOptions = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationMentionCandidateList> {
  const limit = normalizeLimit(options.limit, '成员分页大小无效');
  const query = new URLSearchParams();
  if (options.query?.trim()) query.set('query', options.query.trim());
  query.set('limit', String(limit));
  return collaborationRequest(
    projectMessagePath(workspace, `mention-candidates?${query.toString()}`),
    { signal: options.signal },
    fetcher
  );
}

export type ListMyMentionsOptions = {
  beforeCursor?: string | null;
  afterCursor?: string | null;
  limit?: number;
  signal?: AbortSignal;
};

export function listMyMentions(
  workspace: ActiveCollaborationWorkspace,
  options: ListMyMentionsOptions = {},
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationMentionInboxPage> {
  if (options.beforeCursor && options.afterCursor) {
    throw new Error('提及历史与增量不能同时查询');
  }
  const limit = normalizeLimit(options.limit, '提及消息分页大小无效');
  const query = new URLSearchParams();
  if (options.beforeCursor) query.set('beforeCursor', options.beforeCursor);
  if (options.afterCursor) query.set('afterCursor', options.afterCursor);
  query.set('limit', String(limit));
  return collaborationRequest(
    projectMessagePath(workspace, `mentions/me?${query.toString()}`),
    { signal: options.signal },
    fetcher
  );
}

function normalizeLimit(value: number | undefined, message: string): number {
  const limit = value ?? 30;
  if (!Number.isInteger(limit) || limit < 1 || limit > 50) {
    throw new Error(message);
  }
  return limit;
}

function requireOpaqueId(value: string, message: string): string {
  const normalized = value.trim();
  if (!/^[A-Za-z0-9_-]{8,160}$/.test(normalized)) throw new Error(message);
  return normalized;
}
