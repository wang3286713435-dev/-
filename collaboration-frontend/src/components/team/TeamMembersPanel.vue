<template>
  <section
    id="team-panel-members"
    class="team-panel"
    role="tabpanel"
    aria-labelledby="team-tab-members"
    :aria-busy="state === 'loading'"
  >
    <header ref="panelHeading" class="team-panel__heading" tabindex="-1">
      <div>
        <h2>项目成员</h2>
        <p v-if="state === 'ready'" class="team-panel__count">
          <span class="tabular-nums">{{ members.length }}</span> 名
        </p>
      </div>
      <button
        class="team-button team-button--secondary"
        type="button"
        :disabled="state === 'loading'"
        @click="loadMembers"
      >
        刷新
      </button>
    </header>
    <p v-if="actionMessage" class="team-feedback team-feedback--success" role="status" aria-live="polite">
      {{ actionMessage }}
    </p>

    <ul v-if="state === 'loading'" class="member-list member-list--loading" role="status" aria-live="polite">
      <li v-for="index in 3" :key="index" class="member-card member-card--skeleton" aria-hidden="true">
        <span />
        <span />
        <span />
      </li>
      <li class="sr-only">正在读取项目成员…</li>
    </ul>

    <div v-else-if="state === 'error'" class="team-state" role="alert">
      <h3>成员信息加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button class="team-button team-button--primary" type="button" @click="loadMembers">重新加载</button>
    </div>

    <div v-else-if="members.length === 0" class="team-state">
      <h3>暂无项目成员</h3>
      <p>{{ canManage ? '可前往“外部邀请”添加参建成员。' : '请联系项目负责人维护成员。' }}</p>
      <button
        v-if="canManage"
        class="team-button team-button--primary"
        type="button"
        @click="emit('open-invitations')"
      >
        前往外部邀请
      </button>
      <button v-else class="team-button team-button--secondary" type="button" @click="loadMembers">重新加载</button>
    </div>

    <ul v-else class="member-list" aria-label="当前项目成员">
      <li v-for="member in members" :key="member.memberId" class="member-card">
        <div class="member-card__identity">
          <strong>{{ member.displayName }}</strong>
          <span class="member-card__source">
            {{ member.memberType === 'INTERNAL' ? '内部' : '外部' }}
          </span>
        </div>
        <dl class="member-card__details">
          <div>
            <dt>项目单位</dt>
            <dd>{{ member.unitName || '未设置' }}</dd>
          </div>
          <div>
            <dt>协同角色</dt>
            <dd>{{ member.roleNames.join('、') || '未分配' }}</dd>
          </div>
          <div>
            <dt>状态</dt>
            <dd :class="member.status === 'ACTIVE' ? 'member-status--active' : 'member-status--disabled'">
              {{ member.status === 'ACTIVE' ? '有效' : '已停用' }}
            </dd>
          </div>
        </dl>
        <div v-if="canManage && member.status === 'ACTIVE'" class="member-card__actions">
          <button
            class="team-button team-button--secondary"
            type="button"
            @click="openUnitDialog(member, $event)"
          >
            调整单位
          </button>
          <button
            class="team-button team-button--secondary"
            type="button"
            @click="openRoleDialog(member, $event)"
          >
            调整角色
          </button>
          <button
            v-if="member.memberType === 'EXTERNAL'"
            class="team-button team-button--danger"
            type="button"
            @click="openDisableDialog(member, $event)"
          >
            停用
          </button>
        </div>
      </li>
    </ul>

    <dialog
      ref="unitDialog"
      class="team-dialog"
      aria-labelledby="member-unit-dialog-title"
      @cancel="handleUnitCancel"
      @close="handleUnitDialogClose"
    >
      <form class="team-dialog__form" :aria-busy="unitState === 'submitting'" @submit.prevent="submitUnit">
        <header class="team-dialog__heading">
          <h2 id="member-unit-dialog-title">调整{{ editingMember?.displayName }}的单位</h2>
        </header>
        <div class="team-field">
          <label for="member-unit-select">项目单位</label>
          <select
            id="member-unit-select"
            ref="unitSelect"
            v-model="unitSelection"
            :disabled="unitState === 'submitting'"
            :aria-invalid="Boolean(unitError)"
            aria-describedby="member-unit-error"
          >
            <option value="">未设置</option>
            <option v-for="unit in activeUnits" :key="unit.unitId" :value="String(unit.unitId)">
              {{ unit.unitName }}
            </option>
          </select>
        </div>
        <p id="member-unit-error" class="team-feedback team-feedback--error" role="alert" aria-live="assertive">
          {{ unitError }}
        </p>
        <div class="team-dialog__actions">
          <button
            class="team-button team-button--secondary"
            type="button"
            :disabled="unitState === 'submitting'"
            @click="closeUnitDialog"
          >
            取消
          </button>
          <button class="team-button team-button--primary" type="submit" :disabled="unitState === 'submitting'">
            {{ unitState === 'submitting' ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
    </dialog>

    <dialog
      ref="roleDialog"
      class="team-dialog"
      aria-labelledby="member-role-dialog-title"
      @cancel="handleRoleCancel"
      @close="handleRoleDialogClose"
    >
      <form class="team-dialog__form" :aria-busy="roleState === 'submitting'" @submit.prevent="submitRoles">
        <header class="team-dialog__heading">
          <h2 id="member-role-dialog-title">调整{{ editingMember?.displayName }}的角色</h2>
        </header>
        <fieldset
          class="team-role-options"
          :disabled="roleState === 'submitting'"
          :aria-invalid="Boolean(roleError)"
          aria-describedby="member-role-error"
        >
          <legend>可配置角色</legend>
          <template v-for="role in assignableRoles" :key="role.roleId">
            <label :for="`member-role-${role.roleId}`">
              <input
                :id="`member-role-${role.roleId}`"
                v-model="selectedRoleIds"
                type="checkbox"
                :value="role.roleId"
              />
              <span>{{ role.roleName }}</span>
            </label>
          </template>
          <p v-if="assignableRoles.length === 0" class="team-field__hint">当前没有可分配角色。</p>
        </fieldset>
        <div class="team-field">
          <label for="member-role-reason">变更原因</label>
          <input
            id="member-role-reason"
            ref="roleReasonInput"
            v-model.trim="roleReason"
            type="text"
            maxlength="200"
            required
            :disabled="roleState === 'submitting'"
            :aria-invalid="Boolean(roleError)"
            aria-describedby="member-role-error"
          />
        </div>
        <p id="member-role-error" class="team-feedback team-feedback--error" role="alert" aria-live="assertive">
          {{ roleError }}
        </p>
        <div class="team-dialog__actions">
          <button
            class="team-button team-button--secondary"
            type="button"
            :disabled="roleState === 'submitting'"
            @click="closeRoleDialog"
          >
            取消
          </button>
          <button class="team-button team-button--primary" type="submit" :disabled="roleState === 'submitting'">
            {{ roleState === 'submitting' ? '保存中…' : '保存' }}
          </button>
        </div>
      </form>
    </dialog>

    <dialog
      ref="disableDialog"
      class="team-dialog"
      role="alertdialog"
      aria-labelledby="member-disable-dialog-title"
      aria-describedby="member-disable-description member-disable-error"
      @cancel="handleDisableCancel"
      @close="handleDisableDialogClose"
    >
      <form class="team-dialog__form" :aria-busy="disableState === 'submitting'" @submit.prevent="submitDisable">
        <header class="team-dialog__heading">
          <h2 id="member-disable-dialog-title">停用{{ editingMember?.displayName }}</h2>
          <p id="member-disable-description">停用后，该外部成员将无法继续进入当前项目。</p>
        </header>
        <div class="team-field">
          <label for="member-disable-reason">变更原因</label>
          <input
            id="member-disable-reason"
            ref="disableReasonInput"
            v-model.trim="disableReason"
            type="text"
            maxlength="200"
            required
            :disabled="disableState === 'submitting'"
            :aria-invalid="Boolean(disableError)"
            aria-describedby="member-disable-error"
          />
        </div>
        <p id="member-disable-error" class="team-feedback team-feedback--error" role="alert" aria-live="assertive">
          {{ disableError }}
        </p>
        <div class="team-dialog__actions">
          <button
            class="team-button team-button--secondary"
            type="button"
            :disabled="disableState === 'submitting'"
            @click="closeDisableDialog"
          >
            取消
          </button>
          <button class="team-button team-button--danger" type="submit" :disabled="disableState === 'submitting'">
            {{ disableState === 'submitting' ? '停用中…' : '确认停用' }}
          </button>
        </div>
      </form>
    </dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  disableProjectMember,
  listProjectMembers,
  listProjectRoles,
  listProjectUnits,
  replaceProjectMemberRoles,
  updateProjectMemberUnit
} from '@/api/team';
import { isExternallyAssignableRole } from '@/lib/project-roles';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectMember,
  CollaborationProjectRole,
  CollaborationProjectUnit
} from '@/types/collaboration';

