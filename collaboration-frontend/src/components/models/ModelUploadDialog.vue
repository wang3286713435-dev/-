<template>
  <dialog
    ref="dialog"
    class="model-upload-dialog"
    aria-modal="true"
    aria-labelledby="model-upload-dialog-title"
    aria-describedby="model-upload-dialog-description"
    @cancel="handleCancel"
    @close="handleClose"
  >
    <form
      v-if="state !== 'complete'"
      class="model-upload-form"
      :aria-busy="state === 'submitting'"
      @submit.prevent="submitUpload"
    >
      <header class="model-upload-form__heading">
        <div>
          <p class="eyebrow">模型文件</p>
          <h2 id="model-upload-dialog-title">{{ dialogTitle }}</h2>
          <p id="model-upload-dialog-description">{{ dialogDescription }}</p>
        </div>
        <button
          class="model-upload-form__close"
          type="button"
          :disabled="state === 'submitting'"
          aria-label="关闭上传窗口"
          @click="closeDialog"
        >
          <span aria-hidden="true">×</span>
        </button>
      </header>

      <div v-if="mode === 'new'" class="model-upload-field">
        <label for="model-upload-name">模型名称</label>
        <input
          id="model-upload-name"
          ref="modelNameInput"
          v-model="modelName"
          type="text"
          maxlength="120"
          required
          :disabled="state === 'submitting'"
          :aria-invalid="Boolean(formError) && !modelName.trim()"
          aria-describedby="model-upload-name-hint model-upload-error"
          placeholder="例如：B2 结构模型"
          @input="resetAttempt"
        />
        <p id="model-upload-name-hint">名称用于后续查找和版本管理。</p>
      </div>

      <div v-else-if="targetModel" class="model-upload-target" aria-label="目标模型">
        <span>上传到</span>
        <strong>{{ targetModel.modelName }}</strong>
        <p>将为该模型创建下一个版本。</p>
      </div>

      <EngineeringNodeSelect
        v-if="mode === 'new'"
        :model-value="sectionNodeId"
        :nodes="engineeringNodes"
        :disabled="state === 'submitting'"
        @update:model-value="selectEngineeringNode"
      />

      <div class="model-upload-field">
        <label for="model-upload-file">模型文件</label>
        <input
          id="model-upload-file"
          ref="fileInput"
          type="file"
          accept=".rvt,.ifc,.nwd,.nwc,.glb,.gltf"
          required
          :disabled="state === 'submitting'"
          :aria-invalid="Boolean(formError) && !selectedFile"
          aria-describedby="model-upload-file-hint model-upload-error"
          @change="selectFile"
        />
        <p id="model-upload-file-hint">支持项目约定的 RVT、IFC、NWD/NWC、GLB/GLTF 模型文件。</p>
      </div>

      <div class="model-upload-field">
        <label for="model-upload-remark">版本备注（可选）</label>
        <textarea
          id="model-upload-remark"
          v-model="remark"
          maxlength="1000"
          rows="3"
          :disabled="state === 'submitting'"
          aria-describedby="model-upload-remark-hint"
          placeholder="说明本次模型范围或主要变更"
          @input="resetAttempt"
        />
        <p id="model-upload-remark-hint">备注会保留在本次版本记录中。</p>
      </div>

      <ol
        v-if="uploadPhase"
        class="model-upload-steps"
        aria-label="上传进度"
        role="status"
        aria-live="polite"
      >
        <li
          v-for="step in uploadSteps"
          :key="step.phase"
          :class="`model-upload-steps__item model-upload-steps__item--${uploadStepState(step.phase)}`"
        >
          <span class="model-upload-steps__marker" aria-hidden="true">
            {{ uploadStepState(step.phase) === 'done' ? '✓' : step.order }}
          </span>
          <span>
            <strong>{{ step.label }}</strong>
            <small>{{ step.description }}</small>
          </span>
        </li>
      </ol>

      <p
        id="model-upload-error"
        class="model-upload-feedback model-upload-feedback--error"
        role="alert"
        aria-live="assertive"
      >
        {{ formError }}
      </p>

      <div class="model-upload-form__actions">
        <button
          class="secondary-button"
          type="button"
          :disabled="state === 'submitting'"
          @click="closeDialog"
        >
          取消
        </button>
        <button class="primary-button" type="submit" :disabled="state === 'submitting'">
          <span v-if="state === 'error'">重试上传</span>
          <span v-else>{{ submitLabel }}</span>
        </button>
      </div>
    </form>

    <section v-else class="model-upload-complete" role="status" aria-live="polite">
      <p class="eyebrow">上传完成</p>
      <h2 id="model-upload-dialog-title">版本已创建</h2>
      <p id="model-upload-dialog-description">文件已保存，模型正在生成可查看版本。</p>
      <button ref="completeButton" class="primary-button" type="button" @click="closeDialog">
        完成
      </button>
    </section>
  </dialog>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  abortModelUpload,
  finalizeModelUpload,
  getModelUpload,
  prepareModelVersionUpload,
  prepareNewModelUpload,
  uploadModelContent
} from '@/api/models';
import EngineeringNodeSelect from '@/components/models/EngineeringNodeSelect.vue';
import type {
  CollaborationModelSummary,
  FinalizedModelUpload,
  PreparedModelUpload,
  PrepareModelVersionUploadRequest
} from '@/types/assets';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { CollaborationEngineeringNode } from '@/types/engineering';

