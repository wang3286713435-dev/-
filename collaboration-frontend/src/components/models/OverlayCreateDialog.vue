<template>
  <div class="overlay-dialog-backdrop" role="presentation" @click.self="close">
    <section
      class="overlay-dialog"
      role="dialog"
      aria-modal="true"
      aria-labelledby="overlay-create-title"
    >
      <header class="overlay-dialog__header">
        <div>
          <h2 id="overlay-create-title">新建多专业叠图</h2>
          <p>选择 2–12 个 IFC 模型即可叠图；已轻量化的直接复用 COS 产物，未轻量化的将自动排队转换并在完成后生成叠图链接。</p>
        </div>
        <button class="overlay-dialog__close" type="button" aria-label="关闭" :disabled="submitting" @click="close">×</button>
      </header>

      <div class="overlay-dialog__body">
        <p v-if="loadError" class="overlay-dialog__error" role="alert">{{ loadError }}</p>
        <p v-if="submitError" class="overlay-dialog__error" role="alert">{{ submitError }}</p>

        <div class="overlay-dialog__grid">
          <label class="overlay-field">
            <span>叠图名称</span>
            <input
              v-model="overlayName"
              type="text"
              maxlength="120"
              placeholder="例如：高频束流大厅 2F 土建 + 机电叠图"
            />
          </label>
          <label class="overlay-field">
            <span>楼层标签（可选）</span>
            <input
              v-model="storeyLabel"
              type="text"
              maxlength="64"
              placeholder="例如：F2 / B1 / 24-25轴"
            />
          </label>
        </div>

        <div class="overlay-candidates">
          <div class="overlay-candidates__head">
            <strong>选择 IFC 模型（已选 {{ selectedIds.length }} / 12）</strong>
            <span v-if="loadingCandidates" class="overlay-candidates__hint">正在加载项目 IFC 模型…</span>
            <span v-else class="overlay-candidates__hint">
              显示 {{ filteredCandidates.length }} / {{ candidates.length }} 个模型 · 鼠标悬停可查看完整文件名
            </span>
          </div>

          <div v-if="candidates.length > 0" class="overlay-filter-bar" aria-label="筛选与模糊搜索模型">
            <label class="overlay-search-box">
              <span class="sr-only">模糊搜索模型</span>
              <input
                v-model="searchQuery"
                type="search"
                autocomplete="off"
                placeholder="模糊搜索文件名、专业、楼层或目录（支持空格分词）"
              />
              <button
                v-if="searchQuery"
                class="overlay-search-box__clear"
                type="button"
                aria-label="清空搜索"
                @click="searchQuery = ''"
              >×</button>
            </label>

            <label class="overlay-filter-select">
              <span class="sr-only">按专业筛选</span>
              <select v-model="disciplineFilter" aria-label="按专业筛选">
                <option value="">全部专业</option>
                <option v-for="opt in disciplineFilterOptions" :key="opt.code" :value="opt.code">
                  {{ opt.name }}（{{ opt.count }}）
                </option>
                <option v-if="unclassifiedCount > 0" value="__UNCLASSIFIED__">
                  未设专业（{{ unclassifiedCount }}）
                </option>
              </select>
            </label>

            <div class="overlay-status-tabs" role="group" aria-label="按轻量化状态筛选">
              <button
                type="button"
                :class="{ 'is-active': statusFilter === 'ALL' }"
                @click="statusFilter = 'ALL'"
              >全部 {{ candidates.length }}</button>
              <button
                type="button"
                :class="{ 'is-active': statusFilter === 'READY' }"
                @click="statusFilter = 'READY'"
              >已就绪 {{ readyCount }}</button>
              <button
                type="button"
                :class="{ 'is-active': statusFilter === 'NEEDS_LIGHTWEIGHT' }"
                @click="statusFilter = 'NEEDS_LIGHTWEIGHT'"
              >待轻量化 {{ needsLightweightTotalCount }}</button>
            </div>
          </div>

          <div v-if="selectedItems.length > 0" class="overlay-selected-strip" aria-label="已选模型清单">
            <span
              v-for="sel in selectedItems"
              :key="sel.fileId"
              class="overlay-selected-chip"
              :title="formatCandidateFullTooltip(sel)"
            >
              <span v-if="sel.disciplineName" class="overlay-selected-chip__disc">{{ sel.disciplineName }}</span>
              <span class="overlay-selected-chip__name">{{ sel.name }}</span>
              <button
                type="button"
                :aria-label="`移除 ${sel.name}`"
                @click="toggleCandidate(sel.fileId)"
              >×</button>
            </span>
          </div>

          <p v-if="!loadingCandidates && candidates.length === 0" class="overlay-candidates__empty">
            当前项目暂无可用 IFC 模型，请先在「项目文件」中上传 IFC 模型。
          </p>

          <p v-else-if="!loadingCandidates && filteredCandidates.length === 0" class="overlay-candidates__empty">
            没有符合当前搜索/筛选条件的 IFC 模型。
            <button class="overlay-reset-filter" type="button" @click="resetFilters">清空筛选</button>
          </p>

          <ul v-else class="overlay-candidates__list">
            <li
              v-for="item in filteredCandidates"
              :key="item.fileId"
              class="overlay-candidate-row"
              :class="{ 'is-selected': selectedSet.has(item.fileId) }"
              :title="formatCandidateFullTooltip(item)"
            >
              <label class="overlay-candidate-row__check" :title="formatCandidateFullTooltip(item)">
                <input
                  type="checkbox"
                  :checked="selectedSet.has(item.fileId)"
                  :disabled="!selectedSet.has(item.fileId) && selectedIds.length >= 12"
                  @change="toggleCandidate(item.fileId)"
                />
                <span class="overlay-candidate-row__info">
                  <strong class="overlay-candidate-row__name" :title="item.name">{{ item.name }}</strong>
                  <small>
                    <span
                      v-if="item.disciplineName"
                      class="disc-pill"
                      :data-tone="disciplineTone(item.disciplineCode)"
                    >{{ item.disciplineName }}</span>
                    <span v-else class="disc-pill disc-pill--unset">未设专业</span>
                    <span v-if="item.storeyLabel" class="storey-tag">{{ item.storeyLabel }}</span>
                    <span>{{ item.versionLabel }}</span>
                    <span v-if="item.sizeBytes > 0">{{ formatCandidateSize(item.sizeBytes) }}</span>
                    <span v-if="item.directoryPath" class="dir-tag" :title="item.directoryPath">
                      目录：{{ item.directoryPath }}
                    </span>
                    <span class="lw-tag" :class="lightweightTagClass(item.lightweightState)">
                      {{ lightweightTagLabel(item) }}
                    </span>
                  </small>
                </span>
              </label>

              <label
                v-if="selectedSet.has(item.fileId)"
                class="overlay-ref-radio"
                :title="`将「${item.name}」设为基准参考模型（位置锁定）`"
              >
                <input
                  type="radio"
                  name="overlay-reference"
                  :value="item.fileId"
                  :checked="referenceFileId === item.fileId"
                  @change="referenceFileId = item.fileId"
                />
                <span>{{ referenceFileId === item.fileId ? '基准' : '设为基准' }}</span>
              </label>
            </li>
          </ul>
        </div>

        <p v-if="selectedNeedsLightweightCount > 0" class="overlay-auto-plan-tip" role="status">
          所选模型中有 <strong>{{ selectedNeedsLightweightCount }}</strong> 个尚未完成轻量化：提交后系统将自动排队完成轻量化（已轻量化的直接复用），全部就绪后自动生成公网叠图链接。
        </p>

        <div class="overlay-dialog__grid overlay-dialog__grid--footer">
          <label class="overlay-field">
            <span>链接有效期（天）</span>
            <input
              v-model.number="expiryDays"
              type="number"
              min="1"
              max="30"
              step="1"
            />
          </label>
          <label class="overlay-checkbox">
            <input v-model="generateQr" type="checkbox" />
            <span>生成分享二维码</span>
          </label>
        </div>
      </div>

      <footer class="overlay-dialog__footer">
        <button class="secondary-button" type="button" :disabled="submitting" @click="close">取消</button>
        <button
          class="primary-button"
          type="button"
          :disabled="submitting || selectedIds.length < 2"
          @click="submit"
        >
          {{ submitting
            ? '正在提交…'
            : (selectedNeedsLightweightCount > 0 ? '自动轻量化并创建叠图' : '创建公网叠图链接') }}
        </button>
      </footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import { DISCIPLINE_TONE_MAP } from '@/api/file-classifications';