import { captureActionTarget, isActionLocked, selectFocusTarget } from './team-action-state';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  canManage: boolean;
}>();

const emit = defineEmits<{
  'open-invitations': [];
  'request-error': [error: unknown];
}>();

const state = ref<'loading' | 'ready' | 'error'>('loading');
const members = ref<CollaborationProjectMember[]>([]);
const roles = ref<CollaborationProjectRole[]>([]);
const units = ref<CollaborationProjectUnit[]>([]);
const errorMessage = ref('');
const actionMessage = ref('');
const panelHeading = ref<HTMLElement | null>(null);
const unitDialog = ref<HTMLDialogElement | null>(null);
const unitSelect = ref<HTMLSelectElement | null>(null);
const unitDialogTrigger = ref<HTMLElement | null>(null);
const editingMember = ref<CollaborationProjectMember | null>(null);
const unitSelection = ref('');
const unitState = ref<'idle' | 'submitting'>('idle');
const unitError = ref('');
const roleDialog = ref<HTMLDialogElement | null>(null);
const roleReasonInput = ref<HTMLInputElement | null>(null);
const roleDialogTrigger = ref<HTMLElement | null>(null);
const selectedRoleIds = ref<number[]>([]);
const roleReason = ref('');
const roleState = ref<'idle' | 'submitting'>('idle');
const roleError = ref('');
const disableDialog = ref<HTMLDialogElement | null>(null);
const disableReasonInput = ref<HTMLInputElement | null>(null);
const disableDialogTrigger = ref<HTMLElement | null>(null);
const disableReason = ref('');
const disableState = ref<'idle' | 'submitting'>('idle');
const disableError = ref('');
const activeUnits = computed(() => units.value.filter((unit) => unit.status === 'ACTIVE'));
const assignableRoles = computed(() => roles.value.filter((role) => {
  const isActiveNonOwner = role.status === 'ACTIVE'
    && role.roleCode.toUpperCase() !== 'PROJECT_OWNER';
  if (!isActiveNonOwner) return false;
  return editingMember.value?.memberType !== 'EXTERNAL' || isExternallyAssignableRole(role);
}));

