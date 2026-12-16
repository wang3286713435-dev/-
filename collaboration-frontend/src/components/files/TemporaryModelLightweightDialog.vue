<template>
  <div class="temp-lw-backdrop" role="presentation" @mousedown.self="emit('close')">
    <section
      ref="panel"
      class="temp-lw-dialog"
      role="dialog"
      aria-modal="true"
      aria-labelledby="temp-lw-title"
      @keydown="onKeydown"
    >
      <header class="temp-lw-dialog__head">
        <div>
          <p class="temp-lw-dialog__eyebrow">{{ modeHeading }}</p>
          <h2 id="temp-lw-title">{{ fileName }}</h2>
          <p v-if="versionLabel" class="temp-lw-dialog__meta">当前版本：{{ versionLabel }}</p>
        </div>
        <button
          ref="closeButton"
          type="button"
          class="temp-lw-close"
          aria-label="关闭模型轻量化窗口"
          :disabled="submitting"
          @click="emit('close')"
        >×</button>
      </header>

      <form class="temp-lw-dialog__body" @submit.prevent="submit">
        <fieldset class="temp-lw-field">
          <legend>预览链接有效期（1 ～ 30 天）</legend>
          <div class="temp-lw-presets" role="group" aria-label="预设有效期">
            <button
              v-for="preset in PRESET_DAYS"
              :key="preset"
              type="button"
              class="temp-lw-preset"
              :class="{ 'is-active': expiryDays === preset }"
              :disabled="submitting"
              @click="selectPreset(preset)"
            >{{ preset }} 天</button>
          </div>
          <label class="temp-lw-custom">
            <span>自定义天数</span>
            <input
              v-model.number="customDays"
              type="number"
              min="1"
              max="30"
              step="1"
              :disabled="submitting"
              @input="onCustomInput"
            />
            <span>天</span>
          </label>
          <p v-if="validationError" class="temp-lw-error" role="alert">{{ validationError }}</p>
        </fieldset>

        <label class="temp-lw-checkbox">
          <input v-model="generateQr" type="checkbox" :disabled="submitting" />
          <span>同时生成预览 QR 码（可在轻量化模型列表查看、下载二维码）</span>
        </label>

        <p v-if="mode === 'create'" class="temp-lw-summary">
          确认后将自动执行：本机轻量化 → 产物上传 COS → 校验 Viewer 版本 → 生成公开预览链接，进度可在顶栏「队列」查看。
        </p>
        <p v-else class="temp-lw-summary">
          确认后将重新校验 Viewer 版本并更新有效期，COS 有效产物将直接复用。
        </p>

        <p v-if="errorMessage" class="temp-lw-error" role="alert">{{ errorMessage }}</p>

        <footer class="temp-lw-dialog__foot">
          <button type="button" class="secondary-button" :disabled="submitting" @click="emit('close')">取消</button>
          <button type="submit" class="primary-button" :disabled="submitting || Boolean(validationError)">
            {{ submitting ? '正在提交…' : confirmText }}
          </button>
        </footer>
      </form>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';

const PRESET_DAYS = [1, 3, 7, 30] as const;

const props = withDefaults(defineProps<{
  fileName: string;
  versionLabel?: string;
  mode?: 'create' | 'extend' | 'republish';
  initialExpiryDays?: number;
  initialGenerateQr?: boolean;
  submitting: boolean;
  errorMessage: string | null;
}>(), {
  versionLabel: '',
  mode: 'create',
  initialExpiryDays: 7,
  initialGenerateQr: true
});

const emit = defineEmits<{
  close: [];
  confirm: [payload: { expiryDays: number; generateQr: boolean }];
}>();

const expiryDays = ref(clampDays(props.initialExpiryDays));
const customDays = ref<number>(expiryDays.value);
const generateQr = ref(props.initialGenerateQr);
const closeButton = ref<HTMLButtonElement | null>(null);
const panel = ref<HTMLElement | null>(null);
let opener: HTMLElement | null = null;

watch(() => [props.initialExpiryDays, props.initialGenerateQr] as const, ([days, qr]) => {
  expiryDays.value = clampDays(days);
  customDays.value = expiryDays.value;
  generateQr.value = qr;
});

onMounted(() => {
  opener = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  closeButton.value?.focus({ preventScroll: true });
});

