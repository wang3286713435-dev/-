<template>
  <section class="temporary-workspace-create" :aria-labelledby="titleId">
    <h2 :id="titleId">添加临时项目</h2>
    <form
      class="form-stack"
      novalidate
      :aria-busy="formBusy"
      @submit.prevent="submitForm"
      @keydown.esc="handleEscape"
    >
      <div class="field-group">
        <label :for="nameId">项目名称</label>
        <input
          ref="nameInput"
          :id="nameId"
          v-model="name"
          type="text"
          autocomplete="off"
          required
          :disabled="formBusy"
          :aria-describedby="descriptionIds"
          :aria-invalid="fieldError ? 'true' : undefined"
          @input="fieldError = ''"
        />
        <p :id="helperId" class="field-helper">创建后即可上传文件，成员可稍后添加。</p>
        <p v-if="fieldError" :id="errorId" class="form-message form-message--error" role="alert">{{ fieldError }}</p>
      </div>
      <p v-if="errorMessage" :id="serverErrorId" class="form-message form-message--error" role="alert">{{ errorMessage }}</p>
      <p v-if="formBusy" class="form-message" role="status">正在创建项目，请稍候。</p>
      <div class="temporary-workspace-create__actions">
        <button class="secondary-button" type="button" :disabled="formBusy" @click="cancelForm">取消</button>
        <button class="primary-button" type="submit" :disabled="formBusy">{{ formBusy ? '创建中…' : '创建项目' }}</button>
      </div>
    </form>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref, useId } from 'vue';

const props = defineProps<{ busy: boolean; errorMessage: string | null }>();
const emit = defineEmits<{ submit: [name: string]; cancel: [] }>();
const name = ref('');
const fieldError = ref('');
const submitPending = ref(false);
const nameInput = ref<HTMLInputElement | null>(null);
const formId = useId();
const titleId = `${formId}-title`;
const nameId = `${formId}-name`;
const helperId = `${formId}-helper`;
const errorId = `${formId}-error`;
const serverErrorId = `${formId}-server-error`;
const formBusy = computed(() => props.busy || submitPending.value);
const descriptionIds = computed(() => [
  helperId,
  fieldError.value ? errorId : '',
  props.errorMessage ? serverErrorId : ''
].filter(Boolean).join(' '));

onMounted(() => {
  void nextTick(() => nameInput.value?.focus({ preventScroll: true }));
});

function submitForm(): void {
  if (props.busy || submitPending.value) return;
  if (!name.value.trim()) {
    fieldError.value = '请输入项目名称。';
    return;
  }
  fieldError.value = '';
  submitPending.value = true;
  emit('submit', name.value.trim());
  void nextTick(() => { submitPending.value = false; });
}

function cancelForm(): void {
  if (!props.busy && !submitPending.value) emit('cancel');
}

function handleEscape(event: KeyboardEvent): void {
  if (event.isComposing || event.keyCode === 229 || props.busy || submitPending.value) return;
  event.preventDefault();
  cancelForm();
}
</script>

<style scoped>
.temporary-workspace-create {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  margin-bottom: 24px;
  padding: 24px;
}

.temporary-workspace-create h2 {
  font-size: 18px;
  line-height: 1.35;
  margin: 0;
}

.temporary-workspace-create .form-stack {
  margin-top: 18px;
}

.temporary-workspace-create__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  justify-content: flex-end;
}

@media (max-width: 640px) {
  .temporary-workspace-create {
    padding: 16px;
  }
}
</style>
