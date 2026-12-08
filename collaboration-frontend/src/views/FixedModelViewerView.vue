<template>
  <main class="fixed-model-viewer">
    <BimLwV2Viewer v-if="workspace && opened" :workspace="workspace" :initial-launch="opened.launch"
      :reissue-launch="opened.issue" presentation="FULLSCREEN" />
    <section v-else class="workspace-state" :role="failed || pageState === 'error' ? 'alert' : 'status'">
      <p>{{ failed || errorMessage || (pageState === 'ready' && !workspace ? '当前项目没有模型查看权限。' : '正在打开指定版本的轻量化模型…') }}</p>
      <button v-if="failed && workspace" type="button" class="secondary-button" @click="retry++">重试打开</button>
      <RouterLink :to="{name:'project-models',params:{projectId}}">返回模型列表</RouterLink>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue';
import { useRoute } from 'vue-router';
import type { ViewerLaunch } from '@zhuoyu/platform-contracts';
import BimLwV2Viewer from '@/components/models/BimLwV2Viewer.vue';
import { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import { hasProjectPermission } from '@/lib/project-roles';
import { friendlyCollaborationError } from '@/api/collaboration';
import { createBimLwV2ViewerLaunch } from '@/api/models';
import { requestFixedModelViewerLaunch } from '@/api/fixed-model-viewer-launch';

const route = useRoute();
const { projectId, workspaceSession, context, pageState, errorMessage } = useProjectWorkspace();
const workspace = computed(() => pageState.value === 'ready' && context.value?.projectId === projectId.value
  && workspaceSession.value?.projectId === projectId.value && hasProjectPermission(context.value.permissions, 'BIM', 'VIEW')
  ? workspaceSession.value : null);
const opened = shallowRef<{launch:ViewerLaunch; issue:()=>Promise<ViewerLaunch>} | null>(null);
const failed = ref(''), retry = ref(0);

watch([workspace, () => route.params.modelId, () => route.params.revisionId, retry],
  async ([active, model, revision], _, onCleanup) => {
    opened.value = null;
    failed.value = '';
    if (!active) return;
    const abort = new AbortController();
    onCleanup(() => abort.abort());
    const issue = () => requestFixedModelViewerLaunch(active, model, revision, (ws, m, r) =>
      createBimLwV2ViewerLaunch(ws, m, r, (input, init) => fetch(input,
        {...init, signal:abort.signal, redirect:'error', referrerPolicy:'no-referrer'})));
    try {
      const launch = await issue();
      if (!abort.signal.aborted) opened.value = {launch, issue};
    } catch (error) {
      if (!abort.signal.aborted) failed.value = friendlyCollaborationError(error);
    }
  }, {immediate:true});
</script>

<style scoped>
.fixed-model-viewer { height: 100dvh; }
</style>
