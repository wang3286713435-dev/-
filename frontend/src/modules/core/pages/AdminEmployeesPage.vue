<template>
  <section class="mvp-page employee-page">
    <div class="mvp-page__header">
      <div>
        <h1>员工权限</h1>
        <p>创建员工账号，控制账号状态，并分配项目角色。</p>
      </div>
      <div class="mvp-page__actions">
        <el-button type="primary" :icon="Plus" @click="openCreateDialog">新增员工</el-button>
        <el-input
          v-model.trim="filters.keyword"
          class="employee-search"
          clearable
          placeholder="姓名、用户名、手机号"
          :prefix-icon="Search"
          @keyup.enter="loadEmployees"
          @clear="loadEmployees"
        />
        <el-select v-model="filters.status" class="employee-status-filter" clearable placeholder="全部状态" @change="loadEmployees">
          <el-option label="启用" value="ACTIVE" />
          <el-option label="停用" value="DISABLED" />
        </el-select>
        <el-button :icon="Refresh" @click="loadEmployees">刷新</el-button>
      </div>
    </div>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="保存授权后，表格中的项目就是该员工可访问范围。"
    />

    <el-table v-loading="loading" :data="employees" class="master-table" empty-text="暂无员工账号">
      <el-table-column label="员工" min-width="170" show-overflow-tooltip>
        <template #default="{ row }">
          <div class="employee-user-cell">
            <strong>{{ row.displayName }}</strong>
            <span>{{ row.username }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="phoneNumber" label="手机号" width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.phoneNumber || row.username }}</template>
      </el-table-column>
      <el-table-column prop="departmentName" label="部门" min-width="150" show-overflow-tooltip>
        <template #default="{ row }">{{ row.departmentName || '-' }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="projectCount" label="项目数" width="100" align="right" />
      <el-table-column label="最近登录" width="170">
        <template #default="{ row }">{{ formatDate(row.lastLoginAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="300" fixed="right">
        <template #default="{ row }">
          <el-button text :icon="Edit" @click="openEmployee(row.userId)">查看/编辑权限</el-button>
          <el-button
            text
            :type="row.status === 'ACTIVE' ? 'warning' : 'success'"
            :disabled="row.userId === authStore.currentUser?.userId"
            @click="toggleStatus(row)"
          >
            {{ row.status === 'ACTIVE' ? '停用' : '启用' }}
          </el-button>
          <el-button
            text
            type="danger"
            :icon="Delete"
            :disabled="row.userId === authStore.currentUser?.userId"
            @click="deleteAccount(row)"
          >
            删除
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="createDialogVisible" title="新增员工" width="520px">
      <el-form label-position="top" class="employee-create-form">
        <el-form-item label="用户名">
          <el-input v-model.trim="createForm.username" placeholder="例如 zhangsan" maxlength="32" />
        </el-form-item>
        <el-form-item label="手机号">
          <el-input v-model.trim="createForm.phoneNumber" placeholder="员工手机号" maxlength="11" />
        </el-form-item>
        <el-form-item label="姓名">
          <el-input v-model.trim="createForm.displayName" placeholder="员工姓名" maxlength="128" />
        </el-form-item>
        <el-form-item label="部门">
          <el-input v-model.trim="createForm.departmentName" placeholder="可选" maxlength="128" />
        </el-form-item>
        <el-form-item label="初始密码">
          <el-input v-model="createForm.password" type="password" show-password placeholder="至少 6 位" maxlength="64" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="createAccount">创建并授权</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="drawerVisible" title="员工项目授权" size="760px">
      <div v-if="detail" class="employee-drawer">
        <el-descriptions :column="2" border>
          <el-descriptions-item label="姓名">{{ detail.displayName }}</el-descriptions-item>
          <el-descriptions-item label="用户名">{{ detail.username }}</el-descriptions-item>
          <el-descriptions-item label="手机号">{{ detail.phoneNumber || detail.username }}</el-descriptions-item>
          <el-descriptions-item label="部门">{{ detail.departmentName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            <el-tag size="small" :type="statusTagType(detail.status)">{{ statusText(detail.status) }}</el-tag>
          </el-descriptions-item>
        </el-descriptions>

        <section class="permission-overview">
          <article>
            <span>可见项目</span>
            <strong>{{ permissionStats.visible }}</strong>
          </article>
          <article>
            <span>只读</span>
            <strong>{{ permissionStats.viewer }}</strong>
          </article>
          <article>
            <span>参与</span>
            <strong>{{ permissionStats.participant }}</strong>
          </article>
          <article>
            <span>管理</span>
            <strong>{{ permissionStats.manager }}</strong>
          </article>
        </section>

        <div class="permission-batchbar">
          <div>
            <strong>项目权限矩阵</strong>
            <span>无权限的项目不会出现在员工项目列表；经营金额只对“管理”开放。</span>
          </div>
          <div class="permission-batchbar__controls">
            <el-select
              v-model="selectedProjectIds"
              multiple
              collapse-tags
              collapse-tags-tooltip
              filterable
              placeholder="多选项目"
              class="permission-project-picker"
            >
              <el-option
                v-for="project in assignableProjects"
                :key="project.id"
                :label="`${project.code} ${project.name}`"
                :value="project.id"
              />
            </el-select>
            <el-select v-model="batchRole" class="permission-role-picker">
              <el-option
                v-for="option in permissionLevelOptions"
                :key="option.code"
                :label="option.name"
                :value="option.code"
              />
            </el-select>
            <el-button :disabled="!selectedProjectIds.length" @click="applyBatchRole">批量应用</el-button>
          </div>
        </div>

        <el-table :data="assignableProjects" class="master-table permission-matrix-table" empty-text="暂无可授权项目">
          <el-table-column label="项目" min-width="260" show-overflow-tooltip>
            <template #default="{ row }">
              <div class="permission-project-cell">
                <strong>{{ row.name }}</strong>
                <span>{{ row.code }} · {{ row.industryType || '项目类型待维护' }}</span>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="权限级别" min-width="360">
            <template #default="{ row }">
              <el-radio-group
                :model-value="roleForProject(row.id)"
                class="permission-level-group"
                @change="(value) => onProjectRoleChange(row.id, value)"
              >
                <el-radio-button
                  v-for="option in permissionLevelOptions"
                  :key="option.code"
                  :label="option.code"
                >
                  {{ option.name }}
                </el-radio-button>
              </el-radio-group>
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="220" show-overflow-tooltip>
            <template #default="{ row }">
              {{ permissionDescription(roleForProject(row.id)) }}
            </template>
          </el-table-column>
        </el-table>

        <div class="employee-drawer__footer">
          <el-button @click="drawerVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" @click="saveAssignments">保存授权</el-button>
        </div>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Delete, Edit, Plus, Refresh, Search } from '@element-plus/icons-vue';

import {
  createEmployee,
  deleteEmployee,
  fetchAssignableProjects,
  fetchEmployeeDetail,
  fetchEmployees,
  fetchProjectRoleOptions,
  updateEmployeeProjectRoles,
  updateEmployeeStatus
} from '@/modules/core/api/employees';
import type {
  AssignableProject,
  EmployeeDetail,
  EmployeeSummary,
  ProjectRoleOption
} from '@/modules/core/api/types';
import { confirmProjectAuthorizationChange } from '@/modules/core/utils/projectAuthorizationChange';
import { useAuthStore } from '@/stores/auth';

type EmployeeStatus = 'ACTIVE' | 'DISABLED';
type ProjectRoleCode = ProjectRoleOption['code'];
type PermissionLevelCode = ProjectRoleCode | 'NONE';

interface AssignmentDraft {
  projectId: number | null;
  roleCode: ProjectRoleCode;
}

const authStore = useAuthStore();

const filters = reactive({
  keyword: '',
  status: '' as '' | EmployeeStatus
});
const loading = ref(false);
const saving = ref(false);
const creating = ref(false);
const createDialogVisible = ref(false);
const drawerVisible = ref(false);
const employees = ref<EmployeeSummary[]>([]);
const detail = ref<EmployeeDetail | null>(null);
const assignableProjects = ref<AssignableProject[]>([]);
const roleOptions = ref<ProjectRoleOption[]>([]);
const assignmentDrafts = ref<AssignmentDraft[]>([]);
const selectedProjectIds = ref<number[]>([]);
const batchRole = ref<PermissionLevelCode>('PROJECT_VIEWER');
const createForm = reactive({
  username: '',
  phoneNumber: '',
  displayName: '',
  departmentName: '',
  password: ''
});

const permissionLevelOptions = computed(() => [
  { code: 'NONE' as const, name: '无权限', description: '员工看不到这个项目，也不能访问项目接口' },
  ...roleOptions.value
]);

const permissionStats = computed(() => {
  const roleCounts = assignmentDrafts.value.reduce((counts, item) => {
    if (item.roleCode === 'PROJECT_VIEWER') counts.viewer += 1;
    if (item.roleCode === 'DELIVERY_ENGINEER') counts.participant += 1;
    if (item.roleCode === 'PROJECT_ADMIN') counts.manager += 1;
    return counts;
  }, { viewer: 0, participant: 0, manager: 0 });
  return {
    visible: assignmentDrafts.value.length,
    ...roleCounts
  };
});

onMounted(async () => {
  await Promise.all([loadEmployees(), loadOptions()]);
});

async function loadEmployees() {
  loading.value = true;
  try {
    employees.value = await fetchEmployees({
      keyword: filters.keyword || undefined,
      status: filters.status
    });
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '员工列表加载失败');
  } finally {
    loading.value = false;
  }
}