type UploadDialogState = 'idle' | 'submitting' | 'error' | 'complete';
type UploadPhase = 'preparing' | 'transferring' | 'finalizing' | 'complete';
type UploadStepState = 'pending' | 'current' | 'done' | 'error';
type ModelUploadSubmission = {
  workspace: ActiveCollaborationWorkspace;
  mode: 'new' | 'version';
  targetModel: CollaborationModelSummary | null;
  modelName: string;
  sectionNodeId: number | null;
};

const UPLOAD_STEPS: ReadonlyArray<{
  phase: Exclude<UploadPhase, 'complete'>;
  order: number;
  label: string;
  description: string;
}> = [
  {
    phase: 'preparing',
    order: 1,
    label: '准备上传',
    description: '检查项目和文件信息'
  },
  {
    phase: 'transferring',
    order: 2,
    label: '传输模型文件',
    description: '上传模型原文件'
  },
  {
    phase: 'finalizing',
    order: 3,
    label: '创建模型版本',
    description: '保存版本号和上传记录'
  }
];

const props = withDefaults(defineProps<{
  workspace: ActiveCollaborationWorkspace;
  mode: 'new' | 'version';
  targetModel?: CollaborationModelSummary | null;
  engineeringNodes?: CollaborationEngineeringNode[];
}>(), {
  targetModel: null,
  engineeringNodes: () => []
});

const emit = defineEmits<{
  close: [];
  completed: [result: FinalizedModelUpload];
  'request-error': [error: unknown];
}>();

const dialog = ref<HTMLDialogElement | null>(null);
const modelNameInput = ref<HTMLInputElement | null>(null);
const fileInput = ref<HTMLInputElement | null>(null);
const completeButton = ref<HTMLButtonElement | null>(null);
const state = ref<UploadDialogState>('idle');
const modelName = ref('');
const sectionNodeId = ref<number | null>(null);
const selectedFile = ref<File | null>(null);
const remark = ref('');
const formError = ref('');
const idempotencyKey = ref(createIdempotencyKey());
const preparedUpload = ref<PreparedModelUpload | null>(null);
const uploadPhase = ref<UploadPhase | null>(null);
let opener: HTMLElement | null = null;

const dialogTitle = computed(() => props.mode === 'new' ? '新增模型' : '上传新版本');
const dialogDescription = computed(() => props.mode === 'new'
  ? '新建模型并上传首个 V1 文件。'
  : '为选中的模型上传新版本。');
const submitLabel = computed(() => {
  if (state.value === 'submitting') return '上传中…';
  return props.mode === 'new' ? '创建并上传' : '上传新版本';
});
const uploadSteps = UPLOAD_STEPS;

onMounted(async () => {
  opener = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  dialog.value?.showModal();
  await nextTick();
  (props.mode === 'new' ? modelNameInput.value : fileInput.value)?.focus();
});

