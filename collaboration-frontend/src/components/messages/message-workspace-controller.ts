import type {
  CollaborationConversationList,
  CollaborationConversationSummary,
  CollaborationMessage,
  CollaborationMessagePage
} from '@/types/messages';

export type ReadMessagesRequest = {
  projectId: number;
  conversationId: string;
  beforeCursor: string | null;
  afterCursor: string | null;
  signal?: AbortSignal;
};

export type ReadConversationsRequest = {
  projectId: number;
  cursor: string | null;
  afterCursor: string | null;
  signal?: AbortSignal;
};

export type MessageWorkspacePort = {
  readConversations(request: ReadConversationsRequest): Promise<CollaborationConversationList>;
  readMessages(request: ReadMessagesRequest): Promise<CollaborationMessagePage>;
};

export type MessageWorkspaceState = {
  projectId: number | null;
  generation: number;
  activeConversationId: string | null;
  conversations: CollaborationConversationSummary[];
  conversationHistoryCursor: string | null;
  conversationLiveCursor: string | null;
  conversationsHasMore: boolean;
  messages: CollaborationMessage[];
  latestSequence: string;
  historyCursor: string | null;
  liveCursor: string | null;
  hasOlder: boolean;
  conversationsLoading: boolean;
  conversationsHistoryLoading: boolean;
  messagesLoading: boolean;
  conversationError: string;
  conversationHistoryError: string;
  messageError: string;
  messageHistoryError: string;
};

export type CreateMessageWorkspaceControllerOptions = {
  port: MessageWorkspacePort;
};

