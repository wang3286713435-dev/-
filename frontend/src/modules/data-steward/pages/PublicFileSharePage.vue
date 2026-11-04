<template>
  <main class="public-file-share">
    <section
      class="public-file-share__panel"
      aria-labelledby="public-file-share-title"
      :aria-busy="loading"
    >
      <header class="public-file-share__brand">
        <img :src="logoUrl" alt="" aria-hidden="true" />
        <div>
          <span>卓羽智能</span>
          <strong>文件高速下载</strong>
        </div>
      </header>

      <div v-if="loading" class="public-file-share__state" role="status" aria-live="polite">
        <span class="public-file-share__spinner" aria-hidden="true" />
        <strong>正在读取分享信息</strong>
        <p>请稍候，不需要登录平台账号。</p>
      </div>

      <div v-else-if="errorMessage && !summary" class="public-file-share__state" role="alert">
        <strong>{{ errorMessage }}</strong>
        <p>请向分享人确认链接仍在有效期内。</p>
        <button type="button" class="public-file-share__secondary" @click="loadSummary()">重新加载</button>
      </div>

      <template v-else-if="summary">
        <section class="public-file-share__file">
          <span class="public-file-share__file-icon" aria-hidden="true">{{ fileExtension }}</span>
          <div>
            <h1 id="public-file-share-title">{{ summary.fileName }}</h1>
            <p>{{ formatBytes(summary.sizeBytes) }} · 剩余 {{ summary.remainingDownloads }} 次</p>
            <p v-if="summary.expiresAt">有效至 {{ formatDate(summary.expiresAt) }}</p>
            <p v-else>链接已生成，有效期将在文件准备完成后开始计算</p>
          </div>
        </section>

        <section v-if="summary.state === 'ACTIVE'" class="public-file-share__access">
          <label for="file-share-code">提取码</label>
          <input
            id="file-share-code"
            v-model="extractCode"
            inputmode="numeric"
            maxlength="6"
            autocomplete="one-time-code"
            placeholder="请输入 6 位数字提取码"
            :disabled="submitting"
            :aria-invalid="Boolean(errorMessage)"
            :aria-describedby="errorMessage ? 'file-share-error file-share-privacy' : 'file-share-privacy'"
            @keyup.enter="startDownload"
          />
          <p v-if="errorMessage" id="file-share-error" class="public-file-share__error" role="alert">
            {{ errorMessage }}
          </p>
          <button
            type="button"
            class="public-file-share__primary"
            :disabled="submitting || extractCode.length !== 6"
            @click="startDownload"
          >
            {{ submitting ? '正在创建安全下载…' : downloadSession ? '重新打开下载' : '验证并下载' }}
          </button>
          <p id="file-share-privacy" class="public-file-share__privacy">
            提取码只用于本次文件验证，页面不会要求登录公司账号。
          </p>
        </section>

        <section v-else class="public-file-share__state" role="status">
          <strong>{{ unavailableTitle }}</strong>
          <p>{{ unavailableDescription }}</p>
          <div
            v-if="summary.cacheState === 'UPLOADING'"
            class="public-file-share__progress"
            role="progressbar"
            :aria-valuenow="summary.progressPercent ?? undefined"
            aria-valuemin="0"
            aria-valuemax="100"
          >
            <span :style="{ width: `${summary.progressPercent ?? 0}%` }" />
          </div>
          <p v-if="summary.cacheState === 'UPLOADING'" class="public-file-share__progress-copy">
            已上传 {{ formatBytes(summary.uploadedBytes) }} / {{ formatBytes(summary.totalBytes) }}
            <template v-if="summary.progressPercent !== null"> · {{ summary.progressPercent }}%</template>
          </p>
          <p v-else-if="summary.cacheState === 'VERIFYING'">文件已上传，正在校验完整性。</p>
          <p v-else-if="summary.cacheState === 'QUEUED'">任务正在排队，开始上传后将显示真实进度。</p>
          <button
            v-if="summary.state === 'PENDING_CACHE'"
            type="button"
            class="public-file-share__secondary"
            @click="loadSummary()"
          >
            刷新准备状态
          </button>
        </section>
      </template>
    </section>
    <footer>文件由卓羽智能安全分享 · 链接可由分享人随时撤销</footer>
  </main>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute } from 'vue-router';

