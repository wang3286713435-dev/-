<template>
  <section class="temp-pubs" aria-label="临时项目轻量化模型" :aria-busy="loading">
    <div class="temp-pubs__toolbar">
      <div class="temp-pubs__heading-block">
        <div class="temp-pubs__title-row">
          <h2>临时项目轻量化模型</h2>
          <span
            class="temp-pubs__engine-dot-wrap"
            tabindex="0"
            role="status"
            :aria-label="`轻量化引擎状态：${engineStatus.label}。${engineStatus.detail}`"
            :title="`${engineStatus.label}：${engineStatus.detail}`"
          >
            <span
              class="temp-pubs__engine-dot"
              :class="`temp-pubs__engine-dot--${engineStatus.kind}`"
              aria-hidden="true"
            />
            <span class="temp-pubs__engine-tooltip" role="tooltip">
              <strong>{{ engineStatus.label }}</strong>
              <span>{{ engineStatus.detail }}</span>
            </span>
          </span>
        </div>
        <p class="temp-pubs__hint">
          上传与本机轻量化全程走内网高速流转；产生产物后自动上传 COS 并生成支持外网访问的 Viewer 分享链接与 QR 码，双击有效模型可直接打开预览。
        </p>
      </div>
      <div class="temp-pubs__toolbar-actions">
        <div ref="settingsWrapRef" class="temp-pubs__settings-wrap">
          <button
            class="secondary-button"
            type="button"
            :aria-expanded="settingsOpen"
            aria-haspopup="dialog"
            @click="settingsOpen = !settingsOpen"
          >
            设置
          </button>
          <div
            v-if="settingsOpen"
            class="temp-pubs__settings-popover"
            role="dialog"
            aria-label="轻量化面板设置与版本信息"
          >
            <div class="temp-pubs__settings-head">
              <strong>版本与引擎信息</strong>
              <button
                class="temp-pubs__settings-close"
                type="button"
                aria-label="关闭设置"
                @click="settingsOpen = false"
              >×</button>
            </div>
            <dl class="temp-pubs__settings-dl">
              <div>
                <dt>版本号</dt>
                <dd><code>{{ data?.expectedViewerBuildId || '—' }}</code></dd>
              </div>
              <div>
                <dt>引擎状态</dt>
                <dd>{{ engineStatus.label }} · {{ engineStatus.detail }}</dd>
              </div>
            </dl>
            <div v-if="verifiedVersionItems.length" class="temp-pubs__settings-trace">
              <span class="temp-pubs__settings-trace-title">有效链接版本号追溯</span>
              <ul>
                <li v-for="entry in verifiedVersionItems" :key="entry.publicationId">
                  <span class="temp-pubs__settings-trace-name" :title="entry.modelName">{{ entry.modelName }}</span>
                  <code>{{ entry.verifiedViewerBuildId }}</code>
                </li>
              </ul>
            </div>
          </div>
        </div>
        <button class="secondary-button" type="button" :disabled="loading" @click="refreshNow">
          {{ loading ? '刷新中…' : '刷新列表' }}
        </button>
      </div>
    </div>

    <p v-if="noticeMessage" class="temp-pubs__notice" role="status">{{ noticeMessage }}</p>
    <p v-if="errorMessage" class="temp-pubs__error" role="alert">{{ errorMessage }}</p>

    <div v-if="loading && !data" class="inline-state" role="status">正在加载临时轻量化模型…</div>

    <template v-else-if="data">
      <section v-if="data.inProgressItems.length" class="temp-pubs__section" aria-label="队列与失败任务">
        <h3 class="temp-pubs__section-title">进行中 / 异常（{{ data.inProgressItems.length }}）</h3>
        <ul class="temp-pubs__list">
          <li
            v-for="item in data.inProgressItems"
            :key="item.publicationId"
            class="temp-pub-row"
            :class="{ 'temp-pub-row--failed': item.stage === 'FAILED' }"
          >
            <div class="temp-pub-row__main">
              <div class="temp-pub-row__title-line">
                <strong>{{ item.modelName }}</strong>
                <span
                  v-if="disciplineLabelOf(item.fileId)"
                  class="temp-pub-disc-pill"
                  :data-tone="disciplineToneOf(item.fileId)"
                >{{ disciplineLabelOf(item.fileId) }}</span>
                <span v-else class="temp-pub-disc-pill temp-pub-disc-pill--unset">未设专业</span>
                <span v-if="storeyLabelOf(item.fileId)" class="temp-pub-storey-pill">
                  {{ storeyLabelOf(item.fileId) }}
                </span>
                <span class="temp-pub-badge">{{ item.versionLabel }}</span>
                <span
                  class="temp-pub-badge"
                  :class="item.stage === 'FAILED' ? 'temp-pub-badge--danger' : 'temp-pub-badge--progress'"
                >{{ temporaryPublicationStageLabel(item.stage) }}</span>
              </div>
              <p class="temp-pub-row__meta">
                {{ item.progressDetail || item.stageMessage || '正在处理…' }}
                <template v-if="item.failureCode">（错误码：{{ item.failureCode }}）</template>
              </p>
              <div
                v-if="item.stage !== 'FAILED'"
                class="temp-pub-progress"
                role="progressbar"
                :aria-label="`${item.modelName} 轻量化进度`"
                aria-valuemin="0"
                aria-valuemax="100"
                :aria-valuenow="progressPercentOf(item)"
              >
                <div class="temp-pub-progress__track">
                  <span
                    class="temp-pub-progress__fill"
                    :style="{ width: `${progressPercentOf(item)}%` }"
                  />
                </div>
                <strong class="temp-pub-progress__pct tabular-nums">{{ progressPercentOf(item) }}%</strong>
              </div>
            </div>
            <div class="temp-pub-row__actions temp-pub-row__actions--compact">
              <button
                v-if="item.canRepublish"
                class="secondary-button temp-pub-btn"
                type="button"
                @click="openDialog(item, 'republish')"
              >重新发布</button>
              <button
                v-if="item.stage === 'FAILED'"
                class="temp-pub-btn temp-pub-btn--danger"
                type="button"
                :disabled="deletingId === item.publicationId"
                @click="requestDelete(item)"
              >{{ deletingId === item.publicationId ? '删除中…' : '删除' }}</button>
            </div>
          </li>
        </ul>
      </section>

      <section class="temp-pubs__section" aria-label="有效期内的轻量化模型">
        <h3 class="temp-pubs__section-title">有效期内（{{ data.activeItems.length }}）</h3>
        <ul v-if="data.activeItems.length" class="temp-pubs__list">
          <li
            v-for="item in data.activeItems"
            :key="item.publicationId"
            class="temp-pub-row temp-pub-row--active"
            tabindex="0"
            @dblclick="openViewer(item)"
            @keydown.enter.self="openViewer(item)"
          >
            <div class="temp-pub-row__main" title="双击在新标签页打开公开 Viewer 预览">
              <div class="temp-pub-row__title-line">
                <strong class="temp-pub-row__name">{{ item.modelName }}</strong>
                <span
                  v-if="disciplineLabelOf(item.fileId)"
                  class="temp-pub-disc-pill"
                  :data-tone="disciplineToneOf(item.fileId)"
                >{{ disciplineLabelOf(item.fileId) }}</span>
                <span v-else class="temp-pub-disc-pill temp-pub-disc-pill--unset">未设专业</span>
                <span v-if="storeyLabelOf(item.fileId)" class="temp-pub-storey-pill">
                  {{ storeyLabelOf(item.fileId) }}
                </span>
                <span class="temp-pub-badge">{{ item.versionLabel }}</span>
                <span
                  class="temp-pub-badge"
                  :class="validityBadgeClass(item)"
                  :title="item.expiresAt ? `过期时间：${formatDateTime(item.expiresAt)}` : undefined"
                >{{ validityOf(item).label }}</span>
                <span v-if="item.expiresAt" class="temp-pub-row__expiry-at">
                  到期：{{ formatDateTime(item.expiresAt) }}
                </span>
              </div>
              <p v-if="item.cosReady" class="temp-pub-row__meta">
                <span>COS 产物已就绪 · 支持外网访问</span>
              </p>
            </div>
            <div class="temp-pub-row__actions temp-pub-row__actions--active" @dblclick.stop>
              <button class="primary-button temp-pub-btn" type="button" @click="openViewer(item)">打开预览</button>
              <button class="secondary-button temp-pub-btn" type="button" @click="copyLink(item)">
                {{ copiedId === item.publicationId ? '已复制' : '复制链接' }}
              </button>
              <button
                v-if="item.generateQr"
                class="secondary-button temp-pub-btn"
                type="button"
                :aria-expanded="qrOpenId === item.publicationId"
                @click="toggleQr(item.publicationId)"
              >{{ qrOpenId === item.publicationId ? '收起 QR' : 'QR 码' }}</button>
              <span v-else class="temp-pub-btn-placeholder" aria-hidden="true" />
              <button
                v-if="item.canExtend"
                class="secondary-button temp-pub-btn"
                type="button"
                @click="openDialog(item, 'extend')"
              >延长有效期</button>
              <span v-else class="temp-pub-btn-placeholder" aria-hidden="true" />
              <button
                class="temp-pub-btn temp-pub-btn--danger"
                type="button"
                :disabled="deletingId === item.publicationId"
                title="删除此分享链接并清理对应 COS 空间"
                @click="requestDelete(item)"
              >{{ deletingId === item.publicationId ? '删除中…' : '删除' }}</button>
            </div>

            <div
              v-if="item.generateQr && qrOpenId === item.publicationId && item.viewerUrl"
              class="temp-pub-qr"
              @dblclick.stop
            >
              <img
                :src="qrDataUrl(item.viewerUrl)"
                :alt="`${item.modelName} 预览二维码`"
                width="176"
                height="176"
              />
              <div class="temp-pub-qr__info">
                <p>手机扫码或导出二维码用于外部分享（仅查看当前有效期内的轻量化结果）</p>
                <div class="temp-pub-qr__buttons">
                  <button class="secondary-button" type="button" @click="downloadSvg(item)">下载 SVG</button>
                  <button class="secondary-button" type="button" @click="downloadPng(item)">下载 PNG</button>
                </div>
              </div>
            </div>
          </li>
        </ul>
        <p v-else class="temp-pubs__empty" role="status">
          当前暂无有效期内的轻量化模型。可在「项目文件」中上传 IFC 模型后，右键选择「模型轻量化」。
        </p>
      </section>

      <section
        v-if="data.expiredItems.length"
        class="temp-pubs__section temp-pubs__section--expired"
        aria-label="已过期的轻量化模型"
      >
        <h3 class="temp-pubs__section-title">已过期（{{ data.expiredItems.length }}）</h3>
        <ul class="temp-pubs__list">
          <li
            v-for="item in data.expiredItems"
            :key="item.publicationId"
            class="temp-pub-row temp-pub-row--expired"
          >
            <div class="temp-pub-row__main">
              <div class="temp-pub-row__title-line">
                <strong>{{ item.modelName }}</strong>
                <span
                  v-if="disciplineLabelOf(item.fileId)"
                  class="temp-pub-disc-pill"
                  :data-tone="disciplineToneOf(item.fileId)"
                >{{ disciplineLabelOf(item.fileId) }}</span>
                <span v-else class="temp-pub-disc-pill temp-pub-disc-pill--unset">未设专业</span>
                <span v-if="storeyLabelOf(item.fileId)" class="temp-pub-storey-pill">
                  {{ storeyLabelOf(item.fileId) }}
                </span>
                <span class="temp-pub-badge">{{ item.versionLabel }}</span>
                <span class="temp-pub-badge temp-pub-badge--expired">已过期</span>
                <span v-if="item.expiresAt" class="temp-pub-row__expiry-at">
                  原到期：{{ formatDateTime(item.expiresAt) }}
                </span>
              </div>
              <p class="temp-pub-row__meta">
                {{ cosRetentionLabel(item) }}
                <template v-if="item.cosCleanupAfter && !item.cosCleaned">
                  （计划清理时间：{{ formatDateTime(item.cosCleanupAfter) }}）
                </template>
              </p>
            </div>
            <div class="temp-pub-row__actions temp-pub-row__actions--compact">
              <button
                v-if="item.canRepublish"
                class="secondary-button temp-pub-btn"
                type="button"
                @click="openDialog(item, 'republish')"
              >续期 / 重新发布</button>
              <button
                class="temp-pub-btn temp-pub-btn--danger"
                type="button"
                :disabled="deletingId === item.publicationId"
                title="删除此过期记录并立即清理对应 COS 空间"
                @click="requestDelete(item)"
              >{{ deletingId === item.publicationId ? '删除中…' : '删除' }}</button>
            </div>
          </li>
        </ul>
      </section>
    </template>

    <TemporaryModelLightweightDialog
      v-if="dialogState"
      :file-name="dialogState.item.modelName"
      :version-label="dialogState.item.versionLabel"
      :mode="dialogState.mode"
      :initial-expiry-days="dialogState.item.expiryDays"
      :initial-generate-qr="dialogState.item.generateQr"
      :submitting="dialogSubmitting"
      :error-message="dialogError"
      @close="closeDialog"
      @confirm="submitDialog"
    />

    <div
      v-if="deleteConfirmItem"
      class="temp-pub-modal-backdrop"
      role="presentation"
      @click.self="cancelDelete"
    >
      <div
        class="temp-pub-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="temp-pub-delete-title"
      >
        <h3 id="temp-pub-delete-title">删除轻量化链接并释放 COS 空间</h3>
        <p class="temp-pub-modal__body">
          确定删除「<strong>{{ deleteConfirmItem.modelName }}</strong>（{{ deleteConfirmItem.versionLabel }}）」的轻量化分享链接吗？
        </p>
        <p class="temp-pub-modal__note">
          删除后原公开预览链接与二维码将立即失效，并同步清理 COS 中对应的轻量化产物以释放云端空间（不影响项目文件中的原始 IFC 模型）。
        </p>
        <p v-if="deleteError" class="temp-pubs__error" role="alert">{{ deleteError }}</p>
        <div class="temp-pub-modal__actions">
          <button
            class="secondary-button"
            type="button"
            :disabled="Boolean(deletingId)"
            @click="cancelDelete"
          >取消</button>
          <button
            class="temp-pub-btn temp-pub-btn--danger-solid"
            type="button"
            :disabled="Boolean(deletingId)"
            @click="confirmDelete"
          >{{ deletingId ? '正在删除并清理 COS…' : '确认删除' }}</button>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import {
  DISCIPLINE_TONE_MAP,
  readFileClassifications,
  type FileClassificationItem
} from '@/api/file-classifications';
import {
  deleteTemporaryPublication,
  extendTemporaryPublication,
  formatRemainingValidity,
  issueTemporaryPublicationReviewHandoff,
  listTemporaryPublications,
  republishTemporaryPublication,
  type TemporaryPublicationItem,
  type TemporaryPublicationListResponse
} from '@/api/temporary-publications';
import TemporaryModelLightweightDialog from '@/components/files/TemporaryModelLightweightDialog.vue';
import {
  appendViewerHandoffToken,
  cosRetentionLabel,
  qrDownloadFileName,
  resolveLightweightEngineStatus,
  resolveSafePublicViewerUrl,
  temporaryPublicationStageLabel
} from './temporary-publications-panel';
import { ApiError } from '@/lib/api';
import { renderQrDataUrl, renderQrSvg } from '@/lib/qr-code';
import { isWorkspaceSessionInvalid } from '@/lib/session';

