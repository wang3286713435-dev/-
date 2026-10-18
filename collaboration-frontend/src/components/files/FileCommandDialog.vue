<template>
  <div
    class="file-command-backdrop"
    role="presentation"
    @mousedown.self="emit('close')"
  >
    <section
      ref="dialogRef"
      class="file-command-dialog"
      role="dialog"
      aria-modal="true"
      :aria-labelledby="titleId"
      tabindex="-1"
      @keydown.esc="emit('close')"
    >
      <header>
        <div>
          <span>文件管理</span>
          <h2 :id="titleId">{{ title }}</h2>
        </div>
        <button type="button" aria-label="关闭操作窗口" @click="emit('close')">
          <FileManagerIcon name="x" />
        </button>
      </header>

      <div class="file-command-body">
        <label v-if="needsName" class="file-command-field">
          <span>{{ action === 'CREATE_DIR' ? '文件夹名称' : '新名称' }}</span>
          <input
            v-model="name"
            type="text"
            maxlength="180"
            autocomplete="off"
            :placeholder="action === 'CREATE_DIR' ? '请输入文件夹名称' : '请输入新名称'"
          />
        </label>

        <template v-if="needsTarget">
          <div class="file-command-target-heading">
            <div>
              <strong>选择目标目录</strong>
              <span>目录按需展开，不会一次加载整个项目。</span>
            </div>
            <span class="file-command-selected">{{ selectedTargetLabel }}</span>
          </div>
          <FileDirectoryNavigator
            class="file-command-directory-tree"
            :tree="tree"
            :active-directory-id="targetDirectoryId"
            :expanded-directory-ids="expandedDirectoryIds"
            :loading-directory-ids="loadingDirectoryIds"
            @expand="emit('expandDirectory', $event)"
            @open="selectTarget($event)"
            @open-root="selectRoot"
          />
        </template>

        <p v-if="action === 'TRASH'" class="file-command-warning">
          “{{ resource?.name }}”将进入回收站，可在保留期内恢复；本页面不提供永久删除。
        </p>
        <p v-if="errorMessage" class="file-command-error" role="alert">
          {{ errorMessage }}
        </p>
      </div>

      <footer>
        <button type="button" class="secondary-button" :disabled="busy" @click="emit('close')">
          取消
        </button>
        <button
          type="button"
          class="primary-button"
          :disabled="!canSubmit || busy"
          @click="submit"
        >
          {{ busy ? '处理中…' : submitLabel }}
        </button>
      </footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue';

import FileDirectoryNavigator from './FileDirectoryNavigator.vue';
import FileManagerIcon from './FileManagerIcon.vue';
import {
  isDirectoryMoveTargetAllowed,
  type FileDirectoryNode,
  type FileDirectoryTree
} from './file-browser-state';
import type {
  FileBrowserDirectory,
  FileBrowserFile
} from '@/types/file-manager';

export type FileCommandDialogAction =
  | 'CREATE_DIR'
  | 'RENAME'
  | 'MOVE'
  | 'COPY'
  | 'TRASH';

export type FileCommandResource = FileBrowserDirectory | FileBrowserFile;

const props = defineProps<{
  action: FileCommandDialogAction;
  resource: FileCommandResource | null;
  tree: FileDirectoryTree;
  expandedDirectoryIds: string[];
  loadingDirectoryIds: string[];
  targetDirectoryId: string | null;
  targetDirectoryName: string;
  busy: boolean;
  errorMessage: string | null;
}>();

const emit = defineEmits<{
  close: [];
  submit: [payload: { name: string; targetDirectoryId: string | null }];
  selectTarget: [directory: FileDirectoryNode | null];
  expandDirectory: [directory: FileDirectoryNode];
}>();

const dialogRef = ref<HTMLElement | null>(null);
const name = ref('');
const titleId = `file-command-${Math.random().toString(36).slice(2)}`;

watch(
  [() => props.action, () => props.resource],
  () => {
    name.value = props.action === 'RENAME' || props.action === 'COPY'
      ? props.resource?.name ?? ''
      : '';
  },
  { immediate: true }
);

onMounted(() => {
  void nextTick(() => dialogRef.value?.focus());
});