import logoUrl from '../../../../../collaboration-frontend/public/zhuoyusmart/logo-mark.png';
import {
  createPublicFileShareAccessSession,
  createPublicFileShareDownloadSession,
  normalizeExtractCode,
  readPublicFileShare,
  type PublicFileShareDownloadSession,
  type PublicFileShareSummary
} from '@/modules/data-steward/api/publicFileDelivery';

const route = useRoute();
const summary = ref<PublicFileShareSummary | null>(null);
const extractCode = ref('');
const loading = ref(true);
const submitting = ref(false);
const errorMessage = ref('');
const downloadSession = ref<PublicFileShareDownloadSession | null>(null);
const downloadRequestKey = ref('');
let pollTimer: number | undefined;
let visiblePollingStartedAt = 0;

const shareToken = computed(() => String(route.params.shareToken || '').trim());
const fileExtension = computed(() => {
  const name = summary.value?.fileName ?? '';
  const extension = name.includes('.') ? name.split('.').pop() : '';
  return (extension || 'FILE').slice(0, 5).toUpperCase();
});
const unavailableTitle = computed(() => ({
  PENDING_CACHE: '文件正在准备高速下载',
  PREPARATION_FAILED: '文件准备失败',
  REVOKED: '分享已撤销',
  EXPIRED: '分享已过期',
  EXHAUSTED: '下载次数已用完',
  SOURCE_INVALID: '源文件已更新'
} as Record<string, string>)[summary.value?.state ?? ''] ?? '分享当前不可用');
const unavailableDescription = computed(() => {
  if (summary.value?.state === 'PENDING_CACHE') {
    return '分享链接已经生效，文件准备完成后即可输入提取码下载。';
  }
  if (summary.value?.state === 'PREPARATION_FAILED') {
    return '请联系分享人从文件详情中重试准备，原链接和提取码会继续保留。';
  }
  return '请联系分享人重新创建文件分享。';
});

onMounted(() => {
  document.title = '文件高速下载 · 卓羽智能';
  document.addEventListener('visibilitychange', handleVisibilityChange);
  void loadSummary();
});

onBeforeUnmount(() => {
  stopPolling();
  document.removeEventListener('visibilitychange', handleVisibilityChange);
});

async function loadSummary(background = false) {
  if (!background) loading.value = true;
  if (!background) errorMessage.value = '';
  try {
    summary.value = await readPublicFileShare(shareToken.value);
    if (summary.value.state === 'PENDING_CACHE') schedulePolling();
    else stopPolling();
  } catch (error) {
    if (!background) summary.value = null;
    errorMessage.value = publicErrorMessage(error, '分享链接无法访问');
    if (background) schedulePolling();
  } finally {
    if (!background) loading.value = false;
  }
}

function schedulePolling() {
  stopPolling(false);
  if (document.visibilityState !== 'visible' || summary.value?.state !== 'PENDING_CACHE') return;
  if (visiblePollingStartedAt === 0) visiblePollingStartedAt = Date.now();
  const elapsed = Date.now() - visiblePollingStartedAt;
  const delay = elapsed < 120_000 ? 3_000 : 10_000;
  pollTimer = window.setTimeout(() => void loadSummary(true), delay);
}

function stopPolling(resetStartedAt = true) {
  if (pollTimer !== undefined) window.clearTimeout(pollTimer);
  pollTimer = undefined;
  if (resetStartedAt) visiblePollingStartedAt = 0;
}

function handleVisibilityChange() {
  if (document.visibilityState !== 'visible') {
    stopPolling(false);
    return;
  }
  visiblePollingStartedAt = Date.now();
  if (summary.value?.state === 'PENDING_CACHE') void loadSummary(true);
}

