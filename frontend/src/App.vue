<template>
  <div class="route-progress" :class="{ 'is-active': navigationPending }" aria-hidden="true">
    <span></span>
  </div>
  <RouterView />
</template>

<script setup lang="ts">
import { navigationPending } from '@/router';
</script>

<style scoped>
.route-progress {
  position: fixed;
  top: 0;
  right: 0;
  left: 0;
  z-index: 9999;
  height: 3px;
  overflow: hidden;
  pointer-events: none;
  opacity: 0;
  transition: opacity 120ms ease;
}

.route-progress span {
  display: block;
  width: 72%;
  height: 100%;
  background: #2563eb;
  transform: translateX(-105%);
}

.route-progress.is-active {
  opacity: 1;
}

.route-progress.is-active span {
  animation: route-progress-slide 850ms ease-in-out infinite;
}

@keyframes route-progress-slide {
  to { transform: translateX(245%); }
}

@media (prefers-reduced-motion: reduce) {
  .route-progress,
  .route-progress span {
    transition: none;
    animation: none;
  }

  .route-progress.is-active span {
    transform: translateX(40%);
  }
}
</style>
