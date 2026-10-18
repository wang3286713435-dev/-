<template>
  <section class="model-list" aria-labelledby="project-model-list-heading">
    <h2 id="project-model-list-heading" class="sr-only">当前项目模型</h2>

    <ul v-if="models.length > 0" class="model-list__items">
      <li v-for="model in models" :key="model.modelId" class="model-card">
        <div class="model-card__identity">
          <div>
            <strong>{{ model.modelName }}</strong>
            <span v-if="model.archived" class="model-badge model-badge--archived">已归档</span>
            <span v-else class="model-badge model-badge--active">使用中</span>
          </div>
          <p>{{ engineeringNodeLabel(model) }}</p>
        </div>

        <dl class="model-card__versions">
          <div>
            <dt>当前可用版本</dt>
            <dd>{{ model.currentReadyRevisionId == null ? '尚无可用版本' : '已就绪' }}</dd>
          </div>
          <div>
            <dt>最新上传</dt>
            <dd v-if="model.latestUploadedRevisionId == null">尚未上传</dd>
            <dd v-else-if="model.latestUploadedRevisionId !== model.currentReadyRevisionId">
              尚未成为当前版本
            </dd>
            <dd v-else>已成为当前版本</dd>
          </div>
        </dl>

        <div class="model-card__actions">
          <RouterLink
            class="model-action model-action--primary"
            :to="`/p/${projectId}/models/${model.modelId}`"
            :aria-label="`查看 ${model.modelName} 详情`"
          >
            查看详情
          </RouterLink>
          <button
            v-if="canUploadVersion && !model.archived"
            class="model-action"
            type="button"
            :disabled="busy"
            :aria-label="`为 ${model.modelName} 上传新版本`"
            @click="emit('upload-version', model)"
          >
            上传新版本
          </button>
        </div>
      </li>
    </ul>

    <div v-else class="model-list__empty" role="status">
      <h3>{{ hasFilters ? '没有符合条件的模型' : '当前项目还没有模型' }}</h3>
      <p>{{ emptyDescription }}</p>
      <button
        v-if="hasFilters"
        class="model-action model-action--primary"
        type="button"
        @click="emit('clear-filters')"
      >
        清除筛选
      </button>
      <button
        v-else-if="canCreate"
        class="model-action model-action--primary"
        type="button"
        @click="emit('create-model')"
      >
        新增模型
      </button>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed } from 'vue';

import type { CollaborationModelSummary } from '@/types/assets';

const props = withDefaults(defineProps<{
  models: CollaborationModelSummary[];
  projectId: number;
  nodeLabels: Record<number, string>;
  canCreate: boolean;
  canUploadVersion: boolean;
  hasFilters: boolean;
  busy?: boolean;
}>(), {
  busy: false
});

const emit = defineEmits<{
  'upload-version': [model: CollaborationModelSummary];
  'create-model': [];
  'clear-filters': [];
}>();

const emptyDescription = computed(() => {
  if (props.hasFilters) return '清除筛选后可查看当前项目的其他模型。';
  if (props.canCreate) return '新增首个模型并上传 V1 文件。';
  return '你可以查看后续由项目成员新增的模型。';
});

function engineeringNodeLabel(model: CollaborationModelSummary): string {
  if (model.sectionNodeId == null) return '未归属工程节点';
  return props.nodeLabels[model.sectionNodeId] ?? '已关联工程节点';
}
</script>

<style scoped>
.model-list {
  min-width: 0;
}

.model-list__items {
  display: grid;
  gap: 12px;
  list-style: none;
  margin: 0;
  padding: 0;
}

.model-card {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 20px;
  grid-template-columns: minmax(220px, 1.1fr) minmax(270px, 1fr) auto;
  min-width: 0;
  padding: 18px 20px;
}

.model-card__identity {
  display: grid;
  gap: 7px;
  min-width: 0;
}

.model-card__identity > div {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.model-card__identity strong {
  color: var(--zy-navy);
  line-height: 1.45;
  overflow-wrap: anywhere;
}

.model-card__identity p {
  color: var(--zy-muted);
  font-size: 12px;
  margin: 0;
  overflow-wrap: anywhere;
}

.model-badge {
  border-radius: 999px;
  font-size: 12px;
  line-height: 1.35;
  padding: 4px 8px;
}

.model-badge--active {
  background: #e8f7ef;
  color: var(--zy-success);
}

.model-badge--archived {
  background: #edf2f7;
  color: var(--zy-muted);
}

.model-card__versions {
  display: grid;
  gap: 8px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin: 0;
  min-width: 0;
}

.model-card__versions div {
  min-width: 0;
}

.model-card__versions dt {
  color: var(--zy-muted);
  font-size: 11px;
  font-weight: 650;
}

.model-card__versions dd {
  color: var(--zy-ink);
  font-size: 13px;
  line-height: 1.45;
  margin: 4px 0 0;
  overflow-wrap: anywhere;
}

.model-card__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: flex-end;
}

.model-action {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-blue-dark);
  cursor: pointer;
  display: inline-flex;
  font-size: 13px;
  font-weight: 650;
  justify-content: center;
  min-height: 44px;
  padding: 8px 13px;
  text-decoration: none;
}

.model-action--primary {
  background: var(--zy-blue);
  border-color: var(--zy-blue);
  color: var(--zy-surface);
}

.model-list__empty {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  padding: 42px 20px;
  text-align: center;
}

.model-list__empty h3 {
  font-size: 18px;
  margin: 0;
}

.model-list__empty p {
  color: var(--zy-muted);
  line-height: 1.6;
  margin: 9px auto 18px;
  max-width: 440px;
}

@media (max-width: 640px) {
  .model-card {
    align-items: stretch;
    gap: 16px;
    grid-template-columns: minmax(0, 1fr);
    padding: 16px;
  }

  .model-card__versions {
    border-bottom: 1px solid var(--zy-line);
    border-top: 1px solid var(--zy-line);
    padding: 14px 0;
  }

  .model-card__actions {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .model-card__actions > :only-child {
    grid-column: 1 / -1;
  }

  .model-list__empty {
    border-radius: 10px;
    padding: 34px 16px;
  }
}
</style>