const IN_PROGRESS_POLL_MS = 3_000;
const COUNTDOWN_TICK_MS = 60_000;

function progressPercentOf(item: TemporaryPublicationItem): number {
  if (typeof item.progressPercent === 'number' && Number.isFinite(item.progressPercent)) {
    return Math.max(0, Math.min(100, Math.round(item.progressPercent)));
  }
  switch (item.stage) {
    case 'QUEUED': return 5;
    case 'CONVERTING': return 15;
    case 'UPLOADING_COS': return 70;
    case 'VERIFYING_VIEWER': return 96;
    case 'PUBLISHED': return 100;
    default: return 0;
  }
}

const props = defineProps<{
  projectId: number;
}>();

const emit = defineEmits<{
  sessionInvalid: [message: string];
}>();

const data = ref<TemporaryPublicationListResponse | null>(null);
const classificationMap = ref<Record<string, FileClassificationItem>>({});
const loading = ref(false);
const errorMessage = ref<string | null>(null);
const noticeMessage = ref<string | null>(null);
const copiedId = ref<string | null>(null);
const qrOpenId = ref<string | null>(null);
const nowMs = ref(Date.now());

const dialogState = ref<{
  item: TemporaryPublicationItem;
  mode: 'extend' | 'republish';
} | null>(null);
const dialogSubmitting = ref(false);
const dialogError = ref<string | null>(null);