import {
  listOverlayCandidates,
  submitOverlayJob,
  type OverlayCandidateItem,
  type OverlayDetail,
  type OverlayJob
} from '@/api/project-overlays';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import {
  formatCandidateFullTooltip,
  formatCandidateSize,
  matchesOverlayCandidate,
  type OverlayCandidateStatusFilter
} from './overlay-candidate-filter';

const props = defineProps<{
  projectId: number;
  workspace?: ActiveCollaborationWorkspace | null;
  isTemporary?: boolean;
  preselectedFileIds?: string[];
}>();

const emit = defineEmits<{
  close: [];
  created: [detail: OverlayDetail];
  queued: [job: OverlayJob];
}>();

const candidates = ref<OverlayCandidateItem[]>([]);
const loadingCandidates = ref(false);
const loadError = ref<string | null>(null);
const submitError = ref<string | null>(null);
const submitting = ref(false);

const searchQuery = ref('');
const disciplineFilter = ref('');
const statusFilter = ref<OverlayCandidateStatusFilter>('ALL');

const selectedIds = ref<string[]>([]);
const referenceFileId = ref<string | null>(null);
const overlayName = ref('');
const storeyLabel = ref('');
const expiryDays = ref(14);
const generateQr = ref(true);

const selectedSet = computed(() => new Set(selectedIds.value));