onMounted(loadMembers);

async function loadMembers(): Promise<void> {
  state.value = 'loading';
  errorMessage.value = '';
  actionMessage.value = '';
  try {
    const [nextMembers, nextRoles, nextUnits] = await Promise.all([
      listProjectMembers(props.workspace),
      listProjectRoles(props.workspace),
      listProjectUnits(props.workspace)
    ]);
    members.value = nextMembers;
    roles.value = nextRoles;
    units.value = nextUnits;
    state.value = 'ready';
  } catch (error) {
    state.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function openUnitDialog(member: CollaborationProjectMember, event: MouseEvent): Promise<void> {
  if (!props.canManage || member.status !== 'ACTIVE') return;
  editingMember.value = member;
  unitSelection.value = member.unitId === null ? '' : String(member.unitId);
  unitError.value = '';
  unitState.value = 'idle';
  unitDialogTrigger.value = event.currentTarget as HTMLElement;
  unitDialog.value?.showModal();
  await nextTick();
  unitSelect.value?.focus();
}

function closeUnitDialog(): void {
  if (isActionLocked(unitState.value)) return;
  unitDialog.value?.close();
}

function completeUnitDialog(): void {
  unitDialog.value?.close();
}

function handleUnitCancel(event: Event): void {
  if (isActionLocked(unitState.value)) event.preventDefault();
}

function handleUnitDialogClose(): void {
  const trigger = unitDialogTrigger.value;
  editingMember.value = null;
  unitSelection.value = '';
  unitError.value = '';
  unitState.value = 'idle';
  unitDialogTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitUnit(): Promise<void> {
  if (!editingMember.value || !props.canManage) return;
  const selectedUnitId = Number(unitSelection.value);
  const unitId = Number.isSafeInteger(selectedUnitId) && selectedUnitId > 0 ? selectedUnitId : null;
  unitState.value = 'submitting';
  unitError.value = '';
  actionMessage.value = '';
  try {
    const updatedMember = await updateProjectMemberUnit(props.workspace,
      editingMember.value.memberId,
      { unitId }
    );
    replaceMember(updatedMember);
    actionMessage.value = '单位已更新。';
    completeUnitDialog();
  } catch (error) {
    unitState.value = 'idle';
    unitError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

function replaceMember(updatedMember: CollaborationProjectMember): void {
  members.value = members.value.map((member) =>
    member.memberId === updatedMember.memberId ? updatedMember : member
  );
}

async function openRoleDialog(member: CollaborationProjectMember, event: MouseEvent): Promise<void> {
  if (!props.canManage || member.status !== 'ACTIVE') return;
  editingMember.value = member;
  const configurableRoleIds = new Set(
    assignableRoles.value.map((role) => role.roleId)
  );
  selectedRoleIds.value = member.roleIds.filter((roleId) => configurableRoleIds.has(roleId));
  roleReason.value = '';
  roleError.value = '';
  roleState.value = 'idle';
  roleDialogTrigger.value = event.currentTarget as HTMLElement;
  roleDialog.value?.showModal();
  await nextTick();
  const firstRoleInput = roleDialog.value?.querySelector<HTMLInputElement>('input[type="checkbox"]');
  (firstRoleInput ?? roleReasonInput.value)?.focus();
}

function closeRoleDialog(): void {
  if (isActionLocked(roleState.value)) return;
  roleDialog.value?.close();
}

function completeRoleDialog(): void {
  roleDialog.value?.close();
}

function handleRoleCancel(event: Event): void {
  if (isActionLocked(roleState.value)) event.preventDefault();
}

function handleRoleDialogClose(): void {
  const trigger = roleDialogTrigger.value;
  editingMember.value = null;
  selectedRoleIds.value = [];
  roleReason.value = '';
  roleError.value = '';
  roleState.value = 'idle';
  roleDialogTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitRoles(): Promise<void> {
  if (!editingMember.value || !props.canManage) return;
  const changeReason = roleReason.value.trim();
  if (!changeReason) {
    roleError.value = '请填写变更原因。';
    roleReasonInput.value?.focus();
    return;
  }
  const hasProtectedOwner = roles.value.some((role) =>
    role.roleCode.toUpperCase() === 'PROJECT_OWNER'
      && editingMember.value?.roleIds.includes(role.roleId)
  );
  if (selectedRoleIds.value.length === 0 && !hasProtectedOwner) {
    roleError.value = '请至少选择一个角色。';
    return;
  }

  roleState.value = 'submitting';
  roleError.value = '';
  actionMessage.value = '';
  try {
    const updatedMember = await replaceProjectMemberRoles(props.workspace,
      editingMember.value.memberId,
      {
        roleIds: [...selectedRoleIds.value],
        changeReason
      }
    );
    replaceMember(updatedMember);
    actionMessage.value = '角色已更新。';
    completeRoleDialog();
  } catch (error) {
    roleState.value = 'idle';
    roleError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function openDisableDialog(member: CollaborationProjectMember, event: MouseEvent): Promise<void> {
  if (
    isActionLocked(disableState.value)
    || !props.canManage
    || member.memberType !== 'EXTERNAL'
    || member.status !== 'ACTIVE'
  ) return;
  editingMember.value = member;
  disableReason.value = '';
  disableError.value = '';
  disableState.value = 'idle';
  disableDialogTrigger.value = event.currentTarget as HTMLElement;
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
  if (isActionLocked(disableState.value)) {
    event.preventDefault();
  }
}

function handleDisableDialogClose(): void {
  const trigger = disableDialogTrigger.value;
  editingMember.value = null;
  disableReason.value = '';
  disableError.value = '';
  disableState.value = 'idle';
  disableDialogTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitDisable(): Promise<void> {
  if (
    !editingMember.value
    || editingMember.value.memberType !== 'EXTERNAL'
    || !props.canManage
    || isActionLocked(disableState.value)
  ) return;
  const changeReason = disableReason.value.trim();
  if (!changeReason) {
    disableError.value = '请填写变更原因。';
    disableReasonInput.value?.focus();
    return;
  }
  const targetMember = captureActionTarget(editingMember.value.memberId, editingMember.value);

  disableState.value = 'submitting';
  disableError.value = '';
  actionMessage.value = '';
  try {
    await disableProjectMember(props.workspace,
      targetMember.id,
      { changeReason }
    );
    replaceMember({
      ...targetMember.snapshot,
      status: 'DISABLED',
      authVersion: targetMember.snapshot.authVersion + 1
    });
    actionMessage.value = '外部成员已停用。';
    completeDisableDialog();
  } catch (error) {
    disableState.value = 'idle';
    disableError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}
</script>

<style scoped>
.team-panel {
  min-width: 0;
}

.team-panel__heading {
  align-items: center;
  display: flex;
  gap: 16px;
  justify-content: space-between;
  margin-bottom: 18px;
}

.team-panel__heading h2,
.team-state h3 {
  margin: 0;
}

.team-panel__heading h2 {
  font-size: 20px;
}

.team-panel__count {
  color: var(--zy-muted);
  font-size: 13px;
  margin: 6px 0 0;
}

.team-button {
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

.team-button--primary {
  background: var(--zy-blue);
  border: 1px solid var(--zy-blue);
  color: var(--zy-surface);
}

.team-button--secondary {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  color: var(--zy-ink);
}

.team-button--danger {
  background: var(--zy-surface);
  border: 1px solid var(--zy-danger);
  color: var(--zy-danger);
}

.member-list {
  display: grid;
  gap: 10px;
  list-style: none;
  margin: 0;
  padding: 0;
}

.member-card {
  align-items: center;
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  display: grid;
  gap: 24px;
  grid-template-columns: minmax(150px, 0.7fr) minmax(0, 1.8fr) auto;
  padding: 16px 18px;
}

.member-card__actions {
  display: flex;
  gap: 8px;
}

.member-card__identity {
  align-items: center;
  display: flex;
  gap: 8px;
  min-width: 0;
}

.member-card__identity strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.member-card__source {
  background: var(--zy-blue-soft);
  border-radius: 999px;
  color: var(--zy-blue-dark);
  flex: 0 0 auto;
  font-size: 12px;
  padding: 3px 8px;
}

.member-card__details {
  display: grid;
  gap: 16px;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin: 0;
}

.member-card__details div {
  min-width: 0;
}

.member-card__details dt {
  color: var(--zy-muted);
  font-size: 12px;
  margin-bottom: 4px;
}

.member-card__details dd {
  font-size: 14px;
  margin: 0;
  overflow-wrap: anywhere;
}

.member-status--active {
  color: var(--zy-success);
}

.member-status--disabled {
  color: var(--zy-muted);
}

.member-card--skeleton span {
  background: #e8eef6;
  border-radius: 6px;
  display: block;
  height: 16px;
}

.member-card--skeleton span:nth-child(2) {
  width: 78%;
}

.member-card--skeleton span:nth-child(3) {
  width: 58%;
}

.team-state {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  padding: 28px;
}

.team-state p {
  color: var(--zy-muted);
  line-height: 1.6;
  margin: 8px 0 18px;
}

.team-feedback {
  font-size: 13px;
  line-height: 1.5;
  margin: 0 0 14px;
  min-height: 20px;
}

.team-feedback--success {
  color: var(--zy-success);
}

.team-feedback--error {
  color: var(--zy-danger);
}

.team-dialog {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  box-shadow: 0 14px 36px rgba(15, 31, 53, 0.16);
  color: var(--zy-ink);
  max-width: min(460px, calc(100vw - 32px));
  padding: 0;
  width: 100%;
}

.team-dialog::backdrop {
  background: rgba(15, 31, 53, 0.46);
}

.team-dialog__form {
  display: grid;
  gap: 18px;
  padding: 24px;
}

.team-dialog__heading h2 {
  font-size: 20px;
  margin: 0;
}

.team-dialog__heading p {
  color: var(--zy-muted);
  line-height: 1.55;
  margin: 8px 0 0;
}

.team-field {
  display: grid;
  gap: 7px;
}

.team-field label {
  font-size: 13px;
  font-weight: 650;
}

.team-field input,
.team-field select {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line-strong);
  border-radius: 8px;
  color: var(--zy-ink);
  min-height: 44px;
  padding: 10px 12px;
  width: 100%;
}

.team-role-options {
  border: 1px solid var(--zy-line);
  border-radius: 8px;
  display: grid;
  gap: 8px;
  margin: 0;
  max-height: 240px;
  overflow-y: auto;
  padding: 12px;
}

.team-role-options legend {
  font-size: 13px;
  font-weight: 650;
  padding: 0 4px;
}

.team-role-options label {
  align-items: center;
  cursor: pointer;
  display: flex;
  gap: 9px;
  min-height: 44px;
}

.team-role-options input {
  accent-color: var(--zy-blue);
  min-height: 18px;
  width: 18px;
}

.team-field__hint {
  color: var(--zy-muted);
  font-size: 13px;
  margin: 0;
}

.team-dialog__actions {
  display: flex;
  gap: 10px;
  justify-content: flex-end;
}

@media (max-width: 760px) {
  .member-card {
    align-items: start;
    gap: 14px;
    grid-template-columns: 1fr;
  }

  .member-card__details {
    grid-template-columns: 1fr;
  }

  .member-card__actions {
    flex-wrap: wrap;
  }
}
</style>
