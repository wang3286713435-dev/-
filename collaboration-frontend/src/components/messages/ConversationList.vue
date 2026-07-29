<template>
  <section class="conversation-list" aria-label="项目会话">
    <div class="conversation-list__heading">
      <div>
        <p class="eyebrow">消息</p>
        <h2>会话</h2>
      </div>
      <button
        v-if="canStartDirect"
        class="text-button"
        type="button"
        @click="handleStartDirect"
      >
        发起对话
      </button>
    </div>

    <div v-if="loading && conversations.length === 0" class="conversation-list__skeleton" role="status">
      <span v-for="index in 4" :key="index" />
      <p class="sr-only">正在读取项目会话…</p>
    </div>
    <div v-if="errorMessage" class="message-inline-error" role="alert">
      <p>{{ errorMessage }}</p>
      <button class="text-button" type="button" @click="$emit('retry')">重新加载</button>
    </div>
    <p v-if="!loading && !errorMessage && conversations.length === 0" class="conversation-list__empty">
      暂无会话。你可以从项目讨论开始协作。
    </p>
    <ol v-if="conversations.length > 0" class="conversation-list__items">
      <li v-for="conversation in conversations" :key="conversation.conversationId">
        <button
          type="button"
          :class="{
            'conversation-list__item--active': conversation.conversationId === activeConversationId
          }"
          :aria-current="conversation.conversationId === activeConversationId ? 'true' : undefined"
          @click="$emit('select', conversation.conversationId)"
        >
          <span class="conversation-list__avatar" aria-hidden="true">
            {{ conversation.type === 'PROJECT_DISCUSSION' ? '讨' : initial(conversation.title) }}
          </span>
          <span class="conversation-list__summary">
            <span class="conversation-list__title-row">
              <strong>{{ conversation.title }}</strong>
              <time v-if="conversation.lastMessage" :datetime="conversation.lastMessage.createdAt">
                {{ formatConversationTime(conversation.lastMessage.createdAt) }}
              </time>
            </span>
            <span class="conversation-list__preview">
              {{ conversation.lastMessage?.text || (conversation.type === 'PROJECT_DISCUSSION'
                ? '所有项目成员可见'
                : '尚无消息') }}
            </span>
          </span>
          <span v-if="conversation.unreadCount > 0" class="conversation-list__unread">
            {{ conversation.unreadCount > 99 ? '99+' : conversation.unreadCount }}
            <span class="sr-only">条未读</span>
          </span>
        </button>
      </li>
    </ol>
    <div
      v-if="historyErrorMessage"
      class="message-inline-error conversation-history-error"
      role="alert"
    >
      <p>{{ historyErrorMessage }}</p>
      <button class="text-button" type="button" @click="$emit('retry-history')">重试加载更多</button>
    </div>
    <button
      v-if="hasMore && !historyErrorMessage"
      class="text-button conversation-list__more"
      type="button"
      :disabled="loadingMore"
      @click="$emit('load-more')"
    >
      {{ loadingMore ? '加载中…' : '加载更多会话' }}
    </button>
  </section>
</template>

<script setup lang="ts">
import type { CollaborationConversationSummary } from '@/types/messages';

withDefaults(defineProps<{
  conversations: CollaborationConversationSummary[];
  activeConversationId?: string | null;
  loading?: boolean;
  errorMessage?: string;
  historyErrorMessage?: string;
  canStartDirect?: boolean;
  hasMore?: boolean;
  loadingMore?: boolean;
}>(), {
  activeConversationId: null,
  loading: false,
  errorMessage: '',
  historyErrorMessage: '',
  canStartDirect: false,
  hasMore: false,
  loadingMore: false
});

const emit = defineEmits<{
  select: [conversationId: string];
  retry: [];
  'start-direct': [trigger: HTMLButtonElement];
  'load-more': [];
  'retry-history': [];
}>();

function handleStartDirect(event: MouseEvent): void {
  emit('start-direct', event.currentTarget as HTMLButtonElement);
}

function initial(value: string): string {
  return value.trim().slice(0, 1) || '会';
}

function formatConversationTime(value: string): string {
  const parsed = new Date(value);
  if (!Number.isFinite(parsed.valueOf())) return '';
  return new Intl.DateTimeFormat('zh-CN', {
    month: 'numeric',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit'
  }).format(parsed);
}
</script>
