<template>
  <section class="project-overlays" aria-label="多专业叠图" :aria-busy="loading">
    <div class="project-overlays__toolbar">
      <div>
        <h2>多专业叠图（{{ items.length }}）</h2>
        <p class="project-overlays__hint">
          统一走公网 COS 叠图链接，复用单模型产物零重复转换；访客可浏览与创建共享视点，团队成员登录后可在 Viewer 内手动对齐并保存。
        </p>
      </div>
      <div class="project-overlays__toolbar-actions">
        <button class="primary-button" type="button" @click="createOpen = true">新建叠图</button>
        <button class="secondary-button" type="button" :disabled="loading" @click="loadList">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>
    </div>

    <p v-if="noticeMessage" class="project-overlays__notice" role="status">{{ noticeMessage }}</p>
    <p v-if="errorMessage" class="project-overlays__error" role="alert">{{ errorMessage }}</p>

    <section v-if="jobs.length" class="overlay-jobs" aria-label="自动编排中的叠图任务">
      <h3 class="overlay-jobs__title">自动编排中 / 待处理（{{ jobs.length }}）</h3>
      <ul class="project-overlays__list">
        <li
          v-for="job in jobs"
          :key="job.jobHandle"
          class="overlay-job-row"
          :class="{ 'overlay-job-row--failed': job.status === 'FAILED' }"
        >
          <div class="overlay-job-row__main">
            <div class="overlay-row__title-line">
              <strong :title="job.name">{{ job.name }}</strong>
              <span v-if="job.storeyLabel" class="overlay-badge overlay-badge--storey">{{ job.storeyLabel }}</span>
              <span
                class="overlay-badge"
                :class="job.status === 'FAILED' ? 'overlay-badge--expired' : 'overlay-badge--manual'"
              >
                {{ job.status === 'FAILED'
                  ? '编排失败'
                  : (job.status === 'FINALIZING' ? '正在生成叠图' : `自动轻量化中 ${job.readyMemberCount}/${job.totalMemberCount}`) }}
              </span>
            </div>
            <p class="overlay-row__meta">
              {{ job.failureMessage || job.stageMessage || '正在等待轻量化完成后自动生成叠图…' }}
            </p>
            <div
              v-if="job.status !== 'FAILED'"
              class="overlay-job-progress"
              role="progressbar"
              :aria-label="`${job.name} 编排进度`"
              aria-valuemin="0"
              aria-valuemax="100"
              :aria-valuenow="job.progressPercent"
            >
              <div class="overlay-job-progress__track">
                <span class="overlay-job-progress__fill" :style="{ width: `${job.progressPercent}%` }" />
              </div>
              <strong class="overlay-job-progress__pct tabular-nums">{{ job.progressPercent }}%</strong>
            </div>
            <ul v-if="job.members.length" class="overlay-job-members">
              <li
                v-for="m in job.members"
                :key="m.fileId"
                class="overlay-job-member"
                :title="`${m.name}${m.stageMessage ? ` · ${m.stageMessage}` : ''}`"
              >
                <span v-if="m.disciplineName" class="overlay-job-member__disc">{{ m.disciplineName }}</span>
                <span class="overlay-job-member__name">{{ m.name }}</span>
                <span class="overlay-job-member__state" :data-state="m.lightweightState">
                  {{ jobMemberStateLabel(m) }}
                </span>
              </li>
            </ul>
          </div>
          <div class="overlay-row__actions">
            <button
              v-if="job.status === 'FAILED'"
              class="primary-button"
              type="button"
              :disabled="busyHandle === job.jobHandle"
              @click="retryJob(job)"
            >重试</button>
            <button
              class="secondary-button overlay-row__danger"
              type="button"
              :disabled="busyHandle === job.jobHandle"
              @click="dismissJob(job)"
            >{{ job.status === 'FAILED' ? '移除' : '取消' }}</button>
          </div>
        </li>
      </ul>
    </section>

    <ul v-if="items.length" class="project-overlays__list">
      <li
        v-for="item in items"
        :key="item.overlayHandle"
        class="overlay-row"
        :class="{ 'overlay-row--expired': item.expired }"
        :title="item.expired ? '该叠图链接已过期，请先延长有效期' : '双击在新标签页打开叠图预览'"
        tabindex="0"
        @dblclick="!item.expired && openOverlay(item)"
        @keydown.enter.self="!item.expired && openOverlay(item)"
      >
        <div class="overlay-row__main">
          <div class="overlay-row__title-line">
            <strong>{{ item.name }}</strong>
            <span v-if="item.storeyLabel" class="overlay-badge overlay-badge--storey">{{ item.storeyLabel }}</span>
            <span
              class="overlay-badge"
              :class="`overlay-badge--${alignmentInfo(item.overallAlignmentMode).tone}`"
            >{{ alignmentInfo(item.overallAlignmentMode).label }}</span>
            <span
              class="overlay-badge"
              :class="validityBadgeClass(item)"
            >{{ validityOf(item).label }}</span>
          </div>
          <p class="overlay-row__meta">
            <span>{{ item.memberCount }} 个模型</span>
            <template v-if="item.disciplineNames.length">
              · {{ item.disciplineNames.join(' / ') }}
            </template>
            <template v-if="item.expiresAt">
              · 到期：{{ formatDateTime(item.expiresAt) }}
            </template>
          </p>
        </div>

        <div class="overlay-row__actions" @dblclick.stop>
          <button
            class="primary-button"
            type="button"
            :disabled="item.expired"
            @click="openOverlay(item)"
          >打开叠图</button>
          <button
            class="secondary-button"
            type="button"
            :disabled="!item.viewerUrl"
            @click="copyLink(item)"
          >{{ copiedId === item.overlayHandle ? '已复制' : '复制链接' }}</button>
          <button
            v-if="item.generateQr && item.viewerUrl"
            class="secondary-button"
            type="button"
            :aria-expanded="qrOpenId === item.overlayHandle"
            @click="qrOpenId = qrOpenId === item.overlayHandle ? null : item.overlayHandle"
          >{{ qrOpenId === item.overlayHandle ? '收起 QR 码' : 'QR 码' }}</button>
          <button
            class="secondary-button"
            type="button"
            :disabled="busyHandle === item.overlayHandle"
            @click="extendItem(item)"
          >延长有效期</button>
          <button
            class="secondary-button overlay-row__danger"
            type="button"
            :disabled="busyHandle === item.overlayHandle"
            @click="removeItem(item)"
          >删除</button>
        </div>

        <div
          v-if="item.generateQr && qrOpenId === item.overlayHandle && item.viewerUrl"
          class="overlay-qr"
          @dblclick.stop
        >
          <img
            :src="qrDataUrl(item.viewerUrl)"
            :alt="`${item.name} 叠图二维码`"
            width="160"
            height="160"
          />
          <div class="overlay-qr__info">
            <p>手机扫码或导出二维码用于外部分享叠图预览</p>
            <div class="overlay-qr__buttons">
              <button class="secondary-button" type="button" @click="downloadSvg(item)">下载 SVG</button>
              <button class="secondary-button" type="button" @click="downloadPng(item)">下载 PNG</button>
            </div>
          </div>
        </div>
      </li>
    </ul>

    <p v-else-if="!loading && jobs.length === 0" class="project-overlays__empty" role="status">
      暂无多专业叠图方案。点击右上角「新建叠图」，或在「项目文件」中多选 2–12 个 IFC 文件一键发起叠图。
    </p>

    <OverlayCreateDialog
      v-if="createOpen"
      :project-id="projectId"
      :workspace="workspace"
      :is-temporary="isTemporary"
      @close="createOpen = false"
      @created="onCreated"
      @queued="onQueued"
    />
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import {
  cancelOverlayJob,
  deleteProjectOverlay,
  extendProjectOverlay,
  issueOverlayReviewHandoff,
  listOverlayJobs,
  listProjectOverlays,
  overlayAlignmentLabel,
  retryOverlayJob,
  type OverlayDetail,
  type OverlayJob,
  type OverlayJobMemberStatus,
  type OverlaySummary
} from '@/api/project-overlays';
import { formatRemainingValidity } from '@/api/temporary-publications';
import { renderQrDataUrl, renderQrSvg } from '@/lib/qr-code';
import { isWorkspaceSessionInvalid } from '@/lib/session';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import OverlayCreateDialog from './OverlayCreateDialog.vue';
import {
  appendViewerHandoffToken,
  qrDownloadFileName,
  resolveSafePublicViewerUrl
} from './temporary-publications-panel';

