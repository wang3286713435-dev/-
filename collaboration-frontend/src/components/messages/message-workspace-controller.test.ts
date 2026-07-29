import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createMessageWorkspaceController,
  isDecimalSequenceAhead,
  type MessageWorkspacePort
} from './message-workspace-controller';
import type {
  CollaborationConversationList,
  CollaborationConversationSummary,
  CollaborationMessage,
  CollaborationMessagePage
} from '@/types/messages';

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((nextResolve, nextReject) => {
    resolve = nextResolve;
    reject = nextReject;
  });
  return { promise, resolve, reject };
}

function message(
  messageId: string,
  sequence: string,
  conversationId = 'conv-project-503'
): CollaborationMessage {
  return {
    messageId,
    conversationId,
    sender: { memberId: 'member-a', displayName: '张工' },
    type: 'TEXT',
    text: `消息 ${messageId}`,
    sequence,
    mentionedMemberIds: [],
    createdAt: '2026-07-28T08:00:00Z'
  };
}

function page(input: {
  projectId?: number;
  conversationId?: string;
  items?: CollaborationMessage[];
  olderCursor?: string | null;
  incrementalCursor?: string | null;
  hasOlder?: boolean;
} = {}): CollaborationMessagePage {
  return {
    projectId: input.projectId ?? 503,
    conversationId: input.conversationId ?? 'conv-project-503',
    items: input.items ?? [],
    olderCursor: input.olderCursor ?? null,
    incrementalCursor: input.incrementalCursor ?? 'after-empty',
    hasOlder: input.hasOlder ?? false,
    hasMore: false
  };
}

function conversation(
  projectId: number,
  conversationId: string
): CollaborationConversationSummary {
  return {
    conversationId,
    type: 'PROJECT_DISCUSSION',
    title: '项目讨论',
    counterpart: null,
    lastMessage: null,
    unreadCount: 0,
    mentionCount: 0,
    lastSequence: '0'
  };
}

function conversationList(
  projectId: number,
  items: CollaborationConversationSummary[] = [],
  input: {
    nextCursor?: string | null;
    incrementalCursor?: string | null;
    hasMore?: boolean;
  } = {}
): CollaborationConversationList {
  return {
    projectId,
    items,
    nextCursor: input.nextCursor ?? null,
    incrementalCursor: input.incrementalCursor ?? 'conversation-live',
    hasMore: input.hasMore ?? false
  };
}

test('a late message response cannot cross a project or conversation boundary', async () => {
  const first = deferred<CollaborationMessagePage>();
  const second = deferred<CollaborationMessagePage>();
  const readMessages: MessageWorkspacePort['readMessages'] = async (request) => (
    request.projectId === 503 ? first.promise : second.promise
  );
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async (request) => conversationList(request.projectId),
      readMessages
    }
  });

  controller.openProject(503);
  const staleLoad = controller.openConversation('conv-project-503');
  controller.openProject(504);
  const currentLoad = controller.openConversation('conv-project-504');
  second.resolve(page({
    projectId: 504,
    conversationId: 'conv-project-504',
    items: [message('msg-current', '9007199254740993', 'conv-project-504')],
    incrementalCursor: 'after-current'
  }));
  await currentLoad;
  first.resolve(page({
    items: [message('msg-stale', '99')],
    incrementalCursor: 'after-stale'
  }));
  await staleLoad;

  assert.equal(controller.state.projectId, 504);
  assert.equal(controller.state.activeConversationId, 'conv-project-504');
  assert.deepEqual(controller.state.messages.map((item) => item.messageId), [
    'msg-current'
  ]);
});

test('refresh appends only new ordered messages to the active thread', async () => {
  const requests: Array<{ afterCursor: string | null }> = [];
  const pages: CollaborationMessagePage[] = [
    page({
      items: [message('msg-1', '9007199254740993')],
      olderCursor: 'before-1',
      incrementalCursor: 'after-1',
      hasOlder: true
    }),
    page({
      items: [
        message('msg-2', '9007199254740994'),
        message('msg-1', '9007199254740993')
      ],
      incrementalCursor: 'after-2'
    })
  ];
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async () => conversationList(503),
      readMessages: async (request) => {
        requests.push(request);
        return pages.shift()!;
      }
    }
  });

  controller.openProject(503);
  await controller.openConversation('conv-project-503');
  await controller.refreshMessages();

  assert.deepEqual(requests.map((request) => request.afterCursor), [null, 'after-1']);
  assert.deepEqual(controller.state.messages.map((item) => item.messageId), [
    'msg-1', 'msg-2'
  ]);
  assert.equal(controller.state.latestSequence, '9007199254740994');
});