async function loadOptions() {
  try {
    const [projects, roles] = await Promise.all([fetchAssignableProjects(), fetchProjectRoleOptions()]);
    assignableProjects.value = projects;
    roleOptions.value = roles;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '授权选项加载失败');
  }
}

async function openEmployee(userId: number) {
  try {
    detail.value = await fetchEmployeeDetail(userId);
    assignmentDrafts.value = detail.value.projectRoles.map((item) => ({
      projectId: item.projectId,
      roleCode: item.roleCode
    }));
    selectedProjectIds.value = [];
    batchRole.value = 'PROJECT_VIEWER';
    drawerVisible.value = true;
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '员工详情加载失败');
  }
}

function openCreateDialog() {
  createForm.username = '';
  createForm.phoneNumber = '';
  createForm.displayName = '';
  createForm.departmentName = '';
  createForm.password = '';
  createDialogVisible.value = true;
}

async function createAccount() {
  if (!/^[A-Za-z][A-Za-z0-9._-]{2,31}$/.test(createForm.username)) {
    ElMessage.error('用户名需以字母开头，支持字母、数字、点、下划线和短横线，长度 3-32 位');
    return;
  }
  if (!/^1[3-9]\d{9}$/.test(createForm.phoneNumber)) {
    ElMessage.error('请输入有效手机号');
    return;
  }
  if (!createForm.displayName) {
    ElMessage.error('请输入员工姓名');
    return;
  }
  if (createForm.password.length < 6) {
    ElMessage.error('初始密码至少 6 位');
    return;
  }
  creating.value = true;
  try {
    const created = await createEmployee({
      username: createForm.username,
      phoneNumber: createForm.phoneNumber,
      displayName: createForm.displayName,
      departmentName: createForm.departmentName || undefined,
      password: createForm.password
    });
    createDialogVisible.value = false;
    await loadEmployees();
    await openEmployee(created.userId);
    ElMessage.success('员工已创建，请分配项目权限');
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '员工创建失败');
  } finally {
    creating.value = false;
  }
}

