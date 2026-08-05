<template>
  <section v-loading="loading" class="contract-panel" aria-labelledby="project-contract-title">
    <header class="contract-panel__header">
      <div>
        <span>PROJECT CONTRACT</span>
        <h2 id="project-contract-title">合同额与回款计划</h2>
        <p>按六个阶段维护应收与已回比例，金额、余额和回款状态由平台统一计算。</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="loadContract">刷新</el-button>
    </header>

    <el-alert
      v-if="profile && !profile.editable"
      class="contract-panel__alert"
      type="info"
      show-icon
      :closable="false"
      title="当前账号可以查看合同与回款信息，但没有维护权限。"
    />
    <el-alert
      v-if="profile?.legacySummary?.requiresAllocation"
      class="contract-panel__alert"
      type="warning"
      show-icon
      :closable="false"
      title="这是首次建立六阶段台账，阶段已回款合计必须与历史已回款金额一致。"
    />

    <div v-if="profile" class="contract-summary" aria-label="合同回款摘要">
      <article>
        <span>合同总额</span>
        <strong>{{ formatMoney(form.contractAmount) }}</strong>
        <em>{{ form.contractClientName || '甲方待维护' }}</em>
      </article>
      <article>
        <span>已回款</span>
        <strong>{{ formatMoney(draftSummary.receivedAmount) }}</strong>
        <em>{{ formatPercent(draftSummary.receivedPercentTotal) }}</em>
      </article>
      <article>
        <span>剩余未回</span>
        <strong>{{ formatMoney(draftSummary.outstandingAmount) }}</strong>
        <em>{{ paymentStatusLabel(profile.paymentStatus) }}</em>
      </article>
      <article>
        <span>下一阶段</span>
        <strong>{{ profile.nextIncompleteStageName || '已全部完成' }}</strong>
        <em>{{ form.expectedPaymentDate ? `计划 ${form.expectedPaymentDate}` : '收款时间待维护' }}</em>
      </article>
    </div>

    <el-form
      v-if="profile"
      class="contract-form"
      label-position="top"
      @submit.prevent="saveContract"
    >
      <section class="contract-form__section" aria-labelledby="contract-base-title">
        <div class="contract-form__section-head">
          <div>
            <h3 id="contract-base-title">合同信息</h3>
            <p>项目名称会同步到项目主档，备注不会写入审计正文。</p>
          </div>
        </div>
        <div class="contract-form__grid">
          <el-form-item label="项目名称" required>
            <el-input
              v-model.trim="form.projectName"
              maxlength="255"
              :disabled="!profile.editable"
            />
          </el-form-item>
          <el-form-item label="甲方">
            <el-input
              v-model.trim="form.contractClientName"
              maxlength="255"
              clearable
              :disabled="!profile.editable"
            />
          </el-form-item>
          <el-form-item label="合同总额（元）" required>
            <el-input-number
              v-model="form.contractAmount"
              :min="0"
              :precision="2"
              :step="10000"
              controls-position="right"
              :disabled="!profile.editable"
            />
          </el-form-item>
          <el-form-item label="下次收款时间">
            <el-date-picker
              v-model="form.expectedPaymentDate"
              type="date"
              value-format="YYYY-MM-DD"
              clearable
              :disabled="!profile.editable"
            />
          </el-form-item>
          <el-form-item label="提前提醒">
            <el-select v-model="form.paymentReminderLeadDays" :disabled="!profile.editable">
              <el-option label="当天提醒" :value="0" />
              <el-option label="提前 3 天" :value="3" />
              <el-option label="提前 7 天" :value="7" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="备注">
          <el-input
            v-model="form.businessRemark"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            :disabled="!profile.editable"
          />
        </el-form-item>
      </section>

      <section class="contract-form__section" aria-labelledby="contract-stage-title">
        <div class="contract-form__section-head">
          <div>
            <h3 id="contract-stage-title">六阶段回款</h3>
            <p>六阶段应收比例合计必须为 100%，每阶段已回比例不能超过该阶段应收比例。</p>
          </div>
          <div class="contract-stage-total" :class="{ 'is-invalid': draftSummary.plannedPercentTotal !== 100 }">
            <span>应收比例合计</span>
            <strong>{{ formatPercent(draftSummary.plannedPercentTotal) }}</strong>
          </div>
        </div>

        <div class="contract-stage-table" role="table" aria-label="六阶段回款计划">
          <div class="contract-stage-table__head" role="row">
            <span role="columnheader">阶段</span>
            <span role="columnheader">应收比例</span>
            <span role="columnheader">已回比例</span>
            <span role="columnheader">应收金额</span>
            <span role="columnheader">已回金额</span>
            <span role="columnheader">剩余金额</span>
          </div>
          <div
            v-for="stage in form.stages"
            :key="stage.stageNo"
            class="contract-stage-table__row"
            role="row"
          >
            <div class="contract-stage-name" role="cell">
              <span>阶段 {{ stage.stageNo }}</span>
              <el-input
                v-model.trim="stage.stageName"
                :aria-label="`第 ${stage.stageNo} 阶段名称`"
                maxlength="128"
                :disabled="!profile.editable"
              />
            </div>
            <div role="cell" data-label="应收比例">
              <el-input-number
                v-model="stage.plannedPercent"
                :aria-label="`${stage.stageName}应收比例`"
                :min="0"
                :max="100"
                :precision="2"
                :controls="false"
                :disabled="!profile.editable"
              />
              <span class="contract-stage-unit">%</span>
            </div>
            <div role="cell" data-label="已回比例">
              <el-input-number
                v-model="stage.receivedPercent"
                :aria-label="`${stage.stageName}已回比例`"
                :min="0"
                :max="100"
                :precision="2"
                :controls="false"
                :disabled="!profile.editable"
              />
              <span class="contract-stage-unit">%</span>
            </div>
            <strong role="cell" data-label="应收金额">{{ formatMoney(stageAmount(stage.plannedPercent)) }}</strong>
            <strong role="cell" data-label="已回金额">{{ formatMoney(stageAmount(stage.receivedPercent)) }}</strong>
            <strong role="cell" data-label="剩余金额">
              {{ formatMoney(stageAmount(Math.max(0, stage.plannedPercent - stage.receivedPercent))) }}
            </strong>
          </div>
        </div>
      </section>

      <footer v-if="profile.editable" class="contract-form__footer">
        <span v-if="validationMessage" role="alert">{{ validationMessage }}</span>
        <el-button type="primary" native-type="submit" :loading="saving">
          保存合同额
        </el-button>
      </footer>
    </el-form>

    <el-empty v-else-if="!loading" description="合同额信息暂时无法读取" />
  </section>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { Refresh } from '@element-plus/icons-vue';

