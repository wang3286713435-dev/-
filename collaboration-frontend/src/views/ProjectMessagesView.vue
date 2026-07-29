<template>
  <WorkspaceShell
    v-if="validProjectId"
    :project-id="projectId"
    :project-name="context?.projectName || workspaceSession?.projectName"
    :role-name="context?.roleName || workspaceSession?.roleName"
    :permissions="context?.permissions"
    :bim-ready="Boolean(context?.readyModels?.length)"
  >
    <section class="workspace-view messages-view" :aria-busy="pageState === 'loading'">
      <header v-if="pageState !== 'forbidden'" class="page-heading messages-view__heading">
        <div>
          <p class="eyebrow">当前项目</p>
          <h1>项目消息</h1>
          <p>在当前项目中进行全员讨论和一对一沟通。</p>
        </div>
        <button
          v-if="pageState === 'ready'"
          ref="mentionToggleButton"
          class="secondary-button"
          type="button"
          :aria-pressed="mentionInboxOpen ? 'true' : 'false'"
          @click="toggleMentionInbox"
        >
          提及我的<span v-if="totalMentionCount > 0"> ({{ totalMentionCount }})</span>
        </button>
      </header>

      <div v-if="pageState === 'loading'" class="messages-view__skeleton" role="status">
        <span /><span /><span />
        <p class="sr-only">正在读取项目消息…</p>
      </div>

      <div v-else-if="pageState === 'expired'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目会话已失效</h2>
        <p>{{ localSessionError || errorMessage }}</p>
        <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
      </div>

      <div v-else-if="pageState === 'forbidden'" class="inline-state inline-state--bordered" role="status">
        <h1>消息功能未开通</h1>
        <p>{{ localActionForbidden ? '你的项目消息权限已被收回。' : '当前角色不包含项目消息查看权限。' }}</p>
        <RouterLink
          class="primary-button"
          :to="{ name: 'project-overview', params: { projectId } }"
        >
          返回项目概览
        </RouterLink>
      </div>

      <div v-else-if="pageState === 'error'" class="inline-state inline-state--bordered" role="alert">
        <h2>项目消息加载失败</h2>
        <p>{{ errorMessage }}</p>
        <button class="primary-button" type="button" @click="loadWorkspace">重新加载</button>
      </div>

      <div
        v-else-if="pageState === 'ready' && workspaceSession && context"
        class="messages-workspace"
      >
        <p
          v-if="readOnlyMessages"
          class="messages-workspace__read-only"
          role="status"
        >
          项目已归档，当前仅可查看历史消息。
        </p>
        <ConversationList
          :class="{ 'conversation-history-error': Boolean(controllerState.conversationHistoryError) }"
          :conversations="controllerState.conversations"
          :active-conversation-id="controllerState.activeConversationId"
          :loading="controllerState.conversationsLoading"
          :error-message="controllerState.conversationError"
          :history-error-message="controllerState.conversationHistoryError"
          :can-start-direct="canSendMessages"
          :has-more="controllerState.conversationsHasMore"
          :loading-more="controllerState.conversationsHistoryLoading"
          @select="openConversation"
          @retry="reloadConversations"
          @start-direct="openDirectPicker"
          @load-more="loadMoreConversations"
          @retry-history="loadMoreConversations"
        />

        <div class="messages-workspace__thread">
          <DirectConversationPicker
            v-if="directPickerOpen"
            :candidates="mentionCandidates"
            :loading="candidatesLoading"
            :error-message="candidateError"
            :busy-member-id="directBusyMemberId"
            @search="searchDirectCandidates"
            @select="createDirectConversation"
            @close="closeDirectPicker()"
          />
          <template v-else>
            <div
              v-if="controllerState.messageHistoryError"
              class="message-inline-error message-history-error messages-workspace__older"
              role="alert"
            >
              <p>{{ controllerState.messageHistoryError }}</p>
              <button
                class="text-button"
                type="button"
                :disabled="olderLoading"
                @click="loadOlder"
              >
                {{ olderLoading ? '加载中…' : '重试加载更早消息' }}
              </button>
            </div>
            <button
              v-else-if="controllerState.hasOlder"
              class="text-button messages-workspace__older"
              type="button"
              :disabled="olderLoading"
              @click="loadOlder"
            >
              {{ olderLoading ? '加载中…' : '查看更早消息' }}
            </button>
            <MessageThread
              :active-conversation-id="controllerState.activeConversationId"
              :conversation-type="activeConversation?.type"
              :title="activeConversation?.title"
              :messages="controllerState.messages"
              :latest-sequence="controllerState.latestSequence"
              :last-read-sequence="lastReadSequence"
              :loading="controllerState.messagesLoading"
              :error-message="controllerState.messageError"
              :current-member-id="currentMemberId"
              @retry="retryActiveConversation"
            />
            <MessageComposer
              v-if="controllerState.activeConversationId"
              v-model="draft"
              :mention-candidates="mentionCandidates"
              :can-send="canSendMessages"
              :can-mention="canMentionMembers"
              :sending="sending"
              :error-message="sendError"
              :candidate-loading="candidatesLoading"
              :candidate-error-message="candidateError"
              @candidate-search="searchMentionCandidates"
              @candidate-search-close="cancelCandidateSearch"
              @send="sendDraft"
            />
          </template>
        </div>

        <aside
          v-if="mentionInboxOpen"
          ref="mentionInboxElement"
          class="mention-inbox"
          aria-label="提及我的消息"
          tabindex="-1"
        >
          <header>
            <div><p class="eyebrow">待响应</p><h2>提及我的</h2></div>
            <button class="text-button" type="button" @click="closeMentionInbox">关闭</button>
          </header>
          <div v-if="mentionsLoading" role="status">正在读取提及消息…</div>
          <p v-else-if="mentionError" class="form-message form-message--error" role="alert">
            {{ mentionError }}
          </p>
          <p v-else-if="mentions.length === 0" class="mention-inbox__empty">暂无提及你的消息。</p>
          <ol v-else>
            <li v-for="message in mentions" :key="message.messageId">
              <button type="button" @click="openMention(message.conversationId)">
                <strong>{{ message.sender.displayName }}</strong>
                <span>{{ message.text }}</span>
                <time :datetime="message.createdAt">{{ formatShortTime(message.createdAt) }}</time>
              </button>
            </li>
          </ol>
          <div
            v-if="mentionHistoryError"
            class="form-message form-message--error mention-history-error"
            role="alert"
          >
            <p>{{ mentionHistoryError }}</p>
            <button
              class="text-button"
              type="button"
              :disabled="mentionsHistoryLoading"
              @click="loadOlderMentions"
            >
              {{ mentionsHistoryLoading ? '加载中…' : '重试加载更早提及' }}
            </button>
          </div>
          <button
            v-else-if="mentionsHasOlder"
            class="text-button mention-inbox__more"
            type="button"
            :disabled="mentionsHistoryLoading"
            @click="loadOlderMentions"
          >
            {{ mentionsHistoryLoading ? '加载中…' : '加载更早的提及' }}
          </button>
        </aside>
      </div>
    </section>
  </WorkspaceShell>

  <main v-else class="auth-page auth-page--compact">
    <section class="auth-panel inline-state" role="alert">
      <h1>项目地址无效</h1>
      <p>请返回项目大厅，重新选择一个已授权项目。</p>
      <RouterLink class="primary-button" to="/projects">返回项目大厅</RouterLink>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import {
  getUnreadSummary,
  listConversationMessages,
  listMentionCandidates,
  listMyMentions,
  listProjectConversations,
  markConversationRead,
  sendConversationMessage,
  startDirectConversation
} from '@/api/messages';
import WorkspaceShell from '@/components/WorkspaceShell.vue';
import ConversationList from '@/components/messages/ConversationList.vue';
import DirectConversationPicker from '@/components/messages/DirectConversationPicker.vue';
import MessageComposer from '@/components/messages/MessageComposer.vue';
import MessageThread from '@/components/messages/MessageThread.vue';
import { buildSendMessagePayload } from '@/components/messages/message-composer-state';
import { createMessageSendAttemptTracker } from '@/components/messages/message-send-attempt-state';
import {
  createDebouncedMemberSearch,
  type MemberSearchInput,
  type MemberSearchRequest,
  type MemberSearchSurface
} from '@/components/messages/debounced-member-search';
import {
  createMessageWorkspaceController,
  isDecimalSequenceAhead
} from '@/components/messages/message-workspace-controller';
import { createPageMessagePoller } from '@/components/messages/page-message-poller';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { friendlyCollaborationError } from '@/api/collaboration';
import { ApiError } from '@/lib/api';
import { hasProjectPermission } from '@/lib/project-roles';
import {
  clearActiveProjectSession,
  isWorkspaceSessionInvalid
} from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  CollaborationMessage,
  CollaborationMessageMention,
  CollaborationMentionCandidate
} from '@/types/messages';

