<template>
  <aside class="file-detail-panel" aria-label="文件详情">
    <header>
      <div>
        <strong>文件详情</strong>
        <span>当前选择</span>
      </div>
      <button
        v-if="file"
        type="button"
        aria-label="关闭文件详情"
        @click="emit('close')"
      >
        <FileManagerIcon name="x" />
      </button>
    </header>

    <div v-if="file" class="file-detail-content">
      <figure
        v-if="file.thumbnail && (thumbnailSrc || thumbnailLoading)"
        class="file-detail-thumbnail"
      >
        <div v-if="thumbnailLoading" class="file-detail-thumbnail__loading" role="status">
          <span aria-hidden="true" />
          <span class="sr-only">正在读取当前版本缩略图…</span>
        </div>
        <img
          v-else-if="thumbnailSrc"
          :src="thumbnailSrc"
          :alt="`${file.name} 缩略图`"
          @error="emit('thumbnailError')"
        />
      </figure>

      <div class="file-detail-identity">
        <span><FileManagerIcon name="file" /></span>
        <h2>{{ file.name }}<FileScanIndicator :file="file" /></h2>
        <p>{{ availabilityLabel(file) }}</p>
      </div>

      <dl>
        <div>
          <dt>文件类型</dt>
          <dd>{{ fileKindLabel(file.fileKind) }}</dd>
        </div>
        <div>
          <dt>内容类型</dt>
          <dd>{{ file.mimeType || '类型待识别' }}</dd>
        </div>
        <div>
          <dt>文件大小</dt>
          <dd class="tabular-nums">{{ formatFileSize(file.sizeBytes) }}</dd>
        </div>
        <div>
          <dt>更新时间</dt>
          <dd>{{ formatDate(file.updatedAt) }}</dd>
        </div>
        <div v-if="file.versionLabel">
          <dt>当前版本</dt>
          <dd>{{ file.versionLabel }}</dd>
        </div>
        <div>
          <dt>所属专业 / 楼层</dt>
          <dd v-if="disciplines?.length" class="file-detail-classification">
            <select v-model="draftDiscipline" aria-label="选择专业">
              <option value="">未分类</option>
              <option v-for="d in disciplines" :key="d.code" :value="d.code">{{ d.name }}</option>
            </select>
            <input
              v-model="draftStorey"
              type="text"
              maxlength="128"
              placeholder="楼层标签（可选）"
              aria-label="楼层标签"
            />
            <button
              class="secondary-button file-detail-classification__save"
              type="button"
              :disabled="classificationBusy"
              @click="saveClassification"
            >{{ classificationBusy ? '保存中…' : '保存' }}</button>
          </dd>
          <dd v-else>{{ file.disciplineName || file.disciplineCode || '未分类' }}</dd>
        </div>
        <div v-if="file.locationLabel">
          <dt>所在目录</dt>
          <dd>{{ file.locationLabel }}</dd>
        </div>
        <div v-if="file.modifiedByName || file.createdByName">
          <dt>最近维护</dt>
          <dd>{{ file.modifiedByName || file.createdByName }}</dd>
        </div>
      </dl>

      <div class="file-detail-actions">
        <button
          v-if="fileBrowserCanPreview(file)"
          class="primary-button"
          type="button"
          :disabled="Boolean(actionKey)"
          @click="emit('preview', file)"
        >
          预览文件
        </button>
        <button
          v-if="fileBrowserActions(file).includes('DOWNLOAD')"
          class="secondary-button"
          type="button"
          :disabled="downloadPreparing?.(file)"
          @click="emit('download', file)"
        >
          {{ downloadPreparing?.(file) ? '准备下载…' : '下载文件' }}
        </button>
        <button
          v-if="fileBrowserReadOnlyNasActions(file).includes('PREVIEW')"
          class="primary-button"
          type="button"
          :disabled="Boolean(actionKey)"
          @click="emit('preview', file)"
        >
          预览文件
        </button>
        <button
          v-if="fileBrowserReadOnlyNasActions(file).includes('DOWNLOAD')"
          class="secondary-button"
          type="button"
          :disabled="downloadPreparing?.(file)"
          @click="emit('download', file)"
        >
          {{ downloadPreparing?.(file) ? '准备下载…' : '下载文件' }}
        </button>
        <div v-if="managementActions(file).length" class="file-detail-manage">
          <button
            v-for="action in managementActions(file)"
            :key="action"
            class="secondary-button"
            type="button"
            @click="emit('manage', file, action)"
          >
            {{ actionLabel(action) }}
          </button>
        </div>
        <p v-if="!hasVisibleAction(file)">
          当前文件不支持平台内预览，或尚未对象化、暂不可用。
        </p>
      </div>

      <FileRelationsPanel
        v-if="file.access.identity.fileId"
        :key="workspace.projectId + ':' + file.access.identity.fileId"
        :workspace="workspace"
        :file-id="file.access.identity.fileId"
        @select="emit('selectRelated', $event)"
      />
      <FileVersionTimeline
        :page="versionPage"
        :loading="versionLoading"
        :busy="versionBusy"
        :can-download="fileBrowserActions(file).includes('DOWNLOAD')"
        :download-preparing="revisionId => downloadPreparing?.(file!, revisionId) ?? false"
        :preview-revision="versionPreviewRevision"
        :can-preview="fileBrowserActions(file).includes('PREVIEW')"
        :can-upload="fileBrowserAvailability(file) === 'AVAILABLE' && file.access.allowedActions.includes('UPLOAD_VERSION') && isEditableVersionTarget(file)"
        :can-switch="fileBrowserAvailability(file) === 'AVAILABLE' && file.access.allowedActions.includes('SWITCH_CURRENT') && isEditableVersionTarget(file)"
        :upload-state="versionUploadState"
        :upload-progress="versionUploadProgress"
        :error-message="versionErrorMessage"
        @upload-version="emit('uploadVersion', $event)"
        @preview-version="emit('previewVersion', $event)"
        @download-version="emit('downloadVersion', $event)"
        @switch-version="emit('switchVersion', $event)"
      />
    </div>

    <div v-else class="file-detail-empty">
      <FileManagerIcon name="file" />
      <strong>选择一个文件</strong>
      <p>这里会显示完整文件名、类型、大小和可用操作。</p>
    </div>
  </aside>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import type { DisciplineOption } from '@/api/file-classifications';
