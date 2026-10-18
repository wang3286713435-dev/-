<template>
  <el-dialog
    :model-value="modelValue"
    class="file-delivery-dialog"
    width="min(620px, calc(100vw - 32px))"
    title="高速分享"
    destroy-on-close
    @close="emit('update:modelValue', false)"
  >
    <div v-if="file" class="file-delivery-dialog__body">
      <header class="file-delivery-dialog__file">
        <div>
          <span>当前文件</span>
          <strong>{{ file.fileName }}</strong>
        </div>
        <small>{{ formatBytes(file.sizeBytes) }}</small>
      </header>

      <section class="file-delivery-dialog__preparation" :data-tone="preparationView.tone">
        <div class="file-delivery-dialog__section-heading">
          <div>
            <strong>{{ preparationView.title }}</strong>
            <p>{{ preparationView.description }}</p>
          </div>
          <el-tag v-if="preparation?.cacheHit" type="success" effect="plain">已命中缓存</el-tag>
        </div>
        <el-progress
          v-if="!preparationView.ready"
          :percentage="preparationView.progressPercent"
          :stroke-width="8"
          :status="preparationView.tone === 'danger' ? 'exception' : undefined"
        />
        <el-button
          v-if="preparationView.retryable"
          type="primary"
          plain
          :loading="preparing"
          @click="startPreparation"
        >
          重新准备
        </el-button>
      </section>

      <section v-if="preparationView.ready" class="file-delivery-dialog__form">
        <div class="file-delivery-dialog__field">
          <label for="share-expiry">有效期</label>
          <el-select id="share-expiry" v-model="expiresInDays">
            <el-option :value="1" label="1 天" />
            <el-option :value="3" label="3 天" />
            <el-option :value="7" label="7 天" />
            <el-option :value="30" label="30 天" />
          </el-select>
        </div>
        <div class="file-delivery-dialog__field">
          <label for="share-downloads">最多下载</label>
          <el-select id="share-downloads" v-model="maxDownloads">
            <el-option :value="1" label="1 次" />
            <el-option :value="5" label="5 次" />
            <el-option :value="10" label="10 次" />
            <el-option :value="30" label="30 次" />
          </el-select>
        </div>
        <el-button type="primary" :loading="creating" @click="createShare">
          生成链接与提取码
        </el-button>
      </section>

      <section v-if="createdShare" class="file-delivery-dialog__result" aria-live="polite">
        <div class="file-delivery-dialog__section-heading">
          <div>
            <strong>分享已创建</strong>
            <p>提取码只在本次创建后显示，请一起发送给接收方。</p>
          </div>
        </div>
        <el-input :model-value="createdShare.publicUrl" readonly aria-label="分享链接">
          <template #append>
            <el-button @click="copyText(createdShare.publicUrl, '分享链接已复制')">复制链接</el-button>
          </template>
        </el-input>
        <div class="file-delivery-dialog__code-row">
          <span>提取码</span>
          <strong>{{ createdShare.extractCode }}</strong>
          <el-button text type="primary" @click="copyText(createdShare.extractCode, '提取码已复制')">复制</el-button>
        </div>
        <el-button plain type="primary" @click="copyShareMessage">复制完整分享信息</el-button>
      </section>

      <section class="file-delivery-dialog__history">
        <div class="file-delivery-dialog__section-heading">
          <div>
            <strong>本文件的分享记录</strong>
            <p>链接可随时撤销；已撤销或已过期的链接不能继续下载。</p>
          </div>
          <el-button text :loading="loadingShares" @click="loadShares">刷新</el-button>
        </div>
        <div v-if="activeShares.length" class="file-delivery-dialog__share-list">
          <article v-for="share in activeShares" :key="share.shareId">
            <div>
              <strong>{{ share.state === 'ACTIVE' ? '有效分享' : shareStateLabel(share.state) }}</strong>
              <span v-if="share.expiresAt">有效至 {{ formatDate(share.expiresAt) }}</span>
              <span v-else>准备完成后开始计算有效期</span>
              <span>已使用 {{ share.usedDownloads }} / {{ share.maxDownloads }} 次</span>
            </div>
            <el-button
              v-if="share.state === 'ACTIVE'"
              text
              type="danger"
              :loading="revokingShareId === share.shareId"
              @click="revokeShare(share.shareId)"
            >
              撤销
            </el-button>
          </article>
        </div>
        <el-empty v-else-if="!loadingShares" description="暂无分享记录" :image-size="56" />
      </section>
    </div>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';