const props = defineProps<{
  projectId: number;
  workspace?: ActiveCollaborationWorkspace | null;
  isTemporary?: boolean;
}>();

const emit = defineEmits<{
  sessionInvalid: [message: string];
}>();

const items = ref<OverlaySummary[]>([]);
const jobs = ref<OverlayJob[]>([]);
const loading = ref(false);
const errorMessage = ref<string | null>(null);
const noticeMessage = ref<string | null>(null);
const createOpen = ref(false);
const copiedId = ref<string | null>(null);
const qrOpenId = ref<string | null>(null);
const busyHandle = ref<string | null>(null);
const nowMs = ref(Date.now());

let disposed = false;
let copyTimer: number | undefined;
let tickTimer: number | undefined;
let jobPollTimer: number | undefined;
let knownPreparingJobHandles = new Set<string>();

function jobMemberStateLabel(member: OverlayJobMemberStatus): string {
  switch (member.lightweightState) {
    case 'READY': return '已就绪';
    case 'IN_PROGRESS': return `轻量化 ${member.progressPercent}%`;
    case 'FAILED': return '轻量化失败';
    case 'MISSING': return '源文件缺失';
    default: return '等待排队';
  }
}

function stopJobPoll(): void {
  if (jobPollTimer !== undefined) {
    window.clearTimeout(jobPollTimer);
    jobPollTimer = undefined;
  }
}