const deleteConfirmItem = ref<TemporaryPublicationItem | null>(null);
const deletingId = ref<string | null>(null);
const deleteError = ref<string | null>(null);
const settingsOpen = ref(false);
const settingsWrapRef = ref<HTMLElement | null>(null);

const engineStatus = computed(() =>
  resolveLightweightEngineStatus(data.value, errorMessage.value)
);

const verifiedVersionItems = computed(() =>
  (data.value?.activeItems ?? []).filter((item) => Boolean(item.verifiedViewerBuildId))
);

let disposed = false;
let loadGeneration = 0;
let activeController: AbortController | null = null;
let pollTimer: number | undefined;
let tickTimer: number | undefined;
let copyTimer: number | undefined;

function stopPoll(): void {
  if (pollTimer !== undefined) {
    window.clearTimeout(pollTimer);
    pollTimer = undefined;
  }
}

function schedulePollIfNeeded(): void {
  stopPoll();
  if (disposed || document.visibilityState === 'hidden') return;
  if (!data.value?.inProgressItems.length) return;
  pollTimer = window.setTimeout(() => {
    void loadList({ silent: true });
  }, IN_PROGRESS_POLL_MS);
}

async function loadList(options: { silent?: boolean } = {}): Promise<void> {
  if (disposed || !Number.isSafeInteger(props.projectId) || props.projectId <= 0) return;
  const requestedProjectId = props.projectId;
  const generation = ++loadGeneration;
  activeController?.abort();
  const controller = new AbortController();
  activeController = controller;
  if (!options.silent) {
    loading.value = true;
  }
  errorMessage.value = null;
  try {
    const response = await listTemporaryPublications(requestedProjectId, controller.signal);
    if (disposed || generation !== loadGeneration || props.projectId !== requestedProjectId) return;
    data.value = response;
    nowMs.value = Date.now();
    schedulePollIfNeeded();
    void hydrateClassifications(requestedProjectId, response, generation, controller.signal);
  } catch (error) {
    if (controller.signal.aborted || disposed || generation !== loadGeneration || props.projectId !== requestedProjectId) {
      return;
    }
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      emit('sessionInvalid', message);
      return;
    }
    errorMessage.value = message;
  } finally {
    if (generation === loadGeneration) {
      loading.value = false;
    }
  }
}

