import assert from 'node:assert/strict';
import test from 'node:test';

import { ApiError } from '@/lib/api';
import { createMemberDirectConversationController } from './member-direct-conversation-controller';
import type {
  ActiveCollaborationWorkspace
} from '@/types/collaboration';
import type { DirectConversationResponse } from '@/types/messages';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PROJECT_MEMBER',
  roleName: '项目成员',
  targetPath: '/p/503/team',
  expiresAt: '2026-07-31T12:00:00Z'
};

function directResponse(target: string): DirectConversationResponse {
  return {
    projectId: 503,
    conversation: {
      conversationId: `cnv_${target}`,
      type: 'DIRECT',
      title: target,
      counterpart: { memberId: target, displayName: target },
      lastMessage: null,
      unreadCount: 0,
      mentionCount: 0,
      lastSequence: '0'
    }
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

test('same member repeated activation shares one request promise', async () => {
  const request = deferred<DirectConversationResponse>();
  let requestCount = 0;
  const successes: string[] = [];
  const controller = createMemberDirectConversationController({
    startRequest: (_workspace, target) => {
      requestCount += 1;
      assert.equal(target, 'member-a');
      return request.promise;
    },
    onSuccess: ({ directTarget }) => {
      successes.push(directTarget);
    }
  });

  const first = controller.start(workspace, 'member-a');
  const second = controller.start(workspace, 'member-a');

  assert.equal(first, second);
  assert.equal(requestCount, 1);
  request.resolve(directResponse('member-a'));
  await first;
  assert.deepEqual(successes, ['member-a']);
});

test('A then B accepts only the latest intent and stale finally cannot clear B loading', async () => {
  const requests = new Map([
    ['member-a', deferred<DirectConversationResponse>()],
    ['member-b', deferred<DirectConversationResponse>()]
  ]);
  const successes: string[] = [];
  const states: Array<{ busyTarget: string | null }> = [];
  const controller = createMemberDirectConversationController({
    startRequest: (_workspace, target) => requests.get(target)!.promise,
    onSuccess: ({ directTarget }) => {
      successes.push(directTarget);
    },
    onStateChange: (state) => states.push({ busyTarget: state.busyTarget })
  });

  const first = controller.start(workspace, 'member-a');
  const second = controller.start(workspace, 'member-b');
  requests.get('member-a')!.resolve(directResponse('member-a'));
  await first;
  assert.equal(controller.state().busyTarget, 'member-b');
  requests.get('member-b')!.resolve(directResponse('member-b'));
  await second;

  assert.deepEqual(successes, ['member-b']);
  assert.equal(controller.state().busyTarget, null);
  assert.ok(states.some((state) => state.busyTarget === 'member-b'));
});

test('project or session invalidation aborts requests and rejects late success', async () => {
  const request = deferred<DirectConversationResponse>();
  let capturedSignal: AbortSignal | undefined;
  let successCount = 0;
  const controller = createMemberDirectConversationController({
    startRequest: (_workspace, _target, signal) => {
      capturedSignal = signal;
      return request.promise;
    },
    onSuccess: () => {
      successCount += 1;
    }
  });

  const pending = controller.start(workspace, 'member-a');
  controller.invalidate();
  assert.equal(capturedSignal?.aborted, true);
  request.resolve(directResponse('member-a'));
  await pending;

  assert.equal(successCount, 0);
  assert.equal(controller.state().busyTarget, null);
});

test('a non-DIRECT response never reaches the success callback', async () => {
  let successCount = 0;
  const response = directResponse('member-a');
  response.conversation.type = 'PROJECT_DISCUSSION';
  const controller = createMemberDirectConversationController({
    startRequest: async () => response,
    onSuccess: () => {
      successCount += 1;
    }
  });

  await controller.start(workspace, 'member-a');

  assert.equal(successCount, 0);
});

test('a response for a different project never reaches the success callback', async () => {
  let successCount = 0;
  const response = directResponse('member-a');
  response.projectId = 504;
  const controller = createMemberDirectConversationController({
    startRequest: async () => response,
    onSuccess: () => {
      successCount += 1;
    }
  });

  await controller.start(workspace, 'member-a');

  assert.equal(successCount, 0);
});

test('a DIRECT response requires a present, exactly matching counterpart', async () => {
  for (const counterpart of [
    null,
    { memberId: 'member-b', displayName: 'member-b' }
  ]) {
    let successCount = 0;
    const response = directResponse('member-a');
    response.conversation.counterpart = counterpart;
    const controller = createMemberDirectConversationController({
      startRequest: async () => response,
      onSuccess: () => {
        successCount += 1;
      }
    });

    await controller.start(workspace, 'member-a');

    assert.equal(successCount, 0);
  }
});

test('current 401, 403, 404 and retryable failures use their distinct recovery paths', async () => {
  const recoveries: string[] = [];
  let nextError: unknown;
  const controller = createMemberDirectConversationController({
    startRequest: async () => {
      throw nextError;
    },
    onSuccess: () => undefined,
    onUnauthorized: () => {
      recoveries.push('unauthorized');
    },
    onForbidden: async () => {
      recoveries.push('refresh-context');
      recoveries.push('refresh-directory');
    },
    onNotFound: async () => {
      recoveries.push('not-found-refresh-directory');
    }
  });

  nextError = new ApiError('HTTP_403', '无权限', '', undefined, 403);
  await controller.start(workspace, 'member-a');
  nextError = new ApiError('HTTP_404', '成员不存在', '', undefined, 404);
  await controller.start(workspace, 'member-a');
  nextError = new ApiError('HTTP_401', '未登录', '', undefined, 401);
  await controller.start(workspace, 'member-a');
  nextError = new ApiError('HTTP_503', '暂时不可用', '', undefined, 503);
  await controller.start(workspace, 'member-a');

  assert.deepEqual(recoveries, [
    'refresh-context',
    'refresh-directory',
    'not-found-refresh-directory',
    'unauthorized'
  ]);
  assert.equal(controller.state().errorTarget, 'member-a');
  assert.equal(controller.state().retryable, true);
});
