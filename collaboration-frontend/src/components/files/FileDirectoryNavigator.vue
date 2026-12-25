<template>
  <aside class="file-directory-navigator" aria-label="文件目录">
    <header>
      <div>
        <strong>文件目录</strong>
        <span>按需展开层级</span>
      </div>
      <span v-if="loadingDirectoryIds.includes('root')" class="directory-loading">
        读取中
      </span>
    </header>

    <div
      ref="treeRef"
      class="file-directory-scroll"
      role="tree"
      aria-label="项目文件目录"
    >
      <button
        class="directory-root"
        :class="{
          'is-active': activeDirectoryId === null,
          'is-drop-target': dropTargetKey === 'root'
        }"
        type="button"
        role="treeitem"
        aria-level="1"
        :aria-selected="activeDirectoryId === null"
        :tabindex="focusedDirectoryId === null ? 0 : -1"
        @focus="focusedDirectoryId = null"
        @keydown="handleTreeKeydown($event, null)"
        @click="emit('openRoot')"
        @dragenter="onTreeDragOver(null, $event)"
        @dragover="onTreeDragOver(null, $event)"
        @dragleave="onTreeDragLeave('root', $event)"
        @drop="onTreeDrop(null, '项目文件', $event)"
      >
        <FileManagerIcon name="folder-open" />
        <span>项目文件</span>
      </button>

      <ul class="directory-rows" role="group">
        <li v-for="row in rows" :key="row.directoryId" role="none">
          <div
            class="directory-row"
            :style="{ paddingLeft: `${12 + row.depth * 18}px` }"
          >
            <button
              v-if="row.hasChildren"
              class="directory-expand"
              type="button"
              tabindex="-1"
              :disabled="loadingDirectoryIds.includes(row.directoryId)"
              :aria-label="`${expandedDirectoryIds.includes(row.directoryId) ? '收起' : '展开'} ${row.name}`"
              :aria-expanded="expandedDirectoryIds.includes(row.directoryId)"
              @click="emit('expand', row)"
            >
              <FileManagerIcon
                :name="expandedDirectoryIds.includes(row.directoryId)
                  ? 'chevron-down'
                  : 'chevron-right'"
              />
            </button>
            <span v-else class="directory-expand-spacer" aria-hidden="true" />

            <button
              class="directory-open"
              :class="{
                'is-active': activeDirectoryId === row.directoryId,
                'is-drop-target': dropTargetKey === row.directoryId
              }"
              type="button"
              role="treeitem"
              :aria-level="row.depth + 2"
              :aria-selected="activeDirectoryId === row.directoryId"
              :aria-expanded="row.hasChildren
                ? expandedDirectoryIds.includes(row.directoryId)
                : undefined"
              :tabindex="focusedDirectoryId === row.directoryId ? 0 : -1"
              @focus="focusedDirectoryId = row.directoryId"
              @keydown="handleTreeKeydown($event, row)"
              @click="emit('open', row)"
              @dblclick="handleDirectoryDoubleClick(row)"
              @dragenter="onTreeDragOver(row.directoryId, $event)"
              @dragover="onTreeDragOver(row.directoryId, $event)"
              @dragleave="onTreeDragLeave(row.directoryId, $event)"
              @drop="onTreeDrop(row.directoryId, row.name, $event)"
            >
              <FileManagerIcon
                :name="activeDirectoryId === row.directoryId
                  ? 'folder-open'
                  : 'folder'"
              />
              <span class="directory-name">{{ row.name }}</span>
              <small v-if="row.fileCount !== null" class="tabular-nums">
                {{ row.fileCount }}
              </small>
            </button>
          </div>
        </li>
      </ul>
    </div>
  </aside>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';

import FileManagerIcon from './FileManagerIcon.vue';
import {
  canDropFilesIntoDirectory,
  isInternalFileMoveDrag
} from './file-drag-move';
import {
  visibleFileDirectories,
  type FileDirectoryNode,
  type FileDirectoryTree,
  type VisibleFileDirectory
} from './file-browser-state';

