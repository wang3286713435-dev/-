<template>
  <main class="launch-page">
    <section class="launch-card" aria-live="polite">
      <ZhuoyuBrandMark />
      <p class="eyebrow">卓羽项目协同</p>
      <h1>企业微信身份验证未完成</h1>
      <p>登录状态可能已过期、被使用，或当前员工无权进入该项目。请从项目管理平台或原项目邀请重新进入。</p>
      <a class="primary-button" href="https://datahub.zhuoyusmart.top">返回项目管理平台</a>
      <small>页面不会展示企业微信返回的原始错误，以免泄露身份信息。</small>
    </section>
  </main>
</template>

<script setup lang="ts">
import ZhuoyuBrandMark from '@/components/ZhuoyuBrandMark.vue';
</script>