function scheduleJobPollIfNeeded(): void {
  stopJobPoll();
  if (disposed || document.visibilityState === 'hidden') return;
  const hasActiveJob = jobs.value.some((j) => j.status === 'PREPARING' || j.status === 'FINALIZING');
  if (!hasActiveJob) return;
  jobPollTimer = window.setTimeout(() => {
    void pollJobsSilently();
  }, 3_000);
}

async function pollJobsSilently(): Promise<void> {
  if (disposed || !Number.isSafeInteger(props.projectId) || props.projectId <= 0) return;
  try {
    const nextJobs = await listOverlayJobs(props.projectId);
    if (disposed) return;
    const activeNow = new Set(
      nextJobs.filter((j) => j.status === 'PREPARING' || j.status === 'FINALIZING').map((j) => j.jobHandle)
    );
    const failedNow = new Set(nextJobs.filter((j) => j.status === 'FAILED').map((j) => j.jobHandle));
    let completedAny = false;
    for (const prevHandle of knownPreparingJobHandles) {
      if (!activeNow.has(prevHandle) && !failedNow.has(prevHandle)) {
        completedAny = true;
      }
    }
    knownPreparingJobHandles = activeNow;
    jobs.value = nextJobs;
    if (completedAny) {
      const list = await listProjectOverlays(props.projectId);
      if (!disposed) {
        items.value = list;
        noticeMessage.value = '自动轻量化编排已完成，新的多专业叠图链接已生成。';
      }
    }
    scheduleJobPollIfNeeded();
  } catch {
    scheduleJobPollIfNeeded();
  }
}

function alignmentInfo(mode: string) {
  return overlayAlignmentLabel(mode);
}

function validityOf(item: OverlaySummary) {
  return formatRemainingValidity(item.expiresAt, nowMs.value);
}

function validityBadgeClass(item: OverlaySummary): string {
  const v = validityOf(item);
  if (v.expired || item.expired) return 'overlay-badge--expired';
  if (v.expiringSoon) return 'overlay-badge--warn';
  return 'overlay-badge--ok';
}

function formatDateTime(iso: string): string {
  const ms = Date.parse(iso);
  if (!Number.isFinite(ms)) return iso;
  return new Date(ms).toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
  });
}

