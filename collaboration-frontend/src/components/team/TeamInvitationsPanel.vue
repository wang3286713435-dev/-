<template>
  <section
    v-if="canManage"
    id="team-panel-invitations"
    class="invitation-panel"
    role="tabpanel"
    aria-labelledby="team-tab-invitations"
    :aria-busy="state === 'loading'"
  >
    <header ref="panelHeading" class="invitation-panel__heading" tabindex="-1">
      <div>
        <h2>外部邀请</h2>
        <p v-if="state === 'ready'">
          <span class="tabular-nums">{{ invitations.length }}</span> 条
        </p>
      </div>
      <div class="invitation-panel__actions">
        <button
          class="invitation-button invitation-button--secondary"
          type="button"
          :disabled="state === 'loading'"
          @click="loadInvitations"
        >
          刷新
        </button>
        <button
          class="invitation-button invitation-button--primary"
          type="button"
          :disabled="state === 'loading' || invitableRoles.length === 0"
          :aria-describedby="invitableRoles.length === 0 ? 'invitation-role-unavailable' : undefined"
          @click="openCreateDialog"
        >
          新建邀请
        </button>
      </div>
    </header>
    <p
      v-if="state === 'ready' && invitableRoles.length === 0"
      id="invitation-role-unavailable"
      class="invitation-feedback invitation-feedback--error"
      role="alert"
    >
      当前项目还没有可分配给外部成员的角色。
    </p>
    <p v-if="actionMessage" class="invitation-feedback invitation-feedback--success" role="status" aria-live="polite">
      {{ actionMessage }}
    </p>

    <ul
      v-if="state === 'loading'"
      class="invitation-list invitation-list--loading"
      role="status"
      aria-live="polite"
    >
      <li v-for="index in 3" :key="index" class="invitation-card invitation-card--skeleton" aria-hidden="true">
        <span />
        <span />
      </li>
      <li class="sr-only">正在读取外部邀请…</li>
    </ul>

    <div v-else-if="state === 'error'" class="invitation-state" role="alert">
      <h3>邀请信息加载失败</h3>
      <p>{{ errorMessage }}</p>
      <button class="invitation-button invitation-button--primary" type="button" @click="loadInvitations">
        重新加载
      </button>
    </div>

    <div v-else-if="invitations.length === 0" class="invitation-state">
      <h3>暂无外部邀请</h3>
      <p>可向当前项目的外部参建人员发起邀请。</p>
      <button
        class="invitation-button invitation-button--primary"
        type="button"
        :disabled="invitableRoles.length === 0"
        @click="openCreateDialog"
      >
        新建邀请
      </button>
    </div>

    <ul v-else class="invitation-list" aria-label="当前项目外部邀请">
      <li v-for="invitation in invitations" :key="invitation.invitationId" class="invitation-card">
        <div class="invitation-card__identity">
          <strong>{{ invitation.inviteeName }}</strong>
          <span>{{ invitation.phoneMasked }}</span>
        </div>
        <dl class="invitation-card__details">
          <div><dt>项目角色</dt><dd>{{ invitation.roleName }}</dd></div>
          <div><dt>参建单位</dt><dd>{{ invitation.unitName || '未指定' }}</dd></div>
          <div><dt>邀请状态</dt><dd>{{ invitationStatusLabel(invitation) }}</dd></div>
          <div><dt>到期时间</dt><dd class="tabular-nums">{{ formatDateTime(invitation.expiresAt) }}</dd></div>
        </dl>
        <div v-if="isWebInvitationRevocable(invitation)" class="invitation-card__actions">
          <button
            class="invitation-button invitation-button--danger"
            type="button"
            @click="openRevokeDialog(invitation, $event)"
          >
            撤销邀请
          </button>
        </div>
      </li>
    </ul>

    <dialog
      ref="createDialog"
      class="invitation-dialog"
      aria-labelledby="invitation-dialog-title"
      @cancel="handleCreateCancel"
      @close="handleCreateDialogClose"
    >
      <div class="invitation-dialog__content" :aria-busy="createState === 'submitting'">
        <header class="invitation-dialog__heading">
          <h2 id="invitation-dialog-title">{{ invitationLink ? '一次性激活链接' : '新建外部邀请' }}</h2>
        </header>

        <form v-if="!invitationLink" class="invitation-form" @submit.prevent="submitInvitation">
          <div class="invitation-field">
            <label for="invitation-name">成员姓名</label>
            <input
              id="invitation-name"
              ref="inviteeNameInput"
              v-model.trim="formInviteeName"
              type="text"
              maxlength="128"
              autocomplete="name"
              required
              :disabled="createState === 'submitting'"
              :aria-invalid="Boolean(createError)"
              aria-describedby="invitation-create-error"
            />
          </div>
          <div class="invitation-field">
            <label for="invitation-phone">手机号</label>
            <input
              id="invitation-phone"
              v-model.trim="formPhoneNumber"
              type="tel"
              inputmode="numeric"
              autocomplete="tel"
              maxlength="11"
              required
              :disabled="createState === 'submitting'"
              :aria-invalid="Boolean(createError)"
              aria-describedby="invitation-phone-helper invitation-create-error"
            />
            <p id="invitation-phone-helper">手机号用于核对受邀人身份。</p>
          </div>
          <div class="invitation-field">
            <label for="invitation-unit">参建单位（可选）</label>
            <select
              id="invitation-unit"
              v-model="selectedUnitId"
              :disabled="createState === 'submitting'"
              :aria-invalid="Boolean(createError)"
              aria-describedby="invitation-create-error"
            >
              <option value="">未指定</option>
              <option v-for="unit in activeUnits" :key="unit.unitId" :value="String(unit.unitId)">
                {{ unit.unitName }}
              </option>
            </select>
          </div>
          <div class="invitation-field">
            <label for="invitation-role">项目角色</label>
            <select
              id="invitation-role"
              v-model="selectedRoleId"
              required
              :disabled="createState === 'submitting'"
              :aria-invalid="Boolean(createError)"
              aria-describedby="invitation-create-error"
            >
              <option value="" disabled>请选择</option>
              <option v-for="role in invitableRoles" :key="role.roleId" :value="String(role.roleId)">
                {{ role.roleName }}
              </option>
            </select>
          </div>
          <p
            id="invitation-create-error"
            class="invitation-feedback invitation-feedback--error"
            role="alert"
            aria-live="assertive"
          >
            {{ createError }}
          </p>
          <div class="invitation-dialog__actions">
            <button
              class="invitation-button invitation-button--secondary"
              type="button"
              :disabled="createState === 'submitting'"
              @click="closeCreateDialog"
            >
              取消
            </button>
            <button class="invitation-button invitation-button--primary" type="submit" :disabled="createState === 'submitting'">
              {{ createState === 'submitting' ? '生成中…' : '生成激活链接' }}
            </button>
          </div>
        </form>

        <div v-else class="invitation-disclosure" aria-live="polite">
          <p>这份明文链接只显示本次。关闭窗口或离开页面后无法再次查看。</p>
          <label for="invitation-activation-link">外部成员激活链接</label>
          <textarea
            id="invitation-activation-link"
            ref="activationLinkInput"
            :value="invitationLink"
            rows="4"
            readonly
            @focus="selectInvitationLink"
          />
          <p v-if="copyMessage" class="invitation-feedback invitation-feedback--success" role="status">
            {{ copyMessage }}
          </p>
          <p>有效期至：<span class="tabular-nums">{{ invitationExpiresAt }}</span></p>
          <div class="invitation-dialog__actions">
            <button class="invitation-button invitation-button--secondary" type="button" @click="closeCreateDialog">关闭并清除</button>
            <button class="invitation-button invitation-button--primary" type="button" @click="copyInvitationLink">复制链接</button>
          </div>
        </div>
      </div>
    </dialog>

    <dialog
      ref="revokeDialog"
      class="invitation-dialog"
      role="alertdialog"
      aria-labelledby="invitation-revoke-title"
      aria-describedby="invitation-revoke-description invitation-revoke-error"
      @cancel="handleRevokeCancel"
      @close="handleRevokeDialogClose"
    >
      <div class="invitation-dialog__content" :aria-busy="revokeState === 'submitting'">
        <header class="invitation-dialog__heading">
          <h2 id="invitation-revoke-title">撤销{{ revokingInvitation?.inviteeName }}的邀请</h2>
          <p id="invitation-revoke-description">撤销后，当前激活链接将立即失效。</p>
        </header>
        <p
          id="invitation-revoke-error"
          class="invitation-feedback invitation-feedback--error"
          role="alert"
          aria-live="assertive"
        >
          {{ revokeError }}
        </p>
        <div class="invitation-dialog__actions">
          <button
            ref="revokeCancelButton"
            class="invitation-button invitation-button--secondary"
            type="button"
            :disabled="revokeState === 'submitting'"
            @click="closeRevokeDialog"
          >
            取消
          </button>
          <button
            class="invitation-button invitation-button--danger"
            type="button"
            :disabled="revokeState === 'submitting'"
            @click="submitRevoke"
          >
            {{ revokeState === 'submitting' ? '撤销中…' : '确认撤销' }}
          </button>
        </div>
      </div>
    </dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import {
  createWebInvitation,
  listProjectRoles,
  listProjectUnits,
  listWebInvitations,
  revokeWebInvitation
} from '@/api/team';
import { isExternallyAssignableRole } from '@/lib/project-roles';
import {
  createInvitationActivationUrl,
  invitationStatusLabel,
  isWebInvitationRevocable
} from '@/lib/team-catalog';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectRole,
  CollaborationProjectUnit,
  CollaborationWebInvitation
} from '@/types/collaboration';