async function submitUpload(): Promise<void> {
  if (state.value === 'submitting') return;
  formError.value = '';
  const file = selectedFile.value;
  const submissionWorkspace: ActiveCollaborationWorkspace = { ...props.workspace };
  const submission: ModelUploadSubmission = {
    workspace: submissionWorkspace,
    mode: props.mode,
    targetModel: props.targetModel ? { ...props.targetModel } : null,
    modelName: modelName.value.trim(),
    sectionNodeId: sectionNodeId.value
  };
  if (submission.mode === 'new' && !submission.modelName) {
    formError.value = '请填写模型名称。';
    modelNameInput.value?.focus();
    return;
  }
  if (submission.mode === 'version' && !submission.targetModel) {
    formError.value = '目标模型不存在，请关闭后重新选择。';
    return;
  }
  if (!file) {
    formError.value = '请选择要上传的模型文件。';
    fileInput.value?.focus();
    return;
  }

  state.value = 'submitting';
  uploadPhase.value = 'preparing';
  const contentType = (file.type || 'application/octet-stream').trim().toLowerCase();
  const sharedRequest: PrepareModelVersionUploadRequest = {
    idempotencyKey: idempotencyKey.value,
    originalName: file.name,
    contentType,
    sizeBytes: file.size,
    ...(remark.value.trim() ? { remark: remark.value.trim() } : {})
  };

  try {
    const resolved = await resolveUpload(sharedRequest, file, contentType, submission);
    if ('finalized' in resolved) {
      await finishUpload(resolved.finalized);
      return;
    }

    if (!resolved.contentUploaded) {
      uploadPhase.value = 'transferring';
      const uploaded = await uploadModelContent(
        submissionWorkspace,
        resolved.prepared.uploadSessionId,
        file,
        resolved.prepared.uploadTicket,
        contentType
      );
      if (
        uploaded.status === 'FINALIZED'
        && uploaded.modelId != null
        && uploaded.revisionId != null
      ) {
        await finishUpload({
          modelId: uploaded.modelId,
          revisionId: uploaded.revisionId
        });
        return;
      }
    }

    uploadPhase.value = 'finalizing';
    const result = await finalizeModelUpload(
      submissionWorkspace,
      resolved.prepared.uploadSessionId
    );
    await finishUpload(result);
  } catch (error) {
    state.value = 'error';
    formError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function resolveUpload(
  sharedRequest: PrepareModelVersionUploadRequest,
  file: File,
  contentType: string,
  submission: ModelUploadSubmission
): Promise<
  | { prepared: PreparedModelUpload; contentUploaded: boolean }
  | { finalized: FinalizedModelUpload }
> {
  let prepared = preparedUpload.value;
  if (prepared) {
    const upload = await getModelUpload(submission.workspace, prepared.uploadSessionId);
    if (
      upload.status === 'FINALIZED'
      && upload.modelId != null
      && upload.revisionId != null
    ) {
      return {
        finalized: {
          modelId: upload.modelId,
          revisionId: upload.revisionId
        }
      };
    }
    if (upload.status === 'UPLOADED') {
      await validatePreparedUpload(prepared, file, contentType, submission.workspace);
      return { prepared, contentUploaded: true };
    }
    if (upload.status === 'PREPARED') {
      prepared = await prepareUpload(sharedRequest, submission);
      preparedUpload.value = prepared;
    }
    if (upload.status === 'ABORTED' || upload.status === 'EXPIRED') {
      preparedUpload.value = null;
      idempotencyKey.value = createIdempotencyKey();
      sharedRequest.idempotencyKey = idempotencyKey.value;
      prepared = null;
    }
  }

  if (!prepared) {
    prepared = await prepareUpload(sharedRequest, submission);
    preparedUpload.value = prepared;
  }
  await validatePreparedUpload(prepared, file, contentType, submission.workspace);
  return { prepared, contentUploaded: false };
}

function prepareUpload(
  sharedRequest: PrepareModelVersionUploadRequest,
  submission: ModelUploadSubmission
): Promise<PreparedModelUpload> {
  return submission.mode === 'new'
    ? prepareNewModelUpload(submission.workspace, {
        ...sharedRequest,
        modelName: submission.modelName,
        sectionNodeId: submission.sectionNodeId
      })
    : prepareVersionUpload(sharedRequest, submission);
}

async function validatePreparedUpload(
  prepared: PreparedModelUpload,
  file: File,
  contentType: string,
  workspace: ActiveCollaborationWorkspace
): Promise<void> {
  if (file.size > prepared.maxBytes) {
    await abortPreparedUpload(workspace);
    throw new Error(`文件超过本次允许的 ${formatBytes(prepared.maxBytes)} 上限。`);
  }
  const normalizedContentType = contentType.trim().toLowerCase();
  const normalizedAllowedContentTypes = prepared.allowedContentTypes.map((allowedType) => allowedType.trim().toLowerCase());
  const contentTypeAllowed = normalizedAllowedContentTypes.length === 0
    || normalizedAllowedContentTypes.includes(normalizedContentType)
    || normalizedAllowedContentTypes.includes('*/*');
  if (!contentTypeAllowed) {
    await abortPreparedUpload(workspace);
    throw new Error('当前文件类型不在本次上传允许范围内。');
  }
}

async function finishUpload(result: FinalizedModelUpload): Promise<void> {
  preparedUpload.value = null;
  uploadPhase.value = 'complete';
  state.value = 'complete';
  emit('completed', result);
  await nextTick();
  completeButton.value?.focus();
}

function prepareVersionUpload(
  sharedRequest: PrepareModelVersionUploadRequest,
  submission: ModelUploadSubmission
) {
  if (!submission.targetModel) throw new Error('目标模型不存在，请关闭后重新选择。');
  return prepareModelVersionUpload(
    submission.workspace,
    submission.targetModel.modelId,
    sharedRequest
  );
}

function selectFile(event: Event): void {
  resetAttempt();
  selectedFile.value = (event.currentTarget as HTMLInputElement).files?.[0] ?? null;
}

function selectEngineeringNode(nodeId: number | null): void {
  resetAttempt();
  sectionNodeId.value = nodeId;
}

function resetAttempt(): void {
  if (!preparedUpload.value && state.value === 'idle') return;
  void abortPreparedUpload();
  uploadPhase.value = null;
  formError.value = '';
  if (state.value === 'error') state.value = 'idle';
}

function handleCancel(event: Event): void {
  event.preventDefault();
  closeDialog();
}

function closeDialog(): void {
  if (state.value === 'submitting') return;
  dialog.value?.close();
}

function handleClose(): void {
  void abortPreparedUpload();
  opener?.focus();
  emit('close');
}

async function abortPreparedUpload(
  workspace: ActiveCollaborationWorkspace = { ...props.workspace }
): Promise<void> {
  const prepared = preparedUpload.value;
  preparedUpload.value = null;
  idempotencyKey.value = createIdempotencyKey();
  if (!prepared) return;
  try {
    await abortModelUpload(workspace, prepared.uploadSessionId);
  } catch {
    // The cleanup endpoint is best effort here; expired/finalized sessions are already immutable.
  }
}

function uploadStepState(phase: Exclude<UploadPhase, 'complete'>): UploadStepState {
  if (!uploadPhase.value) return 'pending';
  const stepIndex = UPLOAD_STEPS.findIndex((step) => step.phase === phase);
  const currentIndex = uploadPhase.value === 'complete'
    ? UPLOAD_STEPS.length
    : UPLOAD_STEPS.findIndex((step) => step.phase === uploadPhase.value);
  if (stepIndex < currentIndex) return 'done';
  if (stepIndex > currentIndex) return 'pending';
  return state.value === 'error' ? 'error' : 'current';
}

function createIdempotencyKey(): string {
  if (typeof globalThis.crypto.randomUUID === 'function') {
    return globalThis.crypto.randomUUID();
  }
  const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16));
  return `model-upload-${Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('')}`;
}

