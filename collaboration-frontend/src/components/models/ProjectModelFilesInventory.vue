<template>
  <section class="model-inventory" aria-label="项目模型文件" :aria-busy="busy">
    <form class="model-inventory__search" role="search" aria-label="搜索当前项目模型" @submit.prevent="submitSearch">
      <label>
        搜索模型
        <input
          ref="searchInput"
          :value="query"
          type="search"
          maxlength="100"
          placeholder="输入模型文件名"
          @input="onSearchInput"
          @compositionstart="beginComposition"
          @compositionend="endComposition"
        />
      </label>
      <button v-if="query || state.query" class="secondary-button" type="button" @click="clearSearch">清空</button>
    </form>

    <p v-if="state.status === 'loading'" class="model-inventory__message" role="status">正在读取模型…</p>
    <div v-else-if="state.status === 'error'" class="model-inventory__message" role="alert">
      <p>{{ errorMessage || '模型列表加载失败。' }}</p>
      <button class="secondary-button" type="button" @click="emit('retry')">重新加载</button>
    </div>

    <template v-else-if="state.status === 'ready'">
      <p v-if="errorMessage" class="model-inventory__message" role="alert">{{ errorMessage }}</p>
      <ul v-if="rows.length" class="model-inventory__list">
        <li
          v-for="{ item, action, queueStatus } in rows"
          :key="item.file.access.identity.fileId!"
          class="model-inventory__row"
          :class="{ 'model-inventory__row--preview': action && currentResults && !queueStatus }"
          :title="action && currentResults && !queueStatus
            ? (action.intent === 'OPEN' ? '双击在新标签页打开预览' : '双击加入轻量化队列') : undefined"
          @dblclick="activate(item, action?.intent)"
        >
          <strong class="model-inventory__name">{{ item.file.name }}</strong>
          <span class="model-inventory__status">{{ queueStatus ? queueLabels[queueStatus] : statusLabel(item, action) }}</span>
          <button
            v-if="action && (!queueStatus || queueStatus === 'submitting')"
            class="secondary-button model-inventory__action"
            type="button"
            :disabled="!currentResults || queueStatus === 'submitting'"
            :aria-busy="queueStatus === 'submitting'"
            :aria-label="actionDescription(action, item.file.name)"
            @click="$event.detail < 2 && activate(item, action.intent)"
            @dblclick.stop
          >{{ queueStatus === 'submitting' ? '正在提交…' : actionText(action) }}</button>
        </li>
      </ul>
      <p v-else class="model-inventory__message" role="status">
        {{ state.hasMore ? '本页没有可显示的模型，仍可加载更多。'
          : state.query ? '未找到匹配的模型。' : '当前项目暂无模型。' }}
      </p>
      <div v-if="state.hasMore" class="model-inventory__more">
        <button
          class="secondary-button"
          type="button"
          :disabled="busy || !currentResults"
          @click="emit('loadMore')"
        >{{ state.loadingMore ? '正在加载…' : '加载更多' }}</button>
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import type { ModelFileInventoryItem } from '@zhuoyu/platform-contracts';
import type { InventoryModelQueueStatus } from './project-model-file-activation';
import {
  getInventoryModelPreviewAction,
  type InventoryModelPreviewAction,
  type ProjectModelFileInventoryState
} from './project-model-file-inventory-controller';

const props = defineProps<{
  state: ProjectModelFileInventoryState;
  errorMessage: string;
  queueStatus?: (item: ModelFileInventoryItem) => InventoryModelQueueStatus | undefined;
}>();
const emit = defineEmits<{
  search: [query: string, format: string];
  retry: [];
  loadMore: [];
  preview: [item: ModelFileInventoryItem];
}>();

const query = ref(props.state.query);
const searchInput = ref<HTMLInputElement | null>(null);
const composing = ref(false);
const SEARCH_DELAY_MS = 250;
let timer: ReturnType<typeof setTimeout> | undefined;
const busy = computed(() => props.state.status === 'loading' || props.state.refreshing || props.state.loadingMore);
const currentResults = computed(() => !composing.value && query.value.trim() === props.state.query);
const rows = computed(() => props.state.items
  .filter(canShowModel)
  .map(item => ({ item, action: actionFor(item), queueStatus: props.queueStatus?.(item) })));

const queueLabels: Record<InventoryModelQueueStatus, string> = {
  submitting: '提交中', queued: '排队中', running: '转换中', ready: '已有预览'
};

const labels: Record<ModelFileInventoryItem['state'], string> = {
  SOURCE_NOT_READY: '源文件未就绪',
  NOT_LIGHTWEIGHTED: '未轻量化',
  QUEUED: '排队中',
  RUNNING: '转换中',
  READY: '可预览',
  FAILED: '转换失败',
  UNSUPPORTED: '仅存档'
};