async function loadList(): Promise<void> {
  if (disposed || !Number.isSafeInteger(props.projectId) || props.projectId <= 0) return;
  loading.value = true;
  errorMessage.value = null;
  try {
    const [list, nextJobs] = await Promise.all([
      listProjectOverlays(props.projectId),
      listOverlayJobs(props.projectId).catch(() => [] as OverlayJob[])
    ]);
    if (disposed) return;
    items.value = list;
    jobs.value = nextJobs;
    knownPreparingJobHandles = new Set(
      nextJobs.filter((j) => j.status === 'PREPARING' || j.status === 'FINALIZING').map((j) => j.jobHandle)
    );
    nowMs.value = Date.now();
    scheduleJobPollIfNeeded();
  } catch (error) {
    if (disposed) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      emit('sessionInvalid', message);
      return;
    }
    errorMessage.value = message;
  } finally {
    if (!disposed) loading.value = false;
  }
}

function openOverlay(item: OverlaySummary): void {
  const resolved = resolveSafePublicViewerUrl(item.viewerUrl);
  if (!resolved.ok) {
    errorMessage.value = resolved.message;
    return;
  }
  errorMessage.value = null;
  const tab = window.open('about:blank', '_blank');
  void issueOverlayReviewHandoff(props.projectId)
    .then((handoff) => appendViewerHandoffToken(resolved.url, handoff.handoffToken))
    .catch(() => resolved.url)
    .then((targetUrl) => {
      if (tab && !tab.closed) {
        try {
          tab.opener = null;
        } catch {
          // Ignore readonly opener in restricted contexts.
        }
        tab.location.replace(targetUrl);
      } else {
        window.open(targetUrl, '_blank', 'noopener,noreferrer');
      }
    });
}

async function copyLink(item: OverlaySummary): Promise<void> {
  const resolved = resolveSafePublicViewerUrl(item.viewerUrl);
  if (!resolved.ok) {
    errorMessage.value = resolved.message;
    return;
  }
  let copied = false;
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(resolved.url);
      copied = true;
    } catch {
      copied = false;
    }
  }
  if (!copied) {
    const el = document.createElement('textarea');
    el.value = resolved.url;
    el.setAttribute('readonly', 'true');
    el.style.position = 'fixed';
    el.style.opacity = '0';
    document.body.appendChild(el);
    el.select();
    try {
      copied = document.execCommand('copy');
    } catch {
      copied = false;
    } finally {
      document.body.removeChild(el);
    }
  }
  if (!copied) {
    errorMessage.value = '浏览器未授予剪贴板权限，请手动复制。';
    return;
  }
  copiedId.value = item.overlayHandle;
  noticeMessage.value = `已复制「${item.name}」公网叠图链接。`;
  if (copyTimer !== undefined) window.clearTimeout(copyTimer);
  copyTimer = window.setTimeout(() => { copiedId.value = null; }, 2500);
}

function qrDataUrl(url: string): string {
  const resolved = resolveSafePublicViewerUrl(url);
  return renderQrDataUrl(resolved.ok ? resolved.url : url, { sizePx: 220 });
}

function triggerBlobDownload(blob: Blob, fileName: string): void {
  const objectUrl = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = objectUrl;
  link.download = fileName;
  document.body.appendChild(link);
  link.click();
  document.body.removeChild(link);
  window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
}

function downloadSvg(item: OverlaySummary): void {
  const resolved = resolveSafePublicViewerUrl(item.viewerUrl);
  if (!resolved.ok) return;
  const svg = renderQrSvg(resolved.url, { sizePx: 512 });
  triggerBlobDownload(new Blob([svg], { type: 'image/svg+xml;charset=utf-8' }), qrDownloadFileName(item.name, 'overlay', 'svg'));
}

function downloadPng(item: OverlaySummary): void {
  const resolved = resolveSafePublicViewerUrl(item.viewerUrl);
  if (!resolved.ok) return;
  const img = new Image();
  img.onload = () => {
    const canvas = document.createElement('canvas');
    canvas.width = 512;
    canvas.height = 512;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, 512, 512);
    ctx.drawImage(img, 0, 0, 512, 512);
    canvas.toBlob((blob) => {
      if (blob) triggerBlobDownload(blob, qrDownloadFileName(item.name, 'overlay', 'png'));
    }, 'image/png');
  };
  img.src = renderQrDataUrl(resolved.url, { sizePx: 512 });
}

