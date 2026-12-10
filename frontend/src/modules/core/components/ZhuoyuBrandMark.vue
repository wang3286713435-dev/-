<template>
  <span class="zy-brand-mark" aria-hidden="true">
    <img src="/zhuoyusmart/logo-mark.png" alt="" @error="hideBrokenImage" />
  </span>
</template>

<script setup lang="ts">
function hideBrokenImage(event: Event): void {
  const image = event.currentTarget;
  if (image instanceof HTMLImageElement) {
    image.hidden = true;
  }
}
</script>

<style scoped>
.zy-brand-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
}

.zy-brand-mark img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
}
</style>
