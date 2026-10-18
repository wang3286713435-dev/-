<template>
  <div class="file-breadcrumb-bar">
    <div class="file-history-controls" aria-label="浏览历史">
      <button
        type="button"
        aria-label="后退"
        :disabled="!canBack"
        @click="emit('back')"
      >
        <FileManagerIcon name="arrow-left" />
      </button>
      <button
        type="button"
        aria-label="前进"
        :disabled="!canForward"
        @click="emit('forward')"
      >
        <FileManagerIcon name="arrow-right" />
      </button>
    </div>

    <nav aria-label="文件位置" class="file-breadcrumbs">
      <ol>
        <li v-for="(crumb, index) in breadcrumbs" :key="crumb.directoryId ?? 'root'">
          <FileManagerIcon v-if="index > 0" name="chevron-right" />
          <span v-if="index === breadcrumbs.length - 1" aria-current="location">
            {{ crumb.name }}
          </span>
          <button v-else type="button" @click="emit('navigate', crumb)">
            {{ crumb.name }}
          </button>
        </li>
      </ol>
    </nav>
  </div>
</template>

<script setup lang="ts">
import FileManagerIcon from './FileManagerIcon.vue';
import type { FileBrowserBreadcrumb } from './file-browser-state';

defineProps<{
  breadcrumbs: FileBrowserBreadcrumb[];
  canBack: boolean;
  canForward: boolean;
}>();

const emit = defineEmits<{
  back: [];
  forward: [];
  navigate: [crumb: FileBrowserBreadcrumb];
}>();
</script>

<style scoped>
.file-breadcrumb-bar {
  align-items: center;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  gap: 10px;
  min-width: 0;
  padding: 8px 12px;
}

.file-history-controls {
  display: flex;
  flex: 0 0 auto;
  gap: 4px;
}

.file-history-controls button,
.file-breadcrumbs button {
  align-items: center;
  background: transparent;
  border: 0;
  color: var(--zy-muted);
  cursor: pointer;
  display: inline-flex;
  justify-content: center;
  min-height: 44px;
}

.file-history-controls button {
  border-radius: 8px;
  min-width: 44px;
  padding: 0;
}

.file-history-controls button:hover:not(:disabled),
.file-breadcrumbs button:hover {
  background: var(--zy-blue-soft);
  color: var(--zy-blue-dark);
}

.file-breadcrumbs {
  min-width: 0;
  overflow-x: auto;
  scrollbar-width: thin;
}

.file-breadcrumbs ol {
  align-items: center;
  display: flex;
  list-style: none;
  margin: 0;
  min-width: max-content;
  padding: 0;
}

.file-breadcrumbs li {
  align-items: center;
  color: var(--zy-muted);
  display: flex;
}

.file-breadcrumbs button,
.file-breadcrumbs span {
  border-radius: 6px;
  padding: 8px 9px;
  white-space: nowrap;
}

.file-breadcrumbs span[aria-current="location"] {
  color: var(--zy-ink);
  font-weight: 650;
}
</style>
