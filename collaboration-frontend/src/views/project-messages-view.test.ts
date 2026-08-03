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

test('message page reads the shared unread store and never owns unread polling', () => {
  assert.match(source, /import \{ projectUnreadStore \} from '@\/stores\/useProjectUnreadStore'/);
  assert.match(
    source,
    /const totalMentionCount = computed\(\(\) => projectUnreadStore\.mentionCount\.value\)/
  );
  assert.match(
    source,
    /async function markActiveThreadRead[\s\S]*?void projectUnreadStore\.refresh\(\)/
  );
  assert.doesNotMatch(source, /getUnreadSummary/);
  assert.doesNotMatch(source, /const unreadSummary\s*=\s*ref/);
  assert.doesNotMatch(source, /refreshUnreadSummary|resetUnreadSummary|unreadSummaryRequestGeneration/);
});

test('directTarget route intent uses the executable handoff controller and opens before cleanup', () => {
  assert.match(source, /import \{ useRoute, useRouter \} from 'vue-router'/);
  assert.match(source, /createMessageDirectTargetController/);
  assert.match(source, /normalizeMessageDirectTarget\(route\.query\.directTarget\)/);
  assert.match(source, /directConversationHandoffStore\.take\(projectId, directTarget\)/);
  assert.match(
    source,
    /startDirectConversation\([\s\S]*?\{ memberId: directTarget \}[\s\S]*?\{ signal \}/
  );
  assert.match(
    source,
    /onOpen:\s*async \(conversation,\s*intent\) => \{[\s\S]*?controller\.upsertConversation\(conversation\)[\s\S]*?await openConversation\(\s*conversation\.conversationId,[\s\S]*?intent\.signal[\s\S]*?!intent\.isCurrent\(\)/
  );
  assert.match(
    source,
    /supersedePendingDirectTargetOpen\(directTarget\)[\s\S]*?directTargetController\.activate\(activeWorkspace, directTarget\)/
  );
  assert.match(source, /watch\(\s*\(\) => route\.query\.directTarget/);
});

test('opaque conversationId launch intent opens the exact visible conversation before fallback', () => {
  assert.match(source, /normalizeLaunchConversationId\(route\.query\.conversationId\)/);
  assert.match(source, /watch\(\s*\(\) => route\.query\.conversationId/);
  assert.match(
    source,
    /const conversationOutcome = await openRouteConversation\(nextProjectId, generation\)[\s\S]*?conversationOutcome !== 'opened'[\s\S]*?openRouteDirectTarget/
  );
  assert.match(
    source,
    /async function openRouteConversation[\s\S]*?await openConversation\(conversationId, false, true\)/
  );
  assert.match(source, /\^cnv_\[0-9a-f\]\{32\}\$/);
});

test('manual conversation selection cancels intent and cleanup preserves unrelated query', () => {
  assert.match(source, /@select="selectConversation"/);
  assert.match(
    source,
    /async function selectConversation[\s\S]*?directTargetController\.cancel\(directTarget\)[\s\S]*?else \{[\s\S]*?directTargetController\.invalidate\(\)[\s\S]*?openConversation\(conversationId\)/
  );
  assert.match(
    source,
    /const nextQuery = \{ \.\.\.route\.query \};\s*delete nextQuery\.directTarget;[\s\S]*?query: nextQuery/
  );
  assert.match(
    source,
    /expectedTarget !== undefined[\s\S]*?route\.query\.directTarget !== expectedTarget[\s\S]*?return;/
  );
});

test('network and 5xx direct-target failures stay local with an explicit retry', () => {
  assert.match(source, /directTargetState\.retryable/);
  assert.match(source, /暂时无法打开该对话，请重试/);
  assert.match(source, /@click="retryDirectTargetIntent"/);
  assert.match(
    source,
    /async function retryDirectTargetIntent[\s\S]*?openRouteDirectTarget\(currentProjectId, viewGeneration\)/
  );
});

test('workspace loss and unmount cancel direct intent while mention search also requires send access', () => {
  assert.match(
    source,
    /const canMentionMembers = computed\(\(\) => \([\s\S]*?canSendMessages\.value[\s\S]*?CHAT',\s*'MENTION'/
  );
  assert.match(
    source,
    /if \(state !== 'ready' \|\| typeof nextProjectId !== 'number'\) \{[\s\S]*?directTargetController\.invalidate\(\)[\s\S]*?poller\.stop\(\)/
  );
  assert.match(
    source,
    /onBeforeUnmount\(\(\) => \{[\s\S]*?directTargetController\.invalidate\(\)[\s\S]*?poller\.stop\(\)/
  );
  assert.match(
    source,
    /async function initializeMessages[\s\S]*?const generation = \+\+viewGeneration;\s*directTargetController\.invalidate\(\)/
  );
  assert.match(
    source,
    /async function initializeMessages[\s\S]*?invalidDirectTarget\.value = false;/
  );
});

test('one page visibility bridge pauses message polling and is removed on unmount', () => {
  assert.equal(
    source.match(/document\.addEventListener\('visibilitychange'/g)?.length,
    1
  );
  assert.equal(
    source.match(/document\.removeEventListener\('visibilitychange'/g)?.length,
    1
  );
  assert.match(
    source,
    /function handlePageVisibilityChange\(\): void \{\s*poller\.setVisible\(!document\.hidden\);\s*\}/
  );
  assert.match(
    source,
    /onBeforeUnmount\(\(\) => \{[\s\S]*?document\.removeEventListener\('visibilitychange', handlePageVisibilityChange\)[\s\S]*?poller\.stop\(\)/
  );
});

test('direct-target 401 clears global workspace state while 403 only refreshes context', () => {
  assert.match(
    source,
    /onForbidden:\s*async \(\) => \{\s*await loadWorkspace\(\);\s*\}/
  );
  const directOptions = source.match(
    /createMessageDirectTargetController\(\{([\s\S]*?)\n\}\);/
  )?.[1] ?? '';
  assert.doesNotMatch(directOptions, /revokeMessagingAccess/);
  assert.match(
    source,
    /async function handleDirectTargetUnauthorized[\s\S]*?directConversationHandoffStore\.clear\(\)[\s\S]*?projectUnreadStore\.stop\(\)[\s\S]*?clearActiveProjectSession\(window\.sessionStorage\)[\s\S]*?workspaceSession\.value = null[\s\S]*?context\.value = null[\s\S]*?router\.replace\('\/projects'\)/
  );
});
