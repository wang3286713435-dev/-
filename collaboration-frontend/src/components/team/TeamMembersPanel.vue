<template>
  <section
    id="team-panel-members"
    class="team-panel"
    role="tabpanel"
    aria-labelledby="team-tab-members"
    :aria-busy="state === 'loading'"
  >
    <header class="team-panel__heading">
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

    <div v-if="state === 'ready' && members.length > 0" class="member-directory-filters">
      <div class="member-directory-search">
        <label for="member-directory-search">搜索员工</label>
        <input
          id="member-directory-search"
          v-model="searchQuery"
          type="search"
          autocomplete="off"
          placeholder="搜索姓名、单位、角色或状态"
        />
      </div>
      <label v-if="unitFilterOptions.length > 0" class="member-filter-select">
        <span>单位</span>
        <select v-model="selectedUnit" aria-label="按单位筛选">
          <option value="">全部单位</option>
          <option v-for="unit in unitFilterOptions" :key="unit" :value="unit">{{ unit }}</option>
        </select>
      </label>
      <label v-if="roleFilterOptions.length > 0" class="member-filter-select">
        <span>角色</span>
        <select v-model="selectedRole" aria-label="按角色筛选">
          <option value="">全部角色</option>
          <option v-for="role in roleFilterOptions" :key="role" :value="role">{{ role }}</option>
        </select>
      </label>
    </div>

    <p
      v-if="state === 'ready' && members.length > 0"
      class="sr-only"
      role="status"
      aria-live="polite"
      aria-atomic="true"
    >
      {{ directoryResultAnnouncement }}
    </p>

    <ul v-if="state === 'loading'" class="member-list member-list--loading" role="status" aria-live="polite">
      <li v-for="index in 3" :key="index" class="member-card member-card--skeleton" aria-hidden="true">
        <span /><span /><span />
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
      <p>请联系项目负责人维护成员。</p>
      <button class="team-button team-button--secondary" type="button" @click="loadMembers">重新加载</button>
    </div>

    <div v-else-if="visibleMembers.length === 0" class="team-state">
      <h3>未找到匹配员工</h3>
      <p>请调整姓名、单位、角色或筛选条件。</p>
      <button class="team-button team-button--secondary" type="button" @click="clearFilters">清除筛选</button>
    </div>

    <ul v-else class="member-list" aria-label="当前项目成员">
      <li v-for="member in visibleMembers" :key="member.memberId" class="member-card">
        <button
          class="member-card__primary"
          :class="{ 'member-card__primary--available': memberDirectoryAction(member).canStartDirectConversation }"
          type="button"
          :disabled="!memberDirectoryAction(member).canStartDirectConversation && !memberDirectoryAction(member).opensProfile"
          :aria-busy="isDirectActionBusy(member)"
          :aria-describedby="`member-action-${member.memberId}`"
          @click="activateMember(member, $event)"
        >
          <span class="member-card__identity">
            <strong>{{ member.displayName }}</strong>
            <span class="member-card__source">
              {{ member.memberType === 'INTERNAL' ? '内部' : '外部' }}
            </span>
          </span>
          <span class="member-card__details">
            <span>
              <b>项目单位</b>
              <span>{{ member.unitName || '未设置' }}</span>
            </span>
            <span>
              <b>协同角色</b>
              <span>{{ member.roleNames.join('、') || '未分配' }}</span>
            </span>
            <span>
              <b>状态</b>
              <span :class="member.status === 'ACTIVE' ? 'member-status--active' : 'member-status--disabled'">
                {{ member.status === 'ACTIVE' ? '有效' : '已停用' }}
              </span>
            </span>
          </span>
          <span
            :id="`member-action-${member.memberId}`"
            class="member-card__direct-action"
            :class="{
              'member-card__direct-action--error':
                member.directConversationTargetId && directActionState.errorTarget === member.directConversationTargetId
            }"
          >
            <span v-if="isDirectActionBusy(member)" role="status" aria-live="polite">正在打开对话…</span>
            <span v-else-if="hasDirectActionError(member)" role="alert" aria-live="assertive">
              {{ directActionState.errorMessage }}
              <span v-if="directActionState.retryable">，点击重试</span>
            </span>
            <template v-else>{{ memberDirectoryAction(member).label }}</template>
          </span>
        </button>

        <div v-if="memberDirectoryAction(member).canStartDirectConversation" class="member-card__footer">
          <button
            class="team-button team-button--primary"
            type="button"
            :disabled="directActionState.busyTarget === member.directConversationTargetId"
            :aria-busy="isDirectActionBusy(member)"
            @click="activateMember(member, $event)"
          >
            发消息
          </button>
        </div>
      </li>
    </ul>

    <dialog
      ref="profileDialog"
      class="team-dialog member-profile-dialog"
      aria-labelledby="member-profile-dialog-title"
      @close="handleProfileDialogClose"
    >
      <div class="team-dialog__form">
        <header class="team-dialog__heading">
          <h2 id="member-profile-dialog-title">项目成员资料</h2>
          <p>{{ profileMember?.displayName }}</p>
        </header>
        <dl class="member-profile">
          <div><dt>项目单位</dt><dd>{{ profileMember?.unitName || '未设置' }}</dd></div>
          <div><dt>协同角色</dt><dd>{{ profileMember?.roleNames.join('、') || '未分配' }}</dd></div>
          <div><dt>状态</dt><dd>{{ profileMember?.status === 'ACTIVE' ? '有效' : '已停用' }}</dd></div>
        </dl>
        <div class="team-dialog__actions">
          <button
            ref="profileCloseButton"
            class="team-button team-button--primary"
            type="button"
            @click="profileDialog?.close()"
          >
            关闭
          </button>
        </div>
      </div>
    </dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import { listProjectMembers } from '@/api/team';
