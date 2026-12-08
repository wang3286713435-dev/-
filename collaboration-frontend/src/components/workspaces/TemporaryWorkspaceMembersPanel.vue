<template>
  <section class="temporary-workspace-members" :aria-labelledby="titleId" :aria-busy="busy">
    <header class="temporary-workspace-members__heading">
      <h2 ref="heading" :id="titleId" tabindex="-1">{{ workspaceName }} · 项目成员</h2>
      <button class="secondary-button" type="button" :disabled="state.mutatingUserId !== null" @click="closePanel">关闭成员面板</button>
    </header>
    <p v-if="state.loading" class="form-message" role="status">正在读取项目成员…</p>
    <p v-if="state.error" :id="errorId" class="form-message form-message--error" role="alert">{{ state.error.message }}</p>
    <button v-if="!state.ready && !state.loading" class="secondary-button" type="button" @click="loadMembers">重新加载成员</button>
    <template v-if="state.ready">
      <button v-if="canManage" class="secondary-button" type="button" :disabled="busy" :aria-expanded="inviteOpen" :aria-controls="searchId" @click="toggleInvite">{{ inviteOpen ? '收起添加成员' : '添加成员' }}</button>
      <form v-if="canManage && inviteOpen" :id="searchId" class="temporary-workspace-members__search" :aria-busy="state.searching" @submit.prevent="searchEmployees">
        <div class="field-group">
          <label :for="queryId">搜索公司员工</label>
          <input :id="queryId" v-model="query" type="search" maxlength="100" autocomplete="off" :disabled="busy" :aria-describedby="searchDescriptionIds" :aria-invalid="state.error?.code === 'INVALID_INPUT' ? 'true' : undefined" />
          <p :id="searchHelpId" class="field-helper">按姓名或账号查找，已添加的成员不会重复显示。</p>
        </div>
        <button class="secondary-button" type="submit" :disabled="busy">{{ state.searching ? '正在搜索…' : '搜索员工' }}</button>
        <p v-if="state.searching" class="form-message" role="status">正在查找公司员工…</p>
        <p v-else-if="searched && state.candidates.length === 0 && !state.error" class="form-message">没有可添加的匹配员工，请换一个关键词。</p>
        <ul v-else class="temporary-workspace-members__list" aria-label="可添加的员工">
          <li v-for="employee in state.candidates" :key="employee.userId">
            <span>{{ employee.displayName }}<small>员工 ID {{ employee.userId }}</small></span>
            <button class="secondary-button" type="button" :disabled="busy" :aria-label="`添加成员：${employee.displayName}（${employee.userId}）`" @click="assignEmployee(employee.userId)">添加</button>
          </li>
        </ul>
      </form>
      <p class="field-helper">已分配 {{ state.members.length }} 名成员</p>
      <p v-if="canManage" :id="membershipHelpId" class="field-helper">移除成员会使对方现有项目会话失效，不删除已上传文件。</p>
      <p v-if="state.members.length === 0" class="form-message">暂无已分配成员。</p>
      <ul v-else class="temporary-workspace-members__list" aria-label="已分配成员">
        <li v-for="member in state.members" :key="member.userId">
          <span>{{ member.displayName }}<small>员工 ID {{ member.userId }}</small></span>
          <button v-if="canManage" class="secondary-button" type="button" :disabled="busy" :aria-label="`移除成员：${member.displayName}（${member.userId}）`" :aria-describedby="membershipHelpId" @click="removeEmployee(member)">{{ state.mutatingUserId === member.userId ? '处理中…' : '移除' }}</button>
        </li>
      </ul>
      <p v-if="feedback" class="form-message form-message--success" role="status">{{ feedback }}</p>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, useId, watch } from 'vue';
import { createTemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import { createTemporaryWorkspaceMembersController } from './temporary-workspace-members-controller';
import type { TemporaryWorkspaceEmployee } from '@zhuoyu/platform-contracts';

const props = defineProps<{ projectId: number; workspaceName: string; canManage: boolean }>();
const emit = defineEmits<{ close: []; authRequired: [] }>();
const controller = createTemporaryWorkspaceMembersController(createTemporaryWorkspaceApi());
const state = reactive({ ...controller.state });
const heading = ref<HTMLElement | null>(null);
const titleId = `${useId()}-members-title`;
const searchId = `${titleId}-search`;
const queryId = `${titleId}-query`;
const searchHelpId = `${titleId}-search-help`;
const membershipHelpId = `${titleId}-membership-help`;
const errorId = `${titleId}-error`;
const searchDescriptionIds = computed(() => `${searchHelpId}${state.error ? ` ${errorId}` : ''}`);
const query = ref('');
const inviteOpen = ref(false);
const searched = ref(false);
const feedback = ref('');
const busy = computed(() => state.loading || state.mutatingUserId !== null);
let disposed = false;

watch(() => [props.projectId, props.canManage], () => { void loadMembers(); }, { immediate: true });
onMounted(() => { void nextTick(() => heading.value?.focus({ preventScroll: true })); });
onBeforeUnmount(() => { disposed = true; controller.dispose(); });

function syncState(): void {
  Object.assign(state, controller.state, {
    members: [...controller.state.members], candidates: [...controller.state.candidates]
  });
}

async function finish(request: Promise<boolean>): Promise<boolean> {
  syncState();
  const applied = await request;
  if (disposed || !applied) return false;
  syncState();
  if (state.error?.code === 'AUTH_REQUIRED') emit('authRequired');
  return state.error === null;
}

async function loadMembers(): Promise<void> {
  inviteOpen.value = false;
  searched.value = false;
  query.value = '';
  feedback.value = '';
  if (!disposed) await finish(controller.openProject(props.projectId, props.canManage));
}

async function toggleInvite(): Promise<void> {
  if (!props.canManage || disposed || busy.value || !state.ready) return;
  inviteOpen.value = !inviteOpen.value;
  query.value = '';
  searched.value = false;
  if (inviteOpen.value) await searchEmployees();
  else { controller.closeCandidates(); syncState(); }
}

async function searchEmployees(): Promise<void> {
  if (!props.canManage || disposed || busy.value || !inviteOpen.value) return;
  feedback.value = '';
  searched.value = true;
  await finish(controller.search(query.value));
}

async function assignEmployee(userId: number): Promise<void> {
  if (!props.canManage || disposed || busy.value || !inviteOpen.value) return;
  feedback.value = '';
  if (await finish(controller.assign(userId))) feedback.value = '成员已添加。';
}

async function removeEmployee(employee: TemporaryWorkspaceEmployee): Promise<void> {
  if (!props.canManage || disposed || busy.value) return;
  if (!window.confirm(`确认移除“${employee.displayName}”？对方现有项目会话将失效，不删除已上传文件。`)) return;
  feedback.value = '';
  if (await finish(controller.remove(employee.userId))) feedback.value = '成员已移除。';
}

function closePanel(): void {
  if (!disposed && state.mutatingUserId === null) emit('close');
}
</script>

<style scoped>
.temporary-workspace-members {
  background: var(--zy-surface);
  border: 1px solid var(--zy-line);
  border-radius: 12px;
  display: grid;
  gap: 16px;
  margin-bottom: 24px;
  padding: 24px;
}
.temporary-workspace-members__heading {
  align-items: center;
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  justify-content: space-between;
}
.temporary-workspace-members h2 { flex: 1 1 14rem; font-size: 18px; line-height: 1.35; margin: 0; min-width: 0; overflow-wrap: anywhere; }
.temporary-workspace-members__list { list-style: none; margin: 0; padding: 0; }
.temporary-workspace-members__list li { align-items: center; border-bottom: 1px solid var(--zy-line); display: flex; gap: 12px; justify-content: space-between; padding: 12px 0; }
.temporary-workspace-members__list small { color: var(--zy-muted); display: block; font-size: 12px; margin-top: 4px; }
.temporary-workspace-members__list li > span { min-width: 0; overflow-wrap: anywhere; }
.temporary-workspace-members__list button { flex-shrink: 0; }
.temporary-workspace-members__search { border-bottom: 1px solid var(--zy-line); border-top: 1px solid var(--zy-line); display: grid; gap: 12px; padding: 16px 0; }
@media (max-width: 640px) { .temporary-workspace-members { padding: 16px; } }
</style>