function refreshNow(): void {
  void loadList();
}

async function hydrateClassifications(
  requestedProjectId: number,
  response: TemporaryPublicationListResponse,
  generation: number,
  signal: AbortSignal
): Promise<void> {
  const fileIds = Array.from(
    new Set(
      [...response.inProgressItems, ...response.activeItems, ...response.expiredItems]
        .map((item) => item.fileId)
        .filter((id): id is string => Boolean(id))
    )
  );
  if (!fileIds.length) return;
  try {
    const snapshot = await readFileClassifications({ projectId: requestedProjectId }, fileIds, [], signal);
    if (disposed || generation !== loadGeneration || props.projectId !== requestedProjectId) return;
    const next: Record<string, FileClassificationItem> = {};
    for (const [fid, item] of snapshot.files.entries()) {
      next[fid] = item;
    }
    classificationMap.value = next;
  } catch {
    // Non-fatal metadata enrichment.
  }
}

function disciplineLabelOf(fileId: string): string | null {
  const info = classificationMap.value[fileId];
  if (!info) return null;
  const code = info.disciplineCode?.trim().toUpperCase();
  if (code === 'RESUMABLE_UPLOAD') return null;
  const name = info.disciplineName?.trim();
  if (name && name.toUpperCase() !== 'RESUMABLE_UPLOAD') return name;
  return code || null;
}

function disciplineToneOf(fileId: string): string {
  const code = classificationMap.value[fileId]?.disciplineCode;
  if (!code) return 'slate';
  return DISCIPLINE_TONE_MAP[code.toUpperCase()] ?? 'slate';
}

function storeyLabelOf(fileId: string): string | null {
  return classificationMap.value[fileId]?.storeyLabel?.trim() || null;
}

function validityOf(item: TemporaryPublicationItem) {
  return formatRemainingValidity(item.expiresAt, nowMs.value);
}