import type { DirectConversationControllerState } from '@/domain/member-direct-conversation-controller';
import {
  filterProjectMembers,
  memberDirectoryAction
} from '@/domain/member-directory-state';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectMember
} from '@/types/collaboration';

const props = withDefaults(defineProps<{
  workspace: ActiveCollaborationWorkspace;
  directActionState?: DirectConversationControllerState;
}>(), {
  directActionState: () => ({
    busyTarget: null,
    errorTarget: null,
    errorMessage: '',
    retryable: false
  })
});

const emit = defineEmits<{
  'start-direct': [member: CollaborationProjectMember];
  'request-error': [error: unknown];
}>();

const state = ref<'loading' | 'ready' | 'error'>('loading');
const members = ref<CollaborationProjectMember[]>([]);
const errorMessage = ref('');
const searchQuery = ref('');
const selectedUnit = ref('');
const selectedRole = ref('');
const profileDialog = ref<HTMLDialogElement | null>(null);
const profileCloseButton = ref<HTMLButtonElement | null>(null);
const profileMember = ref<CollaborationProjectMember | null>(null);
let profileTrigger: HTMLElement | null = null;
let loadVersion = 0;
let activeController: AbortController | null = null;

const unitFilterOptions = computed(() =>
  Array.from(new Set(members.value.map((m) => m.unitName).filter((v): v is string => Boolean(v)))).sort()
);
const roleFilterOptions = computed(() =>
  Array.from(new Set(members.value.flatMap((m) => m.roleNames).filter(Boolean))).sort()
);

const visibleMembers = computed(() => {
  const searched = filterProjectMembers(members.value, searchQuery.value);
  return searched.filter((member) => {
    if (selectedUnit.value && member.unitName !== selectedUnit.value) return false;
    if (selectedRole.value && !member.roleNames.includes(selectedRole.value)) return false;
    return true;
  });
});

const directoryResultAnnouncement = computed(() =>
  visibleMembers.value.length === members.value.length
    ? `共 ${members.value.length} 名项目成员`
    : `已筛选出 ${visibleMembers.value.length} 名项目成员`
);

watch(
  () => [props.workspace.projectId, props.workspace.expiresAt],
  () => {
    void loadMembers();
  },
  { immediate: true }
);

onUnmounted(() => {
  loadVersion += 1;
  activeController?.abort();
  activeController = null;
});

async function loadMembers(): Promise<void> {
  const version = ++loadVersion;
  activeController?.abort();
  const controller = new AbortController();
  activeController = controller;
  state.value = 'loading';
  errorMessage.value = '';
  try {
    const loaded = await listProjectMembers(props.workspace, { signal: controller.signal });
    if (version !== loadVersion || controller.signal.aborted) return;
    members.value = loaded;
    state.value = 'ready';
  } catch (error) {
    if (version !== loadVersion || controller.signal.aborted) return;
    errorMessage.value = friendlyCollaborationError(error);
    state.value = 'error';
    emit('request-error', error);
  }
}

function clearFilters(): void {
  searchQuery.value = '';
  selectedUnit.value = '';
  selectedRole.value = '';
}

function isDirectActionBusy(member: CollaborationProjectMember): boolean {
  return Boolean(
    member.directConversationTargetId
    && props.directActionState.busyTarget === member.directConversationTargetId
  );
}

function hasDirectActionError(member: CollaborationProjectMember): boolean {
  return Boolean(
    member.directConversationTargetId
    && props.directActionState.errorTarget === member.directConversationTargetId
  );
}