import { captureActionTarget, isActionLocked, selectFocusTarget } from './team-action-state';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
  canManage: boolean;
}>();

const emit = defineEmits<{
  'request-error': [error: unknown];
}>();

const state = ref<'idle' | 'loading' | 'ready' | 'error'>('idle');
const invitations = ref<CollaborationWebInvitation[]>([]);
const roles = ref<CollaborationProjectRole[]>([]);
const units = ref<CollaborationProjectUnit[]>([]);
const errorMessage = ref('');
const actionMessage = ref('');
const panelHeading = ref<HTMLElement | null>(null);
const createDialog = ref<HTMLDialogElement | null>(null);
const inviteeNameInput = ref<HTMLInputElement | null>(null);
const activationLinkInput = ref<HTMLTextAreaElement | null>(null);
const createTrigger = ref<HTMLElement | null>(null);
const formInviteeName = ref('');
const formPhoneNumber = ref('');
const selectedUnitId = ref('');
const selectedRoleId = ref('');
const createState = ref<'idle' | 'submitting'>('idle');
const createError = ref('');
const invitationLink = ref('');
const invitationExpiresAt = ref('');
const copyMessage = ref('');
const refreshAfterDisclosure = ref(false);
const revokeDialog = ref<HTMLDialogElement | null>(null);
const revokeCancelButton = ref<HTMLButtonElement | null>(null);
const revokeTrigger = ref<HTMLElement | null>(null);
const revokingInvitation = ref<CollaborationWebInvitation | null>(null);
const revokeState = ref<'idle' | 'submitting'>('idle');
const revokeError = ref('');
const invitableRoles = computed(() => roles.value.filter(isExternallyAssignableRole));
const activeUnits = computed(() => units.value.filter((unit) => unit.status === 'ACTIVE'));

