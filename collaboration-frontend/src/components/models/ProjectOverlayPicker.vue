<template>
  <section class="project-overlay-picker" :aria-labelledby="headingId" :aria-busy="state.loading || state.preparing">
    <div class="project-overlay-picker__heading">
      <div>
        <h2 :id="headingId">多模型叠图</h2>
        <p :id="hintId">选择同一项目的 2–12 个已就绪模型。首个所选模型作为参考。</p>
      </div>
      <span class="project-overlay-picker__count tabular-nums" role="status">已选 {{ state.selected.length }} / 12</span>
    </div>

    <div v-if="state.error" class="project-overlay-picker__feedback">
      <p role="alert">{{ state.error }}</p>
      <button class="secondary-button" type="button" :disabled="state.loading || state.preparing" @click="$emit('reload')">
        重读模型列表
      </button>
    </div>
    <p v-else-if="state.loading && !state.items.length" class="project-overlay-picker__feedback" role="status">
      正在读取项目可预览模型…
    </p>
    <p v-else-if="!state.items.length" class="project-overlay-picker__feedback">暂无可选模型。轻量化完成后在这里选择。</p>

    <fieldset v-if="state.items.length" class="project-overlay-picker__choices" :disabled="state.loading || state.preparing" :aria-describedby="hintId">
      <legend>已就绪模型</legend>
      <ul class="project-overlay-picker__list">
        <li v-for="member in state.items" :key="keyOf(member)">
          <label class="project-overlay-picker__option">
            <input
              type="checkbox"
              :checked="selectedKeys.has(keyOf(member))"
              :disabled="state.selected.length >= 12 && !selectedKeys.has(keyOf(member))"
              @change="$emit('toggle', member)"
            />
            <span class="project-overlay-picker__model">
              <strong>{{ member.modelName }}</strong>
              <span>{{ member.originalName }} · {{ member.revisionLabel }}</span>
            </span>
            <span v-if="referenceKey === keyOf(member)" class="project-overlay-picker__reference">参考模型</span>
          </label>
        </li>
      </ul>
    </fieldset>

    <div class="project-overlay-picker__actions">
      <button
        v-if="state.nextCursor"
        class="secondary-button"
        type="button"
        :disabled="state.loading || state.preparing"
        @click="$emit('loadMore')"
      >{{ state.loading ? '读取中…' : '加载更多模型' }}</button>
      <button
        class="primary-button"
        type="button"
        :disabled="!canPrepare"
        :aria-describedby="hintId"
        @click="$emit('prepare')"
      >{{ state.preparing ? '正在检查所选版本…' : '在 Viewer 中叠图' }}</button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, useId } from 'vue';
import type { ReadyModelSummary } from '@zhuoyu/platform-contracts';
import type { ProjectOverlayPickerState } from './project-overlay-picker-controller';

// This candidate must only be mounted by a host with an independently verified
// overlay receiver. It does not read URLs, mint sessions or start a frame.
const props = defineProps<{ state: Readonly<ProjectOverlayPickerState> }>();
defineEmits<{ toggle: [model: ReadyModelSummary]; loadMore: []; reload: []; prepare: [] }>();
const id = useId();
const headingId = `${id}-overlay-heading`;
const hintId = `${id}-overlay-hint`;
const keyOf = (member: ReadyModelSummary) => `${member.modelId}:${member.revisionId}:${member.artifactSetDigest}`;
const selectedKeys = computed(() => new Set(props.state.selected.map(keyOf)));
const referenceKey = computed(() => props.state.reference ? keyOf(props.state.reference) : null);
const canPrepare = computed(() => !props.state.loading && !props.state.preparing
  && props.state.selected.length >= 2 && props.state.selected.length <= 12 && referenceKey.value !== null);
</script>

<style scoped>
.project-overlay-picker {
  border-block: 1px solid var(--zy-line);
  display: grid;
  gap: 12px;
  min-inline-size: 0;
  padding-block: 16px;
}

.project-overlay-picker__heading,
.project-overlay-picker__actions {
  align-items: start;
  display: flex;
  flex-wrap: wrap;
  gap: 10px 16px;
  justify-content: space-between;
}

.project-overlay-picker__heading h2 { margin: 0; }
.project-overlay-picker__heading p,
.project-overlay-picker__feedback { color: var(--zy-muted); margin: 4px 0 0; }
.project-overlay-picker__feedback > p { color: var(--zy-danger); margin-block: 0 8px; }
.project-overlay-picker__count { color: var(--zy-muted); white-space: nowrap; }
.project-overlay-picker__choices { border: 0; margin: 0; min-inline-size: 0; padding: 0; }
.project-overlay-picker__choices legend { font-weight: 650; margin-block-end: 6px; padding: 0; }
.project-overlay-picker__list { list-style: none; margin: 0; padding: 0; }
.project-overlay-picker__list li + li { border-block-start: 1px solid var(--zy-line); }
.project-overlay-picker__option {
  align-items: center;
  cursor: pointer;
  display: grid;
  gap: 10px;
  grid-template-columns: auto minmax(0, 1fr) auto;
  min-block-size: 44px;
  padding-block: 6px;
}
.project-overlay-picker__option input { accent-color: var(--zy-blue); block-size: 16px; inline-size: 16px; margin: 0; }
.project-overlay-picker__model { display: grid; gap: 2px; overflow-wrap: anywhere; }
.project-overlay-picker__model span, .project-overlay-picker__reference { color: var(--zy-muted); font-size: 12px; }
.project-overlay-picker__reference { white-space: nowrap; }
.project-overlay-picker__actions { justify-content: flex-end; }
</style>
