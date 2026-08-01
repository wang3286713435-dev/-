import assert from 'node:assert/strict';
import test from 'node:test';

import {
  createMessageDirectTargetController,
  normalizeMessageDirectTarget
} from './message-direct-target-controller';
import { ApiError } from '@/lib/api';
import { createDirectConversationHandoffStore } from '@/stores/direct-conversation-handoff';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  ConversationSummary,
  DirectConversationResponse
} from '@/types/messages';

const workspace: ActiveCollaborationWorkspace = {
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PROJECT_MEMBER',
  roleName: '项目成员',
  targetPath: '/p/503/messages',
  expiresAt: '2026-07-31T12:00:00Z'
};

const target = 'mbr_0123456789abcdef0123456789abcdef';

function directConversation(
  directTarget = target,
  projectId = workspace.projectId
): ConversationSummary {
  return {
    conversationId: `cnv_${String(projectId).padStart(32, '0')}`,
    type: 'DIRECT',
    title: '李工',
    counterpart: {
      memberId: directTarget,
      displayName: '李工'
    },
    lastMessage: null,
    unreadCount: 0,
    mentionCount: 0,
    lastSequence: '0'
  };
}

function directResponse(
  directTarget = target,
  projectId = workspace.projectId
): DirectConversationResponse {
  return {
    projectId,
    conversation: directConversation(directTarget, projectId)
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((nextResolve, nextReject) => {
    resolve = nextResolve;
    reject = nextReject;
  });
  return { promise, resolve, reject };
}

test('an exact Team handoff survives Team unmount and opens without POST', async () => {
  const handoffStore = createDirectConversationHandoffStore();
  const pendingHandoffVersion = handoffStore.write({
    projectId: workspace.projectId,
    directTarget: target,
    conversation: directConversation()
  });
  // Mirrors ProjectTeamView's successful-navigation unmount rule: a prepared
  // handoff is owned by the destination and must not be cleared by Team.
  if (pendingHandoffVersion === null) handoffStore.clear();

  let requestCount = 0;
  const opened: ConversationSummary[] = [];
  const controller = createMessageDirectTargetController({
    takeHandoff: (projectId, directTarget) =>
      handoffStore.take(projectId, directTarget),
    startRequest: async () => {
      requestCount += 1;
      throw new Error('handoff path must not POST');
    },
    onOpen: (conversation) => {
      opened.push(conversation);
    },
    onRemoveIntent: () => undefined
  });

  const outcome = await controller.activate(workspace, target);

  assert.equal(outcome, 'opened');
  assert.equal(requestCount, 0);
  assert.deepEqual(opened, [directConversation()]);
  assert.equal(handoffStore.take(workspace.projectId, target), null);
});

test('a consumed handoff must be DIRECT with the exact counterpart', async () => {
  for (const conversation of [
    { ...directConversation(), type: 'PROJECT_DISCUSSION' as const, counterpart: null },
    {
      ...directConversation(),
      counterpart: {
        memberId: 'mbr_ffffffffffffffffffffffffffffffff',
        displayName: '王工'
      }
    }
  ]) {
    let requestCount = 0;
    let openCount = 0;
    let removeCount = 0;
    const controller = createMessageDirectTargetController({
      takeHandoff: () => ({
        projectId: workspace.projectId,
        directTarget: target,
        conversation
      }),
      startRequest: async () => {
        requestCount += 1;
        throw new Error('invalid handoff must not POST');
      },
      onOpen: () => {
        openCount += 1;
      },
      onRemoveIntent: () => {
        removeCount += 1;
      }
    });

    assert.equal(await controller.activate(workspace, target), 'discarded');
    assert.equal(requestCount, 0);
    assert.equal(openCount, 0);
    assert.equal(removeCount, 1);
    assert.equal(controller.state().errorTarget, target);
    assert.equal(controller.state().retryable, false);
  }
});

test('missing handoff uses one POST flight and validates project, type and target before opening', async () => {
  const request = deferred<DirectConversationResponse>();
  let requestCount = 0;
  const signals: AbortSignal[] = [];
  const opened: ConversationSummary[] = [];
  let removeCount = 0;
  const controller = createMessageDirectTargetController({
    takeHandoff: () => null,
    startRequest: async (activeWorkspace, directTarget, signal) => {
      requestCount += 1;
      assert.equal(activeWorkspace.projectId, workspace.projectId);
      assert.equal(directTarget, target);
      signals.push(signal);
      return request.promise;
    },
    onOpen: (conversation) => {
      opened.push(conversation);
    },
    onRemoveIntent: () => {
      removeCount += 1;
    }
  });

  const first = controller.activate(workspace, target);
  const second = controller.activate(workspace, target);

  assert.equal(first, second);
  assert.equal(requestCount, 1);
  assert.equal(signals[0]?.aborted, false);
  request.resolve(directResponse());
  assert.equal(await first, 'opened');
  assert.deepEqual(opened, [directConversation()]);
  assert.equal(removeCount, 1);
});

test('route A to B aborts A and generation isolation rejects its late result', async () => {
  const targetB = 'mbr_ffffffffffffffffffffffffffffffff';
  const requests = new Map([
    [target, deferred<DirectConversationResponse>()],
    [targetB, deferred<DirectConversationResponse>()]
  ]);
  const signals = new Map<string, AbortSignal>();
  const opened: string[] = [];
  let removeCount = 0;
  const controller = createMessageDirectTargetController({
    takeHandoff: () => null,
    startRequest: async (_activeWorkspace, directTarget, signal) => {
      signals.set(directTarget, signal);
      return requests.get(directTarget)!.promise;
    },
    onOpen: (conversation) => {
      opened.push(conversation.counterpart!.memberId);
    },
    onRemoveIntent: () => {
      removeCount += 1;
    }
  });

  const first = controller.activate(workspace, target);
  const second = controller.activate(workspace, targetB);

  assert.equal(signals.get(target)?.aborted, true);
  requests.get(target)!.resolve(directResponse(target));
  assert.equal(await first, 'stale');
  assert.deepEqual(opened, []);
  assert.equal(removeCount, 0);

  requests.get(targetB)!.resolve(directResponse(targetB));
  assert.equal(await second, 'opened');
  assert.deepEqual(opened, [targetB]);
  assert.equal(removeCount, 1);
});

test('query removal waits until async upsert and open has really completed', async () => {
  const opened = deferred<void>();
  let removeCount = 0;
  const controller = createMessageDirectTargetController({
    takeHandoff: () => ({
      projectId: workspace.projectId,
      directTarget: target,
      conversation: directConversation()
    }),
    startRequest: async () => {
      throw new Error('handoff path must not POST');
    },
    onOpen: async () => opened.promise,
    onRemoveIntent: () => {
      removeCount += 1;
    }
  });

  const pending = controller.activate(workspace, target);
  await Promise.resolve();
  assert.equal(removeCount, 0);

  opened.resolve();
  assert.equal(await pending, 'opened');
  assert.equal(removeCount, 1);
});

test('route targets reuse the canonical member direct-target validator', () => {
  assert.equal(normalizeMessageDirectTarget(target), target);
  for (const invalid of [
    undefined,
    null,
    '',
    'short',
    'abcdefgh',
    `  ${target}  `,
    target.toUpperCase(),
    'cnv_0123456789abcdef0123456789abcdef',
    'mbr_0123456789abcdef0123456789abcde',
    'mbr_0123456789abcdef0123456789abcdef0',
    'member.with.dot',
    '成员_01234567',
    ['mbr_first', 'mbr_second'],
    'a'.repeat(161)
  ]) {
    assert.equal(normalizeMessageDirectTarget(invalid), null);
  }
});

test('401, 403, 404, confirmed invalid and retryable errors keep their original recovery meaning', async () => {
  const errors = {
    unauthorized: new ApiError('HTTP_401', '登录失效', '', undefined, 401),
    forbidden: new ApiError('HTTP_403', '禁止发起', '', undefined, 403),
    notFound: new ApiError('HTTP_404', '目标不可用', '', undefined, 404),
    invalid: new ApiError('HTTP_400', '请求无效', '', undefined, 400),
    server: new ApiError('HTTP_503', '服务繁忙', '', undefined, 503),
    network: new TypeError('fetch failed')
  };
  for (const [kind, error] of Object.entries(errors)) {
    const received: Array<{ kind: string; error: unknown }> = [];
    const order: string[] = [];
    let removeCount = 0;
    const controller = createMessageDirectTargetController({
      takeHandoff: () => null,
      startRequest: async () => {
        throw error;
      },
      onOpen: () => undefined,
      onRemoveIntent: () => {
        removeCount += 1;
        order.push('remove');
      },
      onUnauthorized: (receivedError) => {
        received.push({ kind: 'unauthorized', error: receivedError });
        order.push('unauthorized');
      },
      onForbidden: (receivedError) => {
        received.push({ kind: 'forbidden', error: receivedError });
        order.push('forbidden');
      },
      onNotFound: (receivedError) => {
        received.push({ kind: 'not-found', error: receivedError });
        order.push('not-found');
      }
    });

    const outcome = await controller.activate(workspace, target);

    if (kind === 'unauthorized') {
      assert.equal(outcome, 'unauthorized');
      assert.deepEqual(received, [{ kind: 'unauthorized', error }]);
      assert.equal(removeCount, 0);
      assert.deepEqual(order, ['unauthorized']);
    } else if (kind === 'forbidden') {
      assert.equal(outcome, 'discarded');
      assert.deepEqual(received, [{ kind: 'forbidden', error }]);
      assert.equal(removeCount, 1);
      assert.deepEqual(order, ['remove', 'forbidden']);
    } else if (kind === 'notFound') {
      assert.equal(outcome, 'discarded');
      assert.deepEqual(received, [{ kind: 'not-found', error }]);
      assert.equal(removeCount, 1);
      assert.deepEqual(order, ['remove', 'not-found']);
    } else if (kind === 'invalid') {
      assert.equal(outcome, 'discarded');
      assert.deepEqual(received, []);
      assert.equal(removeCount, 1);
      assert.deepEqual(order, ['remove']);
    } else {
      assert.equal(outcome, 'retryable');
      assert.deepEqual(received, []);
      assert.equal(removeCount, 0);
      assert.deepEqual(order, []);
      assert.equal(controller.state().error, error);
      assert.equal(controller.state().retryable, true);
    }
  }
});

test('invalidate and manual cancel abort work, reject late results and differ only in query cleanup', async () => {
  const invalidatedRequest = deferred<DirectConversationResponse>();
  const cancelledRequest = deferred<DirectConversationResponse>();
  const signals: AbortSignal[] = [];
  const removedTargets: string[] = [];
  const opened: string[] = [];
  let requestIndex = 0;
  const controller = createMessageDirectTargetController({
    takeHandoff: () => null,
    startRequest: async (_activeWorkspace, _directTarget, signal) => {
      signals.push(signal);
      requestIndex += 1;
      return requestIndex === 1
        ? invalidatedRequest.promise
        : cancelledRequest.promise;
    },
    onOpen: (conversation) => {
      opened.push(conversation.conversationId);
    },
    onRemoveIntent: (directTarget) => {
      removedTargets.push(directTarget);
    }
  });

  const invalidated = controller.activate(workspace, target);
  controller.invalidate();
  assert.equal(signals[0]?.aborted, true);
  invalidatedRequest.resolve(directResponse());
  assert.equal(await invalidated, 'stale');
  assert.deepEqual(removedTargets, []);

  const cancelled = controller.activate(workspace, target);
  await controller.cancel(target);
  assert.equal(signals[1]?.aborted, true);
  assert.deepEqual(removedTargets, [target]);
  cancelledRequest.resolve(directResponse());
  assert.equal(await cancelled, 'stale');
  assert.deepEqual(opened, []);
  assert.deepEqual(controller.state(), {
    busyTarget: null,
    errorTarget: null,
    error: null,
    retryable: false
  });
});

test('an async handoff open shares the same keyed flight instead of falling through to POST', async () => {
  const handoffStore = createDirectConversationHandoffStore();
  handoffStore.write({
    projectId: workspace.projectId,
    directTarget: target,
    conversation: directConversation()
  });
  const opened = deferred<void>();
  let openCount = 0;
  let requestCount = 0;
  const controller = createMessageDirectTargetController({
    takeHandoff: (projectId, directTarget) =>
      handoffStore.take(projectId, directTarget),
    startRequest: async () => {
      requestCount += 1;
      return directResponse();
    },
    onOpen: async () => {
      openCount += 1;
      await opened.promise;
    },
    onRemoveIntent: () => undefined
  });

  const first = controller.activate(workspace, target);
  const second = controller.activate(workspace, target);

  assert.equal(first, second);
  assert.equal(openCount, 1);
  assert.equal(requestCount, 0);
  opened.resolve();
  assert.equal(await first, 'opened');
});

test('A pending in async onOpen cannot commit after retryable B becomes the latest intent', async () => {
  const targetB = 'mbr_ffffffffffffffffffffffffffffffff';
  const aOpen = deferred<void>();
  const aEntered = deferred<void>();
  const requests = new Map([
    [target, deferred<DirectConversationResponse>()],
    [targetB, deferred<DirectConversationResponse>()]
  ]);
  let selectedTarget: string | null = null;
  let aIntent:
    | { signal: AbortSignal; isCurrent(): boolean }
    | undefined;
  const controller = createMessageDirectTargetController({
    takeHandoff: () => null,
    startRequest: async (_activeWorkspace, directTarget) =>
      requests.get(directTarget)!.promise,
    onOpen: async (conversation, intent) => {
      if (conversation.counterpart?.memberId === target) {
        aIntent = intent;
        aEntered.resolve();
        await aOpen.promise;
      }
      if (intent.isCurrent()) {
        selectedTarget = conversation.counterpart?.memberId ?? null;
      }
    },
    onRemoveIntent: () => undefined
  });

  const first = controller.activate(workspace, target);
  requests.get(target)!.resolve(directResponse(target));
  await aEntered.promise;

  const second = controller.activate(workspace, targetB);
  assert.equal(aIntent?.signal.aborted, true);
  requests.get(targetB)!.reject(new TypeError('fetch failed'));
  assert.equal(await second, 'retryable');

  aOpen.resolve();
  assert.equal(await first, 'stale');
  assert.equal(selectedTarget, null);
  assert.equal(controller.state().errorTarget, targetB);
  assert.equal(controller.state().retryable, true);
});
