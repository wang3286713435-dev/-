import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./messages.ts', import.meta.url), 'utf8');
const collaborationSource = readFileSync(
  new URL('./collaboration.ts', import.meta.url),
  'utf8'
);

test('uses authenticated DataHub cross-project message summary routes', () => {
  assert.match(source, /\/api\/core\/collaboration\/messages\/inbox/);
  assert.match(source, /\/api\/core\/collaboration\/messages\/unread-summary/);
  assert.match(source, /cursor/);
  assert.match(source, /limit/);
  assert.doesNotMatch(source, /\.slice\(/);
});

test('conversation launch binds the exact project and opaque conversation id', () => {
  assert.match(collaborationSource, /issueCollaborationMessageLaunchTicket/);
  assert.match(collaborationSource, /target:\s*'MESSAGES'/);
  assert.match(collaborationSource, /conversationId:\s*normalizedConversationId/);
  assert.match(collaborationSource, /\^cnv_\[0-9a-f\]\{32\}\$/);
  assert.match(collaborationSource, /validateCollaborationLaunchUrl/);
});
