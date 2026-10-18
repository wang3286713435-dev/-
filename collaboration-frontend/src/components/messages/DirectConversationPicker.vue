<template>
  <section class="direct-conversation-picker" aria-label="发起一对一对话">
    <header>
      <div>
        <p class="eyebrow">项目成员</p>
        <h3>发起对话</h3>
      </div>
      <button class="text-button" type="button" @click="$emit('close')">关闭</button>
    </header>
    <label for="direct-conversation-search">查找成员</label>
    <input
      id="direct-conversation-search"
      ref="searchInput"
      v-model="query"
      type="search"
      autocomplete="off"
      placeholder="输入姓名"
      @input="handleSearch"
    />
    <p
      v-if="busyMemberId"
      class="sr-only"
      role="status"
      aria-live="polite"
      aria-atomic="true"
    >
      正在创建一对一对话…
    </p>
    <div v-if="loading" class="direct-conversation-picker__loading" role="status" aria-live="polite">
      正在读取项目成员…
    </div>
    <p
      v-else-if="errorMessage"
      class="form-message form-message--error"
      role="alert"
      aria-live="assertive"
    >
      {{ errorMessage }}
    </p>
    <ul v-else class="direct-conversation-picker__list">
      <li v-for="candidate in candidates" :key="candidate.memberId">
        <button
          type="button"
          :disabled="busyMemberId === candidate.memberId"
          :aria-busy="busyMemberId === candidate.memberId"
          @click="$emit('select', candidate.memberId)"
        >
          <span class="direct-conversation-picker__avatar" aria-hidden="true">
            {{ candidate.displayName.slice(0, 1) }}
          </span>
          <span>
            <strong>{{ candidate.displayName }}</strong>
            <small>项目成员</small>
          </span>
          <span v-if="busyMemberId === candidate.memberId" aria-hidden="true">创建中…</span>
          <span v-else aria-hidden="true">对话</span>
        </button>
      </li>
    </ul>
    <p v-if="!loading && !errorMessage && candidates.length === 0" class="direct-conversation-picker__empty">
      没有符合条件的项目成员。
    </p>
  </section>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';

import type { CollaborationMentionCandidate } from '@/types/messages';

const props = withDefaults(defineProps<{
  candidates?: CollaborationMentionCandidate[];
  loading?: boolean;
  errorMessage?: string;
  busyMemberId?: string | null;
}>(), {
  candidates: () => [],
  loading: false,
  errorMessage: '',
  busyMemberId: null
});

const emit = defineEmits<{
  select: [memberId: string];
  close: [];
  search: [query: string];
}>();

const query = ref('');
const searchInput = ref<HTMLInputElement | null>(null);

onMounted(() => searchInput.value?.focus());

function handleSearch(): void {
  emit('search', query.value);
}
</script>