import {
  createFileDeliveryShare,
  listFileDeliveryShares,
  prepareFileDeliveryShare,
  readFileDeliveryPreparation,
  revokeFileDeliveryShare,
  type FileDeliveryPreparation,
  type FileDeliveryShareCreateResult,
  type FileDeliveryShareGrant
} from '@/modules/data-steward/api/dataSteward';
import { describeFileDeliveryPreparation } from '@/modules/data-steward/utils/fileDeliveryState';

export interface FileDeliveryShareTarget {
  fileId: number;
  fileName: string;
  sizeBytes: number;
}

const props = defineProps<{
  modelValue: boolean;
  projectId: number;
  file: FileDeliveryShareTarget | null;
}>();

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
}>();

const preparation = ref<FileDeliveryPreparation | null>(null);
const shares = ref<FileDeliveryShareGrant[]>([]);
const createdShare = ref<FileDeliveryShareCreateResult | null>(null);
const preparing = ref(false);
const creating = ref(false);
const loadingShares = ref(false);
const revokingShareId = ref('');
const expiresInDays = ref(7);
const maxDownloads = ref(10);
let pollTimer: number | undefined;
let requestGeneration = 0;

const preparationView = computed(() => describeFileDeliveryPreparation({
  state: preparation.value?.state ?? 'QUEUED',
  cacheHit: preparation.value?.cacheHit ?? false,
  uploadedBytes: preparation.value?.uploadedBytes ?? 0,
  totalBytes: preparation.value?.totalBytes ?? 0,
  progressPercent: preparation.value?.progressPercent ?? 0,
  errorCode: preparation.value?.errorCode ?? null
}));

const activeShares = computed(() => [...shares.value].sort((left, right) =>
  Date.parse(right.createdAt) - Date.parse(left.createdAt)
));

watch(
  () => [props.modelValue, props.projectId, props.file?.fileId] as const,
  ([visible]) => {
    stopPolling();
    requestGeneration += 1;
    if (!visible || !props.file) {
      preparation.value = null;
      createdShare.value = null;
      return;
    }
    createdShare.value = null;
    void Promise.all([startPreparation(), loadShares()]);
  },
  { immediate: true }
);

onUnmounted(stopPolling);

async function startPreparation() {
  if (!props.file || !props.modelValue) return;
  const generation = requestGeneration;
  preparing.value = true;
  try {
    const result = await prepareFileDeliveryShare(props.projectId, props.file.fileId);
    if (generation !== requestGeneration) return;
    preparation.value = result;
    schedulePoll(result, generation);
  } catch (error) {
    if (generation === requestGeneration) ElMessage.error(errorMessage(error, '高速缓存准备失败'));
  } finally {
    if (generation === requestGeneration) preparing.value = false;
  }
}

function schedulePoll(value: FileDeliveryPreparation, generation: number) {
  stopPolling();
  if (['READY', 'FAILED', 'CANCELLED'].includes(value.state)) return;
  pollTimer = window.setTimeout(async () => {
    if (!props.modelValue || generation !== requestGeneration) return;
    try {
      const current = await readFileDeliveryPreparation(props.projectId, value.preparationId);
      if (generation !== requestGeneration) return;
      preparation.value = current;
      schedulePoll(current, generation);
    } catch (error) {
      if (generation === requestGeneration) ElMessage.error(errorMessage(error, '准备进度暂时无法更新'));
    }
  }, 2500);
}

function stopPolling() {
  if (pollTimer !== undefined) window.clearTimeout(pollTimer);
  pollTimer = undefined;
}

async function loadShares() {
  if (!props.file || !props.modelValue) return;
  const generation = requestGeneration;
  loadingShares.value = true;
  try {
    const result = await listFileDeliveryShares(props.projectId, props.file.fileId);
    if (generation === requestGeneration) shares.value = result;
  } catch (error) {
    if (generation === requestGeneration) ElMessage.error(errorMessage(error, '分享记录加载失败'));
  } finally {
    if (generation === requestGeneration) loadingShares.value = false;
  }
}

async function createShare() {
  if (!props.file || !preparation.value || !preparationView.value.ready) return;
  creating.value = true;
  try {
    createdShare.value = await createFileDeliveryShare(props.projectId, props.file.fileId, {
      revisionId: preparation.value.revisionId,
      checksum: preparation.value.checksum,
      expiresInDays: expiresInDays.value,
      maxDownloads: maxDownloads.value
    });
    await loadShares();
  } catch (error) {
    ElMessage.error(errorMessage(error, '分享链接创建失败'));
  } finally {
    creating.value = false;
  }
}