async function extendItem(item: OverlaySummary): Promise<void> {
  const raw = window.prompt(`请输入「${item.name}」新的有效期天数（1–30）：`, String(item.expiryDays || 14));
  if (raw === null) return;
  const days = Math.max(1, Math.min(30, Math.round(Number(raw) || 0)));
  if (!Number.isFinite(days) || days < 1) {
    errorMessage.value = '有效期须为 1–30 天之间的整数。';
    return;
  }
  busyHandle.value = item.overlayHandle;
  errorMessage.value = null;
  try {
    await extendProjectOverlay(props.projectId, item.overlayHandle, { expiryDays: days });
    noticeMessage.value = `已将「${item.name}」有效期更新为 ${days} 天。`;
    await loadList();
  } catch (error) {
    errorMessage.value = friendlyCollaborationError(error);
  } finally {
    busyHandle.value = null;
  }
}

async function removeItem(item: OverlaySummary): Promise<void> {
  if (!window.confirm(`确定删除叠图「${item.name}」？删除后原分享链接将失效，源单模型不受影响。`)) return;
  busyHandle.value = item.overlayHandle;
  errorMessage.value = null;
  try {
    await deleteProjectOverlay(props.projectId, item.overlayHandle);
    noticeMessage.value = `已删除叠图「${item.name}」。`;
    await loadList();
  } catch (error) {
    errorMessage.value = friendlyCollaborationError(error);
  } finally {
    busyHandle.value = null;
  }
}

function onCreated(detail: OverlayDetail): void {
  createOpen.value = false;
  noticeMessage.value = `已创建叠图「${detail.name}」（${alignmentInfo(detail.overallAlignmentMode).label}）。`;
  void loadList();
}

function onQueued(job: OverlayJob): void {
  createOpen.value = false;
  noticeMessage.value = `已启动「${job.name}」自动轻量化编排（${job.readyMemberCount}/${job.totalMemberCount} 就绪），全部完成后将自动生成叠图链接。`;
  void loadList();
}

async function retryJob(job: OverlayJob): Promise<void> {
  busyHandle.value = job.jobHandle;
  errorMessage.value = null;
  try {
    await retryOverlayJob(props.projectId, job.jobHandle);
    noticeMessage.value = `已重新启动「${job.name}」自动轻量化编排。`;
    await loadList();
  } catch (error) {
    errorMessage.value = friendlyCollaborationError(error);
  } finally {
    busyHandle.value = null;
  }
}

async function dismissJob(job: OverlayJob): Promise<void> {
  busyHandle.value = job.jobHandle;
  errorMessage.value = null;
  try {
    await cancelOverlayJob(props.projectId, job.jobHandle);
    noticeMessage.value = `已移除叠图编排任务「${job.name}」。`;
    await loadList();
  } catch (error) {
    errorMessage.value = friendlyCollaborationError(error);
  } finally {
    busyHandle.value = null;
  }
}

watch(() => props.projectId, () => {
  qrOpenId.value = null;
  stopJobPoll();
  knownPreparingJobHandles = new Set();
  void loadList();
}, { immediate: true });

onMounted(() => {
  tickTimer = window.setInterval(() => { nowMs.value = Date.now(); }, 60_000);
});

onBeforeUnmount(() => {
  disposed = true;
  stopJobPoll();
  if (copyTimer !== undefined) window.clearTimeout(copyTimer);
  if (tickTimer !== undefined) window.clearInterval(tickTimer);
});

defineExpose({
  refresh: loadList,
  openCreate: () => { createOpen.value = true; }
});
</script>

<style scoped>
.project-overlays {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin-top: 24px;
}

