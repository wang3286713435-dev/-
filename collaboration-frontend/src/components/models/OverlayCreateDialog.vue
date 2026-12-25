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
          <p>选择 2–12 个已轻量化的 IFC 模型，直接复用既有 COS 产物并生成公网叠图链接。</p>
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
            <strong>选择模型（已选 {{ selectedIds.length }} / 12）</strong>
            <span v-if="loadingCandidates" class="overlay-candidates__hint">正在加载可用模型…</span>
            <span v-else class="overlay-candidates__hint">至少选择 2 个不同专业或同楼层模型</span>
          </div>

          <p v-if="!loadingCandidates && candidates.length === 0" class="overlay-candidates__empty">
            当前暂无已轻量化的 IFC 模型。请先在「项目文件」中上传 IFC 并完成轻量化。
          </p>

          <ul v-else class="overlay-candidates__list">
            <li
              v-for="item in candidates"
              :key="item.fileId"
              class="overlay-candidate-row"
              :class="{ 'is-selected': selectedSet.has(item.fileId) }"
            >
              <label class="overlay-candidate-row__check">
                <input
                  type="checkbox"
                  :checked="selectedSet.has(item.fileId)"
                  :disabled="!selectedSet.has(item.fileId) && selectedIds.length >= 12"
                  @change="toggleCandidate(item.fileId)"
                />
                <span class="overlay-candidate-row__info">
                  <strong>{{ item.name }}</strong>
                  <small>
                    <span
                      v-if="item.disciplineName"
                      class="disc-pill"
                      :data-tone="disciplineTone(item.disciplineCode)"
                    >{{ item.disciplineName }}</span>
                    <span v-if="item.storeyLabel" class="storey-tag">{{ item.storeyLabel }}</span>
                    <span>{{ item.versionLabel }}</span>
                    <span v-if="item.cosReady" class="cos-tag">COS 就绪</span>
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
        >{{ submitting ? '正在生成叠图…' : '创建公网叠图链接' }}</button>
      </footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { friendlyCollaborationError } from '@/api/collaboration';
import {
  DISCIPLINE_TONE_MAP,
  readFileClassifications
} from '@/api/file-classifications';
import {
  createProjectOverlay,
  type OverlayDetail
} from '@/api/project-overlays';
import { readProjectModelFileInventory } from '@/api/project-model-file-inventory';
import { listTemporaryPublications } from '@/api/temporary-publications';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

type OverlayCandidate = {
  fileId: string;
  name: string;
  versionLabel: string;
  disciplineCode: string | null;
  disciplineName: string | null;
  storeyLabel: string | null;
  cosReady: boolean;
};

const props = defineProps<{
  projectId: number;
  workspace?: ActiveCollaborationWorkspace | null;
  isTemporary?: boolean;
  preselectedFileIds?: string[];
}>();

const emit = defineEmits<{
  close: [];
  created: [detail: OverlayDetail];
}>();

const candidates = ref<OverlayCandidate[]>([]);
const loadingCandidates = ref(false);
const loadError = ref<string | null>(null);
const submitError = ref<string | null>(null);
const submitting = ref(false);

const selectedIds = ref<string[]>([]);
const referenceFileId = ref<string | null>(null);
const overlayName = ref('');
const storeyLabel = ref('');
const expiryDays = ref(14);
const generateQr = ref(true);

const selectedSet = computed(() => new Set(selectedIds.value));

function disciplineTone(code: string | null | undefined): string {
  if (!code) return 'slate';
  return DISCIPLINE_TONE_MAP[code.toUpperCase()] ?? 'slate';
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
  const byId = new Map(candidates.value.map((c) => [c.fileId, c]));
  const picked = selectedIds.value.map((id) => byId.get(id)).filter((x): x is OverlayCandidate => Boolean(x));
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
    const map = new Map<string, OverlayCandidate>();
    if (props.isTemporary !== false) {
      const tempList = await listTemporaryPublications(props.projectId);
      for (const item of [...tempList.activeItems, ...tempList.expiredItems]) {
        if (!item.cosReady && !item.active) continue;
        if (map.has(item.fileId)) continue;
        map.set(item.fileId, {
          fileId: item.fileId,
          name: item.modelName,
          versionLabel: item.versionLabel,
          disciplineCode: null,
          disciplineName: null,
          storeyLabel: null,
          cosReady: item.cosReady
        });
      }
    } else if (props.workspace) {
      const inventory = await readProjectModelFileInventory(props.workspace, {
        projectId: props.projectId,
        cursor: null,
        limit: 100,
        query: '',
        format: ''
      });
      for (const item of inventory.items) {
        if (item.state !== 'READY') continue;
        const fid = item.file.access.identity.fileId;
        if (!fid || !/\.ifc$/i.test(item.file.name) || map.has(fid)) continue;
        map.set(fid, {
          fileId: fid,
          name: item.file.name,
          versionLabel: item.file.revisionNumber ? `V${item.file.revisionNumber}` : '当前版本',
          disciplineCode: null,
          disciplineName: null,
          storeyLabel: null,
          cosReady: false
        });
      }
    }

    const fileIds = Array.from(map.keys());
    if (fileIds.length > 0) {
      try {
        const classifications = await readFileClassifications({ projectId: props.projectId }, fileIds);
        for (const [fid, info] of classifications.files.entries()) {
          const entry = map.get(fid);
          if (!entry) continue;
          entry.disciplineCode = info.disciplineCode ?? entry.disciplineCode;
          entry.disciplineName = info.disciplineName ?? entry.disciplineName;
          entry.storeyLabel = info.storeyLabel ?? entry.storeyLabel;
        }
      } catch {
        // Non-fatal: still allow overlay selection even if discipline metadata fails.
      }
    }

    candidates.value = Array.from(map.values());
    if (props.preselectedFileIds?.length) {
      const valid = props.preselectedFileIds.filter((id) => map.has(id)).slice(0, 12);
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
    const detail = await createProjectOverlay(props.projectId, {
      name: finalName,
      storeyLabel: storeyLabel.value.trim() || null,
      fileIds: selectedIds.value,
      referenceFileId: referenceFileId.value,
      expiryDays: days,
      generateQr: generateQr.value
    });
    emit('created', detail);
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
  max-height: min(88dvh, 760px);
  max-width: 680px;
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
  min-height: 40px;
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
  min-height: 40px;
}

.overlay-candidates {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.overlay-candidates__head {
  align-items: baseline;
  display: flex;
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

.overlay-candidates__list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  list-style: none;
  margin: 0;
  max-height: 280px;
  overflow: auto;
  padding: 0;
}

.overlay-candidate-row {
  align-items: center;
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
  align-items: center;
  cursor: pointer;
  display: flex;
  flex: 1;
  gap: 10px;
  min-width: 0;
}

.overlay-candidate-row__info {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.overlay-candidate-row__info strong {
  color: var(--zy-ink);
  font-size: 13px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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

.storey-tag {
  background: #f1f5f9;
  border-radius: 6px;
  color: #475569;
  padding: 1px 6px;
}

.cos-tag {
  color: #15803d;
  font-weight: 600;
}

.overlay-dialog__footer {
  border-top: 1px solid var(--zy-line);
  display: flex;
  gap: 10px;
  justify-content: flex-end;
  padding: 12px 20px;
}

@media (max-width: 600px) {
  .overlay-dialog__grid {
    grid-template-columns: 1fr;
  }
}
</style>