import { ApiRequestError } from '@/app/http';
import {
  fetchProjectContractProfile,
  updateProjectContractProfile,
  type ProjectContractProfile
} from '@/modules/data-steward/api/dataSteward';
import {
  createProjectContractStageDrafts,
  projectContractDraftSummary,
  validateProjectContractDraft,
  type ProjectContractStageDraft
} from '@/modules/data-steward/utils/projectContract';

const props = defineProps<{ projectId: number }>();
const emit = defineEmits<{ saved: [profile: ProjectContractProfile] }>();

const loading = ref(false);
const saving = ref(false);
const profile = ref<ProjectContractProfile | null>(null);
const validationMessage = ref('');
let loadSequence = 0;

const form = reactive<{
  expectedVersion: number;
  projectName: string;
  contractClientName: string;
  contractAmount: number;
  expectedPaymentDate: string;
  paymentReminderLeadDays: 0 | 3 | 7;
  businessRemark: string;
  stages: ProjectContractStageDraft[];
}>({
  expectedVersion: 0,
  projectName: '',
  contractClientName: '',
  contractAmount: 0,
  expectedPaymentDate: '',
  paymentReminderLeadDays: 3,
  businessRemark: '',
  stages: createProjectContractStageDrafts([])
});

const draftSummary = computed(() => projectContractDraftSummary(form.contractAmount, form.stages));

watch(() => props.projectId, () => {
  void loadContract();
}, { immediate: true });

async function loadContract() {
  const requestId = ++loadSequence;
  loading.value = true;
  validationMessage.value = '';
  try {
    const result = await fetchProjectContractProfile(props.projectId);
    if (requestId !== loadSequence) return;
    applyProfile(result);
  } catch (error) {
    if (requestId !== loadSequence) return;
    profile.value = null;
    ElMessage.error(error instanceof Error ? error.message : '合同额信息加载失败');
  } finally {
    if (requestId === loadSequence) loading.value = false;
  }
}

function applyProfile(result: ProjectContractProfile) {
  profile.value = result;
  form.expectedVersion = result.rowVersion;
  form.projectName = result.projectName;
  form.contractClientName = result.contractClientName || '';
  form.contractAmount = Number(result.contractAmount ?? result.legacySummary?.contractAmount ?? 0);
  form.expectedPaymentDate = result.expectedPaymentDate || '';
  form.paymentReminderLeadDays = result.paymentReminderLeadDays ?? 3;
  form.businessRemark = result.businessRemark || '';
  form.stages = createProjectContractStageDrafts(result.stages);
}