export function createMessageWorkspaceController(
  options: CreateMessageWorkspaceControllerOptions
) {
  let current: MessageWorkspaceState = emptyState();
  let initialConversationRequest = 0;
  let liveConversationRequest = 0;
  let historyConversationRequest = 0;
  let openThreadRequest = 0;
  let liveMessageRequest = 0;
  let historyMessageRequest = 0;

  const controller = {
    get state(): MessageWorkspaceState {
      return current;
    },

    openProject(projectId: number): void {
      if (!Number.isSafeInteger(projectId) || projectId <= 0) {
        throw new Error('项目标识无效');
      }
      initialConversationRequest += 1;
      liveConversationRequest += 1;
      historyConversationRequest += 1;
      openThreadRequest += 1;
      liveMessageRequest += 1;
      historyMessageRequest += 1;
      current = {
        ...emptyState(),
        projectId,
        generation: current.generation + 1
      };
    },

    revokeAccess(): void {
      initialConversationRequest += 1;
      liveConversationRequest += 1;
      historyConversationRequest += 1;
      openThreadRequest += 1;
      liveMessageRequest += 1;
      historyMessageRequest += 1;
      current = {
        ...emptyState(),
        projectId: current.projectId,
        generation: current.generation + 1
      };
    },

    async loadConversations(signal?: AbortSignal): Promise<boolean> {
      const projectId = requireProjectId(current.projectId);
      const generation = current.generation;
      const requestId = ++initialConversationRequest;
      liveConversationRequest += 1;
      historyConversationRequest += 1;
      current = {
        ...current,
        conversationsLoading: true,
        conversationsHistoryLoading: false,
        conversationError: '',
        conversationHistoryError: ''
      };
      try {
        const result = await options.port.readConversations({
          projectId,
          cursor: null,
          afterCursor: null,
          signal
        });
        if (
          current.projectId !== projectId
          || current.generation !== generation
          || initialConversationRequest !== requestId
        ) return false;
        assertConversationList(result, projectId);
        current = {
          ...current,
          conversations: deduplicateConversations(result.items),
          conversationHistoryCursor: result.nextCursor,
          conversationLiveCursor: result.incrementalCursor,
          conversationsHasMore: result.hasMore,
          conversationsLoading: false,
          conversationError: '',
          conversationHistoryError: ''
        };
        return true;
      } catch (error) {
        if (
          current.projectId !== projectId
          || current.generation !== generation
          || initialConversationRequest !== requestId
        ) return false;
        current = {
          ...current,
          conversationsLoading: false,
          conversationError: errorMessage(error)
        };
        throw error;
      }
    },

    async refreshConversations(signal?: AbortSignal): Promise<boolean> {
      const projectId = requireProjectId(current.projectId);
      const afterCursor = current.conversationLiveCursor;
      if (!afterCursor) return false;
      const generation = current.generation;
      const requestId = ++liveConversationRequest;
      try {
        const result = await options.port.readConversations({
          projectId,
          cursor: null,
          afterCursor,
          signal
        });
        if (!isCurrentConversationRequest(
          projectId,
          generation,
          'LIVE',
          requestId
        )) return false;
        assertConversationList(result, projectId);
        current = {
          ...current,
          conversations: deduplicateConversations([
            ...current.conversations,
            ...result.items
          ]),
          conversationLiveCursor: result.incrementalCursor,
          conversationError: ''
        };
        return true;
      } catch (error) {
        if (!isCurrentConversationRequest(
          projectId,
          generation,
          'LIVE',
          requestId
        )) return false;
        current = { ...current, conversationError: errorMessage(error) };
        throw error;
      }
    },

    async loadOlderConversations(signal?: AbortSignal): Promise<boolean> {
      const projectId = requireProjectId(current.projectId);
      const cursor = current.conversationHistoryCursor;
      if (!current.conversationsHasMore || !cursor) return false;
      const generation = current.generation;
      const requestId = ++historyConversationRequest;
      current = {
        ...current,
        conversationsHistoryLoading: true,
        conversationHistoryError: ''
      };
      try {
        const result = await options.port.readConversations({
          projectId,
          cursor,
          afterCursor: null,
          signal
        });
        if (!isCurrentConversationRequest(
          projectId,
          generation,
          'HISTORY',
          requestId
        )) return false;
        assertConversationList(result, projectId);
        current = {
          ...current,
          conversations: deduplicateConversations([
            ...current.conversations,
            ...result.items
          ]),
          conversationHistoryCursor: result.nextCursor,
          conversationsHasMore: result.hasMore,
          conversationsHistoryLoading: false,
          conversationHistoryError: ''
        };
        return true;
      } catch (error) {
        if (!isCurrentConversationRequest(
          projectId,
          generation,
          'HISTORY',
          requestId
        )) return false;
        current = {
          ...current,
          conversationsHistoryLoading: false,
          conversationHistoryError: errorMessage(error)
        };
        throw error;
      }
    },

    upsertConversation(conversation: CollaborationConversationSummary): void {
      normalizeOpaqueId(conversation.conversationId, '会话标识无效');
      current = {
        ...current,
        conversations: deduplicateConversations([
          ...current.conversations,
          conversation
        ])
      };
    },

    async openConversation(
      conversationId: string,
      signal?: AbortSignal
    ): Promise<boolean> {
      const projectId = requireProjectId(current.projectId);
      const normalizedConversationId = normalizeOpaqueId(
        conversationId,
        '会话标识无效'
      );
      const generation = current.generation;
      liveMessageRequest += 1;
      historyMessageRequest += 1;
      const requestId = ++openThreadRequest;
      current = {
        ...current,
        activeConversationId: normalizedConversationId,
        messages: [],
        latestSequence: '0',
        historyCursor: null,
        liveCursor: null,
        hasOlder: false,
        messagesLoading: true,
        messageError: '',
        messageHistoryError: ''
      };
      try {
        const page = await options.port.readMessages({
          projectId,
          conversationId: normalizedConversationId,
          beforeCursor: null,
          afterCursor: null,
          signal
        });
        if (!isCurrent(projectId, normalizedConversationId, generation, 'OPEN', requestId)) {
          return false;
        }
        assertMessagePage(page, projectId, normalizedConversationId);
        current = {
          ...current,
          messages: deduplicateMessages(page.items),
          latestSequence: greatestSequence(page.items, '0'),
          historyCursor: page.olderCursor,
          liveCursor: page.incrementalCursor,
          hasOlder: page.hasOlder,
          messagesLoading: false,
          messageError: '',
          messageHistoryError: ''
        };
        return true;
      } catch (error) {
        if (!isCurrent(projectId, normalizedConversationId, generation, 'OPEN', requestId)) {
          return false;
        }
        current = {
          ...current,
          messagesLoading: false,
          messageError: errorMessage(error)
        };
        throw error;
      }
    },

    async refreshMessages(signal?: AbortSignal): Promise<boolean> {
      const projectId = requireProjectId(current.projectId);
      const conversationId = normalizeOpaqueId(
        current.activeConversationId ?? '',
        '请先选择一个会话'
      );
      const generation = current.generation;
      const requestId = ++liveMessageRequest;
      const afterCursor = current.liveCursor;
      try {
        const page = await options.port.readMessages({
          projectId,
          conversationId,
          beforeCursor: null,
          afterCursor,
          signal
        });
        if (!isCurrent(projectId, conversationId, generation, 'LIVE', requestId)) {
          return false;
        }
        assertMessagePage(page, projectId, conversationId);
        current = {
          ...current,
          messages: deduplicateMessages([...current.messages, ...page.items]),
          latestSequence: greatestSequence(page.items, current.latestSequence),
          liveCursor: page.incrementalCursor,
          messageError: ''
        };
        return true;
      } catch (error) {
        if (!isCurrent(projectId, conversationId, generation, 'LIVE', requestId)) {
          return false;
        }
        current = {
          ...current,
          messageError: errorMessage(error)
        };
        throw error;
      }
    },

    async loadOlderMessages(signal?: AbortSignal): Promise<boolean> {
      const projectId = requireProjectId(current.projectId);
      const conversationId = normalizeOpaqueId(
        current.activeConversationId ?? '',
        '请先选择一个会话'
      );
      if (!current.hasOlder || !current.historyCursor) return false;
      const generation = current.generation;
      const requestId = ++historyMessageRequest;
      const beforeCursor = current.historyCursor;
      current = { ...current, messageHistoryError: '' };
      try {
        const page = await options.port.readMessages({
          projectId,
          conversationId,
          beforeCursor,
          afterCursor: null,
          signal
        });
        if (!isCurrent(projectId, conversationId, generation, 'HISTORY', requestId)) {
          return false;
        }
        assertMessagePage(page, projectId, conversationId);
        current = {
          ...current,
          messages: deduplicateMessages([...page.items, ...current.messages]),
          latestSequence: greatestSequence(page.items, current.latestSequence),
          historyCursor: page.olderCursor,
          hasOlder: page.hasOlder,
          messageHistoryError: ''
        };
        return true;
      } catch (error) {
        if (!isCurrent(projectId, conversationId, generation, 'HISTORY', requestId)) {
          return false;
        }
        current = { ...current, messageHistoryError: errorMessage(error) };
        throw error;
      }
    }
  };

  function isCurrent(
    projectId: number,
    conversationId: string,
    generation: number,
    channel: 'OPEN' | 'LIVE' | 'HISTORY',
    requestId: number
  ): boolean {
    return current.projectId === projectId
      && current.activeConversationId === conversationId
      && current.generation === generation
      && (channel === 'OPEN'
        ? openThreadRequest
        : channel === 'LIVE'
          ? liveMessageRequest
          : historyMessageRequest) === requestId;
  }

  function isCurrentConversationRequest(
    projectId: number,
    generation: number,
    channel: 'LIVE' | 'HISTORY',
    requestId: number
  ): boolean {
    return current.projectId === projectId
      && current.generation === generation
      && (channel === 'LIVE'
        ? liveConversationRequest
        : historyConversationRequest) === requestId;
  }

  return controller;
}