async function saveAssignments() {
  if (!detail.value) return;
  const invalid = assignmentDrafts.value.find((item) => !item.projectId || !item.roleCode);
  if (invalid) {
    ElMessage.error('请补齐项目和角色');
    return;
  }
  const employee = detail.value;
  const currentAssignments = employee.projectRoles.map((item) => ({
    projectId: item.projectId,
    roleCode: item.roleCode
  }));
  const nextAssignments = assignmentDrafts.value.map((item) => ({
    projectId: Number(item.projectId),
    roleCode: item.roleCode
  }));

  try {
    const updated = await confirmProjectAuthorizationChange({
      currentAssignments,
      nextAssignments,
      confirm: (message) => ElMessageBox.confirm(message, '确认项目授权', {
        type: 'warning',
        confirmButtonText: '确认保存',
        cancelButtonText: '取消'
      }),
      write: async (payload) => {
        saving.value = true;
        try {
          return await updateEmployeeProjectRoles(employee.userId, payload);
        } finally {
          saving.value = false;
        }
      }
    });
    detail.value = updated;
    assignmentDrafts.value = updated.projectRoles.map((item) => ({
      projectId: item.projectId,
      roleCode: item.roleCode
    }));
    await loadEmployees();
    ElMessage.success('项目授权已保存');
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(error instanceof Error ? error.message : '项目授权保存失败');
    }
  }
}

function roleForProject(projectId: number): PermissionLevelCode {
  return assignmentDrafts.value.find((item) => item.projectId === projectId)?.roleCode ?? 'NONE';
}

function setProjectRole(projectId: number, roleCode: PermissionLevelCode) {
  const index = assignmentDrafts.value.findIndex((item) => item.projectId === projectId);
  if (roleCode === 'NONE') {
    if (index >= 0) {
      assignmentDrafts.value.splice(index, 1);
    }
    return;
  }
  if (index >= 0) {
    assignmentDrafts.value[index].roleCode = roleCode;
    return;
  }
  assignmentDrafts.value.push({ projectId, roleCode });
}

function onProjectRoleChange(projectId: number, value: string | number | boolean | undefined) {
  setProjectRole(projectId, String(value || 'NONE') as PermissionLevelCode);
}