.project-overlays__toolbar {
  align-items: flex-start;
  background: var(--surface-panel, #f8fafc);
  border: 1px solid var(--border-subtle, #e2e8f0);
  border-radius: 10px;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: space-between;
  padding: 12px 14px;
}

.project-overlays__toolbar h2 {
  font-size: 16px;
  margin: 0 0 4px;
}

.project-overlays__hint {
  color: var(--text-muted, #64748b);
  font-size: 13px;
  margin: 0;
}

.project-overlays__toolbar-actions {
  align-items: center;
  display: flex;
  gap: 8px;
}

.project-overlays__notice {
  background: #eff6ff;
  border-radius: 8px;
  color: #1d4ed8;
  font-size: 13px;
  margin: 0;
  padding: 10px 12px;
}

.project-overlays__error {
  background: #fef2f2;
  border-radius: 8px;
  color: #b91c1c;
  font-size: 13px;
  margin: 0;
  padding: 10px 12px;
}

.project-overlays__list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  list-style: none;
  margin: 0;
  padding: 0;
}

.overlay-row {
  align-items: center;
  background: #ffffff;
  border: 1px solid var(--border-subtle, #e2e8f0);
  border-radius: 10px;
  cursor: pointer;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: space-between;
  padding: 12px 14px;
}

.overlay-row:hover {
  background: #f8fbff;
  border-color: #93c5fd;
}

.overlay-row--expired {
  cursor: default;
  filter: grayscale(0.5);
  opacity: 0.65;
}

.overlay-row__main {
  flex: 1 1 240px;
  min-width: 240px;
}

.overlay-row__title-line {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.overlay-row__meta {
  color: #64748b;
  font-size: 12px;
  margin: 4px 0 0;
}

.overlay-row__actions {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.overlay-row__danger {
  color: #b91c1c;
}

.overlay-badge {
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
}
.overlay-badge--storey { background: #f1f5f9; color: #334155; }
.overlay-badge--ok { background: #dcfce7; color: #166534; }
.overlay-badge--manual { background: #dbeafe; color: #1e40af; }
.overlay-badge--warn { background: #fef3c7; color: #92400e; }
.overlay-badge--expired { background: #fee2e2; color: #991b1b; }

.overlay-qr {
  align-items: center;
  border-top: 1px dashed var(--border-subtle, #cbd5e1);
  display: flex;
  flex-basis: 100%;
  gap: 16px;
  padding-top: 12px;
}

.overlay-qr img {
  border: 1px solid #e2e8f0;
  border-radius: 8px;
}

.overlay-qr__info p {
  color: #475569;
  font-size: 12.5px;
  margin: 0 0 8px;
}

.overlay-qr__buttons {
  display: flex;
  gap: 8px;
}

.project-overlays__empty {
  background: #f8fafc;
  border: 1px dashed var(--border-subtle, #cbd5e1);
  border-radius: 10px;
  color: var(--text-muted, #64748b);
  font-size: 13px;
  margin: 0;
  padding: 18px 14px;
  text-align: center;
}

.overlay-jobs {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.overlay-jobs__title {
  color: #334155;
  font-size: 13px;
  font-weight: 600;
  margin: 0;
}

.overlay-job-row {
  align-items: flex-start;
  background: #f8fbff;
  border: 1px solid #bfdbfe;
  border-radius: 10px;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: space-between;
  padding: 12px 14px;
}

.overlay-job-row--failed {
  background: #fffafa;
  border-color: #fecaca;
}

.overlay-job-row__main {
  display: flex;
  flex: 1 1 280px;
  flex-direction: column;
  gap: 6px;
  min-width: 260px;
}

.overlay-job-progress {
  align-items: center;
  display: flex;
  gap: 10px;
  max-width: 420px;
}

.overlay-job-progress__track {
  background: #e2e8f0;
  border-radius: 999px;
  flex: 1;
  height: 7px;
  overflow: hidden;
}

.overlay-job-progress__fill {
  background: linear-gradient(90deg, #0071e3, #38bdf8);
  border-radius: 999px;
  display: block;
  height: 100%;
  transition: width 260ms ease;
}

.overlay-job-progress__pct {
  color: #1e40af;
  font-size: 12px;
}

.overlay-job-members {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  list-style: none;
  margin: 2px 0 0;
  padding: 0;
}

.overlay-job-member {
  align-items: center;
  background: #ffffff;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  display: inline-flex;
  font-size: 11.5px;
  gap: 6px;
  max-width: 320px;
  padding: 3px 8px;
}

.overlay-job-member__disc {
  background: #eef2ff;
  border-radius: 999px;
  color: #3730a3;
  flex: none;
  font-weight: 600;
  padding: 0 6px;
}

.overlay-job-member__name {
  color: #1e293b;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.overlay-job-member__state {
  color: #475569;
  flex: none;
  font-weight: 600;
}
.overlay-job-member__state[data-state='READY'] { color: #15803d; }
.overlay-job-member__state[data-state='IN_PROGRESS'] { color: #1d4ed8; }
.overlay-job-member__state[data-state='FAILED'] { color: #b91c1c; }
</style>
