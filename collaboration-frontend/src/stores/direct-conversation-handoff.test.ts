import assert from 'node:assert/strict';
import test from 'node:test';

import { createDirectConversationHandoffStore } from './direct-conversation-handoff';
import type { ConversationSummary } from '@/types/messages';

const conversation: ConversationSummary = {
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
};

test('direct conversation handoff is memory-only, exact-match and one-shot', () => {
  const store = createDirectConversationHandoffStore();
  const handoff = {
    projectId: 503,
    directTarget: 'mbr_0123456789abcdef0123456789abcdef',
    conversation
  };

  store.write(handoff);
  assert.equal(store.take(504, handoff.directTarget), null);
  assert.equal(store.take(503, 'mbr_other_0123456789abcdef'), null);
  assert.deepEqual(store.take(503, handoff.directTarget), handoff);
  assert.equal(store.take(503, handoff.directTarget), null);
});

test('clearing a handoff prevents a stale project or session from consuming it', () => {
  const store = createDirectConversationHandoffStore();
  store.write({
    projectId: 503,
    directTarget: 'mbr_0123456789abcdef0123456789abcdef',
    conversation
  });

  store.clear();

  assert.equal(
    store.take(503, 'mbr_0123456789abcdef0123456789abcdef'),
    null
  );
});

test('clearing a failed navigation version cannot delete a newer handoff', () => {
  const store = createDirectConversationHandoffStore();
  const firstVersion = store.write({
    projectId: 503,
    directTarget: 'mbr_0123456789abcdef0123456789abcdef',
    conversation
  });
  const newerHandoff = {
    projectId: 503,
    directTarget: 'mbr_ffffffffffffffffffffffffffffffff',
    conversation: {
      ...conversation,
      conversationId: 'cnv_ffffffffffffffffffffffffffffffff',
      counterpart: {
        memberId: 'mbr_ffffffffffffffffffffffffffffffff',
        displayName: '王工'
      }
    }
  };
  store.write(newerHandoff);

  store.clear(firstVersion);

  assert.deepEqual(
    store.take(newerHandoff.projectId, newerHandoff.directTarget),
    newerHandoff
  );
});

test('an expired handoff cannot be consumed', () => {
  let now = 1_000;
  const store = createDirectConversationHandoffStore({
    now: () => now,
    ttlMs: 5_000
  });
  store.write({
    projectId: 503,
    directTarget: 'mbr_0123456789abcdef0123456789abcdef',
    conversation
  });

  now += 5_001;

  assert.equal(
    store.take(503, 'mbr_0123456789abcdef0123456789abcdef'),
    null
  );
});