const readyCount = computed(() =>
  candidates.value.filter((c) => c.lightweightState === 'READY').length
);

const needsLightweightTotalCount = computed(() =>
  candidates.value.length - readyCount.value
);

const unclassifiedCount = computed(() =>
  candidates.value.filter((c) => !c.disciplineCode).length
);

const disciplineFilterOptions = computed(() => {
  const counts = new Map<string, { code: string; name: string; count: number }>();
  for (const item of candidates.value) {
    const code = item.disciplineCode?.trim().toUpperCase();
    if (!code || code === 'RESUMABLE_UPLOAD') continue;
    const prev = counts.get(code);
    if (prev) {
      prev.count += 1;
    } else {
      counts.set(code, { code, name: item.disciplineName || code, count: 1 });
    }
  }
  return Array.from(counts.values()).sort((a, b) => b.count - a.count || a.name.localeCompare(b.name, 'zh-CN'));
});

const filteredCandidates = computed(() =>
  candidates.value.filter((item) =>
    matchesOverlayCandidate(item, searchQuery.value, disciplineFilter.value, statusFilter.value)
  )
);

const selectedItems = computed(() => {
  const byId = new Map(candidates.value.map((c) => [c.fileId, c]));
  return selectedIds.value
    .map((id) => byId.get(id))
    .filter((item): item is OverlayCandidateItem => Boolean(item));
});

const selectedNeedsLightweightCount = computed(() =>
  selectedItems.value.filter((item) => item.lightweightState !== 'READY').length
);

function resetFilters(): void {
  searchQuery.value = '';
  disciplineFilter.value = '';
  statusFilter.value = 'ALL';
}

function disciplineTone(code: string | null | undefined): string {
  if (!code) return 'slate';
  return DISCIPLINE_TONE_MAP[code.toUpperCase()] ?? 'slate';
}

function lightweightTagClass(state: OverlayCandidateItem['lightweightState']): string {
  switch (state) {
    case 'READY': return 'lw-tag--ready';
    case 'IN_PROGRESS': return 'lw-tag--progress';
    case 'FAILED': return 'lw-tag--failed';
    default: return 'lw-tag--pending';
  }
}

function lightweightTagLabel(item: OverlayCandidateItem): string {
  switch (item.lightweightState) {
    case 'READY':
      return item.cosReady ? 'COS 就绪' : '轻量化就绪';
    case 'IN_PROGRESS':
      return typeof item.progressPercent === 'number'
        ? `轻量化中 ${item.progressPercent}%`
        : '轻量化中';
    case 'FAILED':
      return '上次失败（将自动重试）';
    default:
      return '待轻量化（将自动转换）';
  }
}

function pickDefaultReference(ids: string[]): string | null {
  if (!ids.length) return null;
  const byId = new Map(candidates.value.map((c) => [c.fileId, c]));
  const struct = ids.find((id) => byId.get(id)?.disciplineCode === 'STRUCTURE');
  if (struct) return struct;
  const arch = ids.find((id) => byId.get(id)?.disciplineCode === 'ARCHITECTURE');
  if (arch) return arch;
  return ids[0] ?? null;
}

