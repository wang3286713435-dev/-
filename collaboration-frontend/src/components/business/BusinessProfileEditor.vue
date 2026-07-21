<template>
  <div class="business-editor">
    <section class="business-summary" aria-labelledby="business-summary-heading">
      <div class="business-section-heading">
        <div>
          <p class="eyebrow">回款概况</p>
          <h2 id="business-summary-heading">合同与回款</h2>
        </div>
        <span class="business-version">版本 {{ profile.rowVersion }}</span>
      </div>

      <dl class="business-metrics">
        <div>
          <dt>合同额</dt>
          <dd class="tabular-nums">{{ moneyText(profile.contractAmount) }}</dd>
        </div>
        <div>
          <dt>已回款</dt>
          <dd class="tabular-nums">{{ moneyText(profile.receivedAmount) }}</dd>
        </div>
        <div>
          <dt>未回款</dt>
          <dd class="tabular-nums">{{ moneyText(profile.outstandingAmount) }}</dd>
        </div>
        <div>
          <dt>回款进度</dt>
          <dd class="tabular-nums">{{ percentText(profile.paymentProgressPercent) }}</dd>
        </div>
      </dl>
      <div
        class="business-progress"
        role="progressbar"
        aria-label="回款进度"
        aria-valuemin="0"
        aria-valuemax="100"
        :aria-valuenow="boundedPaymentProgress"
      >
        <span :style="{ width: `${boundedPaymentProgress}%` }" />
      </div>
    </section>

    <section
      v-if="latestProfile"
      class="business-conflict"
      role="alert"
      aria-labelledby="business-conflict-heading"
    >
      <div>
        <p class="eyebrow">数据已更新</p>
        <h2 id="business-conflict-heading">服务器上的最新数据</h2>
        <p>其他人已保存新版本。请先比对全部经营字段，再决定如何继续。</p>
      </div>
      <dl class="business-conflict__facts">
        <div><dt>项目预算</dt><dd>{{ moneyText(latestProfile.budgetAmount) }}</dd></div>
        <div><dt>合同额</dt><dd>{{ moneyText(latestProfile.contractAmount) }}</dd></div>
        <div><dt>已回款</dt><dd>{{ moneyText(latestProfile.receivedAmount) }}</dd></div>
        <div><dt>回款进度</dt><dd>{{ percentText(latestProfile.paymentProgressPercent) }}</dd></div>
        <div><dt>合同甲方</dt><dd>{{ textValue(latestProfile.contractClientName) }}</dd></div>
        <div><dt>项目进度</dt><dd>{{ optionalPercentText(latestProfile.projectProgressPercent) }}</dd></div>
        <div><dt>付款状态</dt><dd>{{ paymentStatusText(latestProfile.paymentStatus) }}</dd></div>
        <div><dt>预计回款日</dt><dd>{{ textValue(latestProfile.expectedPaymentDate) }}</dd></div>
        <div><dt>计划交付日</dt><dd>{{ textValue(latestProfile.plannedDeliveryDate) }}</dd></div>
        <div class="business-conflict__remark">
          <dt>经营备注</dt><dd>{{ textValue(latestProfile.businessRemark) }}</dd>
        </div>
        <div><dt>版本</dt><dd>{{ latestProfile.rowVersion }}</dd></div>
      </dl>
      <div class="business-conflict__actions">
        <button class="secondary-button" type="button" :disabled="saving" @click="useLatestProfile">
          采用最新数据
        </button>
        <button class="primary-button" type="button" :disabled="saving" @click="keepDraftForResubmit">
          保留我的修改
        </button>
      </div>
    </section>

    <section class="business-form-section" aria-labelledby="business-form-heading">
      <div class="business-section-heading">
        <div>
          <p class="eyebrow">经营台账</p>
          <h2 id="business-form-heading">项目经营信息</h2>
        </div>
        <p>金额单位：元</p>
      </div>

      <p v-if="requiresResubmit" class="business-confirm" role="status">
        已保留你的修改，并基于最新版本。请再次确认保存。
      </p>

      <form class="business-form" novalidate @submit.prevent="submitDraft">
        <div class="business-field">
          <label for="business-budget">项目预算</label>
          <input
            id="business-budget"
            v-model="draft.budgetAmount"
            inputmode="decimal"
            autocomplete="off"
            :aria-invalid="Boolean(errors.budgetAmount)"
            :aria-describedby="errors.budgetAmount ? 'business-budget-error' : undefined"
          >
          <p v-if="errors.budgetAmount" id="business-budget-error" class="business-field__error">
            {{ errors.budgetAmount }}
          </p>
        </div>

        <div class="business-field">
          <label for="business-contract">合同额</label>
          <input
            id="business-contract"
            v-model="draft.contractAmount"
            inputmode="decimal"
            autocomplete="off"
            :aria-invalid="Boolean(errors.contractAmount)"
            :aria-describedby="errors.contractAmount ? 'business-contract-error' : undefined"
          >
          <p v-if="errors.contractAmount" id="business-contract-error" class="business-field__error">
            {{ errors.contractAmount }}
          </p>
        </div>

        <div class="business-field">
          <label for="business-received">已回款</label>
          <input
            id="business-received"
            v-model="draft.receivedAmount"
            inputmode="decimal"
            autocomplete="off"
            :aria-invalid="Boolean(errors.receivedAmount)"
            :aria-describedby="errors.receivedAmount ? 'business-received-error' : undefined"
          >
          <p v-if="errors.receivedAmount" id="business-received-error" class="business-field__error">
            {{ errors.receivedAmount }}
          </p>
        </div>

        <div class="business-field">
          <label for="business-client">合同甲方</label>
          <input id="business-client" v-model="draft.contractClientName" autocomplete="organization">
        </div>

        <div class="business-field">
          <label for="business-project-progress">项目进度（%）</label>
          <input
            id="business-project-progress"
            v-model="draft.projectProgressPercent"
            inputmode="decimal"
            autocomplete="off"
            :aria-invalid="Boolean(errors.projectProgressPercent)"
            :aria-describedby="errors.projectProgressPercent ? 'business-project-progress-error' : undefined"
          >
          <p
            v-if="errors.projectProgressPercent"
            id="business-project-progress-error"
            class="business-field__error"
          >
            {{ errors.projectProgressPercent }}
          </p>
        </div>

        <div class="business-field">
          <label for="business-payment-status">付款状态</label>
          <select id="business-payment-status" v-model="draft.paymentStatus">
            <option
              v-for="option in BUSINESS_PAYMENT_STATUS_OPTIONS"
              :key="option.value"
              :value="option.value"
            >
              {{ option.label }}
            </option>
          </select>
        </div>

        <div class="business-field">
          <label for="business-payment-date">预计回款日</label>
          <input id="business-payment-date" v-model="draft.expectedPaymentDate" type="date">
        </div>

        <div class="business-field">
          <label for="business-delivery-date">计划交付日</label>
          <input id="business-delivery-date" v-model="draft.plannedDeliveryDate" type="date">
        </div>

        <div class="business-field business-field--wide">
          <label for="business-remark">经营备注</label>
          <textarea id="business-remark" v-model="draft.businessRemark" rows="4" maxlength="1000" />
        </div>

        <div class="business-form__actions">
          <p aria-live="polite">{{ feedbackMessage }}</p>
          <button class="primary-button" type="submit" :disabled="saving || Boolean(latestProfile)">
            {{ saving ? '正在保存…' : requiresResubmit ? '再次确认保存' : '保存经营信息' }}
          </button>
        </div>
      </form>
    </section>
  </div>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';

