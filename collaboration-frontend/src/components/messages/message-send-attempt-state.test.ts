import assert from 'node:assert/strict';
import test from 'node:test';

import { ApiError } from '@/lib/api';
import { createMessageSendAttemptTracker } from './message-send-attempt-state';

const payload = {
  type: 'TEXT' as const,
  text: '@张工 请复核',
  mentionedMemberIds: ['member_zhang']
};

test('a transient failure keeps the same client key for an identical retry', () => {
  const keys = ['client_key_0001', 'client_key_0002'];
  const tracker = createMessageSendAttemptTracker({
    createKey: () => keys.shift()!
  });

  const first = tracker.prepare(payload);
  tracker.fail(first, new TypeError('network timeout'));
  const retry = tracker.prepare({
    ...payload,
    mentionedMemberIds: [...payload.mentionedMemberIds]
  });

  assert.equal(first.clientMessageKey, 'client_key_0001');
  assert.equal(retry.clientMessageKey, first.clientMessageKey);
});

test('a definitive HTTP 4xx rejection releases the key before retry', () => {
  const keys = ['client_key_0001', 'client_key_0002'];
  const tracker = createMessageSendAttemptTracker({
    createKey: () => keys.shift()!
  });

  const rejected = tracker.prepare(payload);
  tracker.fail(
    rejected,
    new ApiError('COLLABORATION_MESSAGE_REJECTED', '消息被拒绝', '', undefined, 422)
  );
  const retry = tracker.prepare(payload);

  assert.equal(retry.clientMessageKey, 'client_key_0002');
});

test('editing the body or mention set creates a new client key', () => {
  const keys = ['client_key_0001', 'client_key_0002', 'client_key_0003'];
  const tracker = createMessageSendAttemptTracker({
    createKey: () => keys.shift()!
  });

  const first = tracker.prepare(payload);
  const changedBody = tracker.prepare({ ...payload, text: '@张工 请立即复核' });
  const changedMentions = tracker.prepare({
    ...payload,
    text: payload.text,
    mentionedMemberIds: ['member_li']
  });

  assert.notEqual(changedBody.clientMessageKey, first.clientMessageKey);
  assert.notEqual(changedMentions.clientMessageKey, changedBody.clientMessageKey);
});

test('the same text in another project conversation never reuses a pending key', () => {
  const keys = ['client_key_0001', 'client_key_0002'];
  const tracker = createMessageSendAttemptTracker({
    createKey: () => keys.shift()!
  });

  const first = tracker.prepare(payload, '503:conversation_a');
  const otherConversation = tracker.prepare(payload, '503:conversation_b');

  assert.notEqual(otherConversation.clientMessageKey, first.clientMessageKey);
});

test('success clears the pending key even when the next message text is identical', () => {
  const keys = ['client_key_0001', 'client_key_0002'];
  const tracker = createMessageSendAttemptTracker({
    createKey: () => keys.shift()!
  });

  const sent = tracker.prepare(payload);
  tracker.succeed(sent);
  const nextMessage = tracker.prepare(payload);

  assert.equal(nextMessage.clientMessageKey, 'client_key_0002');
});