async function revokeShare(shareId: string) {
  revokingShareId.value = shareId;
  try {
    await revokeFileDeliveryShare(props.projectId, shareId);
    ElMessage.success('分享已撤销');
    await loadShares();
  } catch (error) {
    ElMessage.error(errorMessage(error, '分享撤销失败'));
  } finally {
    revokingShareId.value = '';
  }
}

async function copyText(value: string, successMessage: string) {
  try {
    await navigator.clipboard.writeText(value);
    ElMessage.success(successMessage);
  } catch {
    ElMessage.warning('浏览器未允许自动复制，请手动选择内容');
  }
}

async function copyShareMessage() {
  if (!props.file || !createdShare.value) return;
  await copyText(
    `${props.file.fileName}\n下载链接：${createdShare.value.publicUrl}\n提取码：${createdShare.value.extractCode}`,
    '完整分享信息已复制'
  );
}

function formatBytes(bytes: number) {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const index = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), units.length - 1);
  return `${(bytes / 1024 ** index).toFixed(index === 0 ? 0 : 1)} ${units[index]}`;
}

function formatDate(value: string | null) {
  if (!value) return '';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('zh-CN', { hour12: false });
}

function shareStateLabel(state: FileDeliveryShareGrant['state']) {
  return ({
    PENDING_CACHE: '准备中',
    PREPARATION_FAILED: '准备失败',
    EXPIRED: '已过期',
    REVOKED: '已撤销',
    EXHAUSTED: '次数已用完',
    SOURCE_INVALID: '源文件已变化'
  } as Record<string, string>)[state] ?? state;
}

function errorMessage(error: unknown, fallback: string) {
  return error instanceof Error && error.message ? error.message : fallback;
}
</script>

<style scoped>
.file-delivery-dialog__body {
  display: grid;
  gap: 18px;
}

.file-delivery-dialog__file,
.file-delivery-dialog__section-heading,
.file-delivery-dialog__code-row,
.file-delivery-dialog__share-list article {
  align-items: center;
  display: flex;
  gap: 12px;
  justify-content: space-between;
}

.file-delivery-dialog__file div,
.file-delivery-dialog__section-heading > div,
.file-delivery-dialog__share-list article > div {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.file-delivery-dialog__file span,
.file-delivery-dialog__file small,
.file-delivery-dialog__section-heading p,
.file-delivery-dialog__share-list span {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  margin: 0;
}

.file-delivery-dialog__file strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.file-delivery-dialog__preparation,
.file-delivery-dialog__result,
.file-delivery-dialog__history {
  border: 1px solid var(--el-border-color-light);
  border-radius: 12px;
  display: grid;
  gap: 14px;
  padding: 16px;
}

.file-delivery-dialog__preparation[data-tone='success'] {
  border-color: var(--el-color-success-light-5);
  background: var(--el-color-success-light-9);
}

.file-delivery-dialog__preparation[data-tone='danger'] {
  border-color: var(--el-color-danger-light-5);
  background: var(--el-color-danger-light-9);
}

.file-delivery-dialog__form {
  align-items: end;
  display: grid;
  gap: 12px;
  grid-template-columns: 1fr 1fr auto;
}

.file-delivery-dialog__field {
  display: grid;
  gap: 6px;
}

.file-delivery-dialog__field label {
  color: var(--el-text-color-regular);
  font-size: 13px;
}

.file-delivery-dialog__code-row {
  background: var(--el-fill-color-light);
  border-radius: 8px;
  min-height: 44px;
  padding: 0 12px;
}

.file-delivery-dialog__code-row strong {
  font-size: 20px;
  letter-spacing: 0.16em;
}

.file-delivery-dialog__share-list {
  display: grid;
}

.file-delivery-dialog__share-list article {
  border-top: 1px solid var(--el-border-color-lighter);
  min-height: 58px;
  padding: 10px 0;
}

.file-delivery-dialog__share-list article:first-child {
  border-top: 0;
}

@media (max-width: 640px) {
  .file-delivery-dialog__form {
    align-items: stretch;
    grid-template-columns: 1fr;
  }

  .file-delivery-dialog__file,
  .file-delivery-dialog__section-heading {
    align-items: flex-start;
  }
}
</style>
