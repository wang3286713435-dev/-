<template>
  <span class="brand-mark" aria-hidden="true">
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