const props = defineProps<{
  tree: FileDirectoryTree;
  activeDirectoryId: string | null;
  expandedDirectoryIds: string[];
  loadingDirectoryIds: string[];
  draggingFileCount?: number;
  isSearching?: boolean;
}>();

const emit = defineEmits<{
  expand: [directory: FileDirectoryNode];
  open: [directory: FileDirectoryNode];
  openRoot: [];
  dropMoveToDirectory: [payload: { targetDirectoryId: string | null; targetDirectoryName: string }];
}>();

const rows = computed(() =>
  visibleFileDirectories(
    props.tree,
    new Set(props.expandedDirectoryIds)
  )
);

const treeRef = ref<HTMLElement | null>(null);
const focusedDirectoryId = ref<string | null>(props.activeDirectoryId);
const dropTargetKey = ref<string | null>(null);

watch(
  () => props.draggingFileCount ?? 0,
  (count) => {
    if (count <= 0) dropTargetKey.value = null;
  }
);

function onTreeDragOver(targetDirectoryId: string | null, event: DragEvent): void {
  const dragCount = props.draggingFileCount ?? 0;
  if (!isInternalFileMoveDrag(event.dataTransfer, dragCount)) return;
  if (!canDropFilesIntoDirectory(dragCount || 1, targetDirectoryId, props.activeDirectoryId, Boolean(props.isSearching))) {
    return;
  }
  event.preventDefault();
  event.stopPropagation();
  dropTargetKey.value = targetDirectoryId ?? 'root';
  if (event.dataTransfer) event.dataTransfer.dropEffect = 'move';
}

function onTreeDragLeave(key: string, event: DragEvent): void {
  if (dropTargetKey.value !== key) return;
  const target = event.currentTarget;
  if (target instanceof HTMLElement && event.relatedTarget instanceof Node && target.contains(event.relatedTarget)) {
    return;
  }
  dropTargetKey.value = null;
}

function onTreeDrop(targetDirectoryId: string | null, targetDirectoryName: string, event: DragEvent): void {
  const dragCount = props.draggingFileCount ?? 0;
  if (!isInternalFileMoveDrag(event.dataTransfer, dragCount)) return;
  if (!canDropFilesIntoDirectory(dragCount || 1, targetDirectoryId, props.activeDirectoryId, Boolean(props.isSearching))) {
    return;
  }
  event.preventDefault();
  event.stopPropagation();
  dropTargetKey.value = null;
  emit('dropMoveToDirectory', { targetDirectoryId, targetDirectoryName });
}

watch(
  [() => props.activeDirectoryId, rows],
  ([activeDirectoryId, visibleRows]) => {
    focusedDirectoryId.value = activeDirectoryId !== null
      && visibleRows.some((row) => row.directoryId === activeDirectoryId)
      ? activeDirectoryId
      : null;
  },
  { immediate: true }
);

function focusTreeItem(items: HTMLButtonElement[], index: number): void {
  items[index]?.focus();
}

function handleDirectoryDoubleClick(row: VisibleFileDirectory): void {
  if (!row.hasChildren) return;
  emit('expand', row);
}