const workspace = useProjectWorkspace();
const {
  projectId,
  validProjectId,
  pageState: workspacePageState,
  workspaceSession,
  context,
  errorMessage,
  loadWorkspace
} = workspace;
const localSessionExpired = ref(false);
const localSessionError = ref('');
const localActionForbidden = ref(false);
const pageState = computed(() => {
  if (localSessionExpired.value) return 'expired';
  if (localActionForbidden.value) return 'forbidden';
  return workspacePageState.value === 'ready'
    && !hasProjectPermission(context.value?.permissions, 'CHAT', 'VIEW')
    ? 'forbidden'
    : workspacePageState.value;
});
const readOnlyMessages = computed(() => Boolean(context.value?.readOnly));
const canSendMessages = computed(() => (
  !readOnlyMessages.value
  &&
  hasProjectPermission(context.value?.permissions, 'CHAT', 'SEND')
));
const controller = createMessageWorkspaceController({
  port: {
    readConversations: (request) => listProjectConversations(
      requireWorkspace(request.projectId),
      {
        cursor: request.cursor,
        afterCursor: request.afterCursor,
        limit: 50,
        signal: request.signal
      }
    ),
    readMessages: (request) => listConversationMessages(
      requireWorkspace(request.projectId),
      request.conversationId,
      {
        beforeCursor: request.beforeCursor,
        afterCursor: request.afterCursor,
        limit: 50,
        signal: request.signal
      }
    )
  }
});
const controllerRevision = ref(0);
const controllerState = computed(() => {
  void controllerRevision.value;
  return controller.state;
});
const activeConversation = computed(() => controllerState.value.conversations.find(
  (conversation) => conversation.conversationId === controllerState.value.activeConversationId
) ?? null);
const canMentionMembers = computed(() => (
  hasProjectPermission(context.value?.permissions, 'CHAT', 'MENTION')
  && activeConversation.value?.type === 'PROJECT_DISCUSSION'
));
const unreadSummary = ref({ unreadCount: 0, mentionCount: 0 });
const totalMentionCount = computed(() => unreadSummary.value.mentionCount);
const mentionCandidates = ref<CollaborationMentionCandidate[]>([]);
const candidatesLoading = ref(false);
const candidateError = ref('');
const directPickerOpen = ref(false);
const directBusyMemberId = ref<string | null>(null);
const directPickerTrigger = ref<HTMLButtonElement | null>(null);
const currentMemberId = ref<string | null>(null);
const draft = ref('');
const sending = ref(false);
const sendError = ref('');
const olderLoading = ref(false);
const lastReadSequence = ref('0');
const mentionInboxOpen = ref(false);
const mentionsLoading = ref(false);
const mentionError = ref('');
const mentionHistoryError = ref('');
const mentions = ref<CollaborationMessage[]>([]);
const mentionHistoryCursor = ref<string | null>(null);
const mentionLiveCursor = ref<string | null>(null);
const mentionsHasOlder = ref(false);
const mentionsHistoryLoading = ref(false);
const mentionToggleButton = ref<HTMLButtonElement | null>(null);
const mentionInboxElement = ref<HTMLElement | null>(null);
let viewGeneration = 0;
let unreadSummaryRequestGeneration = 0;
let sendRequestGeneration = 0;
let olderRequestGeneration = 0;
let directPickerGeneration = 0;
let mentionPanelGeneration = 0;
let mentionInitialController: AbortController | null = null;
let mentionHistoryController: AbortController | null = null;
const MEMBER_SEARCH_DEBOUNCE_MS = 250;
const sendAttemptTracker = createMessageSendAttemptTracker({
  createKey: createClientMessageKey
});
const candidateSearch = createDebouncedMemberSearch({
  delayMs: MEMBER_SEARCH_DEBOUNCE_MS,
  execute: async (request) => {
    const result = await listMentionCandidates(
      requireWorkspace(request.projectId),
      {
        query: request.query,
        limit: 50,
        signal: request.signal
      }
    );
    if (result.projectId !== request.projectId) {
      throw new Error('成员列表与当前项目不一致');
    }
    return result;
  },
  loading: (request, loading) => {
    if (!isCandidateRequestCurrent(request)) return;
    candidatesLoading.value = loading;
    if (loading) {
      candidateError.value = '';
      mentionCandidates.value = [];
    }
  },
  accept: (request, result) => {
    if (!isCandidateRequestCurrent(request)) return;
    mentionCandidates.value = result.items;
  },
  reject: (request, error) => {
    if (!isCandidateRequestCurrent(request)) return;
    if (handleRequestError(
      error,
      request.projectId,
      controller.state.activeConversationId,
      request.viewGeneration
    )) return;
    candidateError.value = friendlyCollaborationError(error);
  }
});