function suggestNameIfEmpty(): void {
  if (overlayName.value.trim()) return;
  const picked = selectedItems.value;
  if (picked.length < 2) return;
  const discs = Array.from(new Set(picked.map((p) => p.disciplineName || p.name.slice(0, 12)))).slice(0, 3);
  const storey = picked.find((p) => p.storeyLabel)?.storeyLabel;
  if (storey && !storeyLabel.value.trim()) {
    storeyLabel.value = storey;
  }
  overlayName.value = `${storey ? `${storey} ` : ''}${discs.join(' + ')}叠图`;
}

function toggleCandidate(fileId: string): void {
  const next = new Set(selectedIds.value);
  if (next.has(fileId)) {
    next.delete(fileId);
  } else if (next.size < 12) {
    next.add(fileId);
  }
  selectedIds.value = Array.from(next);
  if (!referenceFileId.value || !next.has(referenceFileId.value)) {
    referenceFileId.value = pickDefaultReference(selectedIds.value);
  }
  suggestNameIfEmpty();
}

async function loadCandidates(): Promise<void> {
  loadingCandidates.value = true;
  loadError.value = null;
  try {
    const list = await listOverlayCandidates(props.projectId);
    candidates.value = list;
    if (props.preselectedFileIds?.length) {
      const validIds = new Set(list.map((c) => c.fileId));
      const valid = props.preselectedFileIds.filter((id) => validIds.has(id)).slice(0, 12);
      selectedIds.value = valid;
      referenceFileId.value = pickDefaultReference(valid);
      suggestNameIfEmpty();
    }
  } catch (error) {
    loadError.value = friendlyCollaborationError(error);
  } finally {
    loadingCandidates.value = false;
  }
}

async function submit(): Promise<void> {
  if (submitting.value || selectedIds.value.length < 2) return;
  const days = Math.max(1, Math.min(30, Math.round(Number(expiryDays.value) || 14)));
  const finalName = overlayName.value.trim() || `${selectedIds.value.length}专业叠图`;
  submitting.value = true;
  submitError.value = null;
  try {
    const res = await submitOverlayJob(props.projectId, {
      name: finalName,
      storeyLabel: storeyLabel.value.trim() || null,
      fileIds: selectedIds.value,
      referenceFileId: referenceFileId.value,
      expiryDays: days,
      generateQr: generateQr.value
    });
    if (res.mode === 'IMMEDIATE' && res.overlay) {
      emit('created', res.overlay);
      return;
    }
    if (res.job) {
      if (typeof window !== 'undefined') {
        window.dispatchEvent(new CustomEvent('collab:ifc-queue-changed', {
          detail: { projectId: props.projectId }
        }));
      }
      emit('queued', res.job);
      return;
    }
    submitError.value = '叠图提交未返回有效结果，请刷新列表核对。';
  } catch (error) {
    submitError.value = friendlyCollaborationError(error);
  } finally {
    submitting.value = false;
  }
}

function close(): void {
  if (!submitting.value) emit('close');
}

onMounted(() => {
  void loadCandidates();
});
</script>

<style scoped>
.overlay-dialog-backdrop {
  align-items: center;
  background: rgba(15, 23, 42, 0.36);
  backdrop-filter: blur(8px);
  -webkit-backdrop-filter: blur(8px);
  display: flex;
  inset: 0;
  justify-content: center;
  padding: 16px;
  position: fixed;
  z-index: 90;
}

.overlay-dialog {
  background: #ffffff;
  border: 1px solid var(--zy-line);
  border-radius: 16px;
  box-shadow: 0 24px 60px rgba(15, 23, 42, 0.22);
  display: flex;
  flex-direction: column;
  max-height: min(90dvh, 820px);
  max-width: 780px;
  overflow: hidden;
  width: 100%;
}

.overlay-dialog__header {
  align-items: flex-start;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  gap: 12px;
  justify-content: space-between;
  padding: 18px 20px 14px;
}

.overlay-dialog__header h2 {
  color: var(--zy-navy);
  font-size: 17px;
  margin: 0 0 4px;
}