const needsName = computed(() =>
  props.action === 'CREATE_DIR'
  || props.action === 'RENAME'
  || props.action === 'COPY'
);
const needsTarget = computed(() =>
  props.action === 'MOVE' || props.action === 'COPY'
);
const selectedTargetLabel = computed(() =>
  props.targetDirectoryName || '项目文件'
);
const targetAllowed = computed(() => {
  if (!needsTarget.value || !props.resource) return true;
  if (props.resource.access.resourceType !== 'DIRECTORY') return true;
  const sourceId = props.resource.access.identity.directoryId;
  return Boolean(sourceId) && isDirectoryMoveTargetAllowed(
    props.tree,
    sourceId!,
    props.targetDirectoryId
  );
});
const canSubmit = computed(() =>
  (!needsName.value || Boolean(name.value.trim()))
  && (!needsTarget.value || targetAllowed.value)
);
const title = computed(() => ({
  CREATE_DIR: '新建文件夹',
  RENAME: '重命名',
  MOVE: '移动到目录',
  COPY: '复制到目录',
  TRASH: '移入回收站'
}[props.action]));
const submitLabel = computed(() => ({
  CREATE_DIR: '创建',
  RENAME: '保存',
  MOVE: '移动',
  COPY: '复制',
  TRASH: '移入回收站'
}[props.action]));

function selectTarget(directory: FileDirectoryNode): void {
  if (
    props.resource?.access.resourceType === 'DIRECTORY'
    && !isDirectoryMoveTargetAllowed(
      props.tree,
      props.resource.access.identity.directoryId ?? '',
      directory.directoryId
    )
  ) return;
  emit('selectTarget', directory);
}

function selectRoot(): void {
  emit('selectTarget', null);
}

function submit(): void {
  if (!canSubmit.value) return;
  emit('submit', {
    name: name.value.trim(),
    targetDirectoryId: props.targetDirectoryId
  });
}
</script>

<style scoped>
.file-command-backdrop {
  align-items: center;
  background: rgba(15, 23, 42, 0.42);
  display: flex;
  inset: 0;
  justify-content: center;
  padding: 20px;
  position: fixed;
  z-index: 80;
}

.file-command-dialog {
  background: var(--zy-surface);
  border-radius: 14px;
  box-shadow: 0 24px 80px rgba(15, 23, 42, 0.28);
  display: flex;
  flex-direction: column;
  max-height: min(760px, calc(100vh - 40px));
  outline: none;
  overflow: hidden;
  width: min(620px, 100%);
}

.file-command-dialog > header,
.file-command-dialog > footer {
  align-items: center;
  display: flex;
  gap: 10px;
  justify-content: space-between;
  padding: 14px 18px;
}

.file-command-dialog > header { border-bottom: 1px solid var(--zy-line); }
.file-command-dialog > footer { border-top: 1px solid var(--zy-line); justify-content: flex-end; }
.file-command-dialog h2 { font-size: 18px; margin: 2px 0 0; }
.file-command-dialog header span { color: var(--zy-muted); font-size: 11px; }
.file-command-dialog header button { background: transparent; border: 0; min-height: 44px; width: 44px; }
.file-command-body { display: grid; gap: 16px; min-height: 0; overflow: auto; padding: 18px; }
.file-command-field { display: grid; gap: 7px; }
.file-command-field span { font-size: 12px; font-weight: 700; }
.file-command-field input { border: 1px solid var(--zy-line-strong); border-radius: 8px; min-height: 44px; padding: 0 12px; }
.file-command-target-heading { align-items: end; display: flex; gap: 12px; justify-content: space-between; }
.file-command-target-heading div { display: grid; gap: 3px; }
.file-command-target-heading span { color: var(--zy-muted); font-size: 11px; }
.file-command-selected { background: var(--zy-blue-soft); border-radius: 999px; color: var(--zy-blue-dark) !important; padding: 6px 9px; }
.file-command-directory-tree { border: 1px solid var(--zy-line); border-radius: 10px; min-height: 260px; overflow: hidden; }
.file-command-warning { background: #fff7ed; border: 1px solid #fed7aa; border-radius: 9px; color: #9a3412; line-height: 1.6; margin: 0; padding: 12px; }
.file-command-error { color: #b42318; margin: 0; }
.primary-button, .secondary-button { border-radius: 8px; cursor: pointer; font-weight: 700; min-height: 44px; padding: 0 16px; }
.primary-button { background: var(--zy-blue); border: 1px solid var(--zy-blue); color: white; }
.secondary-button { background: white; border: 1px solid var(--zy-line-strong); color: var(--zy-ink); }
.primary-button:disabled, .secondary-button:disabled { cursor: not-allowed; opacity: .55; }
</style>