async function saveContract() {
  if (!profile.value?.editable || saving.value) return;
  const validation = validateProjectContractDraft({
    projectName: form.projectName,
    contractAmount: form.contractAmount,
    stages: form.stages
  });
  if (!validation.valid) {
    validationMessage.value = validation.errors[0] || '请检查合同额信息';
    ElMessage.warning(validationMessage.value);
    return;
  }

  saving.value = true;
  validationMessage.value = '';
  try {
    const result = await updateProjectContractProfile(props.projectId, {
      expectedVersion: form.expectedVersion,
      projectName: form.projectName.trim(),
      contractClientName: form.contractClientName.trim() || null,
      contractAmount: Number(form.contractAmount),
      expectedPaymentDate: form.expectedPaymentDate || null,
      paymentReminderLeadDays: form.paymentReminderLeadDays,
      businessRemark: form.businessRemark.trim() || null,
      stages: form.stages.map((stage) => ({
        stageNo: stage.stageNo,
        stageName: stage.stageName.trim(),
        plannedPercent: Number(stage.plannedPercent),
        receivedPercent: Number(stage.receivedPercent)
      }))
    });
    applyProfile(result);
    emit('saved', result);
    ElMessage.success('合同额与回款计划已保存');
  } catch (error) {
    if (error instanceof ApiRequestError && error.apiCode === 'PROJECT_CONTRACT_VERSION_CONFLICT') {
      ElMessage.warning('合同额已被其他人更新，平台已重新读取最新版本。');
      await loadContract();
      return;
    }
    ElMessage.error(error instanceof Error ? error.message : '合同额保存失败');
  } finally {
    saving.value = false;
  }
}

function stageAmount(percent: number) {
  return Math.round(Math.max(0, Number(form.contractAmount || 0)) * Number(percent || 0)) / 100;
}

function formatMoney(value: number | null | undefined) {
  const amount = Number(value ?? 0);
  return new Intl.NumberFormat('zh-CN', {
    style: 'currency',
    currency: 'CNY',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2
  }).format(Number.isFinite(amount) ? amount : 0);
}

function formatPercent(value: number | null | undefined) {
  return `${Number(value ?? 0).toFixed(2)}%`;
}

function paymentStatusLabel(value: string) {
  const labels: Record<string, string> = {
    UNSET: '待配置',
    NOT_STARTED: '尚未回款',
    PARTIAL: '回款进行中',
    COMPLETED: '已全部回款',
    OVERDUE: '已逾期'
  };
  return labels[value] || value;
}
</script>

<style scoped>
.contract-panel {
  display: grid;
  gap: 18px;
  width: min(100%, 1440px);
  margin: 0 auto;
}

.contract-panel__header,
.contract-form__section-head,
.contract-form__footer {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
}

.contract-panel__header span {
  color: #2563eb;
  font-size: 12px;
  font-weight: 700;
}

.contract-panel__header h2,
.contract-form__section-head h3 {
  margin: 4px 0 0;
  color: #172033;
  letter-spacing: 0;
}

.contract-panel__header h2 {
  font-size: 22px;
}

.contract-panel__header p,
.contract-form__section-head p {
  margin: 6px 0 0;
  color: #667085;
  line-height: 1.6;
}

.contract-panel__alert {
  margin: 0;
}

.contract-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid #dfe5ef;
  border-radius: 6px;
  background: #fff;
}

.contract-summary article {
  min-width: 0;
  padding: 18px 20px;
  border-right: 1px solid #e8edf4;
}

.contract-summary article:last-child {
  border-right: 0;
}

.contract-summary span,
.contract-summary em,
.contract-stage-total span {
  display: block;
  color: #667085;
  font-size: 13px;
  font-style: normal;
}

.contract-summary strong {
  display: block;
  margin: 8px 0 5px;
  overflow-wrap: anywhere;
  color: #172033;
  font-size: 21px;
  letter-spacing: 0;
}

.contract-form {
  display: grid;
  gap: 18px;
}

.contract-form__section {
  padding: 22px;
  border: 1px solid #dfe5ef;
  border-radius: 6px;
  background: #fff;
}

.contract-form__section-head {
  margin-bottom: 18px;
}

.contract-form__section-head h3 {
  font-size: 17px;
}