const poller = createPageMessagePoller({
  intervalMs: 3_000,
  poll: async (signal) => {
    const expectedProjectId = controller.state.projectId;
    const expectedConversationId = controller.state.activeConversationId;
    const expectedGeneration = viewGeneration;
    if (!expectedProjectId || pageState.value !== 'ready') return;
    try {
      await controller.refreshConversations(signal);
      syncController();
      if (expectedConversationId) {
        const merged = await controller.refreshMessages(signal);
        syncController();
        if (
          merged
          && isCurrentView(expectedProjectId, expectedConversationId, expectedGeneration)
        ) {
          await markActiveThreadRead(
            expectedProjectId,
            expectedConversationId,
            expectedGeneration,
            false
          );
        }
      }
      await refreshUnreadSummary(expectedProjectId, expectedGeneration, signal);
      if (mentionInboxOpen.value && mentionLiveCursor.value) {
        await refreshMentions(
          expectedProjectId,
          expectedGeneration,
          signal
        );
      }
    } catch (error) {
      handleRequestError(error, expectedProjectId, expectedConversationId, expectedGeneration);
      throw error;
    }
  }
});

watch(
  () => [
    workspacePageState.value,
    context.value?.projectId,
    context.value?.expiresAt,
    context.value?.permissions?.join('|')
  ],
  ([state, nextProjectId]) => {
    if (state !== 'ready' || typeof nextProjectId !== 'number') {
      poller.stop();
      resetUnreadSummary();
      return;
    }
    if (!hasProjectPermission(context.value?.permissions, 'CHAT', 'VIEW')) {
      revokeMessagingAccess();
      return;
    }
    void initializeMessages(nextProjectId);
  }
);