function validityBadgeClass(item: TemporaryPublicationItem): string {
  const v = validityOf(item);
  if (v.expired) return 'temp-pub-badge--expired';
  if (v.expiringSoon) return 'temp-pub-badge--warn';
  return 'temp-pub-badge--active';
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

function resolveViewerUrl(rawUrl: string | null | undefined): ReturnType<typeof resolveSafePublicViewerUrl> {
  return resolveSafePublicViewerUrl(rawUrl);
}

function openViewer(item: TemporaryPublicationItem): void {
  const resolved = resolveViewerUrl(item.viewerUrl);
  if (!resolved.ok) {
    errorMessage.value = resolved.message;
    return;
  }
  errorMessage.value = null;
  const tab = window.open('about:blank', '_blank');
  void issueTemporaryPublicationReviewHandoff(props.projectId)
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

async function copyLink(item: TemporaryPublicationItem): Promise<void> {
  const resolved = resolveViewerUrl(item.viewerUrl);
  if (!resolved.ok) {
    errorMessage.value = resolved.message;
    return;
  }
  errorMessage.value = null;
  let copied = false;
  if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(resolved.url);
      copied = true;
    } catch {
      copied = false;
    }
  }
  if (!copied) {
    const input = document.createElement('textarea');
    input.value = resolved.url;
    input.setAttribute('readonly', 'true');
    input.style.position = 'fixed';
    input.style.opacity = '0';
    document.body.appendChild(input);
    input.select();
    try {
      copied = document.execCommand('copy');
    } catch {
      copied = false;
    } finally {
      document.body.removeChild(input);
    }
  }
  if (!copied) {
    errorMessage.value = '浏览器未授予剪贴板写入权限，请手动复制。';
    return;
  }
  copiedId.value = item.publicationId;
  noticeMessage.value = `已复制「${item.modelName}」公开预览链接。`;
  if (copyTimer !== undefined) window.clearTimeout(copyTimer);
  copyTimer = window.setTimeout(() => {
    copiedId.value = null;
  }, 2500);
}

function toggleQr(publicationId: string): void {
  qrOpenId.value = qrOpenId.value === publicationId ? null : publicationId;
}

function qrDataUrl(url: string): string {
  const resolved = resolveViewerUrl(url);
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

function downloadSvg(item: TemporaryPublicationItem): void {
  const resolved = resolveViewerUrl(item.viewerUrl);
  if (!resolved.ok) {
    errorMessage.value = resolved.message;
    return;
  }
  const svg = renderQrSvg(resolved.url, { sizePx: 512 });
  triggerBlobDownload(new Blob([svg], { type: 'image/svg+xml;charset=utf-8' }), qrDownloadFileName(item.modelName, item.versionLabel, 'svg'));
}

function downloadPng(item: TemporaryPublicationItem): void {
  const resolved = resolveViewerUrl(item.viewerUrl);
  if (!resolved.ok) {
    errorMessage.value = resolved.message;
    return;
  }
  const dataUrl = renderQrDataUrl(resolved.url, { sizePx: 512 });
  const img = new Image();
  img.onload = () => {
    const canvas = document.createElement('canvas');
    canvas.width = 512;
    canvas.height = 512;
    const ctx = canvas.getContext('2d');
    if (!ctx) {
      errorMessage.value = '当前浏览器无法导出 PNG 二维码，请改用 SVG 下载。';
      return;
    }
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, 512, 512);
    ctx.drawImage(img, 0, 0, 512, 512);
    canvas.toBlob((blob) => {
      if (blob) {
        triggerBlobDownload(blob, qrDownloadFileName(item.modelName, item.versionLabel, 'png'));
      } else {
        errorMessage.value = 'PNG 二维码生成失败，请改用 SVG 下载。';
      }
    }, 'image/png');
  };
  img.onerror = () => {
    errorMessage.value = 'PNG 二维码渲染失败，请改用 SVG 下载。';
  };
  img.src = dataUrl;
}

function openDialog(item: TemporaryPublicationItem, mode: 'extend' | 'republish'): void {
  dialogError.value = null;
  dialogState.value = { item, mode };
}

function closeDialog(): void {
  if (dialogSubmitting.value) return;
  dialogState.value = null;
  dialogError.value = null;
}

async function submitDialog(payload: { expiryDays: number; generateQr: boolean }): Promise<void> {
  const state = dialogState.value;
  if (!state || dialogSubmitting.value) return;
  const requestedProjectId = props.projectId;
  dialogSubmitting.value = true;
  dialogError.value = null;
  try {
    if (state.mode === 'extend') {
      await extendTemporaryPublication(requestedProjectId, state.item.publicationId, payload);
      noticeMessage.value = `已将「${state.item.modelName}」预览链接延长至 ${payload.expiryDays} 天。`;
    } else {
      await republishTemporaryPublication(requestedProjectId, state.item.publicationId, payload);
      noticeMessage.value = `已提交「${state.item.modelName}」重新发布任务（有效期 ${payload.expiryDays} 天）。`;
    }
    if (disposed || props.projectId !== requestedProjectId) return;
    dialogState.value = null;
    window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
      detail: { projectId: requestedProjectId }
    }));
    await loadList({ silent: true });
  } catch (error) {
    if (disposed || props.projectId !== requestedProjectId) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      dialogState.value = null;
      emit('sessionInvalid', message);
      return;
    }
    if (error instanceof ApiError
      && (error.code === 'TEMP_PUBLICATION_SOURCE_DELETED' || error.code === 'TEMP_PUBLICATION_NOT_FOUND')) {
      dialogState.value = null;
      errorMessage.value = message;
      void loadList({ silent: true });
      return;
    }
    dialogError.value = message;
  } finally {
    dialogSubmitting.value = false;
  }
}

