<template>
  <details class="related-files" @toggle="onToggle">
    <summary>关联文件</summary>
    <p v-if="error" role="alert">{{ error }}</p>
    <button v-if="error" type="button" @click="refresh">重新读取</button>
    <template v-if="ready">
      <p v-if="!links.length && !linkCursor">暂无关联文件</p>
      <ul v-else>
        <li v-for="link in links" :key="link.fileId">
          <button type="button" :disabled="busy" @click="open(link.fileId)">{{ link.name }}</button>
          <small v-if="link.locationLabel">{{ link.locationLabel }}</small>
          <button v-if="editable" type="button" :disabled="busy" @click="change(link.fileId, false)">解除关联</button>
        </li>
      </ul>
      <button v-if="linkCursor" type="button" :disabled="busy" @click="run(() => load(linkCursor))">更多关联文件</button>
      <template v-if="editable">
        <form @submit.prevent="search()">
          <input v-model.trim="keyword" aria-label="相关文件名" placeholder="搜索本项目文件" maxlength="200" @input="clearResults">
          <button type="submit" :disabled="busy || !keyword">搜索</button>
        </form>
        <p v-if="searched && !matches.length">当前结果中没有可关联的文件</p>
        <ul>
          <li v-for="match in matches" :key="match.fileId">
            <span>{{ match.name }}</span>
            <small v-if="match.locationLabel">{{ match.locationLabel }}</small>
            <button type="button" :disabled="busy" @click="change(match.fileId, true)">关联</button>
          </li>
        </ul>
        <button v-if="nextCursor" type="button" :disabled="busy" @click="search(nextCursor)">更多结果</button>
      </template>
    </template>
    <p v-if="busy" role="status">正在处理…</p>
  </details>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';
import {
  collaborationRelatedFileActionPath,
  collaborationRelatedFilesPath,
  type RelatedFileLink,
  type RelatedFilesPage,
  type UnifiedFileBrowserPage
} from '@zhuoyu/platform-contracts';
import { collaborationRequest } from '@/api/client';
import { friendlyCollaborationError } from '@/api/collaboration';
import { readUnifiedFileDetail } from '@/api/unified-file-browser-read-port';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { FileBrowserFile } from '@/types/file-manager';

const props = defineProps<{ workspace: ActiveCollaborationWorkspace; fileId: string }>();
const emit = defineEmits<{ select: [file: FileBrowserFile] }>();
const links = ref<RelatedFileLink[]>([]);
const matches = ref<RelatedFileLink[]>([]);
const linkCursor = ref<string | null>(null);
const keyword = ref('');
const nextCursor = ref<string | null>(null);
const busy = ref(false);
const ready = ref(false);
const editable = ref(false);
const searched = ref(false);
const error = ref('');
let active = true;
onBeforeUnmount(() => { active = false; });
const base = computed(() => `/api/collaboration/projects/${props.workspace.projectId}/files-v2`);
const path = computed(() => collaborationRelatedFilesPath(String(props.workspace.projectId), props.fileId));

async function run(action: () => Promise<void>) {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try { await action(); }
  catch (e) { if (active) error.value = friendlyCollaborationError(e); }
  finally { if (active) busy.value = false; }
}
async function load(cursor?: string | null) {
  const result = await collaborationRequest<RelatedFilesPage>(
    cursor ? path.value + '?' + new URLSearchParams({ cursor }) : path.value
  );
  if (active) { links.value = cursor ? [...links.value, ...result.files] : result.files;
    editable.value = result.editable; linkCursor.value = result.nextCursor; ready.value = true; }
}
function refresh() { return run(load); }
function onToggle(event: Event) {
  if ((event.currentTarget as HTMLDetailsElement).open) void refresh();
}
function clearResults() {
  searched.value = false;
  matches.value = [];
  nextCursor.value = null;
}
function search(cursor?: string | null) {
  const q = keyword.value;
  if (!q) return;
  return run(async () => {
    const params = new URLSearchParams({ q, scope: 'PROJECT', limit: '30' });
    if (cursor) params.set('cursor', cursor);
    const page = await collaborationRequest<UnifiedFileBrowserPage>(`${base.value}/search?${params}`);
    if (!active || q !== keyword.value) return;
    const items = page.items.flatMap(entry => {
      const id = entry.access.identity.fileId;
      if (entry.access.resourceType !== 'FILE' || !id || id === props.fileId
        || !entry.access.allowedActions.includes('VIEW') || links.value.some(link => link.fileId === id)) return [];
      return [{ fileId: id, name: entry.name, locationLabel: entry.locationLabel ?? null }];
    });
    matches.value = cursor ? [...matches.value, ...items] : items;
    nextCursor.value = page.hasMore ? page.nextCursor ?? null : null;
    searched.value = true;
  });
}
function change(id: string, add: boolean) {
  return run(async () => {
    await collaborationRequest(
      collaborationRelatedFileActionPath(
        String(props.workspace.projectId),
        props.fileId,
        id,
        add ? 'add' : 'remove'
      ),
      { method: 'POST' }
    );
    if (!active) return;
    clearResults();
    await load();
  });
}
function open(id: string) {
  return run(async () => {
    const file = await readUnifiedFileDetail(props.workspace, id);
    if (active) emit('select', file);
  });
}
</script>
<style scoped>
.related-files { margin: 1rem 0; }
summary { cursor: pointer; font-weight: 600; }
form, li { display: flex; flex-wrap: wrap; align-items: center; gap: .5rem; margin: .6rem 0; }
ul { padding: 0; list-style: none; }
small { flex-basis: 100%; overflow-wrap: anywhere; }
button { cursor: pointer; overflow-wrap: anywhere; }
input { min-width: 0; flex: 1; }
</style>