function applyBatchRole() {
  selectedProjectIds.value.forEach((projectId) => setProjectRole(projectId, batchRole.value));
  ElMessage.success('已应用到所选项目，点击保存后生效');
}

function permissionDescription(roleCode: PermissionLevelCode) {
  if (roleCode === 'NONE') {
    return '不出现在员工项目列表';
  }
  return roleOptions.value.find((role) => role.code === roleCode)?.description ?? '项目权限';
}

async function toggleStatus(row: EmployeeSummary) {
  const nextStatus: EmployeeStatus = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE';
  const action = nextStatus === 'DISABLED' ? '停用' : '启用';
  try {
    await ElMessageBox.confirm(
      nextStatus === 'DISABLED' ? '停用后该员工不能继续登录平台。' : '启用后该员工可重新登录平台。',
      `${action}员工`,
      { type: nextStatus === 'DISABLED' ? 'warning' : 'info' }
    );
    await updateEmployeeStatus(row.userId, nextStatus);
    await loadEmployees();
    if (detail.value?.userId === row.userId) {
      detail.value = await fetchEmployeeDetail(row.userId);
    }
    ElMessage.success(`已${action}员工`);
  } catch (error) {
    if (error !== 'cancel') {
      ElMessage.error(error instanceof Error ? error.message : `${action}失败`);
    }
  }
}

async function deleteAccount(row: EmployeeSummary) {
  try {
    await ElMessageBox.confirm(
      '删除后该员工不能登录，已有项目授权也会失效。平台只做账号软删除，不删除项目数据或 NAS 文件。',
      '删除员工账号',
      { type: 'warning', confirmButtonText: '删除账号', cancelButtonText: '取消' }
    );
    await deleteEmployee(row.userId);
    if (detail.value?.userId === row.userId) {
      drawerVisible.value = false;
      detail.value = null;
    }
    await loadEmployees();
    ElMessage.success('员工账号已删除');
  } catch (error) {
    if (error !== 'cancel') {
      ElMessage.error(error instanceof Error ? error.message : '删除失败');
    }
  }
}

function statusText(status: EmployeeStatus) {
  return status === 'ACTIVE' ? '启用' : '停用';
}

function statusTagType(status: EmployeeStatus) {
  return status === 'ACTIVE' ? 'success' : 'info';
}

function formatDate(value: string | null) {
  if (!value) return '-';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '-';
  return date.toLocaleString('zh-CN', { hour12: false });
}
</script>

<style scoped>
.employee-user-cell {
  display: grid;
  gap: 3px;
  min-width: 0;
}

.employee-user-cell strong {
  color: var(--zy-text-strong);
  font-weight: var(--zy-fw-semi);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.employee-user-cell span {
  color: var(--zy-text-muted);
  font-size: var(--zy-fs-xs);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.permission-overview {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin: 18px 0;
}

.permission-overview article {
  border: 1px solid var(--zy-border);
  border-radius: 12px;
  padding: 12px 14px;
  background: var(--zy-surface);
}

.permission-overview span,
.permission-project-cell span,
.permission-batchbar span {
  color: var(--zy-text-muted);
  font-size: var(--zy-fs-xs);
}

.permission-overview strong {
  display: block;
  margin-top: 4px;
  color: var(--zy-text-strong);
  font-size: 22px;
  font-weight: var(--zy-fw-bold);
}

.permission-batchbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 12px;
  padding: 14px;
  border: 1px solid var(--zy-border);
  border-radius: 14px;
  background: color-mix(in srgb, var(--zy-primary) 5%, var(--zy-surface));
}

.permission-batchbar strong,
.permission-project-cell strong {
  display: block;
  color: var(--zy-text-strong);
  font-weight: var(--zy-fw-semi);
}

.permission-batchbar__controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.permission-project-picker {
  width: 260px;
}

.permission-role-picker {
  width: 120px;
}

.permission-project-cell {
  display: grid;
  gap: 4px;
  min-width: 0;
}

.permission-level-group {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.permission-level-group :deep(.el-radio-button__inner) {
  border-radius: 999px;
  border-left: 1px solid var(--el-border-color);
  min-width: 72px;
}

.permission-level-group :deep(.el-radio-button:first-child .el-radio-button__inner),
.permission-level-group :deep(.el-radio-button:last-child .el-radio-button__inner) {
  border-radius: 999px;
}

@media (max-width: 900px) {
  .permission-overview {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .permission-batchbar {
    align-items: stretch;
    flex-direction: column;
  }

  .permission-batchbar__controls,
  .permission-project-picker,
  .permission-role-picker {
    width: 100%;
  }
}
</style>