function canShowModel(item: ModelFileInventoryItem): boolean {
  const { access } = item.file;
  return props.state.projectId !== null && access.projectId === String(props.state.projectId)
    && access.resourceType === 'FILE' && !!access.identity.fileId && access.allowedActions.includes('VIEW');
}

function actionFor(item: ModelFileInventoryItem): InventoryModelPreviewAction | null {
  const revision = item.file.access.identity.revisionId;
  return revision && item.conversion?.sourceRevisionId === revision
    ? getInventoryModelPreviewAction(item, props.state.projectId) : null;
}

function statusLabel(item: ModelFileInventoryItem, action: InventoryModelPreviewAction | null): string {
  if (item.file.access.contentSafety?.scanState === 'REJECTED'
    || (item.state === 'READY' && action?.intent !== 'OPEN')) return '不可预览';
  return labels[item.state];
}

function actionText(action: InventoryModelPreviewAction): string {
  return action.intent === 'OPEN' ? '打开预览' : '加入队列';
}

function actionDescription(action: InventoryModelPreviewAction, name: string): string {
  return action.intent === 'OPEN' ? `打开预览（新标签页）：${name}` : `加入队列：${name}`;
}

function activate(item: ModelFileInventoryItem, intent?: InventoryModelPreviewAction['intent']): void {
  if (!intent || !currentResults.value || props.state.status !== 'ready'
    || !canShowModel(item) || props.queueStatus?.(item)) return;
  if (actionFor(item)?.intent === intent) emit('preview', item);
}

function submitSearch(): void {
  cancelSearch();
  const keyword = query.value.trim();
  if (!composing.value && keyword !== props.state.query) emit('search', keyword, '');
}

function cancelSearch(): void {
  clearTimeout(timer);
  timer = undefined;
}

function onSearchInput(event: Event): void {
  query.value = (event.currentTarget as HTMLInputElement).value;
  cancelSearch();
  if ((event as InputEvent).isComposing) composing.value = true;
  if (!composing.value && query.value.trim() !== props.state.query) {
    timer = setTimeout(submitSearch, SEARCH_DELAY_MS);
  }
}

function beginComposition(): void {
  composing.value = true;
  cancelSearch();
}

function endComposition(event: CompositionEvent): void {
  composing.value = false;
  onSearchInput(event);
}

function clearSearch(): void {
  composing.value = false;
  query.value = '';
  submitSearch();
  searchInput.value?.focus();
}

watch(() => props.state.projectId, () => {
  cancelSearch();
  composing.value = false;
  query.value = props.state.query;
});
onBeforeUnmount(cancelSearch);
</script>

<style scoped>
.model-inventory { min-width: 0; margin-block-end: 24px; }
.model-inventory__search { display: flex; flex-wrap: wrap; align-items: end; gap: 10px; margin-block-end: 16px; }
.model-inventory__search label { display: grid; gap: 6px; flex: 1 1 200px; max-width: 440px; min-width: 0; color: var(--zy-muted); font-size: 13px; }
.model-inventory__search input { box-sizing: border-box; width: 100%; min-height: 44px; padding: 8px 12px; border: 1px solid var(--zy-line); border-radius: 8px; background: var(--zy-surface); color: var(--zy-ink); font: inherit; }
.model-inventory__search input:focus-visible { outline: 2px solid var(--zy-blue); outline-offset: 2px; }
.model-inventory__list { margin: 0; padding: 0; list-style: none; border-block-start: 1px solid var(--zy-line); }
.model-inventory__row { display: grid; grid-template-columns: minmax(0, 1fr) 92px 110px; grid-template-areas: "name status action"; align-items: center; gap: 8px 16px; min-height: 58px; padding: 6px 10px; border-block-end: 1px solid var(--zy-line); }
.model-inventory__row--preview { cursor: pointer; }
.model-inventory__row--preview:hover, .model-inventory__row:focus-within { background: var(--zy-surface); }
.model-inventory__name { grid-area: name; min-width: 0; overflow-wrap: anywhere; font-weight: 600; }
.model-inventory__status { grid-area: status; color: var(--zy-muted); font-size: 13px; }
.model-inventory__action { grid-area: action; justify-self: end; white-space: nowrap; }
.model-inventory__search button, .model-inventory__action, .model-inventory__more button { min-height: 44px; }
.model-inventory__message, .model-inventory__more { margin: 0; padding: 12px 10px; color: var(--zy-muted); }
.model-inventory__message p { margin: 0 0 8px; }
@media (max-width: 560px) {
  .model-inventory__row { grid-template-columns: minmax(0, 1fr) auto; grid-template-areas: "name name" "status action"; gap: 2px 10px; }
}
</style>