onBeforeUnmount(() => {
  const target = opener;
  queueMicrotask(() => {
    if (target?.isConnected) target.focus({ preventScroll: true });
  });
});

const modeHeading = computed(() => {
  if (props.mode === 'extend') return '延长临时预览链接有效期';
  if (props.mode === 'republish') return '重新发布临时轻量化模型';
  return '临时项目 IFC 模型轻量化';
});

const confirmText = computed(() => {
  if (props.mode === 'extend') return '确认续期';
  if (props.mode === 'republish') return '重新发布';
  return '开始轻量化';
});

const validationError = computed(() => {
  const value = customDays.value;
  if (!Number.isSafeInteger(value) || value < 1 || value > 30) {
    return '请输入 1 到 30 之间的整数天数。';
  }
  return '';
});

function clampDays(value: number): number {
  return Number.isSafeInteger(value) && value >= 1 && value <= 30 ? value : 7;
}

function selectPreset(days: number): void {
  expiryDays.value = days;
  customDays.value = days;
}

function onCustomInput(): void {
  if (Number.isSafeInteger(customDays.value) && customDays.value >= 1 && customDays.value <= 30) {
    expiryDays.value = customDays.value;
  }
}

function submit(): void {
  if (props.submitting || validationError.value) return;
  emit('confirm', {
    expiryDays: customDays.value,
    generateQr: generateQr.value
  });
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key === 'Escape' && !props.submitting) {
    event.stopPropagation();
    emit('close');
  }
}
</script>

<style scoped>
.temp-lw-backdrop {
  position: fixed;
  inset: 0;
  z-index: 95;
  display: grid;
  place-items: center;
  padding: 16px;
  background: rgb(15 23 42 / 46%);
}

.temp-lw-dialog {
  width: min(500px, 100%);
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  background: var(--zy-surface, #fff);
  color: var(--zy-ink);
  box-shadow: 0 22px 48px rgb(15 23 42 / 24%);
}

.temp-lw-dialog__head {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 18px 20px 14px;
  border-bottom: 1px solid var(--zy-line);
}

.temp-lw-dialog__eyebrow {
  margin: 0 0 4px;
  font-size: 12px;
  font-weight: 600;
  color: var(--zy-blue);
}

.temp-lw-dialog__head h2 {
  margin: 0;
  font-size: 17px;
  overflow-wrap: anywhere;
}

.temp-lw-dialog__meta {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zy-muted);
}

.temp-lw-close {
  flex: 0 0 auto;
  width: 36px;
  height: 36px;
  border: 1px solid var(--zy-line);
  border-radius: 8px;
  background: transparent;
  color: var(--zy-muted);
  font-size: 20px;
  cursor: pointer;
}

.temp-lw-dialog__body {
  display: grid;
  gap: 14px;
  padding: 16px 20px 20px;
}

.temp-lw-field {
  margin: 0;
  padding: 0;
  border: 0;
  display: grid;
  gap: 10px;
}

.temp-lw-field legend {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 650;
}

.temp-lw-presets {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 8px;
}

.temp-lw-preset {
  min-height: 40px;
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  background: var(--zy-surface, #fff);
  color: var(--zy-ink);
  font: inherit;
  font-weight: 600;
  cursor: pointer;
}

.temp-lw-preset.is-active {
  border-color: var(--zy-blue);
  background: var(--zy-blue-soft, #edf4ff);
  color: var(--zy-blue-dark, #1644a7);
}

.temp-lw-custom {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--zy-muted);
}

.temp-lw-custom input {
  width: 96px;
  min-height: 38px;
  padding: 6px 10px;
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  font: inherit;
  color: var(--zy-ink);
}

.temp-lw-checkbox {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  cursor: pointer;
}

.temp-lw-checkbox input {
  width: 16px;
  height: 16px;
  accent-color: var(--zy-blue);
}

.temp-lw-summary {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--zy-blue-soft, #f3f7fe);
  color: var(--zy-muted);
  font-size: 12.5px;
  line-height: 1.5;
}

.temp-lw-error {
  margin: 0;
  color: #b42318;
  font-size: 13px;
}

.temp-lw-dialog__foot {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding-top: 4px;
}

.temp-lw-dialog__foot button {
  min-height: 42px;
}
</style>
