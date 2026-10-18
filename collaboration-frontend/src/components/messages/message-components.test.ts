import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function source(name: string): string {
  return readFileSync(new URL(`./${name}.vue`, import.meta.url), 'utf8');
}

test('conversation list exposes discussion and direct conversations as real buttons', () => {
  const value = source('ConversationList');

  assert.match(value, /aria-label="项目会话"/);
  assert.match(value, /type="button"/);
  assert.match(value, /conversation\.unreadCount/);
  assert.match(value, /conversation\.type === 'PROJECT_DISCUSSION'/);
  assert.match(value, /aria-current=/);
  assert.match(value, /v-if="hasMore && !historyErrorMessage"/);
  assert.match(value, /\$emit\('load-more'\)/);
});

test('message thread is an ordered live log with explicit sender and time', () => {
  const value = source('MessageThread');

  assert.match(value, /role="log"/);
  assert.match(value, /aria-live="polite"/);
  assert.match(value, /message\.sender\.displayName/);
  assert.match(value, /<time\s+:datetime="message\.createdAt"/);
  assert.doesNotMatch(value, /v-html/);
});

test('message composer labels text input and gates send and mention capabilities', () => {
  const value = source('MessageComposer');

  assert.match(value, /<label for="project-message-content"/);
  assert.match(value, /:maxlength="MAX_COLLABORATION_MESSAGE_LENGTH"/);
  assert.match(value, /v-if="canMention"/);
  assert.match(value, /:disabled="!canSend \|\| sending/);
  assert.match(value, /aria-label="可提及的项目成员"/);
  assert.match(value, /emit\('candidate-search',\s*mentionQuery\.value\)/);
  assert.match(value, /emit\('candidate-search-close'\)/);
  assert.match(value, /removeMentionToken/);
  assert.match(value, /reconcileMentionTokens/);
  assert.doesNotMatch(value, /contenteditable|v-html/);
});

test('direct conversation picker exposes only server-provided project members', () => {
  const value = source('DirectConversationPicker');

  assert.match(value, /aria-label="发起一对一对话"/);
  assert.match(value, /candidate\.memberId/);
  assert.match(value, /candidate\.displayName/);
  assert.match(value, /\$emit\('select', candidate\.memberId\)/);
  assert.match(value, /emit\('search',\s*query\.value\)/);
  assert.match(value, /ref="searchInput"/);
  assert.match(value, /searchInput\.value\?\.focus\(\)/);
  assert.match(value, /placeholder="输入姓名"/);
  assert.doesNotMatch(value, /userId|projectId\s*:/);
});

test('direct conversation picker announces creation progress and failures', () => {
  const value = source('DirectConversationPicker');

  assert.match(value, /:aria-busy="busyMemberId === candidate\.memberId"/);
  assert.match(
    value,
    /v-if="busyMemberId"[\s\S]*role="status"[\s\S]*aria-live="polite"[\s\S]*正在创建一对一对话/s
  );
  assert.match(
    value,
    /v-else-if="errorMessage"[\s\S]*role="alert"[\s\S]*aria-live="assertive"/s
  );
  assert.doesNotMatch(value, /aria-hidden="true">\s*\{\{\s*busyMemberId/);
});

test('conversation list keeps cached conversations visible beside incremental errors', () => {
  const value = source('ConversationList');

  assert.match(value, /v-if="errorMessage"/);
  assert.match(value, /v-if="conversations\.length > 0"/);
  assert.match(value, /historyErrorMessage/);
  assert.match(value, /\$emit\('retry-history'\)/);
});
