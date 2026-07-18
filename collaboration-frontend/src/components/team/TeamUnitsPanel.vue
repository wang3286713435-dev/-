<template>
  <section
    id="team-panel-units"
    class="unit-panel"
    role="tabpanel"
    aria-labelledby="team-tab-units"
    :aria-busy="state === 'loading'"
  >
    <header ref="panelHeading" class="unit-panel__heading" tabindex="-1">
      <div>
        <h2>项目单位</h2>
        <p v-if="state === 'ready'">
          <span class="tabular-nums">{{ units.length }}</span> 个
        </p>
      </div>
      <div class="unit-panel__actions">
        <button
          class="unit-button unit-button--secondary"
          type="button"
          :disabled="state === 'loading'"
          @click="loadUnits"
        >
          刷新
        </button>
        <button
          v-if="canManage"
          class="unit-button unit-button--primary"
          type="button"
          :disabled="state === 'loading'"
          @click="openCreateDialog"
        >
          新建单位
        </button>
      </div>
    </header>
    <p v-if="actionMessage" class="unit-feedback unit-feedback--success" role="status" aria-live="polite">
      {{ actionMessage }}
    </p>

    <ul v-if="state === 'loading'" class="unit-list unit-list--loading" role="status" aria-live="polite">
      <li v-for="index in 3" :key="index" class="unit-card unit-card--skeleton" aria-hidden="true">
        <span />
        <span />
      </li>
      <li class="sr-only">正在读取项目单位…</li>
    </ul>

    <div v-else-if="state === 'error'" class="unit-state" role="alert">
      <h3>单位信息加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button class="unit-button unit-button--primary" type="button" @click="loadUnits">重新加载</button>
    </div>

    <div v-else-if="units.length === 0" class="unit-state">
      <h3>暂无项目单位</h3>
      <p>{{ canManage ? '可先建立参建单位，再为成员分配。' : '请联系项目负责人维护单位。' }}</p>
      <button
        v-if="canManage"
        class="unit-button unit-button--primary"
        type="button"
        @click="openCreateDialog"
      >
        新建单位
      </button>
      <button v-else class="unit-button unit-button--secondary" type="button" @click="loadUnits">重新加载</button>
    </div>

    <ul v-else class="unit-list" aria-label="当前项目单位">
      <li v-for="unit in units" :key="unit.unitId" class="unit-card">
        <div class="unit-card__identity">
          <strong>{{ unit.unitName }}</strong>
          <span>{{ unitTypeLabel(unit.unitType) }}</span>
        </div>
        <div class="unit-card__controls">
          <span :class="unit.status === 'ACTIVE' ? 'unit-status--active' : 'unit-status--disabled'">
            {{ unit.status === 'ACTIVE' ? '有效' : '已停用' }}
          </span>
          <button
            v-if="canManage && unit.status === 'ACTIVE'"
            class="unit-button unit-button--secondary"
            type="button"
            @click="openEditDialog(unit, $event)"
          >
            编辑
          </button>
          <button
            v-if="canManage && unit.status === 'ACTIVE'"
            class="unit-button unit-button--danger"
            type="button"
            @click="openDisableDialog(unit, $event)"
          >
            停用
          </button>
        </div>
      </li>
    </ul>

    <dialog
      ref="unitFormDialog"
      class="unit-dialog"
      aria-labelledby="unit-form-title"
      @cancel="handleUnitFormCancel"
      @close="handleUnitFormClose"
    >
      <form class="unit-dialog__form" :aria-busy="formState === 'submitting'" @submit.prevent="submitUnitForm">
        <header class="unit-dialog__heading">
          <h2 id="unit-form-title">{{ editingUnit ? '编辑单位' : '新建单位' }}</h2>
        </header>
        <div class="unit-field">
          <label for="unit-name">单位名称</label>
          <input
            id="unit-name"
            ref="unitNameInput"
            v-model.trim="formUnitName"
            type="text"
            maxlength="120"
            required
            :disabled="formState === 'submitting'"
            :aria-invalid="Boolean(formError)"
            aria-describedby="unit-form-error"
          />
        </div>
        <div class="unit-field">
          <label for="unit-type">单位类型</label>
          <select
            id="unit-type"
            v-model="formUnitType"
            required
            :disabled="formState === 'submitting'"
            :aria-invalid="Boolean(formError)"
            aria-describedby="unit-form-error"
          >
            <option v-for="type in unitTypes" :key="type.value" :value="type.value">
              {{ type.label }}
            </option>
          </select>
        </div>
        <p id="unit-form-error" class="unit-feedback unit-feedback--error" role="alert" aria-live="assertive">
          {{ formError }}
        </p>
        <div class="unit-dialog__actions">
          <button
            class="unit-button unit-button--secondary"
            type="button"
            :disabled="formState === 'submitting'"
            @click="closeUnitFormDialog"
          >
            取消
          </button>
          <button class="unit-button unit-button--primary" type="submit" :disabled="formState === 'submitting'">
            {{ formState === 'submitting' ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
    </dialog>

    <dialog
      ref="unitDisableDialog"
      class="unit-dialog"
      role="alertdialog"
      aria-labelledby="unit-disable-title"
      aria-describedby="unit-disable-description unit-disable-error"
      @cancel="handleDisableCancel"
      @close="handleDisableDialogClose"
    >
      <div class="unit-dialog__form" :aria-busy="disableState === 'submitting'">
        <header class="unit-dialog__heading">
          <h2 id="unit-disable-title">停用{{ disablingUnit?.unitName }}</h2>
          <p id="unit-disable-description">停用后，新成员和邀请不能再使用该单位。</p>
        </header>
        <p id="unit-disable-error" class="unit-feedback unit-feedback--error" role="alert" aria-live="assertive">
          {{ disableError }}
        </p>
        <div class="unit-dialog__actions">
          <button
            ref="disableCancelButton"
            class="unit-button unit-button--secondary"
            type="button"
            :disabled="disableState === 'submitting'"
            @click="closeDisableDialog"
          >
            取消
          </button>
          <button
            class="unit-button unit-button--danger"
            type="button"
            :disabled="disableState === 'submitting'"
            @click="submitDisable"
          >
            {{ disableState === 'submitting' ? '停用中…' : '确认停用' }}
          </button>
        </div>
      </div>
    </dialog>
  </section>
</template>

<script setup lang="ts">
import { nextTick, onMounted, ref } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  createProjectUnit,
  disableProjectUnit,
  listProjectUnits,
  updateProjectUnit
} from '@/api/team';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace, CollaborationProjectUnit } from '@/types/collaboration';

