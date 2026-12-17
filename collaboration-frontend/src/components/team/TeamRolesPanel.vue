<template>
  <section
    id="team-panel-roles"
    class="role-panel"
    role="tabpanel"
    aria-labelledby="team-tab-roles"
    :aria-busy="state === 'loading'"
  >
    <header class="role-panel__heading">
      <div>
        <h2>项目角色</h2>
        <p v-if="state === 'ready'"><span class="tabular-nums">{{ roles.length }}</span> 个</p>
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
      </div>
    </header>

    <ul v-if="state === 'loading'" class="role-list role-list--loading" role="status" aria-live="polite">
      <li v-for="index in 3" :key="index" class="role-card role-card--skeleton" aria-hidden="true">
        <span /><span />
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
      <p>请联系项目负责人维护角色。</p>
      <button class="role-button role-button--secondary" type="button" @click="loadRoles">重新加载</button>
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
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';

import { friendlyCollaborationError } from '@/api/collaboration';
import { listProjectRoles } from '@/api/team';
import { rolePermissionLabel } from '@/lib/team-catalog';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectRole
} from '@/types/collaboration';

const props = defineProps<{
  workspace: ActiveCollaborationWorkspace;
}>();

const emit = defineEmits<{
  'request-error': [error: unknown];
}>();

const state = ref<'loading' | 'ready' | 'error'>('loading');
const roles = ref<CollaborationProjectRole[]>([]);
const errorMessage = ref('');
let loadVersion = 0;

watch(
  () => [props.workspace.projectId, props.workspace.expiresAt],
  () => { void loadRoles(); },
  { immediate: true }
);

onUnmounted(() => { loadVersion += 1; });

async function loadRoles(): Promise<void> {
  const version = ++loadVersion;
  state.value = 'loading';
  errorMessage.value = '';
  try {
    const loaded = await listProjectRoles(props.workspace);
    if (version !== loadVersion) return;
    roles.value = loaded;
    state.value = 'ready';
  } catch (error) {
    if (version !== loadVersion) return;
    errorMessage.value = friendlyCollaborationError(error);
    state.value = 'error';
    emit('request-error', error);
  }
}
</script>

<style scoped>
.role-panel { display: grid; gap: 16px; }
.role-panel__heading { align-items: center; display: flex; gap: 12px; justify-content: space-between; }
.role-panel__heading h2 { font-size: 18px; margin: 0; }
.role-panel__heading p { color: var(--zy-muted); font-size: 13px; margin: 4px 0 0; }
.role-list { display: grid; gap: 12px; list-style: none; margin: 0; padding: 0; }
.role-card {
  background: var(--zy-surface); border: 1px solid var(--zy-line); border-radius: 10px;
  display: grid; gap: 10px; padding: 14px 16px;
}
.role-card--skeleton span { background: #e8eef6; border-radius: 6px; display: block; height: 18px; }
.role-card__identity { align-items: center; display: flex; justify-content: space-between; gap: 12px; }
.role-card__identity > div { align-items: center; display: flex; gap: 8px; }
.role-card__identity > div span { color: var(--zy-muted); font-size: 12px; }
.role-status--active { color: #157347; font-size: 13px; font-weight: 600; }
.role-status--disabled { color: var(--zy-danger); font-size: 13px; font-weight: 600; }
.role-card__description { color: var(--zy-muted); font-size: 13px; margin: 0; }
.role-permission-list { display: flex; flex-wrap: wrap; gap: 6px; list-style: none; margin: 0; padding: 0; }
.role-permission-list li {
  background: var(--zy-surface-subtle, #f4f6f9); border-radius: 6px; color: var(--zy-muted);
  font-size: 12px; padding: 3px 8px;
}
.role-button {
  border: 1px solid var(--zy-line-strong); border-radius: 8px; cursor: pointer; font: inherit;
  font-size: 14px; font-weight: 600; min-height: 40px; padding: 0 14px;
}
.role-button--primary { background: var(--zy-blue); border-color: var(--zy-blue); color: #fff; }
.role-button--secondary { background: var(--zy-surface); color: var(--zy-ink); }
.role-state { display: grid; gap: 8px; justify-items: start; padding: 16px 0; }
.role-state h3, .role-state p { margin: 0; }
.role-state p { color: var(--zy-muted); font-size: 14px; }
</style>
