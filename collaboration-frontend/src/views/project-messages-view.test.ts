import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./ProjectMessagesView.vue', import.meta.url), 'utf8');

test('direct message route checks CHAT VIEW before mounting project message content', () => {
  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(
    source,
    /!hasProjectPermission\(context\.value\?\.permissions,\s*'CHAT',\s*'VIEW'\)/
  );
  assert.match(source, /v-else-if="pageState === 'forbidden'"/);
  assert.match(source, /消息功能未开通/);
  assert.match(source, /v-else-if="pageState === 'ready' && workspaceSession && context"/);
});

test('archived message workspace remains readable without writing a read position', () => {
  assert.match(
    source,
    /const readOnlyMessages = computed\(\(\) => Boolean\(context\.value\?\.readOnly\)\)/
  );
  assert.match(
    source,
    /async function markActiveThreadRead[\s\S]*?if \(readOnlyMessages\.value\) return;/
  );
  assert.match(
    source,
    /const canSendMessages = computed\(\(\) => \([\s\S]*?!readOnlyMessages\.value[\s\S]*?CHAT', 'SEND'/
  );
  assert.match(source, /项目已归档，当前仅可查看历史消息。/);
});

test('@ mentions are available only in the project discussion conversation', () => {
  assert.match(
    source,
    /hasProjectPermission\(context\.value\?\.permissions,\s*'CHAT',\s*'MENTION'\)[\s\S]*activeConversation\.value\?\.type === 'PROJECT_DISCUSSION'/
  );
  assert.match(
    source,
    /selectedMentions:\s*canMentionMembers\.value\s*\? input\.selectedMentions\s*:\s*\[\]/
  );
});

test('read position advances only when the latest decimal sequence is ahead', () => {
  assert.match(
    source,
    /isDecimalSequenceAhead\(latest\.sequence, lastReadSequence\.value\)/
  );
});

test('message send retries are backed by a persistent pending-attempt tracker', () => {
  assert.match(source, /createMessageSendAttemptTracker/);
  assert.match(source, /sendAttemptTracker\.prepare/);
  assert.match(source, /result\.clientMessageKey !== request\.clientMessageKey/);
  assert.match(source, /sendAttemptTracker\.succeed/);
  assert.match(source, /request && !accepted[\s\S]*sendAttemptTracker\.fail/);
});

test('mention inbox keeps history and live cursors separate and manages focus', () => {
  assert.match(source, /ref="mentionToggleButton"/);
  assert.match(source, /ref="mentionInboxElement"/);
  assert.match(source, /tabindex="-1"/);
  assert.match(source, /mentionInboxElement\.value\?\.focus\(\)/);
  assert.match(source, /mentionToggleButton\.value\?\.focus\(\)/);
  assert.match(source, /\{\s*beforeCursor,\s*afterCursor:\s*null/);
  assert.match(source, /beforeCursor:\s*null,\s*afterCursor,\s*limit:\s*50/);
  assert.match(source, /mentionHistoryCursor\.value = result\.olderCursor/);
  assert.match(source, /mentionLiveCursor\.value = result\.incrementalCursor/);
  assert.match(source, /loadOlderMentions/);
});

test('member search is remote, debounced, and isolated from closed or switched views', () => {
  assert.match(source, /MEMBER_SEARCH_DEBOUNCE_MS\s*=\s*250/);
  assert.match(source, /createDebouncedMemberSearch/);
  assert.match(source, /@search="searchDirectCandidates"/);
  assert.match(source, /@candidate-search="searchMentionCandidates"/);
  assert.match(source, /query:\s*request\.query/);
  assert.match(source, /candidateSearch\.cancel\(\)/);
  assert.match(source, /request\.viewGeneration\s*!==\s*viewGeneration/);
});

test('conversation-scoped async work cannot leave or clear locks in another conversation', () => {
  assert.match(source, /let sendRequestGeneration\s*=\s*0/);
  assert.match(source, /let olderRequestGeneration\s*=\s*0/);
  assert.match(source, /resetThreadOperationState/);
  assert.match(source, /requestGeneration === sendRequestGeneration[\s\S]*sending\.value = false/);
  assert.match(source, /requestGeneration === olderRequestGeneration[\s\S]*olderLoading\.value = false/);
  assert.match(source, /sendAttemptTracker\.reset\(\)/);
});

test('mention inbox close and reopen aborts and invalidates older reads', () => {
  assert.match(source, /let mentionPanelGeneration\s*=\s*0/);
  assert.match(source, /mentionInitialController\?\.abort\(\)/);
  assert.match(source, /mentionHistoryController\?\.abort\(\)/);
  assert.match(source, /signal:\s*abortController\.signal/);
  assert.match(source, /panelGeneration !== mentionPanelGeneration/);
  assert.match(source, /cancelMentionInboxRequests\(\)/);
});

test('closing the direct picker invalidates a late direct-conversation response', () => {
  assert.match(source, /let directPickerGeneration\s*=\s*0/);
  assert.match(source, /const pickerGeneration = directPickerGeneration/);
  assert.match(
    source,
    /pickerGeneration !== directPickerGeneration[\s\S]*!directPickerOpen\.value/
  );
});

test('dynamic CHAT revocation fails closed without clearing the valid workspace', () => {
  assert.match(source, /COLLAB_ACTION_FORBIDDEN/);
  assert.match(source, /localActionForbidden\.value = true/);
  assert.match(source, /controller\.revokeAccess\(\)/);
  assert.match(source, /poller\.stop\(\)/);
  assert.match(source, /viewGeneration \+= 1/);
  const revokeBody = source.match(
    /function revokeMessagingAccess\(\): void \{([\s\S]*?)\n\}/
  )?.[1] ?? '';
  assert.doesNotMatch(revokeBody, /clearActiveProjectSession/);
});

test('explicit reload heals live cursors while history retries stay in place', () => {
  assert.match(
    source,
    /async function reloadConversations[\s\S]*?controller\.loadConversations\(\)/
  );
  assert.match(source, /conversation-history-error/);
  assert.match(source, /messageHistoryError/);
  assert.match(source, /mentionHistoryError/);
  assert.match(
    source,
    /function handleRequestError[\s\S]*?syncController\(\)[\s\S]*?COLLAB_ACTION_FORBIDDEN/
  );
});

test('direct picker restores its trigger and the thread receives a safe current member id', () => {
  assert.match(source, /directPickerTrigger/);
  assert.match(source, /directPickerTrigger\.value\?\.focus\(\)/);
  assert.match(source, /:current-member-id="currentMemberId"/);
  assert.match(source, /currentMemberId\.value = result\.message\.sender\.memberId/);
});

test('project unread badges use the aggregate endpoint and reject stale project responses', () => {
  assert.match(source, /getUnreadSummary/);
  assert.doesNotMatch(
    source,
    /controllerState\.value\.conversations\.reduce\([\s\S]*?conversation\.mentionCount/
  );
  assert.match(
    source,
    /async function refreshUnreadSummary\([\s\S]*?getUnreadSummary\([\s\S]*?result\.projectId !== expectedProjectId[\s\S]*?requestGeneration !== unreadSummaryRequestGeneration[\s\S]*?generation !== viewGeneration[\s\S]*?projectId\.value !== expectedProjectId/
  );
  assert.match(
    source,
    /async function initializeMessages[\s\S]*?resetUnreadSummary\(\)[\s\S]*?refreshUnreadSummary\(nextProjectId, generation\)/
  );
  assert.match(
    source,
    /const poller = createPageMessagePoller\([\s\S]*?refreshUnreadSummary\(expectedProjectId, expectedGeneration, signal\)/
  );
  assert.match(
    source,
    /async function markActiveThreadRead[\s\S]*?refreshUnreadSummary\(expectedProjectId, generation\)/
  );
  assert.match(
    source,
    /function revokeMessagingAccess[\s\S]*?resetUnreadSummary\(\)/
  );
});

test('unread summary fails closed when the workspace is no longer ready', () => {
  assert.match(
    source,
    /if \(state !== 'ready' \|\| typeof nextProjectId !== 'number'\) \{\s*poller\.stop\(\);\s*resetUnreadSummary\(\);\s*return;/
  );
  assert.match(
    source,
    /if \(!isWorkspaceSessionInvalid\(error\)\) return false;\s*poller\.stop\(\);\s*resetUnreadSummary\(\);/
  );
});

test('a transient unread-summary failure cannot permanently stop initialization or thread polling', () => {
  assert.match(
    source,
    /catch \(error\) \{[\s\S]*?resetUnreadSummary\(\);[\s\S]*?if \(isUnreadSummaryAccessFailure\(error\)\) throw error;[\s\S]*?return false;[\s\S]*?\n\}/
  );
  assert.match(
    source,
    /function isUnreadSummaryAccessFailure\(error: unknown\): boolean \{[\s\S]*?COLLAB_ACTION_FORBIDDEN[\s\S]*?isWorkspaceSessionInvalid\(error\)/
  );
  assert.match(
    source,
    /async function initializeMessages[\s\S]*?await refreshUnreadSummary\(nextProjectId, generation\);[\s\S]*?await openConversation\([\s\S]*?poller\.start\(\)/
  );
  assert.match(
    source,
    /async function openConversation[\s\S]*?await markActiveThreadRead\([\s\S]*?if \(restartPolling && pageState\.value === 'ready'\) poller\.start\(\)/
  );
});