import { captureActionTarget, isActionLocked, selectFocusTarget } from './team-action-state';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  canManage: boolean;
}>();

const emit = defineEmits<{
  'request-error': [error: unknown];
  'catalog-changed': [];
}>();

const state = ref<'loading' | 'ready' | 'error'>('loading');
const units = ref<CollaborationProjectUnit[]>([]);
const errorMessage = ref('');
const actionMessage = ref('');
const panelHeading = ref<HTMLElement | null>(null);
const unitFormDialog = ref<HTMLDialogElement | null>(null);
const unitNameInput = ref<HTMLInputElement | null>(null);
const unitFormTrigger = ref<HTMLElement | null>(null);
const formUnitName = ref('');
const formUnitType = ref('OWNER');
const formState = ref<'idle' | 'submitting'>('idle');
const formError = ref('');
const editingUnit = ref<CollaborationProjectUnit | null>(null);
const unitDisableDialog = ref<HTMLDialogElement | null>(null);
const disableCancelButton = ref<HTMLButtonElement | null>(null);
const unitDisableTrigger = ref<HTMLElement | null>(null);
const disablingUnit = ref<CollaborationProjectUnit | null>(null);
const disableState = ref<'idle' | 'submitting'>('idle');
const disableError = ref('');

const unitTypes = [
  { value: 'OWNER', label: '建设' },
  { value: 'CONSULTING', label: '咨询' },
  { value: 'DESIGN', label: '设计' },
  { value: 'SUPERVISION', label: '监理' },
  { value: 'CONSTRUCTION', label: '施工' },
  { value: 'OTHER', label: '其他' }
] as const;

onMounted(loadUnits);