function handleTreeKeydown(
  event: KeyboardEvent,
  row: VisibleFileDirectory | null
): void {
  const items = Array.from(
    treeRef.value?.querySelectorAll<HTMLButtonElement>('[role="treeitem"]')
      ?? []
  );
  const currentIndex = items.indexOf(event.currentTarget as HTMLButtonElement);
  if (currentIndex < 0) {
    return;
  }

  if (event.key === 'ArrowDown') {
    event.preventDefault();
    focusTreeItem(items, Math.min(items.length - 1, currentIndex + 1));
    return;
  }
  if (event.key === 'ArrowUp') {
    event.preventDefault();
    focusTreeItem(items, Math.max(0, currentIndex - 1));
    return;
  }
  if (event.key === 'Home') {
    event.preventDefault();
    focusTreeItem(items, 0);
    return;
  }
  if (event.key === 'End') {
    event.preventDefault();
    focusTreeItem(items, items.length - 1);
    return;
  }
  if (event.key === 'ArrowRight') {
    event.preventDefault();
    if (row === null) {
      focusTreeItem(items, Math.min(1, items.length - 1));
      return;
    }
    if (!row.hasChildren) {
      return;
    }
    if (!props.expandedDirectoryIds.includes(row.directoryId)) {
      emit('expand', row);
      return;
    }
    const next = rows.value[currentIndex];
    if (next && next.depth > row.depth) {
      focusTreeItem(items, currentIndex + 1);
    }
    return;
  }
  if (event.key === 'ArrowLeft' && row !== null) {
    event.preventDefault();
    if (
      row.hasChildren
      && props.expandedDirectoryIds.includes(row.directoryId)
    ) {
      emit('expand', row);
      return;
    }
    const rowIndex = rows.value.findIndex(
      (candidate) => candidate.directoryId === row.directoryId
    );
    let parentIndex = -1;
    for (let index = rowIndex - 1; index >= 0; index -= 1) {
      if (rows.value[index]?.depth === row.depth - 1) {
        parentIndex = index;
        break;
      }
    }
    focusTreeItem(items, parentIndex < 0 ? 0 : parentIndex + 1);
  }
}
</script>

<style scoped>
.file-directory-navigator {
  background: var(--zy-surface);
  border-right: 1px solid var(--zy-line);
  display: flex;
  flex-direction: column;
  min-height: 0;
  min-width: 0;
}

.file-directory-navigator > header {
  align-items: center;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  justify-content: space-between;
  min-height: 64px;
  padding: 10px 14px;
}

.file-directory-navigator > header div {
  display: grid;
  gap: 2px;
}

.file-directory-navigator > header strong {
  color: var(--zy-navy);
  font-size: 14px;
}

.file-directory-navigator > header span,
.directory-loading {
  color: var(--zy-muted);
  font-size: 11px;
}

.file-directory-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 8px;
}

.directory-root,
.directory-open,
.directory-expand {
  align-items: center;
  background: transparent;
  border: 0;
  color: var(--zy-muted);
  cursor: pointer;
  display: inline-flex;
  min-height: 44px;
}

.directory-root {
  border-radius: 8px;
  gap: 9px;
  padding: 0 10px;
  width: 100%;
}

.directory-root:hover,
.directory-open:hover,
.directory-root.is-active,
.directory-open.is-active {
  background: var(--zy-blue-soft);
  color: var(--zy-blue-dark);
}

.directory-root.is-active,
.directory-open.is-active {
  font-weight: 650;
}

.directory-root.is-drop-target,
.directory-open.is-drop-target {
  background: rgba(0, 113, 227, 0.16);
  box-shadow: inset 0 0 0 2px var(--zy-blue);
  color: var(--zy-blue-dark);
  font-weight: 650;
}

.directory-rows {
  list-style: none;
  margin: 2px 0 0;
  padding: 0;
}

.directory-row {
  align-items: center;
  display: flex;
  min-width: 0;
}

.directory-expand,
.directory-expand-spacer {
  flex: 0 0 44px;
  height: 44px;
  justify-content: center;
  min-width: 44px;
  padding: 0;
  width: 44px;
}

.directory-expand:hover:not(:disabled) {
  color: var(--zy-blue-dark);
}

.directory-open {
  border-radius: 8px;
  flex: 1;
  gap: 8px;
  justify-content: flex-start;
  min-width: 0;
  padding: 0 9px;
}

.directory-name {
  overflow: hidden;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.directory-open small {
  color: var(--zy-muted);
  margin-left: auto;
}
</style>
