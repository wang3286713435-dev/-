import assert from 'node:assert/strict';
import test from 'node:test';

import {
  getUnreadSummary,
  listMyMentions,
  listMentionCandidates,
  markConversationRead,
  sendConversationMessage,
  startDirectConversation,
  listConversationMessages,
  listProjectConversations
} from './messages';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PROJECT_MEMBER',
  roleName: '项目成员',
  targetPath: '/p/503/messages',
  expiresAt: '2026-07-28T12:00:00Z'
};

function okResponse<T>(data: T): Response {
  return new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data,
    traceId: 'trace-messages',
    timestamp: '2026-07-28T08:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } });
}

test('conversation list is project-scoped by URL and uses only the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  await listProjectConversations(workspace, { limit: 50 }, async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return okResponse({
      projectId: 503,
      items: [],
      incrementalCursor: null,
      hasMore: false
    });
  });

  assert.equal(capturedInput, '/api/collaboration/projects/503/conversations?limit=50');
  assert.equal(capturedInit?.method ?? 'GET', 'GET');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(new Headers(capturedInit?.headers).get('Authorization'), null);
  assert.equal(new Headers(capturedInit?.headers).get('X-Collaboration-Session'), null);
});

test('conversation history and live reads use separate frozen cursors', async () => {
  const inputs: Array<RequestInfo | URL> = [];
  const fetcher = async (input: RequestInfo | URL) => {
    inputs.push(input);
    return okResponse({
      projectId: 503,
      items: [],
      nextCursor: null,
      incrementalCursor: 'conversation-live-next',
      hasMore: false
    });
  };

  await listProjectConversations(
    workspace,
    { cursor: 'conversation-history', limit: 30 },
    fetcher
  );
  await listProjectConversations(
    workspace,
    { afterCursor: 'conversation-live', limit: 30 },
    fetcher
  );

  assert.deepEqual(inputs, [
    '/api/collaboration/projects/503/conversations?cursor=conversation-history&limit=30',
    '/api/collaboration/projects/503/conversations?afterCursor=conversation-live&limit=30'
  ]);
});

test('my mentions use the fixed project route and one signed cursor', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  await listMyMentions(
    workspace,
    { afterCursor: 'mention.cursor/signed', limit: 25 },
    async (input) => {
      capturedInput = input;
      return okResponse({
        projectId: 503,
        items: [],
        olderCursor: null,
        incrementalCursor: 'mention.live/signed',
        hasOlder: false,
        hasMore: false
      });
    }
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/mentions/me?'
      + 'afterCursor=mention.cursor%2Fsigned&limit=25'
  );
});

test('mention history uses beforeCursor without mixing the live cursor', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  await listMyMentions(
    workspace,
    { beforeCursor: 'mention.history/signed', limit: 30 },
    async (input) => {
      capturedInput = input;
      return okResponse({
        projectId: 503,
        items: [],
        olderCursor: null,
        incrementalCursor: 'mention-live',
        hasOlder: false,
        hasMore: false
      });
    }
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/mentions/me?'
      + 'beforeCursor=mention.history%2Fsigned&limit=30'
  );
});

test('mention candidates stay inside the current project and keep opaque member ids', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const result = await listMentionCandidates(
    workspace,
    { query: '张 工', limit: 20 },
    async (input) => {
      capturedInput = input;
      return okResponse({
        projectId: 503,
        items: [{
          memberId: 'mbr_0123456789abcdef0123456789abcdef',
          displayName: '张工'
        }]
      });
    }
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/mention-candidates?query=%E5%BC%A0+%E5%B7%A5&limit=20'
  );
  assert.equal(result.items[0]?.memberId, 'mbr_0123456789abcdef0123456789abcdef');
});

test('read position submits only the last opaque message id', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  await markConversationRead(
    workspace,
    'cnv_0123456789abcdef0123456789abcdef',
    { lastReadMessageId: 'msg_0123456789abcdef0123456789abcdef' },
    async (input, init) => {
      capturedInput = input;
      capturedInit = init;
      return okResponse({
        projectId: 503,
        conversationId: 'cnv_0123456789abcdef0123456789abcdef',
        lastReadMessageId: 'msg_0123456789abcdef0123456789abcdef',
        lastReadSequence: '9007199254740993',
        readAt: '2026-07-28T08:00:00Z'
      });
    }
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/conversations/'
      + 'cnv_0123456789abcdef0123456789abcdef/read-position'
  );
  assert.equal(capturedInit?.method, 'PUT');
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    lastReadMessageId: 'msg_0123456789abcdef0123456789abcdef'
  });
});