function emptyState(): MessageWorkspaceState {
  return {
    projectId: null,
    generation: 0,
    activeConversationId: null,
    conversations: [],
    conversationHistoryCursor: null,
    conversationLiveCursor: null,
    conversationsHasMore: false,
    messages: [],
    latestSequence: '0',
    historyCursor: null,
    liveCursor: null,
    hasOlder: false,
    conversationsLoading: false,
    conversationsHistoryLoading: false,
    messagesLoading: false,
    conversationError: '',
    conversationHistoryError: '',
    messageError: '',
    messageHistoryError: ''
  };
}

function requireProjectId(projectId: number | null): number {
  if (projectId === null) throw new Error('请先打开项目工作区');
  return projectId;
}

function normalizeOpaqueId(value: string, message: string): string {
  const normalized = value.trim();
  if (!/^[A-Za-z0-9_-]{8,160}$/.test(normalized)) throw new Error(message);
  return normalized;
}

function assertMessagePage(
  page: CollaborationMessagePage,
  projectId: number,
  conversationId: string
): void {
  if (page.projectId !== projectId || page.conversationId !== conversationId) {
    throw new Error('消息线程与当前项目不一致');
  }
  for (const item of page.items) {
    if (item.conversationId !== conversationId) {
      throw new Error('消息线程与当前项目不一致');
    }
  }
}

function assertConversationList(
  result: CollaborationConversationList,
  projectId: number
): void {
  if (
    result.projectId !== projectId
  ) {
    throw new Error('会话列表与当前项目不一致');
  }
}

function deduplicateConversations(
  items: CollaborationConversationSummary[]
): CollaborationConversationSummary[] {
  return [...new Map(items.map((item) => [item.conversationId, item])).values()]
    .sort((left, right) => {
      if (left.type !== right.type) return left.type === 'PROJECT_DISCUSSION' ? -1 : 1;
      return (right.lastMessage?.createdAt ?? '').localeCompare(
        left.lastMessage?.createdAt ?? ''
      );
    });
}

function deduplicateMessages(items: CollaborationMessage[]): CollaborationMessage[] {
  return [...new Map(items.map((item) => [item.messageId, item])).values()]
    .sort((left, right) => compareDecimalStrings(left.sequence, right.sequence));
}

function greatestSequence(
  items: CollaborationMessage[],
  fallback: string
): string {
  return items.reduce(
    (greatest, item) => compareDecimalStrings(item.sequence, greatest) > 0
      ? item.sequence
      : greatest,
    fallback
  );
}

function compareDecimalStrings(left: string, right: string): number {
  const normalizedLeft = normalizeDecimal(left);
  const normalizedRight = normalizeDecimal(right);
  if (normalizedLeft.length !== normalizedRight.length) {
    return normalizedLeft.length - normalizedRight.length;
  }
  return normalizedLeft.localeCompare(normalizedRight);
}

export function isDecimalSequenceAhead(
  candidate: string,
  current: string
): boolean {
  return compareDecimalStrings(candidate, current) > 0;
}

function normalizeDecimal(value: string): string {
  if (!/^\d+$/.test(value)) throw new Error('消息序号无效');
  return value.replace(/^0+(?=\d)/, '');
}

function errorMessage(error: unknown): string {
  return error instanceof Error && error.message.trim()
    ? error.message
    : '消息加载失败，请重试';
}
