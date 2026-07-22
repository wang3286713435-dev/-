<template>
  <div v-if="selectableNodes.length > 0" class="engineering-node-field">
    <label for="model-engineering-node">工程节点（可选）</label>
    <select
      id="model-engineering-node"
      :value="modelValue ?? ''"
      :disabled="disabled"
      :aria-invalid="Boolean(errorMessage)"
      :aria-describedby="errorMessage ? 'model-engineering-node-hint model-engineering-node-error' : 'model-engineering-node-hint'"
      @change="selectNode"
    >
      <option value="">未归属模型</option>
      <option v-for="node in selectableNodes" :key="node.id" :value="node.id">
        {{ node.pathLabel }}
      </option>
    </select>
    <p id="model-engineering-node-hint">模型后续版本会继承此工程节点。</p>
    <p
      v-if="errorMessage"
      id="model-engineering-node-error"
      class="engineering-node-field__error"
      role="alert"
    >
      {{ errorMessage }}
    </p>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue';

import type { CollaborationEngineeringNode } from '@/types/engineering';

const props = withDefaults(defineProps<{
  nodes: CollaborationEngineeringNode[];
  modelValue: number | null;
  disabled?: boolean;
  errorMessage?: string;
}>(), {
  disabled: false,
  errorMessage: ''
});

const emit = defineEmits<{
  'update:modelValue': [nodeId: number | null];
}>();

const selectableNodes = computed(() => flattenNodes(props.nodes));

function flattenNodes(nodes: CollaborationEngineeringNode[]): CollaborationEngineeringNode[] {
  return nodes.flatMap((node) => [
    ...(node.code.toUpperCase() !== 'ROOT' ? [node] : []),
    ...flattenNodes(node.children)
  ]);
}

function selectNode(event: Event): void {
  const value = (event.currentTarget as HTMLSelectElement).value;
  emit('update:modelValue', value ? Number(value) : null);
}
</script>

<style scoped>
.engineering-node-field {
  display: grid;
  gap: 7px;
}

.engineering-node-field label {
  color: var(--zy-ink);
  font-size: 13px;
  font-weight: 650;
}

.engineering-node-field select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 44px;
  padding: 9px 12px;
  width: 100%;
}

.engineering-node-field p {
  color: var(--zy-muted);
  font-size: 12px;
  line-height: 1.5;
  margin: 0;
}

.engineering-node-field .engineering-node-field__error {
  color: var(--zy-danger);
}
</style>