import {
  BUSINESS_PAYMENT_STATUS_OPTIONS,
  createBusinessDraft,
  createBusinessUpdateRequest,
  validateBusinessDraft,
  type BusinessProfileDraft,
  type BusinessProfileDraftErrors
} from './business-form';
import type {
  CollaborationProjectBusinessProfile,
  UpdateProjectBusinessProfileRequest
} from '@/types/business';

const props = defineProps<{
  profile: CollaborationProjectBusinessProfile;
  latestProfile?: CollaborationProjectBusinessProfile | null;
  saving?: boolean;
  feedbackMessage?: string;
}>();

const emit = defineEmits<{
  submit: [request: UpdateProjectBusinessProfileRequest];
  useLatest: [profile: CollaborationProjectBusinessProfile];
  dismissConflict: [];
}>();

const draft = reactive<BusinessProfileDraft>(createBusinessDraft(props.profile));
const errors = reactive<BusinessProfileDraftErrors>({});
const expectedVersion = ref(props.profile.rowVersion);
const requiresResubmit = ref(false);
const boundedPaymentProgress = computed(() => Math.min(
  100,
  Math.max(0, Number(props.profile.paymentProgressPercent) || 0)
));

watch(() => props.profile, resetDraft);

function resetDraft(profile: CollaborationProjectBusinessProfile): void {
  Object.assign(draft, createBusinessDraft(profile));
  Object.keys(errors).forEach((key) => delete errors[key as keyof BusinessProfileDraftErrors]);
  expectedVersion.value = profile.rowVersion;
  requiresResubmit.value = false;
}

function submitDraft(): void {
  const nextErrors = validateBusinessDraft(draft);
  Object.keys(errors).forEach((key) => delete errors[key as keyof BusinessProfileDraftErrors]);
  Object.assign(errors, nextErrors);
  if (Object.keys(nextErrors).length > 0) return;
  emit('submit', createBusinessUpdateRequest(draft, expectedVersion.value));
}

function useLatestProfile(): void {
  if (!props.latestProfile) return;
  emit('useLatest', props.latestProfile);
}

function keepDraftForResubmit(): void {
  if (!props.latestProfile) return;
  expectedVersion.value = props.latestProfile.rowVersion;
  requiresResubmit.value = true;
  emit('dismissConflict');
}

function moneyText(value: string | null): string {
  return value ? `¥${value}` : '未填写';
}

function percentText(value: number): string {
  return `${value}%`;
}