onMounted(() => {
  document.addEventListener('visibilitychange', handleVisibilityChange);
  poller.setVisible(!document.hidden);
});
onBeforeUnmount(() => {
  viewGeneration += 1;
  candidateSearch.cancel();
  cancelMentionInboxRequests();
  poller.stop();
  document.removeEventListener('visibilitychange', handleVisibilityChange);
});

async function initializeMessages(nextProjectId: number): Promise<void> {
  const generation = ++viewGeneration;
  resetUnreadSummary();
  poller.stop();
  closeDirectPicker(false);
  cancelMentionInboxRequests();
  resetThreadOperationState();
  localSessionExpired.value = false;
  localSessionError.value = '';
  localActionForbidden.value = false;
  currentMemberId.value = null;
  mentionInboxOpen.value = false;
  mentions.value = [];
  mentionHistoryCursor.value = null;
  mentionLiveCursor.value = null;
  mentionsHasOlder.value = false;
  mentionHistoryError.value = '';
  mentionsHistoryLoading.value = false;
  controller.openProject(nextProjectId);
  syncController();
  try {
    const loaded = await controller.loadConversations();
    syncController();
    if (!loaded || generation !== viewGeneration || projectId.value !== nextProjectId) return;
    await refreshUnreadSummary(nextProjectId, generation);
    const firstConversation = controller.state.conversations.find(
      (conversation) => conversation.type === 'PROJECT_DISCUSSION'
    ) ?? controller.state.conversations[0];
    if (firstConversation) await openConversation(firstConversation.conversationId, false);
    if (generation === viewGeneration && pageState.value === 'ready') poller.start();
  } catch (error) {
    handleRequestError(error, nextProjectId, null, generation);
  }
}

async function reloadConversations(): Promise<void> {
  const currentProjectId = projectId.value;
  const generation = viewGeneration;
  if (!currentProjectId) return;
  try {
    await controller.loadConversations();
    syncController();
  } catch (error) {
    handleRequestError(error, currentProjectId, controller.state.activeConversationId, generation);
  }
}

async function loadMoreConversations(): Promise<void> {
  const currentProjectId = projectId.value;
  const generation = viewGeneration;
  if (!currentProjectId) return;
  try {
    await controller.loadOlderConversations();
    syncController();
  } catch (error) {
    handleRequestError(
      error,
      currentProjectId,
      controller.state.activeConversationId,
      generation
    );
  }
}

