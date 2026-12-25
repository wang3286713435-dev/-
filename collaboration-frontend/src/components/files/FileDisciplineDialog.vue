<template>
  <div class="disc-dialog-backdrop" role="presentation" @click.self="emit('close')">
    <section class="disc-dialog" role="dialog" aria-modal="true" aria-labelledby="disc-dialog-title">
      <header>
        <h2 id="disc-dialog-title">{{ title }}</h2>
        <button type="button" aria-label="关闭" :disabled="busy" @click="emit('close')">×</button>
      </header>
      <form class="disc-dialog__body" @submit.prevent="submit">
        <p class="disc-dialog__desc">将为 <strong>{{ targetCount }}</strong> 个文件更新专业分类元数据。</p>
        <p v-if="errorMessage" class="disc-dialog__error" role="alert">{{ errorMessage }}</p>

        <label class="disc-field">
          <span>所属专业</span>
          <select v-model="disciplineCode">
            <option value="">未分类</option>
            <option v-for="d in disciplines" :key="d.code" :value="d.code">{{ d.name }}</option>
          </select>
        </label>

        <label v-if="allowStoreyToggle" class="disc-check">
          <input v-model="updateStorey" type="checkbox" />
          <span>同时更新楼层标签</span>
        </label>

        <label v-if="!allowStoreyToggle || updateStorey" class="disc-field">
          <span>楼层标签（可选）</span>
          <input
            v-model="storeyLabel"
            type="text"
            maxlength="128"
            placeholder="例如：F2 / B1 / 24-25轴"
          />
        </label>

        <footer>
          <button class="secondary-button" type="button" :disabled="busy" @click="emit('close')">取消</button>
          <button class="primary-button" type="submit" :disabled="busy">
            {{ busy ? '正在保存…' : '保存' }}
          </button>
        </footer>
      </form>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import type { DisciplineOption } from '@/api/file-classifications';

const props = defineProps<{
  title: string;
  targetCount: number;
  disciplines: DisciplineOption[];
  initialDisciplineCode?: string | null;
  initialStoreyLabel?: string | null;
  allowStoreyToggle?: boolean;
  busy?: boolean;
  errorMessage?: string | null;
}>();

const emit = defineEmits<{
  close: [];
  submit: [payload: { disciplineCode: string | null; storeyLabel: string | null; updateStorey: boolean }];
}>();

const disciplineCode = ref(props.initialDisciplineCode ?? '');
const storeyLabel = ref(props.initialStoreyLabel ?? '');
const updateStorey = ref(!props.allowStoreyToggle);

function submit(): void {
  if (props.busy) return;
  emit('submit', {
    disciplineCode: disciplineCode.value.trim() || null,
    storeyLabel: storeyLabel.value.trim() || null,
    updateStorey: !props.allowStoreyToggle || updateStorey.value
  });
}
</script>

<style scoped>
.disc-dialog-backdrop {
  align-items: center;
  background: rgba(15, 23, 42, 0.34);
  backdrop-filter: blur(6px);
  display: flex;
  inset: 0;
  justify-content: center;
  padding: 16px;
  position: fixed;
  z-index: 95;
}

.disc-dialog {
  background: #fff;
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  box-shadow: 0 20px 48px rgba(15, 23, 42, 0.2);
  max-width: 420px;
  overflow: hidden;
  width: 100%;
}

.disc-dialog header {
  align-items: center;
  border-bottom: 1px solid var(--zy-line);
  display: flex;
  justify-content: space-between;
  padding: 14px 18px;
}

.disc-dialog header h2 {
  font-size: 15px;
  margin: 0;
}

.disc-dialog header button {
  background: transparent;
  border: 0;
  cursor: pointer;
  font-size: 20px;
  height: 32px;
  width: 32px;
}

.disc-dialog__body {
  display: grid;
  gap: 12px;
  padding: 16px 18px;
}

.disc-dialog__desc {
  color: var(--zy-muted);
  font-size: 13px;
  margin: 0;
}

.disc-dialog__error {
  background: #fef2f2;
  border-radius: 8px;
  color: #b91c1c;
  font-size: 12.5px;
  margin: 0;
  padding: 8px 10px;
}

.disc-field {
  display: grid;
  gap: 5px;
}

.disc-field span {
  color: var(--zy-muted);
  font-size: 12px;
  font-weight: 600;
}

.disc-field select,
.disc-field input {
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  font: inherit;
  min-height: 38px;
  padding: 0 10px;
}

.disc-check {
  align-items: center;
  display: inline-flex;
  font-size: 13px;
  gap: 8px;
}

.disc-dialog footer {
  display: flex;
  gap: 8px;
  justify-content: flex-end;
  padding-top: 4px;
}
</style>
