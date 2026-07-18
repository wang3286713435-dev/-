<template>
  <main class="launch-page">
    <section class="launch-card" aria-live="polite">
      <ZhuoyuBrandMark />
      <p class="eyebrow">卓羽项目协同</p>
      <template v-if="state === 'redirecting'">
        <h1>正在打开企业微信</h1>
        <p>正在校验项目入口，随后将由企业微信确认你的员工身份……</p>
        <div class="progress-line" aria-label="正在跳转"><span /></div>
        <small>项目和模型权限仍会由服务端重新校验。</small>
      </template>
      <template v-else>
        <h1>无法验证企业微信身份</h1>
        <p>{{ errorMessage }}</p>
        <a class="primary-button" href="https://datahub.zhuoyusmart.top">返回项目管理平台</a>
        <small>为保护项目数据，失效入口不会被自动重用。</small>
      </template>
    </section>
  </main>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';

import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
import {
  handleWeComEntry,
  submitWeComStartForm,
  weComEntryErrorMessage
} from '@/lib/wecom-entry';

const state = ref<'redirecting' | 'error'>('redirecting');
const errorMessage = ref('');

onMounted(() => {
  const outcome = handleWeComEntry(
    {
      pathname: window.location.pathname,
      search: window.location.search,
      hash: window.location.hash
    },
    {
      replaceHistory: (url) => window.history.replaceState(null, document.title, url),
      submitForm: (submission) => submitWeComStartForm(submission)
    }
  );

  if (outcome.status === 'error') {
    state.value = 'error';
    errorMessage.value = weComEntryErrorMessage(outcome.reason);
  }
});
</script>