async function openConversation(conversationId: string, restartPolling = true): Promise<void> {
  const currentProjectId = projectId.value;
  const generation = viewGeneration;
  if (!currentProjectId) return;
  poller.stop();
  closeDirectPicker(false);
  if (controller.state.activeConversationId !== conversationId) {
    resetThreadOperationState();
  }
  lastReadSequence.value = '0';
  try {
    const opened = await controller.openConversation(conversationId);
    syncController();
    if (!opened || !isCurrentView(currentProjectId, conversationId, generation)) return;
    await markActiveThreadRead(currentProjectId, conversationId, generation);
    if (restartPolling && pageState.value === 'ready') poller.start();
  } catch (error) {
    handleRequestError(error, currentProjectId, conversationId, generation);
  }
}

async function retryActiveConversation(): Promise<void> {
  const conversationId = controller.state.activeConversationId;
  if (conversationId) await openConversation(conversationId);
}

async function loadOlder(): Promise<void> {
  const currentProjectId = projectId.value;
  const conversationId = controller.state.activeConversationId;
  const generation = viewGeneration;
  if (!currentProjectId || !conversationId || olderLoading.value) return;
  const requestGeneration = ++olderRequestGeneration;
  olderLoading.value = true;
  try {
    await controller.loadOlderMessages();
    syncController();
  } catch (error) {
    handleRequestError(error, currentProjectId, conversationId, generation);
  } finally {
    if (requestGeneration === olderRequestGeneration) {
      olderLoading.value = false;
    }
  }
}

function openDirectPicker(trigger: HTMLButtonElement): void {
  if (!canSendMessages.value) return;
  directPickerTrigger.value = trigger;
  candidateSearch.cancel();
  directPickerGeneration += 1;
  directPickerOpen.value = true;
  searchDirectCandidates('');
}

function closeDirectPicker(restoreFocus = true): void {
  directPickerGeneration += 1;
  directPickerOpen.value = false;
  directBusyMemberId.value = null;
  cancelCandidateSearch();
  if (restoreFocus && directPickerTrigger.value) {
    void nextTick(() => {
      directPickerTrigger.value?.focus();
      directPickerTrigger.value = null;
    });
  } else {
    directPickerTrigger.value = null;
  }
}

function searchDirectCandidates(query: string): void {
  scheduleCandidateSearch('DIRECT', query);
}

function searchMentionCandidates(query: string): void {
  scheduleCandidateSearch('MENTION', query);
}

function scheduleCandidateSearch(surface: MemberSearchSurface, query: string): void {
  const currentProjectId = projectId.value;
  if (!currentProjectId) return;
  if (surface === 'DIRECT' && (!directPickerOpen.value || !canSendMessages.value)) return;
  if (surface === 'MENTION' && !canMentionMembers.value) return;
  candidateSearch.schedule({
    projectId: currentProjectId,
    viewGeneration,
    surface,
    query
  });
}

function cancelCandidateSearch(): void {
  candidateSearch.cancel();
  candidatesLoading.value = false;
  candidateError.value = '';
  mentionCandidates.value = [];
}

function isCandidateRequestCurrent(request: MemberSearchInput | MemberSearchRequest): boolean {
  if (
    request.viewGeneration !== viewGeneration
    || projectId.value !== request.projectId
  ) return false;
  if (request.surface === 'DIRECT') return directPickerOpen.value;
  return canMentionMembers.value && !directPickerOpen.value;
}

