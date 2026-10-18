<template>
  <div class="batch-result-backdrop" @mousedown.self="emit('close')">
    <section class="batch-result-dialog" role="dialog" aria-modal="true" aria-labelledby="batch-result-title" @keydown.esc="emit('close')">
      <header><div><span>批量操作</span><h2 id="batch-result-title">处理结果</h2></div><button type="button" aria-label="关闭结果" @click="emit('close')">×</button></header>
      <div class="batch-result-body">
        <p>已返回 {{ result.items.length }} 条逐项结果。失败项不会被伪装成整体成功。</p>
        <table>
          <thead><tr><th>序号</th><th>资源</th><th>状态</th><th>说明</th></tr></thead>
          <tbody>
            <tr v-for="item in result.items" :key="`${item.itemOrdinal}:${item.resourceId}`">
              <td>{{ item.itemOrdinal }}</td><td>{{ item.resourceType }} · {{ item.resourceId }}</td><td>{{ item.state }}</td><td>{{ item.message || item.errorCode || '已完成' }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <footer><button type="button" class="primary-button" @click="emit('close')">知道了</button></footer>
    </section>
  </div>
</template>

<script setup lang="ts">
import type { UnifiedFileBatchCommandResult } from '@zhuoyu/platform-contracts';
defineProps<{ result: UnifiedFileBatchCommandResult }>();
const emit = defineEmits<{ close: [] }>();
</script>

<style scoped>
.batch-result-backdrop { align-items: center; background: rgba(15,23,42,.42); display: flex; inset: 0; justify-content: center; padding: 20px; position: fixed; z-index: 96; }
.batch-result-dialog { background: white; border-radius: 12px; box-shadow: 0 24px 80px rgba(15,23,42,.28); max-height: calc(100vh - 40px); overflow: hidden; width: min(760px, 100%); }
.batch-result-dialog header, .batch-result-dialog footer { align-items: center; display: flex; justify-content: space-between; padding: 14px 18px; }.batch-result-dialog header { border-bottom: 1px solid var(--zy-line); }.batch-result-dialog footer { border-top: 1px solid var(--zy-line); justify-content: flex-end; }
.batch-result-dialog header span { color: var(--zy-muted); font-size: 11px; }.batch-result-dialog h2 { font-size: 18px; margin: 2px 0 0; }.batch-result-dialog header button { background: transparent; border: 0; cursor: pointer; font-size: 22px; min-height: 44px; width: 44px; }
.batch-result-body { min-height: 0; overflow: auto; padding: 18px; }.batch-result-body p { color: var(--zy-muted); font-size: 12px; }.batch-result-body table { border-collapse: collapse; font-size: 12px; width: 100%; }.batch-result-body th, .batch-result-body td { border-bottom: 1px solid var(--zy-line); padding: 10px; text-align: left; overflow-wrap: anywhere; }
.primary-button { background: var(--zy-blue); border: 1px solid var(--zy-blue); border-radius: 8px; color: white; cursor: pointer; min-height: 44px; padding: 0 16px; }
</style>