test('message send uses the frozen route and never submits project or sender identity', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  await sendConversationMessage(
    workspace,
    'cnv_0123456789abcdef0123456789abcdef',
    {
      clientMessageKey: 'client-message-0001',
      type: 'TEXT',
      text: '@张工 请审核',
      mentionedMemberIds: ['mbr_0123456789abcdef0123456789abcdef']
    },
    async (input, init) => {
      capturedInput = input;
      capturedInit = init;
      return okResponse({
        projectId: 503,
        conversationId: 'cnv_0123456789abcdef0123456789abcdef',
        clientMessageKey: 'client-message-0001',
        deduplicated: false,
        message: {
          messageId: 'msg_0123456789abcdef0123456789abcdef',
          conversationId: 'cnv_0123456789abcdef0123456789abcdef',
          sender: {
            memberId: 'mbr_sender_0123456789abcdef',
            displayName: '李工'
          },
          type: 'TEXT',
          text: '@张工 请审核',
          sequence: '9007199254740993',
          mentionedMemberIds: ['mbr_0123456789abcdef0123456789abcdef'],
          createdAt: '2026-07-28T08:00:00Z'
        }
      });
    }
  );

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/conversations/'
      + 'cnv_0123456789abcdef0123456789abcdef/messages'
  );
  assert.equal(capturedInit?.method, 'POST');
  const body = JSON.parse(String(capturedInit?.body));
  assert.deepEqual(body, {
    clientMessageKey: 'client-message-0001',
    type: 'TEXT',
    text: '@张工 请审核',
    mentionedMemberIds: ['mbr_0123456789abcdef0123456789abcdef']
  });
  assert.equal('projectId' in body, false);
  assert.equal('senderMemberId' in body, false);
});

test('direct conversation creation submits only one opaque project member id', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const abortController = new AbortController();
  await startDirectConversation(workspace, {
    memberId: 'mbr_0123456789abcdef0123456789abcdef'
  }, {
    signal: abortController.signal
  }, async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return okResponse({
      projectId: 503,
      conversation: {
        conversationId: 'cnv_0123456789abcdef0123456789abcdef',
        type: 'DIRECT',
        title: '李工',
        counterpart: {
          memberId: 'mbr_0123456789abcdef0123456789abcdef',
          displayName: '李工'
        },
        lastMessage: null,
        unreadCount: 0,
        mentionCount: 0,
        lastSequence: '0'
      }
    });
  });

  assert.equal(capturedInput, '/api/collaboration/projects/503/direct-conversations');
  assert.equal(capturedInit?.method, 'POST');
  assert.equal(capturedInit?.signal, abortController.signal);
  assert.deepEqual(JSON.parse(String(capturedInit?.body)), {
    memberId: 'mbr_0123456789abcdef0123456789abcdef'
  });
  assert.equal('projectId' in JSON.parse(String(capturedInit?.body)), false);
});

test('unread summary uses the approved project endpoint without client counts', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  const response = await getUnreadSummary(workspace, {}, async (input) => {
    capturedInput = input;
    return okResponse({ projectId: 503, unreadCount: 17, mentionCount: 3 });
  });

  assert.equal(capturedInput, '/api/collaboration/projects/503/unread-summary');
  assert.deepEqual(response, { projectId: 503, unreadCount: 17, mentionCount: 3 });
});

test('incremental message reads send only the signed after cursor and AbortSignal', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const abortController = new AbortController();
  await listConversationMessages(workspace, 'cnv_0123456789abcdef0123456789abcdef', {
    beforeCursor: null,
    afterCursor: 'v1.cursor+signed/value',
    limit: 50,
    signal: abortController.signal
  }, async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return okResponse({
      projectId: 503,
      conversationId: 'cnv_0123456789abcdef0123456789abcdef',
      items: [],
      olderCursor: null,
      incrementalCursor: 'next-after',
      hasOlder: false,
      hasMore: false
    });
  });

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/conversations/'
      + 'cnv_0123456789abcdef0123456789abcdef/messages?'
      + 'afterCursor=v1.cursor%2Bsigned%2Fvalue&limit=50'
  );
  assert.equal(capturedInit?.signal, abortController.signal);
});