import FileRelationsPanel from './FileRelationsPanel.vue';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import FileScanIndicator from './FileScanIndicator.vue';
import type {
  FileAction,
  UnifiedFileFileVersion,
  UnifiedFileFileVersionPage
} from '@zhuoyu/platform-contracts';
import FileManagerIcon from './FileManagerIcon.vue';
import FileVersionTimeline from './FileVersionTimeline.vue';
import {
  fileBrowserCanPreview,
  fileBrowserActions,
  fileBrowserAvailability,
  fileBrowserReadOnlyNasActions
} from './file-browser-resource';
import { formatFileSize } from './file-list';
import type { FileBrowserFile } from '@/types/file-manager';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  file: FileBrowserFile | null;
  thumbnailSrc: string | null;
  thumbnailLoading: boolean;
  actionKey: string | null;
  downloadPreparing?: (file: FileBrowserFile, revisionId?: string) => boolean;
  versionPreviewRevision?: string | null;
  versionPage: UnifiedFileFileVersionPage | null;
  versionLoading: boolean;
  versionBusy: boolean;
  versionUploadState: string;
  versionUploadProgress: number;
  versionErrorMessage: string | null;
  temporaryModelVersionEnabled?: boolean;
  disciplines?: DisciplineOption[];
  classificationBusy?: boolean;
}>();

const draftDiscipline = ref(props.file?.disciplineCode ?? '');
const draftStorey = ref(props.file?.storeyLabel ?? '');

watch(
  () => [props.file?.access.identity.fileId, props.file?.disciplineCode, props.file?.storeyLabel] as const,
  () => {
    draftDiscipline.value = props.file?.disciplineCode ?? '';
    draftStorey.value = props.file?.storeyLabel ?? '';
  },
  { immediate: true }
);

function saveClassification(): void {
  if (!props.file || props.classificationBusy) return;
  emit('updateClassification', props.file, {
    disciplineCode: draftDiscipline.value.trim() || null,
    storeyLabel: draftStorey.value.trim() || null
  });
}

function isEditableVersionTarget(file: FileBrowserFile): boolean {
  const isModel = file.fileKind === 'MODEL'
    || /\.(?:ifc|obj|rvt|nwd|nwc|glb|gltf|fbx|stl)$/i.test(file.name.trim());
  if (!isModel) return true;
  return props.temporaryModelVersionEnabled === true && /\.(?:ifc|obj)$/i.test(file.name.trim());
}

const emit = defineEmits<{
  selectRelated: [file: FileBrowserFile];
  close: [];
  thumbnailError: [];
  preview: [file: FileBrowserFile];
  download: [file: FileBrowserFile];
  manage: [file: FileBrowserFile, action: FileAction];
  uploadVersion: [file: File];
  previewVersion: [version: UnifiedFileFileVersion];
  downloadVersion: [version: UnifiedFileFileVersion];
  switchVersion: [version: UnifiedFileFileVersion];
  updateClassification: [file: FileBrowserFile, payload: { disciplineCode: string | null; storeyLabel: string | null }];
}>();

function availabilityLabel(file: FileBrowserFile): string {
  const availability = fileBrowserAvailability(file);
  if (availability === 'NAS_READ_ONLY') return 'NAS 只读（未对象化）';
  if (file.access.storageState === 'NAS_ONLY') return '未对象化';
  if (availability === 'UNAVAILABLE') return '文件暂不可用';
  return '内容可访问';
}

function managementActions(file: FileBrowserFile): FileAction[] {
  return fileBrowserActions(file).filter((action) =>
    action === 'RENAME'
    || action === 'MOVE'
    || action === 'COPY'
    || action === 'TRASH'
  );
}

function actionLabel(action: FileAction): string {
  return ({ RENAME: '重命名', MOVE: '移动', COPY: '复制', TRASH: '移入回收站' } as Record<string, string>)[action] ?? action;
}