.overlay-dialog__header p {
  color: var(--zy-muted);
  font-size: 12.5px;
  margin: 0;
}

.overlay-dialog__close {
  background: transparent;
  border: 0;
  border-radius: 8px;
  color: var(--zy-muted);
  cursor: pointer;
  font-size: 22px;
  height: 36px;
  line-height: 1;
  width: 36px;
}

.overlay-dialog__close:hover {
  background: rgba(15, 23, 42, 0.06);
  color: var(--zy-ink);
}

.overlay-dialog__body {
  display: flex;
  flex-direction: column;
  gap: 14px;
  overflow: auto;
  padding: 16px 20px;
}

.overlay-dialog__error {
  background: #fef2f2;
  border: 1px solid #fecaca;
  border-radius: 10px;
  color: #b91c1c;
  font-size: 13px;
  margin: 0;
  padding: 10px 12px;
}

.overlay-dialog__grid {
  display: grid;
  gap: 12px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.overlay-dialog__grid--footer {
  align-items: end;
}

.overlay-field {
  display: grid;
  gap: 5px;
}

.overlay-field span {
  color: var(--zy-muted);
  font-size: 12px;
  font-weight: 600;
}

.overlay-field input {
  background: #ffffff;
  border: 1px solid var(--zy-line-strong);
  border-radius: 9px;
  color: var(--zy-ink);
  font: inherit;
  min-height: 38px;
  padding: 0 11px;
}

.overlay-field input:focus {
  border-color: var(--zy-blue);
  box-shadow: 0 0 0 3px rgba(0, 113, 227, 0.14);
  outline: none;
}

.overlay-checkbox {
  align-items: center;
  color: var(--zy-ink);
  cursor: pointer;
  display: inline-flex;
  font-size: 13px;
  gap: 8px;
  min-height: 38px;
}

.overlay-candidates {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.overlay-candidates__head {
  align-items: baseline;
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 8px;
}

.overlay-candidates__head strong {
  color: var(--zy-ink);
  font-size: 13px;
}

.overlay-candidates__hint {
  color: var(--zy-muted);
  font-size: 12px;
}

.overlay-filter-bar {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.overlay-search-box {
  align-items: center;
  display: flex;
  flex: 1 1 240px;
  position: relative;
}

.overlay-search-box input {
  background: #f8fafc;
  border: 1px solid var(--zy-line-strong);
  border-radius: 9px;
  color: var(--zy-ink);
  font: inherit;
  font-size: 13px;
  min-height: 36px;
  padding: 0 30px 0 11px;
  width: 100%;
}

.overlay-search-box input:focus {
  background: #ffffff;
  border-color: var(--zy-blue);
  box-shadow: 0 0 0 3px rgba(0, 113, 227, 0.12);
  outline: none;
}

.overlay-search-box__clear {
  background: transparent;
  border: 0;
  color: var(--zy-muted);
  cursor: pointer;
  font-size: 16px;
  height: 28px;
  position: absolute;
  right: 4px;
  width: 28px;
}

.overlay-filter-select select {
  background: #ffffff;
  border: 1px solid var(--zy-line-strong);
  border-radius: 9px;
  color: var(--zy-ink);
  font: inherit;
  font-size: 12.5px;
  min-height: 36px;
  padding: 0 10px;
}

.overlay-status-tabs {
  background: #f1f5f9;
  border-radius: 9px;
  display: inline-flex;
  gap: 2px;
  padding: 2px;
}

.overlay-status-tabs button {
  background: transparent;
  border: 0;
  border-radius: 7px;
  color: #475569;
  cursor: pointer;
  font-size: 12px;
  font-weight: 500;
  padding: 5px 9px;
  transition: background 140ms ease, color 140ms ease;
}

.overlay-status-tabs button.is-active {
  background: #ffffff;
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08);
  color: var(--zy-navy);
  font-weight: 600;
}

.overlay-selected-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.overlay-selected-chip {
  align-items: center;
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  border-radius: 999px;
  color: #1e3a8a;
  display: inline-flex;
  font-size: 11.5px;
  gap: 5px;
  max-width: 260px;
  padding: 2px 6px 2px 8px;
}

.overlay-selected-chip__disc {
  background: #dbeafe;
  border-radius: 999px;
  color: #1e40af;
  flex: none;
  font-weight: 600;
  padding: 0 5px;
}

.overlay-selected-chip__name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.overlay-selected-chip button {
  background: transparent;
  border: 0;
  color: #1e40af;
  cursor: pointer;
  flex: none;
  font-size: 14px;
  line-height: 1;
  padding: 0 2px;
}

.overlay-candidates__empty {
  background: #f8fafc;
  border: 1px dashed var(--zy-line-strong);
  border-radius: 10px;
  color: var(--zy-muted);
  font-size: 13px;
  margin: 0;
  padding: 18px 14px;
  text-align: center;
}

.overlay-reset-filter {
  background: transparent;
  border: 0;
  color: var(--zy-blue);
  cursor: pointer;
  font: inherit;
  font-weight: 600;
  margin-left: 6px;
  text-decoration: underline;
}

.overlay-candidates__list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  list-style: none;
  margin: 0;
  max-height: 320px;
  overflow: auto;
  padding: 0;
}

.overlay-candidate-row {
  align-items: flex-start;
  background: #f8fafc;
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  display: flex;
  gap: 10px;
  justify-content: space-between;
  padding: 9px 12px;
  transition: background 140ms ease, border-color 140ms ease;
}

.overlay-candidate-row.is-selected {
  background: #eff6ff;
  border-color: #93c5fd;
}

.overlay-candidate-row__check {
  align-items: flex-start;
  cursor: pointer;
  display: flex;
  flex: 1;
  gap: 10px;
  min-width: 0;
}

.overlay-candidate-row__check input {
  margin-top: 3px;
}

.overlay-candidate-row__info {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.overlay-candidate-row__name {
  color: var(--zy-ink);
  font-size: 13px;
  line-height: 1.4;
  overflow-wrap: anywhere;
  word-break: break-word;
}

.overlay-candidate-row__info small {
  align-items: center;
  color: var(--zy-muted);
  display: flex;
  flex-wrap: wrap;
  font-size: 11px;
  gap: 6px;
}

.overlay-ref-radio {
  align-items: center;
  color: var(--zy-blue-dark);
  cursor: pointer;
  display: inline-flex;
  flex: none;
  font-size: 12px;
  font-weight: 600;
  gap: 4px;
  margin-top: 2px;
}

.disc-pill {
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  background: #e2e8f0;
  color: #334155;
}
.disc-pill[data-tone='indigo'] { background: #e0e7ff; color: #3730a3; }
.disc-pill[data-tone='blue'] { background: #dbeafe; color: #1e40af; }
.disc-pill[data-tone='teal'] { background: #ccfbf1; color: #115e59; }
.disc-pill[data-tone='cyan'] { background: #cffafe; color: #155e75; }
.disc-pill[data-tone='amber'] { background: #fef3c7; color: #92400e; }
.disc-pill[data-tone='red'] { background: #fee2e2; color: #991b1b; }
.disc-pill[data-tone='purple'] { background: #f3e8ff; color: #6b21a8; }
.disc-pill[data-tone='emerald'] { background: #d1fae5; color: #065f46; }
.disc-pill--unset {
  background: #f1f5f9;
  border: 1px dashed #cbd5e1;
  color: #64748b;
  font-weight: 500;
}

.storey-tag,
.dir-tag {
  background: #f1f5f9;
  border-radius: 6px;
  color: #475569;
  padding: 1px 6px;
}

.lw-tag {
  border-radius: 999px;
  font-weight: 600;
  padding: 1px 7px;
}
.lw-tag--ready { background: #dcfce7; color: #15803d; }
.lw-tag--progress { background: #dbeafe; color: #1d4ed8; }
.lw-tag--pending { background: #fef3c7; color: #b45309; }
.lw-tag--failed { background: #fee2e2; color: #b91c1c; }

.overlay-auto-plan-tip {
  background: #eff6ff;
  border: 1px solid #bfdbfe;
  border-radius: 10px;
  color: #1e40af;
  font-size: 12.5px;
  line-height: 1.5;
  margin: 0;
  padding: 9px 12px;
}

.overlay-dialog__footer {
  border-top: 1px solid var(--zy-line);
  display: flex;
  gap: 10px;
  justify-content: flex-end;
  padding: 12px 20px;
}

@media (max-width: 640px) {
  .overlay-dialog__grid {
    grid-template-columns: 1fr;
  }
}
</style>
