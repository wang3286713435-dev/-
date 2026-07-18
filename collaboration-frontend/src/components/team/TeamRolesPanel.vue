<template>
  <section
    id="team-panel-roles"
    class="role-panel"
    role="tabpanel"
    aria-labelledby="team-tab-roles"
    :aria-busy="state === 'loading'"
  >
    <header ref="panelHeading" class="role-panel__heading" tabindex="-1">
      <div>
        <h2>项目角色</h2>
        <p v-if="state === 'ready'">
          <span class="tabular-nums">{{ roles.length }}</span> 个
        </p>
      </div>
      <div class="role-panel__actions">
        <button
          class="role-button role-button--secondary"
          type="button"
          :disabled="state === 'loading'"
          @click="loadRoles"
        >
          刷新
        </button>
        <button
          v-if="canManage"
          class="role-button role-button--primary"
          type="button"
          :disabled="state === 'loading'"
          @click="openCreateDialog"
        >
          新建角色
        </button>
      </div>
    </header>
    <p v-if="actionMessage" class="role-feedback role-feedback--success" role="status" aria-live="polite">
      {{ actionMessage }}
    </p>

    <ul v-if="state === 'loading'" class="role-list role-list--loading" role="status" aria-live="polite">
      <li v-for="index in 3" :key="index" class="role-card role-card--skeleton" aria-hidden="true">
        <span />
        <span />
      </li>
      <li class="sr-only">正在读取项目角色…</li>
    </ul>

    <div v-else-if="state === 'error'" class="role-state" role="alert">
      <h3>角色信息加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button class="role-button role-button--primary" type="button" @click="loadRoles">重新加载</button>
    </div>

    <div v-else-if="roles.length === 0" class="role-state">
      <h3>暂无项目角色</h3>
      <p>{{ canManage ? '可创建当前项目使用的自定义角色。' : '请联系项目负责人维护角色。' }}</p>
      <button
        v-if="canManage"
        class="role-button role-button--primary"
        type="button"
        @click="openCreateDialog"
      >
        新建角色
      </button>
      <button v-else class="role-button role-button--secondary" type="button" @click="loadRoles">重新加载</button>
    </div>

    <ul v-else class="role-list" aria-label="当前项目角色">
      <li v-for="role in roles" :key="role.roleId" class="role-card">
        <div class="role-card__identity">
          <div>
            <strong>{{ role.roleName }}</strong>
            <span>{{ role.roleType === 'SYSTEM' || role.builtIn ? '系统角色' : '自定义角色' }}</span>
          </div>
          <span :class="role.status === 'DISABLED' ? 'role-status--disabled' : 'role-status--active'">
            {{ role.status === 'DISABLED' ? '已停用' : '有效' }}
          </span>
        </div>
        <p class="role-card__description">{{ role.description || '暂无说明' }}</p>
        <ul class="role-permission-list" :aria-label="`${role.roleName}权限`">
          <li v-for="permission in role.permissions" :key="`${permission.module}:${permission.action}`">
            {{ rolePermissionLabel(permission) }}
          </li>
          <li v-if="role.permissions.length === 0">暂无权限</li>
        </ul>
        <div v-if="canManage && isEditableCustomRole(role)" class="role-card__actions">
          <button class="role-button role-button--secondary" type="button" @click="openEditDialog(role, $event)">
            编辑
          </button>
          <button class="role-button role-button--danger" type="button" @click="openDisableDialog(role, $event)">
            停用
          </button>
        </div>
      </li>
    </ul>

    <dialog
      ref="roleFormDialog"
      class="role-dialog"
      aria-labelledby="role-form-title"
      @cancel="handleFormCancel"
      @close="handleFormDialogClose"
    >
      <form class="role-dialog__form" :aria-busy="formState === 'submitting'" @submit.prevent="submitRoleForm">
        <header class="role-dialog__heading">
          <h2 id="role-form-title">{{ editingRole ? '编辑角色' : '新建角色' }}</h2>
        </header>
        <div class="role-field">
          <label for="role-name">角色名称</label>
          <input
            id="role-name"
            ref="roleNameInput"
            v-model.trim="formRoleName"
            type="text"
            maxlength="128"
            required
            :disabled="formState === 'submitting'"
            :aria-invalid="Boolean(formError)"
            aria-describedby="role-form-error"
          />
        </div>
        <div class="role-field">
          <label for="role-description">角色说明</label>
          <textarea
            id="role-description"
            v-model.trim="formDescription"
            maxlength="512"
            rows="3"
            :disabled="formState === 'submitting'"
            :aria-invalid="Boolean(formError)"
            aria-describedby="role-form-error"
          />
        </div>
        <fieldset
          class="role-permission-editor"
          :disabled="formState === 'submitting'"
          :aria-invalid="Boolean(formError)"
          aria-describedby="role-permission-helper role-form-error"
        >
          <legend>业务权限</legend>
          <p id="role-permission-helper">选择可执行的操作和可查看的数据范围。</p>
          <section v-for="group in CUSTOM_ROLE_PERMISSION_CATALOG" :key="group.module" class="role-permission-group">
            <h3>{{ group.label }}</h3>
            <div v-for="action in group.actions" :key="action.action" class="role-permission-row">
              <label :for="permissionInputId(group.module, action.action)">
                <input
                  :id="permissionInputId(group.module, action.action)"
                  type="checkbox"
                  :checked="isPermissionSelected(group.module, action.action)"
                  @change="togglePermission(group.module, action.action, $event)"
                />
                <span>{{ action.label }}</span>
              </label>
              <label v-if="isPermissionSelected(group.module, action.action)" class="role-scope-field">
                <span class="sr-only">{{ group.label }}{{ action.label }}的数据范围</span>
                <select
                  :value="permissionSelection[permissionKey(group.module, action.action)]"
                  @change="updatePermissionScope(group.module, action.action, $event)"
                >
                  <option v-for="scope in CUSTOM_ROLE_SCOPE_OPTIONS" :key="scope.value" :value="scope.value">
                    {{ scope.label }}
                  </option>
                </select>
              </label>
            </div>
          </section>
        </fieldset>
        <div v-if="editingRole" class="role-field">
          <label for="role-change-reason">变更原因</label>
          <input
            id="role-change-reason"
            ref="changeReasonInput"
            v-model.trim="formChangeReason"
            type="text"
            maxlength="200"
            required
            :disabled="formState === 'submitting'"
            :aria-invalid="Boolean(formError)"
            aria-describedby="role-form-error"
          />
        </div>
        <p id="role-form-error" class="role-feedback role-feedback--error" role="alert" aria-live="assertive">
          {{ formError }}
        </p>
        <div class="role-dialog__actions">
          <button
            class="role-button role-button--secondary"
            type="button"
            :disabled="formState === 'submitting'"
            @click="closeRoleFormDialog"
          >
            取消
          </button>
          <button class="role-button role-button--primary" type="submit" :disabled="formState === 'submitting'">
            {{ formState === 'submitting' ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
    </dialog>

    <dialog
      ref="disableDialog"
      class="role-dialog"
      role="alertdialog"
      aria-labelledby="role-disable-title"
      aria-describedby="role-disable-description role-disable-error"
      @cancel="handleDisableCancel"
      @close="handleDisableDialogClose"
    >
      <form class="role-dialog__form" :aria-busy="disableState === 'submitting'" @submit.prevent="submitDisable">
        <header class="role-dialog__heading">
          <h2 id="role-disable-title">停用{{ disablingRole?.roleName }}</h2>
          <p id="role-disable-description">停用后不能再分配该角色。</p>
        </header>
        <div class="role-field">
          <label for="role-disable-reason">变更原因</label>
          <input
            id="role-disable-reason"
            ref="disableReasonInput"
            v-model.trim="disableReason"
            type="text"
            maxlength="200"
            required
            :disabled="disableState === 'submitting'"
            :aria-invalid="Boolean(disableError)"
            aria-describedby="role-disable-error"
          />
        </div>
        <p id="role-disable-error" class="role-feedback role-feedback--error" role="alert" aria-live="assertive">
          {{ disableError }}
        </p>
        <div class="role-dialog__actions">
          <button
            class="role-button role-button--secondary"
            type="button"
            :disabled="disableState === 'submitting'"
            @click="closeDisableDialog"
          >
            取消
          </button>
          <button class="role-button role-button--danger" type="submit" :disabled="disableState === 'submitting'">
            {{ disableState === 'submitting' ? '停用中…' : '确认停用' }}
          </button>
        </div>
      </form>
    </dialog>
  </section>
</template>

<script setup lang="ts">
import { nextTick, onMounted, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  createProjectRole,
  disableProjectRole,
  listProjectRoles,
  updateProjectRole
} from '@/api/team';
import { ApiError } from '@/lib/api';
import {
  CUSTOM_ROLE_PERMISSION_CATALOG,
  CUSTOM_ROLE_SCOPE_OPTIONS,
  rolePermissionLabel,
  toCustomRolePermissions,
  toCustomRoleSelection
} from '@/lib/team-catalog';
import type {
  ActiveCollaborationWorkspace,
  CollaborationDataScope,
  CollaborationProjectRole
} from '@/types/collaboration';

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
const roles = ref<CollaborationProjectRole[]>([]);
const errorMessage = ref('');
const actionMessage = ref('');
const panelHeading = ref<HTMLElement | null>(null);
const roleFormDialog = ref<HTMLDialogElement | null>(null);
const roleNameInput = ref<HTMLInputElement | null>(null);
const changeReasonInput = ref<HTMLInputElement | null>(null);
const formTrigger = ref<HTMLElement | null>(null);
const editingRole = ref<CollaborationProjectRole | null>(null);
const formRoleName = ref('');
const formDescription = ref('');
const formChangeReason = ref('');
const permissionSelection = ref<Record<string, CollaborationDataScope>>({});
const formState = ref<'idle' | 'submitting'>('idle');
const formError = ref('');
const disableDialog = ref<HTMLDialogElement | null>(null);
const disableReasonInput = ref<HTMLInputElement | null>(null);
const disableTrigger = ref<HTMLElement | null>(null);
const disablingRole = ref<CollaborationProjectRole | null>(null);
const disableReason = ref('');
const disableState = ref<'idle' | 'submitting'>('idle');
const disableError = ref('');

onMounted(loadRoles);
watch(
  () => props.canManage,
  (canManage) => {
    if (!canManage) {
      if (roleFormDialog.value?.open) roleFormDialog.value.close();
      if (disableDialog.value?.open) disableDialog.value.close();
    }
  }
);

async function loadRoles(): Promise<void> {
  state.value = 'loading';
  errorMessage.value = '';
  actionMessage.value = '';
  try {
    roles.value = await listProjectRoles(props.workspace);
    state.value = 'ready';
  } catch (error) {
    state.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

function isEditableCustomRole(role: CollaborationProjectRole): boolean {
  return role.roleType === 'CUSTOM' && !role.builtIn && role.status === 'ACTIVE';
}

async function openCreateDialog(event: MouseEvent): Promise<void> {
  if (!props.canManage || isActionLocked(formState.value)) return;
  editingRole.value = null;
  formRoleName.value = '';
  formDescription.value = '';
  formChangeReason.value = '';
  permissionSelection.value = {};
  formError.value = '';
  formState.value = 'idle';
  formTrigger.value = event.currentTarget as HTMLElement;
  roleFormDialog.value?.showModal();
  await nextTick();
  roleNameInput.value?.focus();
}

async function openEditDialog(role: CollaborationProjectRole, event: MouseEvent): Promise<void> {
  if (!props.canManage || !isEditableCustomRole(role) || isActionLocked(formState.value)) return;
  editingRole.value = role;
  formRoleName.value = role.roleName;
  formDescription.value = role.description ?? '';
  formChangeReason.value = '';
  permissionSelection.value = toCustomRoleSelection(role.permissions);
  formError.value = '';
  formState.value = 'idle';
  formTrigger.value = event.currentTarget as HTMLElement;
  roleFormDialog.value?.showModal();
  await nextTick();
  roleNameInput.value?.focus();
}

function permissionKey(module: string, action: string): string {
  return `${module}:${action}`;
}

function permissionInputId(module: string, action: string): string {
  return `role-permission-${module.toLowerCase()}-${action.toLowerCase()}`;
}

function isPermissionSelected(module: string, action: string): boolean {
  return Boolean(permissionSelection.value[permissionKey(module, action)]);
}

function togglePermission(module: string, action: string, event: Event): void {
  const key = permissionKey(module, action);
  const checked = (event.currentTarget as HTMLInputElement).checked;
  const next = { ...permissionSelection.value };
  if (checked) next[key] = next[key] ?? 'SELF';
  else delete next[key];
  permissionSelection.value = next;
}

function updatePermissionScope(module: string, action: string, event: Event): void {
  const nextScope = (event.currentTarget as HTMLSelectElement).value;
  const allowed = CUSTOM_ROLE_SCOPE_OPTIONS.some((scope) => scope.value === nextScope);
  if (!allowed) return;
  permissionSelection.value = {
    ...permissionSelection.value,
    [permissionKey(module, action)]: nextScope as CollaborationDataScope
  };
}

function closeRoleFormDialog(): void {
  if (isActionLocked(formState.value)) return;
  roleFormDialog.value?.close();
}

function completeRoleFormDialog(): void {
  roleFormDialog.value?.close();
}

function handleFormCancel(event: Event): void {
  if (isActionLocked(formState.value)) event.preventDefault();
}

function handleFormDialogClose(): void {
  const trigger = formTrigger.value;
  editingRole.value = null;
  formRoleName.value = '';
  formDescription.value = '';
  formChangeReason.value = '';
  permissionSelection.value = {};
  formError.value = '';
  formState.value = 'idle';
  formTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitRoleForm(): Promise<void> {
  if (!props.canManage || isActionLocked(formState.value)) return;
  const roleName = formRoleName.value.trim();
  const description = formDescription.value.trim();
  const changeReason = formChangeReason.value.trim();
  const permissions = toCustomRolePermissions(permissionSelection.value);
  if (!roleName) {
    formError.value = '请填写角色名称。';
    roleNameInput.value?.focus();
    return;
  }
  if (permissions.length === 0) {
    formError.value = '请至少选择一项权限。';
    return;
  }
  if (editingRole.value && !changeReason) {
    formError.value = '请填写变更原因。';
    changeReasonInput.value?.focus();
    return;
  }

  const targetRole = editingRole.value
    ? captureActionTarget(editingRole.value.roleId, editingRole.value)
    : null;
  formState.value = 'submitting';
  formError.value = '';
  actionMessage.value = '';
  try {
    let savedRole: CollaborationProjectRole;
    if (targetRole) {
      savedRole = await updateProjectRole(props.workspace, targetRole.id, {
        roleName,
        description,
        permissions,
        changeReason
      });
      roles.value = roles.value.map((role) => role.roleId === targetRole.id ? savedRole : role);
      actionMessage.value = '角色已更新。';
      emit('catalog-changed');
    } else {
      savedRole = await createProjectRole(props.workspace, { roleName, description, permissions });
      roles.value = [...roles.value, savedRole];
      actionMessage.value = '角色已新建。';
      emit('catalog-changed');
    }
    completeRoleFormDialog();
  } catch (error) {
    formState.value = 'idle';
    formError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function openDisableDialog(role: CollaborationProjectRole, event: MouseEvent): Promise<void> {
  if (!props.canManage || !isEditableCustomRole(role) || isActionLocked(disableState.value)) return;
  disablingRole.value = role;
  disableReason.value = '';
  disableError.value = '';
  disableState.value = 'idle';
  disableTrigger.value = event.currentTarget as HTMLElement;
  disableDialog.value?.showModal();
  await nextTick();
  disableReasonInput.value?.focus();
}

function closeDisableDialog(): void {
  if (isActionLocked(disableState.value)) return;
  disableDialog.value?.close();
}

function completeDisableDialog(): void {
  disableDialog.value?.close();
}

function handleDisableCancel(event: Event): void {
  if (isActionLocked(disableState.value)) event.preventDefault();
}

function handleDisableDialogClose(): void {
  const trigger = disableTrigger.value;
  disablingRole.value = null;
  disableReason.value = '';
  disableError.value = '';
  disableState.value = 'idle';
  disableTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitDisable(): Promise<void> {
  if (!props.canManage || !disablingRole.value || isActionLocked(disableState.value)) return;
  const changeReason = disableReason.value.trim();
  if (!changeReason) {
    disableError.value = '请填写变更原因。';
    disableReasonInput.value?.focus();
    return;
  }

  const targetRole = captureActionTarget(disablingRole.value.roleId, disablingRole.value);
  disableState.value = 'submitting';
  disableError.value = '';
  actionMessage.value = '';
  try {
    await disableProjectRole(props.workspace, targetRole.id, { changeReason });
    roles.value = roles.value.map((role) =>
      role.roleId === targetRole.id ? { ...targetRole.snapshot, status: 'DISABLED' } : role
    );
    actionMessage.value = '角色已停用。';
    emit('catalog-changed');
    completeDisableDialog();
  } catch (error) {
    disableState.value = 'idle';
    disableError.value = roleDisableErrorMessage(error);
    emit('request-error', error);
  }
}

function roleDisableErrorMessage(error: unknown): string {
  if (error instanceof ApiError && /ROLE.*(?:IN_USE|USED|ASSOCIATED|MEMBER|INVITATION)/.test(error.code)) {
    return '该角色仍有成员或邀请使用。';
  }
  return friendlyCollaborationError(error);
}
</script>

<style scoped>
.role-panel {
  min-width: 0;
}

.role-panel__heading,
.role-card__identity,
.role-panel__actions,
.role-card__actions,
.role-dialog__actions,
.role-permission-row {
  align-items: center;
  display: flex;
  gap: 12px;
}

.role-panel__heading,
.role-card__identity {
  justify-content: space-between;
}

.role-panel__heading h2,
.role-panel__heading p,
.role-card p,
.role-dialog__heading h2,
.role-dialog__heading p,
.role-permission-editor p,
.role-permission-group h3 {
  margin: 0;
}

.role-panel__heading h2,
.role-dialog__heading h2 {
  font-size: 20px;
  text-wrap: balance;
}

.role-panel__heading p,
.role-card__description,
.role-dialog__heading p,
.role-permission-editor p {
  color: var(--zy-muted);
}

.role-button {
  border-radius: 10px;
  cursor: pointer;
  font: inherit;
  font-weight: 700;
  min-height: 44px;
  padding: 9px 16px;
}

.role-button:disabled {
  cursor: not-allowed;
  opacity: 0.58;
}

.role-button--primary {
  background: var(--zy-blue);
  border: 1px solid var(--zy-blue);
  color: #fff;
}

.role-button--secondary {
  background: #fff;
  border: 1px solid var(--zy-line);
  color: var(--zy-ink);
}

.role-button--danger {
  background: #fff;
  border: 1px solid #dc2626;
  color: #b91c1c;
}

.role-list,
.role-permission-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.role-list {
  display: grid;
  gap: 12px;
  margin-top: 18px;
}

.role-card {
  background: #fff;
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  padding: 18px;
}

.role-card__identity > div {
  display: grid;
  gap: 4px;
}

.role-card__identity strong {
  font-size: 16px;
}

.role-card__identity span,
.role-permission-list li,
.role-permission-editor p {
  font-size: 13px;
}

.role-card__identity div span,
.role-permission-list li {
  color: var(--zy-muted);
}

.role-status--active {
  color: #047857;
}

.role-status--disabled {
  color: #9f1239;
}

.role-card__description {
  margin-top: 8px !important;
  text-wrap: pretty;
}

.role-permission-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 12px;
}

.role-permission-list li {
  background: var(--zy-surface);
  border-radius: 999px;
  padding: 5px 9px;
}

.role-card__actions {
  justify-content: flex-end;
  margin-top: 16px;
}

.role-state {
  border: 1px dashed var(--zy-line);
  border-radius: 14px;
  margin-top: 18px;
  padding: 28px;
  text-align: center;
}

.role-state h3,
.role-state p {
  margin: 0;
}

.role-state p {
  color: var(--zy-muted);
  margin: 8px auto 16px;
  text-wrap: pretty;
}

.role-card--skeleton span {
  background: var(--zy-surface);
  border-radius: 8px;
  display: block;
  height: 16px;
  width: 42%;
}

.role-card--skeleton span + span {
  margin-top: 12px;
  width: 70%;
}

.role-feedback {
  margin: 12px 0 0;
}

.role-feedback--success {
  color: #047857;
}

.role-feedback--error {
  color: #b91c1c;
  min-height: 22px;
}

.role-dialog {
  border: 0;
  border-radius: 16px;
  box-shadow: 0 20px 60px rgb(15 23 42 / 18%);
  color: var(--zy-ink);
  max-height: calc(100dvh - 32px);
  max-width: min(760px, calc(100vw - 32px));
  padding: 0;
  width: 100%;
}

.role-dialog::backdrop {
  background: rgb(15 23 42 / 42%);
}

.role-dialog__form {
  display: grid;
  gap: 18px;
  max-height: calc(100dvh - 32px);
  overflow: auto;
  padding: 24px;
}

.role-dialog__heading p {
  margin-top: 8px;
  text-wrap: pretty;
}

.role-field {
  display: grid;
  gap: 7px;
}

.role-field label,
.role-permission-editor legend {
  font-weight: 700;
}

.role-field input,
.role-field textarea,
.role-scope-field select {
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  color: var(--zy-ink);
  font: inherit;
  min-height: 44px;
  padding: 9px 11px;
}

.role-permission-editor {
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 14px;
  margin: 0;
  padding: 16px;
}

.role-permission-group {
  border-top: 1px solid var(--zy-line);
  display: grid;
  gap: 8px;
  padding-top: 12px;
}

.role-permission-group h3 {
  font-size: 15px;
}

.role-permission-row {
  justify-content: space-between;
  min-height: 44px;
}

.role-permission-row > label:first-child {
  align-items: center;
  display: flex;
  gap: 9px;
}

.role-permission-row input[type='checkbox'] {
  min-height: 20px;
  width: 20px;
}

.role-scope-field select {
  min-width: 132px;
}

.role-dialog__actions {
  justify-content: flex-end;
}

@media (max-width: 640px) {
  .role-panel__heading,
  .role-card__identity,
  .role-permission-row {
    align-items: stretch;
    flex-direction: column;
  }

  .role-panel__actions,
  .role-card__actions,
  .role-dialog__actions {
    display: grid;
    grid-template-columns: 1fr 1fr;
  }

  .role-scope-field select {
    width: 100%;
  }
}
</style>
