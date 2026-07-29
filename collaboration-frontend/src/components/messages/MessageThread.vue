<template>
  <section class="message-thread" :aria-busy="loading">
    <header class="message-thread__heading">
      <div>
        <p class="eyebrow">{{ conversationType === 'PROJECT_DISCUSSION' ? '全项目' : '一对一' }}</p>
        <h2>{{ title || '请选择会话' }}</h2>
      </div>
      <p v-if="latestSequence !== '0'" class="message-thread__read-state">
        {{ lastReadSequence === latestSequence ? '已读到最新' : '有未读消息' }}
      </p>
    </header>

    <div v-if="errorMessage" class="message-inline-error" role="alert">
      <p>{{ errorMessage }}</p>
      <button class="text-button" type="button" @click="$emit('retry')">重新加载</button>
    </div>

    <div
      class="message-thread__log"
      role="log"
      aria-live="polite"
      aria-relevant="additions text"
      aria-label="消息记录"
    >
      <div v-if="loading" class="message-thread__skeleton" role="status">
        <span v-for="index in 5" :key="index" />
        <p class="sr-only">正在读取消息…</p>
      </div>
      <p v-else-if="!activeConversationId" class="message-thread__empty">
        从左侧选择项目讨论或一对一会话。
      </p>
      <p v-else-if="messages.length === 0" class="message-thread__empty">
        还没有消息，发送第一条协作内容吧。
      </p>
      <article
        v-for="message in messages"
        v-else
        :key="message.messageId"
        class="message-thread__message"
        :class="{ 'message-thread__message--mine': message.sender.memberId === currentMemberId }"
      >
        <div class="message-thread__meta">
          <strong>{{ message.sender.displayName }}</strong>
          <time :datetime="message.createdAt">{{ formatMessageTime(message.createdAt) }}</time>
        </div>
        <p>{{ message.text }}</p>
      </article>
    </div>
  </section>
</template>

<script setup lang="ts">
import type {
  CollaborationConversationType,
  CollaborationMessage
} from '@/types/messages';

withDefaults(defineProps<{
  activeConversationId?: string | null;
  conversationType?: CollaborationConversationType;
  title?: string;
  messages: CollaborationMessage[];
  currentMemberId?: string | null;
  latestSequence?: string;
  lastReadSequence?: string;
  loading?: boolean;
  errorMessage?: string;
}>(), {
  activeConversationId: null,
  conversationType: 'DIRECT',
  title: '',
  currentMemberId: null,
  latestSequence: '0',
  lastReadSequence: '0',
  loading: false,
  errorMessage: ''
});

defineEmits<{ retry: [] }>();

function formatMessageTime(value: string): string {
  const parsed = new Date(value);
  if (!Number.isFinite(parsed.valueOf())) return '';
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit'
  }).format(parsed);
}
</script>
