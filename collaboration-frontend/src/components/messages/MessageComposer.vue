<template>
  <section class="message-composer" aria-label="编辑消息">
    <div v-if="selectedMentions.length" class="message-composer__selected" aria-label="已提及成员">
      <button
        v-for="mention in selectedMentions"
        :key="mention.memberId"
        type="button"
        :aria-label="`取消提及 ${mention.displayName}`"
        @click="removeMention(mention.memberId)"
      >
        @{{ mention.displayName }}
        <span aria-hidden="true">×</span>
      </button>
    </div>

    <label for="project-message-content">消息内容</label>
    <textarea
      id="project-message-content"
      :value="modelValue"
      :maxlength="MAX_COLLABORATION_MESSAGE_LENGTH"
      :disabled="!canSend || sending"
      rows="3"
      placeholder="输入协作内容…"
      @input="handleInput"
      @keydown.ctrl.enter.prevent="submit"
      @keydown.meta.enter.prevent="submit"
    />

    <div class="message-composer__toolbar">
      <div class="message-composer__mention-wrap">
        <button
          v-if="canMention"
          class="secondary-button message-composer__mention-trigger"
          type="button"
          :aria-expanded="mentionOpen ? 'true' : 'false'"
          aria-controls="project-mention-candidates"
          @click="toggleMentionPicker"
        >
          @ 提及成员
        </button>
        <div
          v-if="canMention && mentionOpen"
          id="project-mention-candidates"
          class="message-composer__mention-menu"
        >
          <label for="mention-candidate-search">查找成员</label>
          <input
            id="mention-candidate-search"
            v-model="mentionQuery"
            type="search"
            autocomplete="off"
            placeholder="输入姓名"
          />
          <p v-if="candidateLoading" role="status">正在查找项目成员…</p>
          <p
            v-else-if="candidateErrorMessage"
            class="form-message form-message--error"
            role="alert"
          >
            {{ candidateErrorMessage }}
          </p>
          <ul v-else aria-label="可提及的项目成员">
            <li v-for="candidate in availableCandidates" :key="candidate.memberId">
              <button type="button" @click="addMention(candidate)">
                <strong>{{ candidate.displayName }}</strong>
                <small>项目成员</small>
              </button>
            </li>
          </ul>
          <p
            v-if="!candidateLoading && !candidateErrorMessage && availableCandidates.length === 0"
          >
            未找到可提及成员
          </p>
        </div>
      </div>

      <div class="message-composer__send">
        <span>{{ modelValue.trim().length }} / {{ MAX_COLLABORATION_MESSAGE_LENGTH }}</span>
        <button
          class="primary-button"
          type="button"
          :disabled="!canSend || sending || !modelValue.trim()"
          @click="submit"
        >
          {{ sending ? '发送中…' : '发送' }}
        </button>
      </div>
    </div>
    <p v-if="!canSend" class="message-composer__notice">当前角色可查看消息，但不能发送。</p>
    <p v-if="errorMessage" class="form-message form-message--error" role="alert">
      {{ errorMessage }}
    </p>
    <p class="message-composer__shortcut">桌面端可使用 Ctrl/Command + Enter 发送</p>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';

import {
  MAX_COLLABORATION_MESSAGE_LENGTH,
  reconcileMentionTokens,
  removeMentionToken
} from './message-composer-state';
import type {
  CollaborationMentionCandidate,
  CollaborationMessageMention
} from '@/types/messages';

const props = withDefaults(defineProps<{
  modelValue: string;
  mentionCandidates?: CollaborationMentionCandidate[];
  canSend?: boolean;
  canMention?: boolean;
  sending?: boolean;
  errorMessage?: string;
  candidateLoading?: boolean;
  candidateErrorMessage?: string;
}>(), {
  mentionCandidates: () => [],
  canSend: false,
  canMention: false,
  sending: false,
  errorMessage: '',
  candidateLoading: false,
  candidateErrorMessage: ''
});

const emit = defineEmits<{
  'update:modelValue': [value: string];
  send: [input: { content: string; selectedMentions: CollaborationMessageMention[] }];
  'candidate-search': [query: string];
  'candidate-search-close': [];
}>();
const mentionOpen = ref(false);
const mentionQuery = ref('');
const selectedMentions = ref<CollaborationMessageMention[]>([]);
const availableCandidates = computed(() => {
  return props.mentionCandidates.filter((candidate) => {
    if (selectedMentions.value.some((item) => item.memberId === candidate.memberId)) {
      return false;
    }
    return true;
  });
});

watch(() => props.modelValue, (value) => {
  if (!value) selectedMentions.value = [];
});

watch(mentionQuery, () => {
  if (mentionOpen.value) emit('candidate-search', mentionQuery.value);
});

watch(() => props.canMention, (value) => {
  if (!value && mentionOpen.value) closeMentionPicker();
});

function handleInput(event: Event): void {
  const content = (event.target as HTMLTextAreaElement).value;
  selectedMentions.value = reconcileMentionTokens(
    content,
    selectedMentions.value
  );
  emit('update:modelValue', content);
}

function toggleMentionPicker(): void {
  if (mentionOpen.value) {
    closeMentionPicker();
    return;
  }
  mentionOpen.value = true;
  emit('candidate-search', mentionQuery.value);
}

function closeMentionPicker(): void {
  mentionOpen.value = false;
  mentionQuery.value = '';
  emit('candidate-search-close');
}

function addMention(candidate: CollaborationMentionCandidate): void {
  selectedMentions.value = [...selectedMentions.value, {
    memberId: candidate.memberId,
    displayName: candidate.displayName
  }];
  const spacer = props.modelValue && !props.modelValue.endsWith(' ') ? ' ' : '';
  emit('update:modelValue', `${props.modelValue}${spacer}@${candidate.displayName} `);
  closeMentionPicker();
}

function removeMention(memberId: string): void {
  const result = removeMentionToken(
    props.modelValue,
    selectedMentions.value,
    memberId
  );
  selectedMentions.value = result.selectedMentions;
  emit('update:modelValue', result.content);
}

function submit(): void {
  if (!props.canSend || props.sending || !props.modelValue.trim()) return;
  emit('send', {
    content: props.modelValue,
    selectedMentions: selectedMentions.value
  });
}
</script>