async function createDirectConversation(memberId: string): Promise<void> {
  const currentProjectId = projectId.value;
  const generation = viewGeneration;
  const pickerGeneration = directPickerGeneration;
  if (!currentProjectId || !canSendMessages.value || directBusyMemberId.value) return;
  directBusyMemberId.value = memberId;
  candidateError.value = '';
  try {
    const result = await startDirectConversation(
      requireWorkspace(currentProjectId),
      { memberId }
    );
    if (result.projectId !== currentProjectId) throw new Error('新对话与当前项目不一致');
    if (
      generation !== viewGeneration
      || projectId.value !== currentProjectId
      || pickerGeneration !== directPickerGeneration
      || !directPickerOpen.value
    ) return;
    controller.upsertConversation(result.conversation);
    syncController();
    await openConversation(result.conversation.conversationId);
  } catch (error) {
    if (
      generation === viewGeneration
      && projectId.value === currentProjectId
      && pickerGeneration === directPickerGeneration
      && directPickerOpen.value
    ) {
      if (!handleRequestError(
        error,
        currentProjectId,
        controller.state.activeConversationId,
        generation
      )) candidateError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (
      generation === viewGeneration
      && projectId.value === currentProjectId
      && pickerGeneration === directPickerGeneration
      && directPickerOpen.value
    ) {
      directBusyMemberId.value = null;
    }
  }
}

async function sendDraft(input: {
  content: string;
  selectedMentions: CollaborationMessageMention[];
}): Promise<void> {
  const currentProjectId = projectId.value;
  const conversationId = controller.state.activeConversationId;
  const generation = viewGeneration;
  if (!currentProjectId || !conversationId || !canSendMessages.value || sending.value) return;
  const requestGeneration = ++sendRequestGeneration;
  sending.value = true;
  sendError.value = '';
  let request: ReturnType<typeof sendAttemptTracker.prepare> | null = null;
  let accepted = false;
  try {
    const payload = buildSendMessagePayload({
      content: input.content,
      selectedMentions: canMentionMembers.value ? input.selectedMentions : []
    });
    request = sendAttemptTracker.prepare(
      payload,
      `${currentProjectId}:${conversationId}`
    );
    const result = await sendConversationMessage(
      requireWorkspace(currentProjectId),
      conversationId,
      request
    );
    if (
      result.projectId !== currentProjectId
      || result.conversationId !== conversationId
      || result.clientMessageKey !== request.clientMessageKey
      || result.message.conversationId !== conversationId
    ) throw new Error('发送结果与当前会话不一致');
    sendAttemptTracker.succeed(request);
    accepted = true;
    if (
      requestGeneration !== sendRequestGeneration
      || !isCurrentView(currentProjectId, conversationId, generation)
    ) return;
    currentMemberId.value = result.message.sender.memberId;
    draft.value = '';
    try {
      await controller.refreshMessages();
      syncController();
      await markActiveThreadRead(currentProjectId, conversationId, generation);
      await controller.refreshConversations();
      syncController();
    } catch (syncError) {
      handleRequestError(
        syncError,
        currentProjectId,
        conversationId,
        generation
      );
    }
  } catch (error) {
    if (request && !accepted) sendAttemptTracker.fail(request, error);
    if (isCurrentView(currentProjectId, conversationId, generation)) {
      sendError.value = friendlyCollaborationError(error);
      handleRequestError(error, currentProjectId, conversationId, generation);
    }
  } finally {
    if (requestGeneration === sendRequestGeneration) sending.value = false;
  }
}

async function markActiveThreadRead(
  expectedProjectId: number,
  expectedConversationId: string,
  generation: number,
  refreshSummary = true
): Promise<void> {
  if (readOnlyMessages.value) return;
  const latest = controller.state.messages.at(-1);
  if (!latest || latest.conversationId !== expectedConversationId) return;
  if (!isDecimalSequenceAhead(latest.sequence, lastReadSequence.value)) return;
  const result = await markConversationRead(
    requireWorkspace(expectedProjectId),
    expectedConversationId,
    { lastReadMessageId: latest.messageId }
  );
  if (
    result.projectId !== expectedProjectId
    || result.conversationId !== expectedConversationId
    || result.lastReadMessageId !== latest.messageId
  ) throw new Error('已读位置与当前会话不一致');
  if (isCurrentView(expectedProjectId, expectedConversationId, generation)) {
    lastReadSequence.value = result.lastReadSequence;
    if (refreshSummary) await refreshUnreadSummary(expectedProjectId, generation);
  }
}

async function refreshUnreadSummary(
  expectedProjectId: number,
  generation: number,
  signal?: AbortSignal
): Promise<boolean> {
  const requestGeneration = ++unreadSummaryRequestGeneration;
  try {
    const result = await getUnreadSummary(
      requireWorkspace(expectedProjectId),
      { signal }
    );
    if (result.projectId !== expectedProjectId) {
      throw new Error('未读汇总与当前项目不一致');
    }
    if (
      requestGeneration !== unreadSummaryRequestGeneration
      || generation !== viewGeneration
      || projectId.value !== expectedProjectId
      || controller.state.projectId !== expectedProjectId
    ) return false;
    unreadSummary.value = {
      unreadCount: result.unreadCount,
      mentionCount: result.mentionCount
    };
    return true;
  } catch (error) {
    if (
      requestGeneration === unreadSummaryRequestGeneration
      && generation === viewGeneration
      && projectId.value === expectedProjectId
    ) resetUnreadSummary();
    if (isUnreadSummaryAccessFailure(error)) throw error;
    return false;
  }
}

function isUnreadSummaryAccessFailure(error: unknown): boolean {
  return (
    error instanceof ApiError
    && error.code === 'COLLAB_ACTION_FORBIDDEN'
  ) || isWorkspaceSessionInvalid(error);
}

function resetUnreadSummary(): void {
  unreadSummaryRequestGeneration += 1;
  unreadSummary.value = { unreadCount: 0, mentionCount: 0 };
}

async function toggleMentionInbox(): Promise<void> {
  if (mentionInboxOpen.value) {
    closeMentionInbox();
    return;
  }
  cancelMentionInboxRequests();
  mentionInboxOpen.value = true;
  mentions.value = [];
  mentionHistoryCursor.value = null;
  mentionLiveCursor.value = null;
  mentionsHasOlder.value = false;
  mentionHistoryError.value = '';
  await nextTick();
  mentionInboxElement.value?.focus();
  const currentProjectId = projectId.value;
  const generation = viewGeneration;
  if (!currentProjectId) return;
  const panelGeneration = mentionPanelGeneration;
  const abortController = new AbortController();
  mentionInitialController = abortController;
  mentionsLoading.value = true;
  mentionError.value = '';
  try {
    const result = await listMyMentions(
      requireWorkspace(currentProjectId),
      {
        beforeCursor: null,
        afterCursor: null,
        limit: 50,
        signal: abortController.signal
      }
    );
    if (result.projectId !== currentProjectId) throw new Error('提及消息与当前项目不一致');
    if (
      generation !== viewGeneration
      || panelGeneration !== mentionPanelGeneration
      || projectId.value !== currentProjectId
      || !mentionInboxOpen.value
    ) return;
    mentions.value = mergeMentions(result.items);
    mentionHistoryCursor.value = result.olderCursor;
    mentionLiveCursor.value = result.incrementalCursor;
    mentionsHasOlder.value = result.hasOlder;
  } catch (error) {
    if (abortController.signal.aborted) return;
    if (
      generation === viewGeneration
      && panelGeneration === mentionPanelGeneration
      && projectId.value === currentProjectId
      && mentionInboxOpen.value
    ) {
      mentionError.value = friendlyCollaborationError(error);
      handleRequestError(error, currentProjectId, controller.state.activeConversationId, generation);
    }
  } finally {
    if (
      generation === viewGeneration
      && panelGeneration === mentionPanelGeneration
      && projectId.value === currentProjectId
    ) {
      if (mentionInitialController === abortController) mentionInitialController = null;
      mentionsLoading.value = false;
    }
  }
}

async function loadOlderMentions(): Promise<void> {
  const currentProjectId = projectId.value;
  const generation = viewGeneration;
  const panelGeneration = mentionPanelGeneration;
  const beforeCursor = mentionHistoryCursor.value;
  if (
    !currentProjectId
    || !beforeCursor
    || !mentionsHasOlder.value
    || mentionsHistoryLoading.value
  ) return;
  mentionsHistoryLoading.value = true;
  const abortController = new AbortController();
  mentionHistoryController = abortController;
  mentionHistoryError.value = '';
  try {
    const result = await listMyMentions(
      requireWorkspace(currentProjectId),
      { beforeCursor, afterCursor: null, limit: 50, signal: abortController.signal }
    );
    if (result.projectId !== currentProjectId) throw new Error('提及消息与当前项目不一致');
    if (
      generation !== viewGeneration
      || panelGeneration !== mentionPanelGeneration
      || projectId.value !== currentProjectId
      || !mentionInboxOpen.value
      || mentionHistoryCursor.value !== beforeCursor
    ) return;
    mentions.value = mergeMentions([...result.items, ...mentions.value]);
    mentionHistoryCursor.value = result.olderCursor;
    mentionsHasOlder.value = result.hasOlder;
  } catch (error) {
    if (abortController.signal.aborted) return;
    if (
      generation === viewGeneration
      && panelGeneration === mentionPanelGeneration
      && projectId.value === currentProjectId
      && mentionInboxOpen.value
    ) {
      if (!handleRequestError(
        error,
        currentProjectId,
        controller.state.activeConversationId,
        generation
      )) mentionHistoryError.value = friendlyCollaborationError(error);
    }
  } finally {
    if (
      generation === viewGeneration
      && panelGeneration === mentionPanelGeneration
      && projectId.value === currentProjectId
    ) {
      if (mentionHistoryController === abortController) mentionHistoryController = null;
      mentionsHistoryLoading.value = false;
    }
  }
}

async function refreshMentions(
  expectedProjectId: number,
  generation: number,
  signal?: AbortSignal
): Promise<void> {
  const afterCursor = mentionLiveCursor.value;
  const panelGeneration = mentionPanelGeneration;
  if (!afterCursor || !mentionInboxOpen.value) return;
  const result = await listMyMentions(
    requireWorkspace(expectedProjectId),
    { beforeCursor: null, afterCursor, limit: 50, signal }
  );
  if (result.projectId !== expectedProjectId) {
    throw new Error('提及消息与当前项目不一致');
  }
  if (
    generation !== viewGeneration
    || panelGeneration !== mentionPanelGeneration
    || projectId.value !== expectedProjectId
    || !mentionInboxOpen.value
    || mentionLiveCursor.value !== afterCursor
  ) return;
  mentions.value = mergeMentions([...mentions.value, ...result.items]);
  mentionLiveCursor.value = result.incrementalCursor;
}

function closeMentionInbox(): void {
  mentionInboxOpen.value = false;
  cancelMentionInboxRequests();
  void nextTick(() => mentionToggleButton.value?.focus());
}

function cancelMentionInboxRequests(): void {
  mentionPanelGeneration += 1;
  mentionInitialController?.abort();
  mentionInitialController = null;
  mentionHistoryController?.abort();
  mentionHistoryController = null;
  mentionsLoading.value = false;
  mentionsHistoryLoading.value = false;
}

function resetThreadOperationState(): void {
  sendRequestGeneration += 1;
  olderRequestGeneration += 1;
  sending.value = false;
  sendError.value = '';
  olderLoading.value = false;
  draft.value = '';
  sendAttemptTracker.reset();
}

async function openMention(conversationId: string): Promise<void> {
  closeMentionInbox();
  await openConversation(conversationId);
}

function mergeMentions(items: CollaborationMessage[]): CollaborationMessage[] {
  return [...new Map(items.map((message) => [message.messageId, message])).values()];
}

function handleVisibilityChange(): void {
  poller.setVisible(!document.hidden);
}

function handleRequestError(
  error: unknown,
  expectedProjectId: number,
  expectedConversationId: string | null,
  generation: number
): boolean {
  if (generation !== viewGeneration || projectId.value !== expectedProjectId) return false;
  syncController();
  if (
    error instanceof ApiError
    && error.code === 'COLLAB_ACTION_FORBIDDEN'
  ) {
    revokeMessagingAccess();
    return true;
  }
  if (
    expectedConversationId
    && controller.state.activeConversationId !== expectedConversationId
  ) return false;
  if (!isWorkspaceSessionInvalid(error)) return false;
  poller.stop();
  resetUnreadSummary();
  clearActiveProjectSession(window.sessionStorage);
  localSessionError.value = friendlyCollaborationError(error);
  localSessionExpired.value = true;
  return true;
}

function revokeMessagingAccess(): void {
  if (localActionForbidden.value) return;
  localActionForbidden.value = true;
  viewGeneration += 1;
  poller.stop();
  closeDirectPicker(false);
  cancelCandidateSearch();
  cancelMentionInboxRequests();
  resetThreadOperationState();
  resetUnreadSummary();
  mentionInboxOpen.value = false;
  mentions.value = [];
  mentionHistoryCursor.value = null;
  mentionLiveCursor.value = null;
  mentionsHasOlder.value = false;
  mentionError.value = '';
  mentionHistoryError.value = '';
  candidatesLoading.value = false;
  candidateError.value = '';
  mentionCandidates.value = [];
  directBusyMemberId.value = null;
  currentMemberId.value = null;
  lastReadSequence.value = '0';
  controller.revokeAccess();
  syncController();
}

function isCurrentView(
  expectedProjectId: number,
  expectedConversationId: string,
  generation: number
): boolean {
  return generation === viewGeneration
    && projectId.value === expectedProjectId
    && controller.state.projectId === expectedProjectId
    && controller.state.activeConversationId === expectedConversationId;
}

function requireWorkspace(expectedProjectId: number): ActiveCollaborationWorkspace {
  const current = workspaceSession.value;
  if (!current || current.projectId !== expectedProjectId) {
    throw new Error('项目会话已失效，请从项目大厅重新进入');
  }
  return current;
}

function syncController(): void {
  controllerRevision.value += 1;
}

function createClientMessageKey(): string {
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  return `client_${[...bytes].map((value) => value.toString(16).padStart(2, '0')).join('')}`;
}

function formatShortTime(value: string): string {
  const parsed = new Date(value);
  if (!Number.isFinite(parsed.valueOf())) return '';
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit'
  }).format(parsed);
}
</script>