function optionalPercentText(value: number | null): string {
  return value == null ? '未填写' : percentText(value);
}

function textValue(value: string | null): string {
  return value || '未填写';
}

function paymentStatusText(value: string | null): string {
  return BUSINESS_PAYMENT_STATUS_OPTIONS.find((option) => option.value === value)?.label || '未设置';
}
</script>

<style scoped>
.business-editor {
  display: grid;
  gap: 20px;
}

.business-summary,
.business-form-section,
.business-conflict {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  padding: 24px;
}

.business-section-heading {
  align-items: flex-end;
  display: flex;
  gap: 20px;
  justify-content: space-between;
}

.business-section-heading h2,
.business-conflict h2 {
  font-size: 18px;
  margin: 0;
}

.business-section-heading > p,
.business-version {
  color: var(--zy-muted);
  font-size: 12px;
  margin: 0;
}

.business-version {
  background: #eef3f9;
  border-radius: 6px;
  padding: 5px 8px;
}

.business-metrics {
  display: grid;
  gap: 0;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  margin: 22px 0 16px;
}

.business-metrics > div {
  min-width: 0;
  padding: 0 18px;
}

.business-metrics > div:first-child {
  padding-left: 0;
}

.business-metrics > div + div {
  border-left: 1px solid var(--zy-line);
}

.business-metrics dt,
.business-conflict__facts dt {
  color: var(--zy-muted);
  font-size: 12px;
}

.business-metrics dd {
  color: var(--zy-navy);
  font-size: 18px;
  font-weight: 700;
  margin: 5px 0 0;
  overflow-wrap: anywhere;
}

.business-progress {
  background: #e8eef6;
  border-radius: 4px;
  height: 8px;
  overflow: hidden;
}

.business-progress span {
  background: var(--zy-blue);
  display: block;
  height: 100%;
  transition: width 180ms ease-out;
}

.business-conflict {
  background: #fff9e8;
  border-color: #e4c878;
}

.business-conflict p {
  color: var(--zy-muted);
  margin: 7px 0 0;
  max-width: 70ch;
}

.business-conflict__facts {
  display: grid;
  gap: 12px 20px;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  margin: 18px 0;
}

.business-conflict__facts dd {
  font-weight: 650;
  margin: 3px 0 0;
  overflow-wrap: anywhere;
}

.business-conflict__remark {
  grid-column: 1 / -1;
}

.business-conflict__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  justify-content: flex-end;
}

.business-confirm {
  background: var(--zy-blue-soft);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-blue-dark);
  margin: 18px 0 0;
  padding: 10px 12px;
}

.business-form {
  display: grid;
  gap: 18px 20px;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin-top: 22px;
}

.business-field {
  align-content: start;
  display: grid;
  gap: 7px;
  min-width: 0;
}

.business-field--wide,
.business-form__actions {
  grid-column: 1 / -1;
}

.business-field label {
  color: var(--zy-ink);
  font-size: 13px;
  font-weight: 650;
}

.business-field input,
.business-field select,
.business-field textarea {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  font: inherit;
  min-height: 44px;
  padding: 10px 12px;
  width: 100%;
}

.business-field textarea {
  min-height: 108px;
  resize: vertical;
}

.business-field input:focus-visible,
.business-field select:focus-visible,
.business-field textarea:focus-visible {
  border-color: var(--zy-blue);
  outline: 3px solid rgba(37, 99, 235, 0.18);
  outline-offset: 1px;
}

.business-field input[aria-invalid="true"] {
  border-color: var(--zy-danger);
}

.business-field__error {
  color: var(--zy-danger);
  font-size: 12px;
  margin: 0;
}

.business-form__actions {
  align-items: center;
  border-top: 1px solid var(--zy-line);
  display: flex;
  gap: 16px;
  justify-content: space-between;
  padding-top: 18px;
}

.business-form__actions p {
  color: var(--zy-muted);
  margin: 0;
}

@media (max-width: 640px) {
  .business-summary,
  .business-form-section,
  .business-conflict {
    border-radius: 10px;
    padding: 18px 16px;
  }

  .business-section-heading {
    align-items: flex-start;
    flex-direction: column;
    gap: 6px;
  }

  .business-metrics,
  .business-conflict__facts,
  .business-form {
    grid-template-columns: 1fr;
  }

  .business-metrics {
    gap: 12px;
  }

  .business-metrics > div,
  .business-metrics > div:first-child {
    padding: 0;
  }

  .business-metrics > div + div {
    border-left: 0;
    border-top: 1px solid var(--zy-line);
    padding-top: 12px;
  }

  .business-field--wide,
  .business-form__actions {
    grid-column: auto;
  }

  .business-conflict__actions,
  .business-form__actions {
    align-items: stretch;
    flex-direction: column;
  }

  .business-conflict__actions button,
  .business-form__actions button {
    min-height: 44px;
    width: 100%;
  }
}

@media (prefers-reduced-motion: reduce) {
  .business-progress span {
    transition: none;
  }
}
</style>