async function loadUnits(): Promise<void> {
  state.value = 'loading';
  errorMessage.value = '';
  actionMessage.value = '';
  try {
    units.value = await listProjectUnits(props.workspace);
    state.value = 'ready';
  } catch (error) {
    state.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

function unitTypeLabel(unitType: string | undefined): string {
  return unitTypes.find((type) => type.value === unitType)?.label ?? '其他';
}

async function openCreateDialog(event: MouseEvent): Promise<void> {
  if (!props.canManage) return;
  editingUnit.value = null;
  formUnitName.value = '';
  formUnitType.value = 'OWNER';
  formError.value = '';
  formState.value = 'idle';
  unitFormTrigger.value = event.currentTarget as HTMLElement;
  unitFormDialog.value?.showModal();
  await nextTick();
  unitNameInput.value?.focus();
}

async function openEditDialog(unit: CollaborationProjectUnit, event: MouseEvent): Promise<void> {
  if (!props.canManage || unit.status !== 'ACTIVE') return;
  editingUnit.value = unit;
  formUnitName.value = unit.unitName;
  formUnitType.value = unit.unitType ?? 'OTHER';
  formError.value = '';
  formState.value = 'idle';
  unitFormTrigger.value = event.currentTarget as HTMLElement;
  unitFormDialog.value?.showModal();
  await nextTick();
  unitNameInput.value?.focus();
}

function closeUnitFormDialog(): void {
  if (isActionLocked(formState.value)) return;
  unitFormDialog.value?.close();
}

function completeUnitFormDialog(): void {
  unitFormDialog.value?.close();
}

function handleUnitFormCancel(event: Event): void {
  if (isActionLocked(formState.value)) event.preventDefault();
}

function handleUnitFormClose(): void {
  const trigger = unitFormTrigger.value;
  editingUnit.value = null;
  formUnitName.value = '';
  formUnitType.value = 'OWNER';
  formError.value = '';
  formState.value = 'idle';
  unitFormTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitUnitForm(): Promise<void> {
  if (!props.canManage) return;
  const unitName = formUnitName.value.trim();
  const unitType = formUnitType.value;
  const hasValidType = unitTypes.some((type) => type.value === unitType);
  if (!unitName || !hasValidType) {
    formError.value = '请填写单位名称并选择类型。';
    unitNameInput.value?.focus();
    return;
  }

  formState.value = 'submitting';
  formError.value = '';
  actionMessage.value = '';
  try {
    let savedUnit: CollaborationProjectUnit;
    if (editingUnit.value) {
      savedUnit = await updateProjectUnit(props.workspace,
        editingUnit.value.unitId,
        { unitName, unitType }
      );
      units.value = units.value.map((unit) =>
        unit.unitId === savedUnit.unitId ? savedUnit : unit
      );
      actionMessage.value = '单位已更新。';
      emit('catalog-changed');
    } else {
      const createdUnit = await createProjectUnit(props.workspace, { unitName, unitType });
      savedUnit = createdUnit;
      units.value = [...units.value, createdUnit];
      actionMessage.value = '单位已新建。';
      emit('catalog-changed');
    }
    completeUnitFormDialog();
  } catch (error) {
    formState.value = 'idle';
    formError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function openDisableDialog(unit: CollaborationProjectUnit, event: MouseEvent): Promise<void> {
  if (isActionLocked(disableState.value) || !props.canManage || unit.status !== 'ACTIVE') return;
  disablingUnit.value = unit;
  disableError.value = '';
  disableState.value = 'idle';
  unitDisableTrigger.value = event.currentTarget as HTMLElement;
  unitDisableDialog.value?.showModal();
  await nextTick();
  disableCancelButton.value?.focus();
}

function closeDisableDialog(): void {
  if (isActionLocked(disableState.value)) return;
  unitDisableDialog.value?.close();
}

function completeDisableDialog(): void {
  unitDisableDialog.value?.close();
}

function handleDisableCancel(event: Event): void {
  if (isActionLocked(disableState.value)) {
    event.preventDefault();
  }
}

function handleDisableDialogClose(): void {
  const trigger = unitDisableTrigger.value;
  disablingUnit.value = null;
  disableError.value = '';
  disableState.value = 'idle';
  unitDisableTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitDisable(): Promise<void> {
  if (!disablingUnit.value || !props.canManage || isActionLocked(disableState.value)) return;
  const targetUnit = captureActionTarget(disablingUnit.value.unitId, disablingUnit.value);
  disableState.value = 'submitting';
  disableError.value = '';
  actionMessage.value = '';
  try {
    await disableProjectUnit(props.workspace, targetUnit.id);
    units.value = units.value.map((unit) =>
      unit.unitId === targetUnit.id ? { ...targetUnit.snapshot, status: 'DISABLED' } : unit
    );
    actionMessage.value = '单位已停用。';
    emit('catalog-changed');
    completeDisableDialog();
  } catch (error) {
    disableState.value = 'idle';
    disableError.value = unitDisableErrorMessage(error);
    emit('request-error', error);
  }
}

function unitDisableErrorMessage(error: unknown): string {
  if (error instanceof ApiError && /UNIT.*(?:IN_USE|USED|ASSOCIATED|MEMBER)/.test(error.code)) {
    return '该单位仍有关联成员。';
  }
  return friendlyCollaborationError(error);
}
</script>

<style scoped>
.unit-panel {
  min-width: 0;
}

.unit-panel__heading {
  align-items: center;
  display: flex;
  gap: 16px;
  justify-content: space-between;
  margin-bottom: 18px;
}

.unit-panel__heading h2,
.unit-state h3 {
  margin: 0;
}

.unit-panel__heading h2 {
  font-size: 20px;
}

.unit-panel__heading p {
  color: var(--zy-muted);
  font-size: 13px;
  margin: 6px 0 0;
}

.unit-panel__actions {
  display: flex;
  gap: 10px;
}

.unit-button {
  align-items: center;
  border-radius: 8px;
  cursor: pointer;
  display: inline-flex;
  font-size: 14px;
  font-weight: 650;
  justify-content: center;
  min-height: 44px;
  padding: 8px 14px;
}

.unit-button--primary {
  background: var(--zy-blue);
  border: 1px solid var(--zy-blue);
  color: var(--zy-surface);
}

.unit-button--secondary {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  color: var(--zy-ink);
}

.unit-button--danger {
  background: var(--zy-surface);
  border: 1px solid var(--zy-danger);
  color: var(--zy-danger);
}

.unit-list {
  display: grid;
  gap: 10px;
  list-style: none;
  margin: 0;
  padding: 0;
}

.unit-card {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  display: flex;
  gap: 20px;
  justify-content: space-between;
  min-height: 72px;
  padding: 14px 18px;
}

.unit-card > .unit-card__identity {
  display: grid;
  gap: 5px;
  min-width: 0;
}

.unit-card strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.unit-card__identity span {
  color: var(--zy-muted);
  font-size: 13px;
}

.unit-card > .unit-card__controls {
  align-items: center;
  display: flex;
  gap: 12px;
}

.unit-status--active {
  color: var(--zy-success);
}

.unit-status--disabled {
  color: var(--zy-muted);
}

.unit-card--skeleton span {
  background: #e8eef6;
  border-radius: 6px;
  display: block;
  height: 16px;
  width: 28%;
}

.unit-card--skeleton span:first-child {
  width: 54%;
}

.unit-state {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  padding: 28px;
}

.unit-state p {
  color: var(--zy-muted);
  line-height: 1.6;
  margin: 8px 0 18px;
}

.unit-feedback {
  font-size: 13px;
  line-height: 1.5;
  margin: 0 0 14px;
  min-height: 20px;
}

.unit-feedback--success {
  color: var(--zy-success);
}

.unit-feedback--error {
  color: var(--zy-danger);
}

.unit-dialog {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  box-shadow: 0 14px 36px rgba(15, 31, 53, 0.16);
  color: var(--zy-ink);
  max-width: min(460px, calc(100vw - 32px));
  padding: 0;
  width: 100%;
}

.unit-dialog::backdrop {
  background: rgba(15, 31, 53, 0.46);
}

.unit-dialog__form {
  display: grid;
  gap: 18px;
  padding: 24px;
}

.unit-dialog__heading h2 {
  font-size: 20px;
  margin: 0;
}

.unit-dialog__heading p {
  color: var(--zy-muted);
  line-height: 1.55;
  margin: 8px 0 0;
}

.unit-field {
  display: grid;
  gap: 7px;
}

.unit-field label {
  font-size: 13px;
  font-weight: 650;
}

.unit-field input,
.unit-field select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 44px;
  padding: 10px 12px;
  width: 100%;
}

.unit-dialog__actions {
  display: flex;
  gap: 10px;
  justify-content: flex-end;
}
</style>