function formatBytes(bytes: number): string {
  if (bytes < 1024 * 1024) return `${Math.ceil(bytes / 1024)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}
</script>

<style scoped>
.model-upload-dialog {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  box-shadow: 0 8px 22px rgba(15, 31, 53, 0.16);
  color: var(--zy-ink);
  max-height: calc(100dvh - 48px);
  max-width: 620px;
  overflow-y: auto;
  padding: 0;
  width: calc(100% - 32px);
}

.model-upload-dialog::backdrop {
  background: rgba(15, 31, 53, 0.58);
}

.model-upload-form,
.model-upload-complete {
  display: grid;
  gap: 18px;
  padding: 26px;
}

.model-upload-form__heading {
  align-items: flex-start;
  display: flex;
  gap: 18px;
  justify-content: space-between;
}

.model-upload-form__heading h2,
.model-upload-complete h2 {
  font-size: 22px;
  margin: 0;
}

.model-upload-form__heading p:not(.eyebrow),
.model-upload-complete > p:not(.eyebrow) {
  color: var(--zy-muted);
  line-height: 1.6;
  margin: 8px 0 0;
}

.model-upload-form__close {
  align-items: center;
  background: #edf2f7;
  border: 0;
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  display: flex;
  flex: 0 0 auto;
  font-size: 22px;
  justify-content: center;
  min-height: 44px;
  min-width: 44px;
}

.model-upload-field {
  display: grid;
  gap: 7px;
}

.model-upload-field label {
  color: var(--zy-ink);
  font-size: 13px;
  font-weight: 650;
}

.model-upload-field input,
.model-upload-field textarea {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 44px;
  padding: 9px 12px;
  width: 100%;
}

.model-upload-field input[type='file'] {
  padding: 7px;
}

.model-upload-field textarea {
  line-height: 1.55;
  resize: vertical;
}

.model-upload-field p,
.model-upload-target p {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.5;
  margin: 0;
}

.model-upload-target {
  background: #f1f5fa;
  border-radius: 8px;
  display: grid;
  gap: 5px;
  padding: 14px;
}

.model-upload-target > span {
  color: var(--zy-muted);
  font-size: 12px;
}

.model-upload-steps {
  background: #f6f9fc;
  border: 1px solid var(--zy-line);
  border-radius: 8px;
  display: grid;
  gap: 10px;
  list-style: none;
  margin: 0;
  padding: 14px;
}

.model-upload-steps__item {
  align-items: center;
  color: var(--zy-muted);
  display: grid;
  gap: 10px;
  grid-template-columns: 28px minmax(0, 1fr);
}

.model-upload-steps__item > span:last-child {
  display: grid;
  gap: 2px;
}

.model-upload-steps__item strong {
  color: inherit;
  font-size: 13px;
}

.model-upload-steps__item small {
  font-size: 11px;
  line-height: 1.45;
}

.model-upload-steps__marker {
  align-items: center;
  border: 1px solid var(--zy-line-strong);
  border-radius: 50%;
  display: flex;
  font-size: 12px;
  justify-content: center;
  min-height: 28px;
  min-width: 28px;
}

.model-upload-steps__item--current,
.model-upload-steps__item--done {
  color: var(--zy-blue-dark);
}

.model-upload-steps__item--current .model-upload-steps__marker,
.model-upload-steps__item--done .model-upload-steps__marker {
  border-color: var(--zy-blue);
}

.model-upload-steps__item--done .model-upload-steps__marker {
  background: var(--zy-blue);
  color: var(--zy-surface);
}

.model-upload-steps__item--error {
  color: var(--zy-danger);
}

.model-upload-steps__item--error .model-upload-steps__marker {
  border-color: var(--zy-danger);
}

.model-upload-feedback {
  font-size: 13px;
  line-height: 1.55;
  margin: 0;
  min-height: 20px;
}

.model-upload-feedback--error {
  color: var(--zy-danger);
}

.model-upload-form__actions {
  display: flex;
  gap: 10px;
  justify-content: flex-end;
}

.model-upload-complete {
  justify-items: start;
  min-height: 280px;
  place-content: center;
}

@media (max-width: 640px) {
  .model-upload-dialog {
    border-bottom-left-radius: 0;
    border-bottom-right-radius: 0;
    margin: auto 0 0;
    max-height: calc(100dvh - env(safe-area-inset-top));
    max-width: none;
    width: 100%;
  }

  .model-upload-form,
  .model-upload-complete {
    padding: 22px 16px max(22px, env(safe-area-inset-bottom));
  }

  .model-upload-form__actions {
    flex-direction: column-reverse;
  }

  .model-upload-form__actions > button,
  .model-upload-complete > button {
    width: 100%;
  }
}
</style>