test('a late conversation list cannot replace the current project list', async () => {
  const first = deferred<CollaborationConversationList>();
  const second = deferred<CollaborationConversationList>();
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async (request) => (
        request.projectId === 503 ? first.promise : second.promise
      ),
      readMessages: async () => page({
        projectId: 504,
        conversationId: 'conv-project-504'
      })
    }
  });

  controller.openProject(503);
  const staleLoad = controller.loadConversations();
  controller.openProject(504);
  const currentLoad = controller.loadConversations();
  second.resolve(conversationList(504, [conversation(504, 'conv-project-504')]));
  await currentLoad;
  first.resolve(conversationList(503));
  await staleLoad;

  assert.equal(controller.state.projectId, 504);
  assert.deepEqual(
    controller.state.conversations.map((item) => item.conversationId),
    ['conv-project-504']
  );
});

test('live cursor advances only after one validated incremental page is merged', async () => {
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async () => conversationList(503),
      readMessages: async () => page({
        olderCursor: 'before-safe',
        incrementalCursor: 'after-safe'
      })
    }
  });

  controller.openProject(503);
  await controller.openConversation('conv-project-503');

  assert.equal(controller.state.historyCursor, 'before-safe');
  assert.equal(controller.state.liveCursor, 'after-safe');
});

test('an invalid incremental page cannot advance the active live cursor', async () => {
  const pages = [
    page({ incrementalCursor: 'after-safe' }),
    page({
      conversationId: 'conv-other-503',
      incrementalCursor: 'after-untrusted'
    })
  ];
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async () => conversationList(503),
      readMessages: async () => pages.shift()!
    }
  });
  controller.openProject(503);
  await controller.openConversation('conv-project-503');

  await assert.rejects(controller.refreshMessages(), /当前项目不一致/);

  assert.equal(controller.state.liveCursor, 'after-safe');
});

test('history and live cursors can merge concurrently without cancelling each other', async () => {
  const history = deferred<CollaborationMessagePage>();
  const live = deferred<CollaborationMessagePage>();
  let initial = true;
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async () => conversationList(503),
      readMessages: async (request) => {
        if (initial) {
          initial = false;
          return page({
            olderCursor: 'before-10',
            incrementalCursor: 'after-10',
            hasOlder: true
          });
        }
        return request.beforeCursor ? history.promise : live.promise;
      }
    }
  });
  controller.openProject(503);
  await controller.openConversation('conv-project-503');

  const historyLoad = controller.loadOlderMessages();
  const liveLoad = controller.refreshMessages();
  live.resolve(page({
    items: [message('msg-11', '11')],
    incrementalCursor: 'after-11'
  }));
  history.resolve(page({
    items: [message('msg-9', '9')],
    olderCursor: 'before-9',
    incrementalCursor: 'ignored-history-cursor',
    hasOlder: true
  }));
  assert.equal(await liveLoad, true);
  assert.equal(await historyLoad, true);

  assert.deepEqual(controller.state.messages.map((item) => item.messageId), [
    'msg-9', 'msg-11'
  ]);
  assert.equal(controller.state.historyCursor, 'before-9');
  assert.equal(controller.state.liveCursor, 'after-11');
});

test('decimal sequence comparison remains exact above the JavaScript safe integer limit', () => {
  assert.equal(isDecimalSequenceAhead('9007199254740994', '9007199254740993'), true);
  assert.equal(isDecimalSequenceAhead('9007199254740993', '9007199254740993'), false);
  assert.equal(isDecimalSequenceAhead('9007199254740992', '9007199254740993'), false);
});

test('more than fifty conversations remain reachable through the history cursor', async () => {
  const firstPage = Array.from({ length: 50 }, (_, index) => (
    conversation(503, `conversation_${String(index).padStart(3, '0')}`)
  ));
  const secondPage = Array.from({ length: 10 }, (_, index) => (
    conversation(503, `conversation_${String(index + 50).padStart(3, '0')}`)
  ));
  const requests: Array<{ cursor: string | null; afterCursor: string | null }> = [];
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async (request) => {
        requests.push(request);
        return request.cursor
          ? conversationList(503, secondPage, {
            nextCursor: null,
            incrementalCursor: 'ignored-history-live',
            hasMore: false
          })
          : conversationList(503, firstPage, {
            nextCursor: 'conversation-history-50',
            incrementalCursor: 'conversation-live-50',
            hasMore: true
          });
      },
      readMessages: async () => page()
    }
  });

  controller.openProject(503);
  await controller.loadConversations();
  await controller.loadOlderConversations();

  assert.equal(controller.state.conversations.length, 60);
  assert.equal(controller.state.conversationLiveCursor, 'conversation-live-50');
  assert.equal(controller.state.conversationsHasMore, false);
  assert.deepEqual(requests, [
    { projectId: 503, cursor: null, afterCursor: null, signal: undefined },
    {
      projectId: 503,
      cursor: 'conversation-history-50',
      afterCursor: null,
      signal: undefined
    }
  ]);
});