async function startDownload() {
  const code = normalizeExtractCode(extractCode.value);
  if (!code || !summary.value || summary.value.state !== 'ACTIVE') {
    errorMessage.value = '请输入 6 位数字提取码';
    return;
  }
  submitting.value = true;
  errorMessage.value = '';
  try {
    if (!downloadSession.value) {
      const access = await createPublicFileShareAccessSession(shareToken.value, code);
      if (!downloadRequestKey.value) downloadRequestKey.value = createIdempotencyKey();
      downloadSession.value = await createPublicFileShareDownloadSession(
        shareToken.value,
        access.accessSessionId,
        downloadRequestKey.value
      );
    }
    window.location.assign(downloadSession.value.downloadUrl);
  } catch (error) {
    errorMessage.value = publicErrorMessage(error, '下载入口创建失败，请稍后重试');
  } finally {
    submitting.value = false;
  }
}

function createIdempotencyKey() {
  if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
  const bytes = crypto.getRandomValues(new Uint8Array(24));
  return Array.from(bytes, (value) => value.toString(16).padStart(2, '0')).join('');
}

function publicErrorMessage(error: unknown, fallback: string) {
  if (!(error instanceof Error)) return fallback;
  const code = 'code' in error ? String(error.code) : '';
  const messages: Record<string, string> = {
    SHARE_CODE_INVALID: '提取码不正确，请检查后重试',
    SHARE_RATE_LIMITED: '提取码尝试次数过多，请稍后再试',
    SHARE_EXPIRED: '分享链接已过期',
    SHARE_REVOKED: '分享链接已撤销',
    SHARE_DOWNLOADS_EXHAUSTED: '分享链接的下载次数已用完',
    SHARE_SOURCE_INVALID: '源文件已变化，请联系分享人重新分享',
    FILE_DELIVERY_CACHE_NOT_READY: '文件仍在后台准备，请稍后重试',
    COS_TEMPORARILY_UNAVAILABLE: '高速下载服务暂时不可用，请稍后重试',
    PUBLIC_FILE_SHARE_UNAVAILABLE: '分享服务暂时不可用，请稍后重试'
  };
  return messages[code] ?? error.message ?? fallback;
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
</script>

<style scoped>
.public-file-share,
.public-file-share * {
  box-sizing: border-box;
}

.public-file-share {
  align-items: center;
  background: #f4f7fb;
  color: #172033;
  display: flex;
  flex-direction: column;
  justify-content: center;
  min-height: 100vh;
  min-height: 100dvh;
  min-width: 0;
  overflow-x: hidden;
  padding: 32px 16px;
  padding-bottom: max(32px, env(safe-area-inset-bottom));
  padding-left: max(16px, env(safe-area-inset-left));
  padding-right: max(16px, env(safe-area-inset-right));
  padding-top: max(32px, env(safe-area-inset-top));
  width: 100%;
}

.public-file-share__panel {
  background: #fff;
  border: 1px solid #dce4ef;
  border-radius: 16px;
  box-shadow: 0 14px 40px rgba(19, 46, 86, 0.08);
  min-width: 0;
  overflow: hidden;
  width: min(100%, 560px);
}

.public-file-share__brand {
  align-items: center;
  border-bottom: 1px solid #e7edf5;
  display: flex;
  gap: 14px;
  min-width: 0;
  padding: 22px 24px;
}

.public-file-share__brand img {
  height: 42px;
  object-fit: contain;
  width: 64px;
}

.public-file-share__brand div {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.public-file-share__brand span {
  color: #5d6b80;
  font-size: 13px;
}

.public-file-share__brand strong {
  font-size: 18px;
}

.public-file-share__file {
  align-items: center;
  display: grid;
  gap: 16px;
  grid-template-columns: 64px minmax(0, 1fr);
  min-width: 0;
  padding: 26px 24px 18px;
}

.public-file-share__file > div {
  min-width: 0;
}

.public-file-share__file-icon {
  align-items: center;
  background: #eaf2ff;
  border: 1px solid #bed3f6;
  border-radius: 12px;
  color: #1767c7;
  display: flex;
  font-size: 12px;
  font-weight: 750;
  height: 64px;
  justify-content: center;
  overflow: hidden;
  width: 64px;
}

.public-file-share__file h1 {
  font-size: 18px;
  line-height: 1.45;
  margin: 0 0 6px;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.public-file-share__file p,
.public-file-share__state p,
.public-file-share__privacy {
  color: #66758a;
  font-size: 13px;
  line-height: 1.6;
  margin: 3px 0 0;
}

.public-file-share__access,
.public-file-share__state {
  display: grid;
  gap: 12px;
  min-width: 0;
  padding: 18px 24px 26px;
  width: 100%;
}

.public-file-share__access label {
  font-size: 14px;
  font-weight: 650;
}

.public-file-share__access input {
  border: 1px solid #bfcbdc;
  border-radius: 10px;
  font-size: 20px;
  letter-spacing: 0;
  max-width: 100%;
  min-height: 50px;
  min-width: 0;
  padding: 0 14px;
  width: 100%;
}

.public-file-share__access input:focus {
  border-color: #1767c7;
  box-shadow: 0 0 0 3px rgba(23, 103, 199, 0.12);
  outline: none;
}

.public-file-share__primary,
.public-file-share__secondary {
  align-items: center;
  border-radius: 10px;
  cursor: pointer;
  display: inline-flex;
  font-size: 15px;
  font-weight: 650;
  justify-content: center;
  max-width: 100%;
  min-height: 48px;
  min-width: 0;
  overflow-wrap: anywhere;
  padding: 0 18px;
  text-align: center;
  white-space: normal;
  width: 100%;
}

.public-file-share__progress {
  background: #e4ebf5;
  border-radius: 4px;
  height: 8px;
  overflow: hidden;
  width: 100%;
}

.public-file-share__progress span {
  background: #1767c7;
  display: block;
  height: 100%;
  transition: width 300ms ease;
}

.public-file-share__progress-copy {
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.public-file-share__primary {
  background: #1767c7;
  border: 1px solid #1767c7;
  color: #fff;
}

.public-file-share__primary:disabled {
  background: #aebdd0;
  border-color: #aebdd0;
  cursor: not-allowed;
}

.public-file-share__secondary {
  background: #fff;
  border: 1px solid #9eb4d2;
  color: #1767c7;
}

.public-file-share__error {
  background: #fff1f0;
  border: 1px solid #f0b9b5;
  border-radius: 8px;
  color: #b42318;
  font-size: 13px;
  margin: 0;
  min-width: 0;
  overflow-wrap: anywhere;
  padding: 10px 12px;
  width: 100%;
}

.public-file-share__spinner {
  animation: public-file-share-spin 800ms linear infinite;
  border: 3px solid #dce8f8;
  border-radius: 50%;
  border-top-color: #1767c7;
  height: 30px;
  width: 30px;
}

.public-file-share > footer {
  color: #718096;
  font-size: 12px;
  margin-top: 16px;
  max-width: 560px;
  min-width: 0;
  overflow-wrap: anywhere;
  text-align: center;
  width: 100%;
}

@keyframes public-file-share-spin {
  to { transform: rotate(360deg); }
}

@media (max-width: 600px) {
  .public-file-share {
    justify-content: flex-start;
    padding-bottom: max(20px, env(safe-area-inset-bottom));
    padding-left: max(12px, env(safe-area-inset-left));
    padding-right: max(12px, env(safe-area-inset-right));
    padding-top: max(20px, env(safe-area-inset-top));
  }

  .public-file-share__panel {
    border-radius: 14px;
  }

  .public-file-share__brand {
    padding: 20px 18px;
  }

  .public-file-share__file {
    gap: 12px;
    grid-template-columns: 52px minmax(0, 1fr);
    padding: 22px 18px 16px;
  }

  .public-file-share__file-icon {
    height: 52px;
    width: 52px;
  }

  .public-file-share__access,
  .public-file-share__state {
    padding: 16px 18px 22px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .public-file-share__spinner { animation: none; }
  .public-file-share__progress span { transition: none; }
}
</style>
