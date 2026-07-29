import assert from 'node:assert/strict';
import test from 'node:test';

import {
  buildSendMessageRequest,
  reconcileMentionTokens,
  removeMentionToken
} from './message-composer-state';

test('the composer sends only unique mentioned members still present in the text', () => {
  const request = buildSendMessageRequest({
    content: '  @张工 请审核，李工无需处理。  ',
    selectedMentions: [{ memberId: 'member-zhang', displayName: '张工' }, {
      memberId: 'member-li',
      displayName: '李工'
    }, {
      memberId: 'member-zhang',
      displayName: '张工'
    }],
    clientMessageKey: 'client-message-0001'
  });

  assert.deepEqual(request, {
    clientMessageKey: 'client-message-0001',
    type: 'TEXT',
    text: '@张工 请审核，李工无需处理。',
    mentionedMemberIds: ['member-zhang'],
  });
});

test('same-name members consume distinct visible mention occurrences', () => {
  const selectedMentions = [
    { memberId: 'member-zhang-a', displayName: '张工' },
    { memberId: 'member-zhang-b', displayName: '张工' }
  ];

  assert.deepEqual(
    reconcileMentionTokens('@张工 请复核', selectedMentions),
    [selectedMentions[0]]
  );
  assert.deepEqual(
    buildSendMessageRequest({
      content: '@张工 请复核',
      selectedMentions,
      clientMessageKey: 'client-message-same-name'
    }).mentionedMemberIds,
    ['member-zhang-a']
  );
});

test('removing one same-name mention removes only its selected visible token', () => {
  const selectedMentions = [
    { memberId: 'member-zhang-a', displayName: '张工' },
    { memberId: 'member-zhang-b', displayName: '张工' }
  ];

  assert.deepEqual(
    removeMentionToken('@张工 跟进，@张工 复核', selectedMentions, 'member-zhang-b'),
    {
      content: '@张工 跟进，复核',
      selectedMentions: [selectedMentions[0]]
    }
  );
});

test('accepts a message containing exactly 4000 Unicode code points', () => {
  const content = '😀'.repeat(4_000);

  const request = buildSendMessageRequest({
    content,
    selectedMentions: [],
    clientMessageKey: 'client-message-unicode-limit'
  });

  assert.equal(request.text, content);
});

test('rejects a message containing 4001 Unicode code points', () => {
  assert.throws(
    () => buildSendMessageRequest({
      content: '😀'.repeat(4_001),
      selectedMentions: [],
      clientMessageKey: 'client-message-unicode-over-limit'
    }),
    /4000/
  );
});