function hasVisibleAction(file: FileBrowserFile): boolean {
  const actions = fileBrowserActions(file);
  const readOnlyNasActions = fileBrowserReadOnlyNasActions(file);
  return actions.includes('DOWNLOAD')
    || fileBrowserCanPreview(file)
    || readOnlyNasActions.length > 0;
}

function fileKindLabel(kind: string): string {
  const labels: Record<string, string> = {
    ARCHIVE: '压缩包',
    DOCUMENT: '文档',
    DRAWING: '图纸',
    IMAGE: '图片',
    MODEL: '模型',
    OTHER: '其他'
  };
  return labels[kind.toUpperCase()] ?? kind;
}

function formatDate(value: string | null): string {
  if (!value) return '暂无记录';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '暂无记录';
  return new Intl.DateTimeFormat('zh-CN', {
    dateStyle: 'medium',
    timeStyle: 'short'
  }).format(date);
}
</script>

<style scoped>
.file-detail-panel {
  background: var(--zy-surface);
  border-left: 1px solid var(--zy-line);
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
}

.file-detail-panel > header {
  align-items: center;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  justify-content: space-between;
  min-height: 64px;
  padding: 10px 14px;
}

.file-detail-panel > header div {
  display: grid;
  gap: 2px;
}

.file-detail-panel > header strong {
  color: var(--zy-navy);
  font-size: 14px;
}

.file-detail-panel > header span {
  color: var(--zy-muted);
  font-size: 11px;
}

.file-detail-panel > header button {
  align-items: center;
  background: transparent;
  border: 0;
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  display: inline-flex;
  justify-content: center;
  min-height: 44px;
  width: 44px;
}

.file-detail-panel > header button:hover {
  background: var(--zy-blue-soft);
  color: var(--zy-blue-dark);
}

.file-detail-content {
  min-height: 0;
  overflow: auto;
  padding: 18px;
}

.file-detail-thumbnail {
  aspect-ratio: 16 / 9;
  background: #edf3fa;
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  margin: 0 0 16px;
  overflow: hidden;
}

.file-detail-thumbnail img {
  display: block;
  height: 100%;
  object-fit: cover;
  width: 100%;
}

.file-detail-thumbnail__loading {
  align-items: center;
  display: flex;
  height: 100%;
  justify-content: center;
}

.file-detail-thumbnail__loading > span[aria-hidden='true'] {
  animation: file-detail-thumbnail-spin 720ms linear infinite;
  border: 2px solid rgb(37 99 235 / 18%);
  border-radius: 999px;
  border-top-color: var(--zy-blue);
  height: 24px;
  width: 24px;
}

@keyframes file-detail-thumbnail-spin {
  to { transform: rotate(360deg); }
}

.file-detail-identity {
  display: grid;
  justify-items: start;
}

.file-detail-identity > span {
  align-items: center;
  background: var(--zy-blue-soft);
  border-radius: 10px;
  color: var(--zy-blue-dark);
  display: inline-flex;
  height: 44px;
  justify-content: center;
  width: 44px;
}

.file-detail-identity h2 {
  font-size: 16px;
  line-height: 1.45;
  margin: 12px 0 3px;
  overflow-wrap: anywhere;
}

.file-detail-identity p {
  color: var(--zy-muted);
  font-size: 12px;
  margin: 0;
}

.file-detail-content dl {
  border-top: 1px solid var(--zy-line);
  display: grid;
  gap: 0;
  margin: 18px 0;
}

.file-detail-content dl div {
  border-bottom: 1px solid var(--zy-line);
  display: grid;
  gap: 5px;
  padding: 12px 0;
}

.file-detail-content dt {
  color: var(--zy-muted);
  font-size: 11px;
  font-weight: 650;
}

.file-detail-content dd {
  color: var(--zy-ink);
  font-size: 13px;
  margin: 0;
  overflow-wrap: anywhere;
}

.file-detail-classification {
  display: grid;
  gap: 6px;
}

.file-detail-classification select,
.file-detail-classification input {
  background: #ffffff;
  border: 1px solid var(--zy-line-strong);
  border-radius: 7px;
  font: inherit;
  font-size: 12.5px;
  min-height: 34px;
  padding: 0 8px;
}

.file-detail-classification__save {
  justify-self: start;
  min-height: 32px;
  padding: 0 12px;
}

.file-detail-actions {
  display: grid;
  gap: 9px;
}

.file-detail-manage {
  display: grid;
  gap: 8px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.file-detail-actions p {
  background: #f1f3f6;
  border-radius: 8px;
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.55;
  margin: 0;
  padding: 10px 12px;
}

.file-detail-empty {
  align-content: center;
  color: var(--zy-muted);
  display: grid;
  flex: 1;
  gap: 8px;
  justify-items: center;
  padding: 24px;
  text-align: center;
}

.file-detail-empty strong {
  color: var(--zy-ink);
}

.file-detail-empty p {
  font-size: 12px;
  line-height: 1.55;
  margin: 0;
}

@media (prefers-reduced-motion: reduce) {
  .file-detail-thumbnail__loading > span[aria-hidden='true'] {
    animation: none;
  }
}
</style>