test('permission revocation clears cached messaging state and invalidates late responses', async () => {
  const live = deferred<CollaborationConversationList>();
  let initial = true;
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async () => {
        if (initial) {
          initial = false;
          return conversationList(503, [conversation(503, 'conv-project-503')], {
            incrementalCursor: 'conversation-live-1'
          });
        }
        return live.promise;
      },
      readMessages: async () => page()
    }
  });
  controller.openProject(503);
  await controller.loadConversations();
  const pending = controller.refreshConversations();

  controller.revokeAccess();
  live.resolve(conversationList(503, [conversation(503, 'conv-late-503')], {
    incrementalCursor: 'conversation-live-2'
  }));

  assert.equal(await pending, false);
  assert.deepEqual(controller.state.conversations, []);
  assert.deepEqual(controller.state.messages, []);
  assert.equal(controller.state.activeConversationId, null);
});

test('a failed live cursor keeps cached conversations until explicit full reload heals it', async () => {
  const requests: Array<{ cursor: string | null; afterCursor: string | null }> = [];
  let call = 0;
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async (request) => {
        requests.push(request);
        call += 1;
        if (call === 1) {
          return conversationList(503, [conversation(503, 'conv-cached-503')], {
            incrementalCursor: 'bad-live-cursor'
          });
        }
        if (call === 2) throw new Error('增量游标已失效');
        return conversationList(503, [conversation(503, 'conv-healed-503')], {
          incrementalCursor: 'healed-live-cursor'
        });
      },
      readMessages: async () => page()
    }
  });
  controller.openProject(503);
  await controller.loadConversations();

  await assert.rejects(controller.refreshConversations(), /增量游标已失效/);
  assert.deepEqual(
    controller.state.conversations.map((item) => item.conversationId),
    ['conv-cached-503']
  );

  await controller.loadConversations();
  assert.deepEqual(requests.map(({ cursor, afterCursor }) => ({ cursor, afterCursor })), [
    { cursor: null, afterCursor: null },
    { cursor: null, afterCursor: 'bad-live-cursor' },
    { cursor: null, afterCursor: null }
  ]);
  assert.equal(controller.state.conversationLiveCursor, 'healed-live-cursor');
});

test('conversation history failure keeps the cache and retries the same history cursor', async () => {
  let historyCalls = 0;
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async (request) => {
        if (!request.cursor) {
          return conversationList(503, [conversation(503, 'conv-cached-503')], {
            nextCursor: 'history-cursor-1',
            incrementalCursor: 'live-cursor-1',
            hasMore: true
          });
        }
        historyCalls += 1;
        if (historyCalls === 1) throw new Error('历史加载失败');
        return conversationList(503, [conversation(503, 'conv-older-503')], {
          incrementalCursor: 'ignored',
          hasMore: false
        });
      },
      readMessages: async () => page()
    }
  });
  controller.openProject(503);
  await controller.loadConversations();

  await assert.rejects(controller.loadOlderConversations(), /历史加载失败/);
  assert.equal(controller.state.conversationError, '');
  assert.equal(controller.state.conversationHistoryError, '历史加载失败');
  assert.equal(controller.state.conversations.length, 1);

  await controller.loadOlderConversations();
  assert.equal(historyCalls, 2);
  assert.equal(controller.state.conversationHistoryError, '');
  assert.equal(controller.state.conversations.length, 2);
});

test('message history failure keeps messages and exposes an in-place retry error', async () => {
  let historyCalls = 0;
  const controller = createMessageWorkspaceController({
    port: {
      readConversations: async () => conversationList(503),
      readMessages: async (request) => {
        if (!request.beforeCursor) {
          return page({
            items: [message('msg-current', '2')],
            olderCursor: 'message-history-1',
            hasOlder: true
          });
        }
        historyCalls += 1;
        if (historyCalls === 1) throw new Error('更早消息加载失败');
        return page({ items: [message('msg-older', '1')] });
      }
    }
  });
  controller.openProject(503);
  await controller.openConversation('conv-project-503');

  await assert.rejects(controller.loadOlderMessages(), /更早消息加载失败/);
  assert.equal(controller.state.messageError, '');
  assert.equal(controller.state.messageHistoryError, '更早消息加载失败');
  assert.deepEqual(controller.state.messages.map((item) => item.messageId), ['msg-current']);

  await controller.loadOlderMessages();
  assert.equal(historyCalls, 2);
  assert.equal(controller.state.messageHistoryError, '');
  assert.deepEqual(controller.state.messages.map((item) => item.messageId), [
    'msg-older', 'msg-current'
  ]);
});