function requestDelete(item: TemporaryPublicationItem): void {
  if (deletingId.value) return;
  deleteError.value = null;
  deleteConfirmItem.value = item;
}

function cancelDelete(): void {
  if (deletingId.value) return;
  deleteConfirmItem.value = null;
  deleteError.value = null;
}

async function confirmDelete(): Promise<void> {
  const item = deleteConfirmItem.value;
  if (!item || deletingId.value) return;
  const requestedProjectId = props.projectId;
  deletingId.value = item.publicationId;
  deleteError.value = null;
  try {
    const result = await deleteTemporaryPublication(requestedProjectId, item.publicationId);
    if (disposed || props.projectId !== requestedProjectId) return;
    if (qrOpenId.value === item.publicationId) {
      qrOpenId.value = null;
    }
    deleteConfirmItem.value = null;
    noticeMessage.value = result.message || `已删除「${item.modelName}」轻量化链接。`;
    window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
      detail: { projectId: requestedProjectId }
    }));
    await loadList({ silent: true });
  } catch (error) {
    if (disposed || props.projectId !== requestedProjectId) return;
    const message = friendlyCollaborationError(error);
    if (isWorkspaceSessionInvalid(error)) {
      deleteConfirmItem.value = null;
      emit('sessionInvalid', message);
      return;
    }
    if (error instanceof ApiError && error.code === 'TEMP_PUBLICATION_NOT_FOUND') {
      deleteConfirmItem.value = null;
      noticeMessage.value = '该轻量化记录已不存在，已刷新列表。';
      void loadList({ silent: true });
      return;
    }
    deleteError.value = message;
  } finally {
    deletingId.value = null;
  }
}

function onQueueChanged(event: Event): void {
  const detail = (event as CustomEvent<{ projectId?: number }>).detail;
  if (!detail?.projectId || detail.projectId === props.projectId) {
    void loadList({ silent: true });
  }
}

function onVisibilityChange(): void {
  if (document.visibilityState === 'hidden') {
    stopPoll();
  } else {
    nowMs.value = Date.now();
    void loadList({ silent: true });
  }
}

watch(
  () => props.projectId,
  () => {
    stopPoll();
    data.value = null;
    errorMessage.value = null;
    noticeMessage.value = null;
    qrOpenId.value = null;
    dialogState.value = null;
    dialogError.value = null;
    deleteConfirmItem.value = null;
    deleteError.value = null;
    deletingId.value = null;
    settingsOpen.value = false;
    void loadList();
  },
  { immediate: true }
);

function onDocumentPointerDown(event: PointerEvent): void {
  if (!settingsOpen.value) return;
  const wrap = settingsWrapRef.value;
  if (wrap && event.target instanceof Node && !wrap.contains(event.target)) {
    settingsOpen.value = false;
  }
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && settingsOpen.value) {
    settingsOpen.value = false;
  }
}

onMounted(() => {
  window.addEventListener('collab:ifc-queue-changed', onQueueChanged);
  document.addEventListener('visibilitychange', onVisibilityChange);
  document.addEventListener('pointerdown', onDocumentPointerDown);
  document.addEventListener('keydown', onDocumentKeydown);
  tickTimer = window.setInterval(() => {
    nowMs.value = Date.now();
  }, COUNTDOWN_TICK_MS);
});

onBeforeUnmount(() => {
  disposed = true;
  stopPoll();
  activeController?.abort();
  if (tickTimer !== undefined) window.clearInterval(tickTimer);
  if (copyTimer !== undefined) window.clearTimeout(copyTimer);
  window.removeEventListener('collab:ifc-queue-changed', onQueueChanged);
  document.removeEventListener('visibilitychange', onVisibilityChange);
  document.removeEventListener('pointerdown', onDocumentPointerDown);
  document.removeEventListener('keydown', onDocumentKeydown);
});
</script>

<style scoped>
.temp-pubs {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.temp-pubs__toolbar {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 12px 16px;
  padding: 14px 16px;
  border: 1px solid var(--border-subtle, #e2e8f0);
  border-radius: 10px;
  background: var(--surface-panel, #f8fafc);
}

.temp-pubs__heading-block {
  min-width: 240px;
  flex: 1 1 360px;
}

.temp-pubs__title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 4px;
}

.temp-pubs__toolbar h2 {
  margin: 0;
  font-size: 16px;
}

.temp-pubs__engine-dot-wrap {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 999px;
  cursor: help;
  outline: none;
}

.temp-pubs__engine-dot-wrap:focus-visible {
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.35);
}

.temp-pubs__engine-dot {
  width: 10px;
  height: 10px;
  border-radius: 999px;
  display: block;
}

.temp-pubs__engine-dot--idle {
  background: #22c55e;
  box-shadow: 0 0 0 3px rgba(34, 197, 94, 0.2);
}

.temp-pubs__engine-dot--running {
  background: #f59e0b;
  box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.25);
  animation: temp-pub-dot-pulse 1.6s ease-in-out infinite;
}

.temp-pubs__engine-dot--error {
  background: #ef4444;
  box-shadow: 0 0 0 3px rgba(239, 68, 68, 0.22);
}