.contract-form__grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0 18px;
}

.contract-form__grid :deep(.el-input-number),
.contract-form__grid :deep(.el-date-editor),
.contract-form__grid :deep(.el-select) {
  width: 100%;
}

.contract-stage-total {
  min-width: 120px;
  text-align: right;
}

.contract-stage-total strong {
  display: block;
  margin-top: 3px;
  color: #087f5b;
  font-size: 20px;
}

.contract-stage-total.is-invalid strong {
  color: #c2410c;
}

.contract-stage-table {
  overflow: hidden;
  border: 1px solid #dfe5ef;
  border-radius: 6px;
}

.contract-stage-table__head,
.contract-stage-table__row {
  display: grid;
  grid-template-columns: minmax(170px, 1.35fr) repeat(2, minmax(112px, 0.75fr)) repeat(3, minmax(128px, 0.9fr));
  align-items: center;
  gap: 12px;
  min-height: 54px;
  padding: 10px 14px;
}

.contract-stage-table__head {
  background: #f5f7fa;
  color: #475467;
  font-size: 12px;
  font-weight: 700;
}

.contract-stage-table__row + .contract-stage-table__row {
  border-top: 1px solid #e8edf4;
}

.contract-stage-table__row > div[role='cell'] {
  position: relative;
  min-width: 0;
}

.contract-stage-table__row > strong {
  min-width: 0;
  overflow-wrap: anywhere;
  color: #344054;
  font-size: 13px;
  letter-spacing: 0;
}

.contract-stage-name {
  display: grid;
  grid-template-columns: 52px minmax(0, 1fr);
  align-items: center;
  gap: 8px;
}

.contract-stage-name > span {
  color: #667085;
  font-size: 12px;
}

.contract-stage-table__row :deep(.el-input-number) {
  width: 100%;
}

.contract-stage-unit {
  position: absolute;
  top: 50%;
  right: 11px;
  z-index: 2;
  color: #667085;
  transform: translateY(-50%);
  pointer-events: none;
}

.contract-stage-table__row :deep(.el-input__inner) {
  padding-right: 26px;
  text-align: left;
}

.contract-form__footer {
  align-items: center;
  justify-content: flex-end;
  position: sticky;
  bottom: 12px;
  z-index: 3;
  padding: 12px 16px;
  border: 1px solid #dfe5ef;
  border-radius: 6px;
  background: rgba(255, 255, 255, 0.96);
  box-shadow: 0 8px 20px rgba(16, 24, 40, 0.08);
}

.contract-form__footer span {
  margin-right: auto;
  color: #b42318;
  font-size: 13px;
}

@media (max-width: 1100px) {
  .contract-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .contract-summary article:nth-child(2) {
    border-right: 0;
  }

  .contract-summary article:nth-child(-n + 2) {
    border-bottom: 1px solid #e8edf4;
  }

  .contract-form__grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .contract-stage-table {
    overflow-x: auto;
  }

  .contract-stage-table__head,
  .contract-stage-table__row {
    min-width: 980px;
  }
}

@media (max-width: 680px) {
  .contract-panel__header,
  .contract-form__section-head {
    align-items: stretch;
    flex-direction: column;
  }

  .contract-summary,
  .contract-form__grid {
    grid-template-columns: 1fr;
  }

  .contract-summary article {
    border-right: 0;
    border-bottom: 1px solid #e8edf4;
  }

  .contract-summary article:last-child {
    border-bottom: 0;
  }

  .contract-form__section {
    padding: 16px;
  }

  .contract-stage-total {
    text-align: left;
  }

  .contract-stage-table {
    overflow: visible;
    border: 0;
  }

  .contract-stage-table__head {
    display: none;
  }

  .contract-stage-table__row {
    display: grid;
    grid-template-columns: 1fr 1fr;
    min-width: 0;
    margin-bottom: 12px;
    padding: 14px;
    border: 1px solid #dfe5ef;
    border-radius: 6px;
  }

  .contract-stage-table__row + .contract-stage-table__row {
    border-top: 1px solid #dfe5ef;
  }

  .contract-stage-name {
    grid-column: 1 / -1;
  }

  .contract-stage-table__row > strong::before {
    content: attr(data-label);
    display: block;
    margin-bottom: 4px;
    color: #667085;
    font-size: 11px;
    font-weight: 400;
  }

  .contract-form__footer {
    align-items: stretch;
    flex-direction: column;
  }

  .contract-form__footer span {
    margin-right: 0;
  }
}
</style>