function activateMember(member: CollaborationProjectMember, event: MouseEvent): void {
  const action = memberDirectoryAction(member);
  if (action.canStartDirectConversation) {
    emit('start-direct', member);
    return;
  }
  if (!action.opensProfile) return;
  profileTrigger = (event.currentTarget as HTMLElement | null) ?? null;
  profileMember.value = member;
  if (profileDialog.value && !profileDialog.value.open) {
    profileDialog.value.showModal();
  }
  void nextTick(() => profileCloseButton.value?.focus());
}

function handleProfileDialogClose(): void {
  profileMember.value = null;
  const trigger = profileTrigger;
  profileTrigger = null;
  if (trigger?.isConnected) trigger.focus();
}
</script>

<style scoped>
.team-panel { display: grid; gap: 18px; }
.team-panel__heading { align-items: center; display: flex; gap: 12px; justify-content: space-between; }
.team-panel__heading h2 { font-size: 18px; margin: 0; }
.team-panel__count { color: var(--zy-muted); font-size: 13px; margin: 4px 0 0; }
.member-directory-filters { align-items: end; display: flex; flex-wrap: wrap; gap: 12px; }
.member-directory-search { display: grid; flex: 1 1 240px; gap: 6px; }
.member-directory-search label, .member-filter-select span { color: var(--zy-muted); font-size: 13px; font-weight: 600; }
.member-directory-search input, .member-filter-select select {
  background: var(--zy-surface); border: 1px solid var(--zy-line-strong); border-radius: 8px;
  color: var(--zy-ink); font: inherit; min-height: 44px; padding: 8px 12px;
}
.member-filter-select { display: grid; gap: 6px; min-width: 140px; }
.member-list { display: grid; gap: 12px; list-style: none; margin: 0; padding: 0; }
.member-card {
  background: var(--zy-surface); border: 1px solid var(--zy-line); border-radius: 10px;
  display: grid; gap: 10px; padding: 14px 16px;
}
.member-card--skeleton { gap: 10px; }
.member-card--skeleton span { background: #e8eef6; border-radius: 6px; display: block; height: 18px; }
.member-card__primary {
  background: transparent; border: 0; color: inherit; cursor: pointer; display: grid;
  font: inherit; gap: 10px; padding: 0; text-align: left; width: 100%;
}
.member-card__identity { align-items: center; display: flex; flex-wrap: wrap; gap: 8px; }
.member-card__identity strong { font-size: 15px; }
.member-card__source {
  background: var(--zy-blue-soft); border-radius: 999px; color: var(--zy-blue-dark);
  font-size: 12px; font-weight: 600; padding: 2px 8px;
}
.member-card__details { display: flex; flex-wrap: wrap; gap: 10px 24px; font-size: 13px; }
.member-card__details > span { display: inline-flex; gap: 6px; }
.member-card__details b { color: var(--zy-muted); font-weight: 600; }
.member-status--active { color: #157347; font-weight: 600; }
.member-status--disabled { color: var(--zy-danger); font-weight: 600; }
.member-card__direct-action { color: var(--zy-muted); font-size: 13px; }
.member-card__direct-action--error { color: var(--zy-danger); }
.member-card__footer { display: flex; justify-content: flex-end; }
.team-button {
  border: 1px solid var(--zy-line-strong); border-radius: 8px; cursor: pointer; font: inherit;
  font-size: 14px; font-weight: 600; min-height: 40px; padding: 0 14px;
}
.team-button--primary { background: var(--zy-blue); border-color: var(--zy-blue); color: #fff; }
.team-button--secondary { background: var(--zy-surface); color: var(--zy-ink); }
.team-state { display: grid; gap: 8px; justify-items: start; padding: 16px 0; }
.team-state h3, .team-state p { margin: 0; }
.team-state p { color: var(--zy-muted); font-size: 14px; }
.team-dialog { border: 1px solid var(--zy-line-strong); border-radius: 12px; max-width: 420px; padding: 20px; width: calc(100% - 24px); }
.team-dialog__form { display: grid; gap: 16px; }
.team-dialog__heading h2 { font-size: 18px; margin: 0; }
.team-dialog__heading p { color: var(--zy-muted); margin: 4px 0 0; }
.member-profile { display: grid; gap: 10px; margin: 0; }
.member-profile > div { display: flex; justify-content: space-between; gap: 12px; }
.member-profile dt { color: var(--zy-muted); font-size: 13px; }
.member-profile dd { font-size: 14px; font-weight: 600; margin: 0; }
.team-dialog__actions { display: flex; justify-content: flex-end; }
</style>