@keyframes temp-pub-dot-pulse {
  0%, 100% {
    box-shadow: 0 0 0 3px rgba(245, 158, 11, 0.25);
  }
  50% {
    box-shadow: 0 0 0 6px rgba(245, 158, 11, 0.08);
  }
}

.temp-pubs__engine-tooltip {
  position: absolute;
  left: 50%;
  top: calc(100% + 8px);
  transform: translateX(-50%) translateY(-2px);
  width: max-content;
  max-width: 280px;
  padding: 8px 10px;
  border-radius: 8px;
  background: #0f172a;
  color: #f8fafc;
  box-shadow: 0 10px 24px rgba(15, 23, 42, 0.22);
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
  line-height: 1.45;
  opacity: 0;
  pointer-events: none;
  transition: opacity 140ms ease, transform 140ms ease;
  z-index: 40;
}

.temp-pubs__engine-tooltip strong {
  font-size: 12px;
  font-weight: 600;
  color: #ffffff;
}

.temp-pubs__engine-tooltip span {
  color: #cbd5e1;
}

.temp-pubs__engine-dot-wrap:hover .temp-pubs__engine-tooltip,
.temp-pubs__engine-dot-wrap:focus-visible .temp-pubs__engine-tooltip {
  opacity: 1;
  transform: translateX(-50%) translateY(0);
}

.temp-pubs__hint {
  margin: 0;
  font-size: 13px;
  color: var(--text-muted, #64748b);
}

.temp-pub-progress {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 8px;
}

.temp-pub-progress__track {
  flex: 1;
  height: 7px;
  border-radius: 999px;
  background: #e2e8f0;
  overflow: hidden;
}

.temp-pub-progress__fill {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, #2563eb 0%, #3b82f6 100%);
  transition: width 320ms ease;
}

.temp-pub-progress__pct {
  flex: none;
  min-width: 38px;
  text-align: right;
  font-size: 12px;
  color: #1d4ed8;
}

.temp-pubs__worker-status--warn {
  background: #fef3c7;
  color: #92400e;
}

.temp-pubs__toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.temp-pubs__settings-wrap {
  position: relative;
}

.temp-pubs__settings-popover {
  position: absolute;
  right: 0;
  top: calc(100% + 8px);
  width: 340px;
  max-width: min(340px, calc(100vw - 32px));
  padding: 14px 16px;
  border: 1px solid #cbd5e1;
  border-radius: 12px;
  background: #ffffff;
  box-shadow: 0 14px 34px rgba(15, 23, 42, 0.16);
  z-index: 45;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.temp-pubs__settings-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: #0f172a;
}

.temp-pubs__settings-close {
  border: 0;
  background: transparent;
  color: #64748b;
  font-size: 18px;
  line-height: 1;
  width: 24px;
  height: 24px;
  border-radius: 6px;
  cursor: pointer;
}

.temp-pubs__settings-close:hover {
  background: #f1f5f9;
  color: #0f172a;
}

.temp-pubs__settings-dl {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  font-size: 12.5px;
}

.temp-pubs__settings-dl > div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.temp-pubs__settings-dl dt {
  color: #64748b;
  font-weight: 500;
}

.temp-pubs__settings-dl dd {
  margin: 0;
  color: #0f172a;
  word-break: break-all;
}

.temp-pubs__settings-dl code,
.temp-pubs__settings-trace code {
  padding: 1px 6px;
  border-radius: 5px;
  background: #f1f5f9;
  font-size: 11.5px;
  color: #1e293b;
}

.temp-pubs__settings-trace {
  padding-top: 8px;
  border-top: 1px solid #e2e8f0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.temp-pubs__settings-trace-title {
  font-size: 12px;
  font-weight: 600;
  color: #475569;
}

.temp-pubs__settings-trace ul {
  list-style: none;
  margin: 0;
  padding: 0;
  max-height: 180px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.temp-pubs__settings-trace li {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
}

.temp-pubs__settings-trace-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: #334155;
}

.temp-pubs__notice {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: #eff6ff;
  color: #1d4ed8;
  font-size: 13px;
}

.temp-pubs__error {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: #fef2f2;
  color: #b91c1c;
  font-size: 13px;
}

.temp-pubs__section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.temp-pubs__section-title {
  margin: 0;
  font-size: 14px;
  color: var(--text-secondary, #334155);
}

.temp-pubs__list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.temp-pub-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  column-gap: 16px;
  row-gap: 10px;
  padding: 13px 16px;
  border: 1px solid var(--border-subtle, #e2e8f0);
  border-radius: 10px;
  background: #ffffff;
  transition: border-color 150ms ease, background-color 150ms ease;
}

.temp-pub-row--active {
  cursor: pointer;
}

.temp-pub-row--active:hover {
  border-color: #93c5fd;
  background: #f8fbff;
}

.temp-pub-row--failed {
  border-color: #fecaca;
  background: #fffafa;
}

.temp-pub-row--expired {
  opacity: 0.72;
  background: #f8fafc;
  color: #64748b;
}

.temp-pub-row__main {
  min-width: 0;
}

.temp-pub-row__title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 8px;
}

.temp-pub-row__name {
  overflow-wrap: anywhere;
  line-height: 1.4;
}

.temp-pub-row__expiry-at {
  font-size: 12px;
  color: #64748b;
  white-space: nowrap;
}

.temp-pub-row__meta {
  margin: 5px 0 0;
  font-size: 12px;
  color: #64748b;
  line-height: 1.45;
}

.temp-pub-row__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-shrink: 0;
}

