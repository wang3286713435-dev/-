<template>
  <main class="launch-page">
    <section class="launch-card" aria-live="polite">
      <ZhuoyuBrandMark />
      <p class="eyebrow">卓羽项目协同</p>
      <template v-if="state === 'exchanging'">
        <h1>正在进入项目空间</h1>
        <p>正在校验你的项目身份和访问范围……</p>
        <div class="progress-line" aria-label="正在加载"><span /></div>
      </template>
      <template v-else>
        <h1>无法进入项目</h1>
        <p>{{ errorMessage }}</p>
        <a class="primary-button" href="https://datahub.zhuoyusmart.top">返回项目管理平台</a>
        <small>为了安全，每个项目入口只能使用一次。</small>
      </template>
    </section>
  </main>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';

import { exchangeLaunchId, friendlyCollaborationError } from '@/api/collaboration';
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import { consumeLaunchIdFromHash, normalizeProjectTargetPath } from '@/lib/launch';
import { saveProjectSession } from '@/lib/session';

const router = useRouter();
const state = ref<'exchanging' | 'error'>('exchanging');
const errorMessage = ref('');

onMounted(async () => {
  const consumed = consumeLaunchIdFromHash(
    window.location.hash,
    window.location.pathname,
    window.location.search
  );
  window.history.replaceState(null, document.title, consumed.clearedUrl);

  if (!consumed.launchId) {
    state.value = 'error';
    errorMessage.value = '未找到有效的项目入口，请从项目管理平台重新点击“进入协同”。';
    return;
  }

  try {
    const session = await exchangeLaunchId(consumed.launchId);
    if (
      !Number.isSafeInteger(session.projectId)
      || session.projectId <= 0
      || typeof session.projectName !== 'string'
      || typeof session.expiresAt !== 'string'
    ) {
      throw new Error('项目会话信息不完整');
    }
    saveProjectSession(window.sessionStorage, session);
    await router.replace(normalizeProjectTargetPath(session.targetPath, session.projectId));
  } catch (error) {
    state.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
  }
});
</script>