onMounted(loadInvitations);
onBeforeUnmount(clearInvitationPlaintext);
watch(
  () => props.canManage,
  (canManage) => {
    if (!canManage) {
      clearInvitationPlaintext();
      if (createDialog.value?.open) createDialog.value?.close();
      if (revokeDialog.value?.open) revokeDialog.value?.close();
      invitations.value = [];
      roles.value = [];
      units.value = [];
      state.value = 'idle';
    } else if (state.value === 'idle') {
      void loadInvitations();
    }
  }
);

async function loadInvitations(): Promise<void> {
  if (!props.canManage) return;
  state.value = 'loading';
  errorMessage.value = '';
  actionMessage.value = '';
  try {
    const [nextInvitations, nextRoles, nextUnits] = await Promise.all([
      listWebInvitations(props.workspace),
      listProjectRoles(props.workspace),
      listProjectUnits(props.workspace)
    ]);
    if (!props.canManage) {
      state.value = 'idle';
      return;
    }
    invitations.value = nextInvitations;
    roles.value = nextRoles;
    units.value = nextUnits;
    state.value = 'ready';
  } catch (error) {
    if (!props.canManage) {
      state.value = 'idle';
      return;
    }
    state.value = 'error';
    errorMessage.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function openCreateDialog(event: MouseEvent): Promise<void> {
  if (!props.canManage || invitableRoles.value.length === 0 || isActionLocked(createState.value)) return;
  clearInvitationPlaintext();
  formInviteeName.value = '';
  formPhoneNumber.value = '';
  selectedUnitId.value = '';
  selectedRoleId.value = '';
  createError.value = '';
  createState.value = 'idle';
  refreshAfterDisclosure.value = false;
  createTrigger.value = event.currentTarget as HTMLElement;
  createDialog.value?.showModal();
  await nextTick();
  inviteeNameInput.value?.focus();
}

function closeCreateDialog(): void {
  if (isActionLocked(createState.value)) return;
  createDialog.value?.close();
}

function handleCreateCancel(event: Event): void {
  if (isActionLocked(createState.value)) event.preventDefault();
}

function handleCreateDialogClose(): void {
  const trigger = createTrigger.value;
  const shouldRefresh = refreshAfterDisclosure.value;
  clearInvitationPlaintext();
  formInviteeName.value = '';
  formPhoneNumber.value = '';
  selectedUnitId.value = '';
  selectedRoleId.value = '';
  createError.value = '';
  createState.value = 'idle';
  refreshAfterDisclosure.value = false;
  createTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
  if (shouldRefresh && props.canManage) void loadInvitations();
}

async function submitInvitation(): Promise<void> {
  if (!props.canManage || isActionLocked(createState.value)) return;
  const roleId = Number(selectedRoleId.value);
  const unitId = Number(selectedUnitId.value);
  const selectedRole = invitableRoles.value.find((role) => role.roleId === roleId);
  const selectedUnit = activeUnits.value.find((unit) => unit.unitId === unitId);
  const normalizedName = formInviteeName.value.trim();
  const normalizedPhone = formPhoneNumber.value.replace(/\s+/g, '');
  if (!normalizedName) {
    createError.value = '请填写成员姓名。';
    inviteeNameInput.value?.focus();
    return;
  }
  if (!/^1\d{10}$/.test(normalizedPhone)) {
    createError.value = '请填写 11 位有效手机号。';
    return;
  }
  if (!selectedRole) {
    createError.value = '请选择可用的项目角色。';
    return;
  }
  if (selectedUnitId.value && !selectedUnit) {
    createError.value = '请选择有效的参建单位。';
    return;
  }

  const inviteeName = normalizedName;
  const phoneNumber = normalizedPhone;
  createState.value = 'submitting';
  createError.value = '';
  actionMessage.value = '';
  try {
    const created = await createWebInvitation(props.workspace, {
      phoneNumber,
      inviteeName,
      roleId,
      ...(selectedUnit ? { unitId: selectedUnit.unitId } : {})
    });
    if (!props.canManage || !createDialog.value?.open) {
      clearInvitationPlaintext();
      createState.value = 'idle';
      return;
    }
    invitationLink.value = createInvitationActivationUrl(created.activationId, window.location.origin);
    invitationExpiresAt.value = formatDateTime(created.expiresAt);
    formPhoneNumber.value = '';
    createState.value = 'idle';
    refreshAfterDisclosure.value = true;
    await nextTick();
    activationLinkInput.value?.focus();
    activationLinkInput.value?.select();
  } catch (error) {
    createState.value = 'idle';
    createError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

async function copyInvitationLink(): Promise<void> {
  if (!invitationLink.value) return;
  try {
    await navigator.clipboard.writeText(invitationLink.value);
    copyMessage.value = '已复制。请通过已确认的联系方式发给受邀人。';
  } catch {
    copyMessage.value = '浏览器未允许自动复制，请手动选中上方链接。';
  }
}

function selectInvitationLink(event: FocusEvent): void {
  (event.currentTarget as HTMLTextAreaElement).select();
}

function clearInvitationPlaintext(): void {
  invitationLink.value = '';
  invitationExpiresAt.value = '';
  copyMessage.value = '';
}

async function openRevokeDialog(
  invitation: CollaborationWebInvitation,
  event: MouseEvent
): Promise<void> {
  if (
    !props.canManage
    || !isWebInvitationRevocable(invitation)
    || isActionLocked(revokeState.value)
  ) return;
  revokingInvitation.value = invitation;
  revokeError.value = '';
  revokeState.value = 'idle';
  revokeTrigger.value = event.currentTarget as HTMLElement;
  revokeDialog.value?.showModal();
  await nextTick();
  revokeCancelButton.value?.focus();
}

function closeRevokeDialog(): void {
  if (isActionLocked(revokeState.value)) return;
  revokeDialog.value?.close();
}

function completeRevokeDialog(): void {
  revokeDialog.value?.close();
}

function handleRevokeCancel(event: Event): void {
  if (isActionLocked(revokeState.value)) event.preventDefault();
}

function handleRevokeDialogClose(): void {
  const trigger = revokeTrigger.value;
  revokingInvitation.value = null;
  revokeError.value = '';
  revokeState.value = 'idle';
  revokeTrigger.value = null;
  void nextTick(() => selectFocusTarget(trigger, panelHeading.value)?.focus());
}

async function submitRevoke(): Promise<void> {
  if (!props.canManage || !revokingInvitation.value || isActionLocked(revokeState.value)) return;
  const targetInvitation = captureActionTarget(
    revokingInvitation.value.invitationId,
    revokingInvitation.value
  );
  revokeState.value = 'submitting';
  revokeError.value = '';
  actionMessage.value = '';
  try {
    await revokeWebInvitation(props.workspace, targetInvitation.id);
    invitations.value = invitations.value.map((invitation) =>
      invitation.invitationId === targetInvitation.id
        ? { ...targetInvitation.snapshot, status: 'REVOKED', revokedAt: new Date().toISOString() }
        : invitation
    );
    actionMessage.value = '邀请已撤销。';
    completeRevokeDialog();
  } catch (error) {
    revokeState.value = 'idle';
    revokeError.value = friendlyCollaborationError(error);
    emit('request-error', error);
  }
}

function formatDateTime(value: string): string {
  const date = new Date(value);
  return Number.isFinite(date.getTime())
    ? date.toLocaleString('zh-CN', { hour12: false })
    : '无法识别';
}
</script>

<style scoped>
.invitation-panel {
  min-width: 0;
}

.invitation-panel__heading,
.invitation-card__identity,
.invitation-panel__actions,
.invitation-dialog__actions {
  align-items: center;
  display: flex;
  justify-content: space-between;
  gap: 12px;
}

.invitation-panel__heading h2,
.invitation-panel__heading p,
.invitation-card__details dt,
.invitation-card__details dd {
  margin: 0;
}

.invitation-panel__heading h2 {
  font-size: 20px;
  text-wrap: balance;
}

.invitation-panel__heading p,
.invitation-card__identity span,
.invitation-card__details dt {
  color: var(--zy-muted);
}

.invitation-button {
  border-radius: 10px;
  cursor: pointer;
  font: inherit;
  font-weight: 700;
  min-height: 44px;
  padding: 9px 16px;
}

.invitation-button:disabled {
  cursor: not-allowed;
  opacity: 0.58;
}

.invitation-button--primary {
  background: var(--zy-blue);
  border: 1px solid var(--zy-blue);
  color: #fff;
}

.invitation-button--secondary {
  background: #fff;
  border: 1px solid var(--zy-line);
  color: var(--zy-ink);
}

.invitation-button--danger {
  background: #fff;
  border: 1px solid #dc2626;
  color: #b91c1c;
}

.invitation-feedback {
  margin: 12px 0 0;
}

.invitation-feedback--success {
  color: #047857;
}

.invitation-feedback--error {
  color: #b91c1c;
  min-height: 22px;
}

.invitation-list {
  display: grid;
  gap: 12px;
  list-style: none;
  margin: 18px 0 0;
  padding: 0;
}

.invitation-card {
  background: #fff;
  border: 1px solid var(--zy-line);
  border-radius: 14px;
  padding: 18px;
}

.invitation-card__identity strong {
  font-size: 16px;
}

.invitation-card__details {
  display: grid;
  gap: 12px;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  margin: 16px 0 0;
}

.invitation-card__details div {
  min-width: 0;
}

.invitation-card__details dt {
  font-size: 12px;
  margin-bottom: 4px;
}

.invitation-card__details dd {
  overflow-wrap: anywhere;
}

.invitation-card__actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

.invitation-state {
  border: 1px dashed var(--zy-line);
  border-radius: 14px;
  margin-top: 18px;
  padding: 28px;
  text-align: center;
}

.invitation-state h3,
.invitation-state p {
  margin: 0;
}

.invitation-state p {
  color: var(--zy-muted);
  margin: 8px auto 16px;
  text-wrap: pretty;
}

.invitation-card--skeleton span {
  background: var(--zy-surface);
  border-radius: 8px;
  display: block;
  height: 16px;
  width: 44%;
}

.invitation-card--skeleton span + span {
  margin-top: 12px;
  width: 72%;
}

.invitation-dialog {
  border: 0;
  border-radius: 16px;
  box-shadow: 0 20px 60px rgb(15 23 42 / 18%);
  color: var(--zy-ink);
  max-height: calc(100dvh - 32px);
  max-width: min(620px, calc(100vw - 32px));
  padding: 0;
  width: 100%;
}

.invitation-dialog::backdrop {
  background: rgb(15 23 42 / 42%);
}

.invitation-dialog__content,
.invitation-form,
.invitation-disclosure {
  display: grid;
  gap: 18px;
}

.invitation-dialog__content {
  max-height: calc(100dvh - 32px);
  overflow: auto;
  padding: 24px;
}

.invitation-dialog__heading h2,
.invitation-dialog__heading p,
.invitation-disclosure p {
  margin: 0;
}

.invitation-dialog__heading h2 {
  font-size: 20px;
  text-wrap: balance;
}

.invitation-dialog__heading p {
  color: var(--zy-muted);
  margin-top: 8px;
  text-wrap: pretty;
}

.invitation-field {
  display: grid;
  gap: 7px;
}

.invitation-field label,
.invitation-disclosure label {
  font-weight: 700;
}

.invitation-field input,
.invitation-field select,
.invitation-disclosure textarea {
  border: 1px solid var(--zy-line);
  border-radius: 10px;
  color: var(--zy-ink);
  font: inherit;
  min-height: 44px;
  padding: 9px 11px;
}

.invitation-field p,
.invitation-disclosure p {
  color: var(--zy-muted);
  margin: 0;
  text-wrap: pretty;
}

.invitation-disclosure textarea {
  min-height: 104px;
  resize: vertical;
}

.invitation-dialog__actions {
  justify-content: flex-end;
}

@media (max-width: 720px) {
  .invitation-card__details {
    grid-template-columns: 1fr 1fr;
  }
}

@media (max-width: 480px) {
  .invitation-panel__heading,
  .invitation-card__identity {
    align-items: stretch;
    flex-direction: column;
  }

  .invitation-card__details {
    grid-template-columns: 1fr;
  }

  .invitation-panel__actions,
  .invitation-dialog__actions {
    display: grid;
    grid-template-columns: 1fr 1fr;
  }
}
</style>