.temp-pub-row__actions--active {
  display: grid;
  grid-template-columns: 88px 88px 76px 96px 64px;
  align-items: center;
  gap: 8px;
}

.temp-pub-row__actions--compact {
  display: flex;
  flex-wrap: nowrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

.temp-pub-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 34px;
  min-height: 34px;
  padding: 0 10px;
  border-radius: 8px;
  font-size: 13px;
  font-weight: 500;
  white-space: nowrap;
  width: 100%;
  box-sizing: border-box;
  cursor: pointer;
}

.temp-pub-row__actions--compact .temp-pub-btn {
  width: auto;
  min-width: 64px;
  padding: 0 12px;
}

.temp-pub-btn-placeholder {
  display: block;
  height: 34px;
}

.temp-pub-btn--danger {
  border: 1px solid #fecaca;
  background: #ffffff;
  color: #dc2626;
  transition: background-color 140ms ease, border-color 140ms ease, color 140ms ease;
}

.temp-pub-btn--danger:hover:not(:disabled) {
  background: #fef2f2;
  border-color: #f87171;
  color: #b91c1c;
}

.temp-pub-btn--danger:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.temp-pub-btn--danger-solid {
  border: 1px solid #dc2626;
  background: #dc2626;
  color: #ffffff;
  width: auto;
  padding: 0 14px;
}

.temp-pub-btn--danger-solid:hover:not(:disabled) {
  background: #b91c1c;
  border-color: #b91c1c;
}

.temp-pub-btn--danger-solid:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

@media (max-width: 960px) {
  .temp-pub-row {
    grid-template-columns: minmax(0, 1fr);
  }

  .temp-pub-row__actions--active {
    display: flex;
    flex-wrap: wrap;
    justify-content: flex-start;
  }

  .temp-pub-row__actions--active .temp-pub-btn {
    width: auto;
    padding: 0 12px;
  }

  .temp-pub-btn-placeholder {
    display: none;
  }
}

.temp-pub-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  background: #e2e8f0;
  color: #334155;
}

.temp-pub-badge--active {
  background: #dcfce7;
  color: #166534;
}

.temp-pub-badge--warn {
  background: #fef3c7;
  color: #92400e;
}

.temp-pub-badge--progress {
  background: #dbeafe;
  color: #1e40af;
}

.temp-pub-badge--danger {
  background: #fee2e2;
  color: #991b1b;
}

.temp-pub-badge--expired {
  background: #e2e8f0;
  color: #475569;
}

.temp-pub-disc-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  background: #e2e8f0;
  color: #334155;
}

.temp-pub-disc-pill[data-tone='indigo'] { background: #e0e7ff; color: #3730a3; }
.temp-pub-disc-pill[data-tone='blue'] { background: #dbeafe; color: #1e40af; }
.temp-pub-disc-pill[data-tone='teal'] { background: #ccfbf1; color: #115e59; }
.temp-pub-disc-pill[data-tone='cyan'] { background: #cffafe; color: #155e75; }
.temp-pub-disc-pill[data-tone='amber'] { background: #fef3c7; color: #92400e; }
.temp-pub-disc-pill[data-tone='red'] { background: #fee2e2; color: #991b1b; }
.temp-pub-disc-pill[data-tone='purple'] { background: #f3e8ff; color: #6b21a8; }
.temp-pub-disc-pill[data-tone='emerald'] { background: #d1fae5; color: #065f46; }

.temp-pub-disc-pill--unset {
  background: #f1f5f9;
  border: 1px dashed #cbd5e1;
  color: #64748b;
  font-weight: 500;
}

.temp-pub-storey-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border-radius: 6px;
  font-size: 11.5px;
  font-weight: 500;
  background: #f1f5f9;
  color: #475569;
}

.temp-pub-qr {
  grid-column: 1 / -1;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 16px;
  padding-top: 10px;
  border-top: 1px dashed #cbd5e1;
}

.temp-pub-qr img {
  border: 1px solid #cbd5e1;
  border-radius: 6px;
  background: #ffffff;
}

.temp-pub-qr__info p {
  margin: 0 0 8px;
  font-size: 13px;
  color: #475569;
}

.temp-pub-qr__buttons {
  display: flex;
  gap: 8px;
}

.temp-pubs__empty {
  margin: 0;
  padding: 18px 14px;
  border: 1px dashed #cbd5e1;
  border-radius: 10px;
  color: #64748b;
  font-size: 13px;
  text-align: center;
}

.temp-pub-modal-backdrop {
  position: fixed;
  inset: 0;
  z-index: 80;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px;
  background: rgba(15, 23, 42, 0.42);
  backdrop-filter: blur(4px);
}

.temp-pub-modal {
  width: 100%;
  max-width: 440px;
  padding: 20px 22px;
  border-radius: 14px;
  background: #ffffff;
  box-shadow: 0 20px 44px rgba(15, 23, 42, 0.24);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.temp-pub-modal h3 {
  margin: 0;
  font-size: 16px;
  color: #0f172a;
}

.temp-pub-modal__body {
  margin: 0;
  font-size: 14px;
  color: #1e293b;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.temp-pub-modal__note {
  margin: 0;
  font-size: 12.5px;
  color: #64748b;
  line-height: 1.5;
}

.temp-pub-modal__actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 6px;
}
</style>
