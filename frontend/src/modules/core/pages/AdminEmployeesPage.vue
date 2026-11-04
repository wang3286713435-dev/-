<template>
  <section class="mvp-page employee-page">
    <div class="mvp-page__header">
      <div><h1>员工管理</h1><p>管理员管理全部项目；普通员工只可访问已加入的项目。</p></div>
      <div class="mvp-page__actions">
        <el-button :icon="Refresh" @click="loadEmployees">刷新</el-button>
        <el-button type="primary" :icon="Plus" :disabled="creating" @click="openCreateDialog">新增员工</el-button>
      </div>
    </div>

    <div class="toolbar-row">
      <el-input v-model.trim="filters.keyword" class="employee-search" clearable aria-label="搜索员工" placeholder="姓名、用户名、手机号" :prefix-icon="Search" @keyup.enter="loadEmployees" @clear="loadEmployees" />
      <el-select v-model="filters.status" class="employee-status-filter" clearable aria-label="员工状态" placeholder="全部状态" @change="loadEmployees">
        <el-option label="启用" value="ACTIVE" /><el-option label="停用" value="DISABLED" />
      </el-select>
    </div>
    <el-alert v-if="listError" type="error" :closable="false" :title="listError" />
    <el-table v-loading="loadingEmployees" :data="employees" class="master-table desktop-only" empty-text="暂无员工账号，可点击新增员工">
      <el-table-column label="员工" min-width="180"><template #default="{ row }"><div class="primary-cell"><strong>{{ row.displayName }}</strong><span>{{ row.username }}</span></div></template></el-table-column>
      <el-table-column label="手机号" width="145"><template #default="{ row }">{{ row.phoneNumber || '-' }}</template></el-table-column>
      <el-table-column label="部门" min-width="140"><template #default="{ row }">{{ row.departmentName || '-' }}</template></el-table-column>
      <el-table-column label="身份" width="110"><template #default="{ row }"><el-tag :type="isAdministrator(row.systemRoleCodes) ? 'primary' : 'info'" size="small">{{ identityLabel(row.systemRoleCodes) }}</el-tag></template></el-table-column>
      <el-table-column label="所属项目" width="110"><template #default="{ row }">{{ isAdministrator(row.systemRoleCodes) ? '全部项目' : `${row.projectCount} 个项目` }}</template></el-table-column>
      <el-table-column label="状态" width="88"><template #default="{ row }"><el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag></template></el-table-column>
      <el-table-column label="操作" width="190" fixed="right"><template #default="{ row }">
        <el-button text :icon="Edit" @click="openEmployee(row.userId)">设置</el-button>
        <el-dropdown trigger="click" :disabled="busyAccountIds.has(row.userId)" @command="(command: string | number | object) => handleEmployeeCommand(command, row)">
          <el-button text :icon="MoreFilled" aria-label="更多员工操作" :disabled="busyAccountIds.has(row.userId)" />
          <template #dropdown><el-dropdown-menu>
            <el-dropdown-item :command="row.status === 'ACTIVE' ? 'disable' : 'enable'" :disabled="row.userId === authStore.currentUser?.userId">{{ row.status === 'ACTIVE' ? '停用账号' : '启用账号' }}</el-dropdown-item>
            <el-dropdown-item command="delete" divided :disabled="row.userId === authStore.currentUser?.userId">删除账号</el-dropdown-item>
          </el-dropdown-menu></template>
        </el-dropdown>
      </template></el-table-column>
    </el-table>
    <div v-loading="loadingEmployees" class="mobile-list mobile-only">
      <article v-for="row in employees" :key="row.userId" class="mobile-item">
        <div class="mobile-item__heading"><div class="primary-cell"><strong>{{ row.displayName }}</strong><span>{{ row.phoneNumber || row.username }}</span></div><el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag></div>
        <p class="source-note">{{ identityLabel(row.systemRoleCodes) }} · {{ isAdministrator(row.systemRoleCodes) ? '全部项目' : `${row.projectCount} 个项目` }}</p>
        <div class="mobile-actions"><el-button type="primary" plain @click="openEmployee(row.userId)">设置</el-button><el-button :disabled="row.userId === authStore.currentUser?.userId || busyAccountIds.has(row.userId)" @click="handleEmployeeCommand(row.status === 'ACTIVE' ? 'disable' : 'enable', row)">{{ row.status === 'ACTIVE' ? '停用' : '启用' }}</el-button><el-button type="danger" plain :disabled="row.userId === authStore.currentUser?.userId || busyAccountIds.has(row.userId)" @click="handleEmployeeCommand('delete', row)">删除</el-button></div>
      </article>
      <el-empty v-if="!loadingEmployees && !employees.length" description="暂无员工账号"><el-button type="primary" @click="openCreateDialog">新增员工</el-button></el-empty>
    </div>

    <el-dialog v-model="createDialogVisible" title="新增员工" width="min(520px, 94vw)" :close-on-click-modal="!creating" :close-on-press-escape="!creating" :show-close="!creating">
      <el-form label-position="top" :disabled="creating">
        <el-form-item label="用户名"><el-input v-model.trim="createForm.username" maxlength="32" /></el-form-item>
        <el-form-item label="手机号"><el-input v-model.trim="createForm.phoneNumber" maxlength="11" /></el-form-item>
        <el-form-item label="姓名"><el-input v-model.trim="createForm.displayName" maxlength="128" /></el-form-item>
        <el-form-item label="部门"><el-input v-model.trim="createForm.departmentName" placeholder="可选" maxlength="128" /></el-form-item>
        <el-form-item label="初始密码"><el-input v-model="createForm.password" type="password" show-password maxlength="64" /></el-form-item>
      </el-form>
      <p class="source-note">新账号为普通员工，创建后选择所属项目。</p>
      <el-alert v-if="createError" type="error" :closable="false" :title="createError" />
      <template #footer><el-button :disabled="creating" @click="createDialogVisible = false">取消</el-button><el-button type="primary" :loading="creating" @click="createAccount">创建员工</el-button></template>
    </el-dialog>

    <el-drawer v-model="employeeDrawerVisible" title="员工设置" size="min(640px, 100vw)" class="employee-drawer">
      <el-skeleton v-if="loadingDetail" :rows="7" />
      <el-alert v-if="detailError" type="error" :closable="false" :title="detailError" />
      <div v-if="employeeDetail && !loadingDetail" class="drawer-content">
        <header class="employee-heading"><div><h2>{{ employeeDetail.displayName }}</h2><p>{{ employeeDetail.username }} · {{ employeeDetail.departmentName || '未设置部门' }}</p></div><el-tag :type="statusTagType(employeeDetail.status)">{{ statusText(employeeDetail.status) }}</el-tag></header>
        <p v-if="employeeDetail.status !== 'ACTIVE'" class="source-note">账号已停用。启用后可修改身份和所属项目。</p>
        <section class="settings-section">
          <h3>账号身份</h3>
          <el-radio-group v-model="identityDraft" aria-label="账号身份" :disabled="!canEditIdentity || savingEmployee">
            <el-radio value="employee">普通员工</el-radio><el-radio value="admin">管理员</el-radio>
          </el-radio-group>
          <p class="source-note">管理员可管理全部项目；普通员工只可访问下方勾选的项目。</p>
          <el-button :disabled="!canEditIdentity || !identityChanged" :loading="savingIdentity" @click="saveIdentity">保存身份</el-button>
        </section>
        <section class="settings-section">
          <div class="section-heading"><h3>所属项目</h3><span class="source-note">已选择 {{ selectedProjectIds.length }} 项</span></div>
          <p v-if="employeeIsAdmin" class="source-note">当前为管理员，可访问全部项目，无需逐项分配。改为普通员工后，下方已有项目分配生效。</p>
          <el-input v-if="projectOptions.length" v-model.trim="projectSearch" clearable :prefix-icon="Search" placeholder="搜索项目名称或编号" aria-label="搜索所属项目" />
          <el-checkbox-group v-model="selectedProjectIds" class="project-options" aria-label="所属项目" :disabled="!canEditProjects || savingEmployee">
            <el-checkbox v-for="project in visibleProjects" :key="project.id" :value="project.id"><span class="project-name">{{ project.name }}</span><span class="project-code">{{ project.code }}</span></el-checkbox>
          </el-checkbox-group>
          <el-empty v-if="!projectOptions.length" :image-size="64" description="暂无可分配项目，请先在项目管理中新增项目" />
          <p v-else-if="!visibleProjects.length" class="source-note">没有匹配的项目。</p>
          <p v-if="!employeeIsAdmin && !selectedProjectIds.length" class="source-note">未加入任何项目，员工登录后将看不到项目内容。</p>
          <el-button type="primary" :disabled="!canEditProjects || !projectsChanged" :loading="savingProjects" @click="saveProjects">保存所属项目</el-button>
        </section>
        <el-alert v-if="saveError" type="error" :closable="false" :title="saveError" />
        <p v-if="exceptionsError" class="source-note" role="status">{{ exceptionsError }}。历史个人限制状态未知，本次设置不会清除限制。</p>
        <details v-else-if="hasHistoricalRestrictions" class="historical-restrictions">
          <summary>存在历史个人限制（只读）</summary>
          <p class="source-note">这些记录仍保留，可能影响实际访问；保存身份或所属项目不会清除它们。</p>
          <ul><li v-for="item in employeeExceptions?.projectDenials" :key="`project-${item.projectId}`">{{ item.projectName }}：{{ item.reason }}</li><li v-for="(item, index) in employeeExceptions?.permissionDenials" :key="`permission-${index}`">{{ item.projectName || '全部项目' }} · {{ item.permissionName }}：{{ item.reason }}</li></ul>
        </details>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Edit, MoreFilled, Plus, Refresh, Search } from '@element-plus/icons-vue';
import { ApiRequestError } from '@/app/http';
import { commitAuthorizationChange, fetchEmployeeAuthorizationExceptions, previewAuthorizationChange } from '@/modules/core/api/authorization';
import { createEmployee, deleteEmployee, fetchAssignableProjects, fetchEmployeeDetail, fetchEmployees, updateEmployeeProjectRoles, updateEmployeeStatus } from '@/modules/core/api/employees';
import type { AssignableProject, EmployeeAuthorizationExceptions, EmployeeDetail, EmployeeSummary } from '@/modules/core/api/types';
import { createEmployeeRequestScope, identityChange, membershipPayload, saveForCurrentEmployee, simpleEmployeeIdentity, type SimpleEmployeeIdentity } from '@/modules/core/utils/simpleProjectMembership';
import { useAuthStore } from '@/stores/auth';

type EmployeeStatus = 'ACTIVE' | 'DISABLED';
const authStore = useAuthStore();
const filters = reactive({ keyword: '', status: '' as '' | EmployeeStatus });
const employees = ref<EmployeeSummary[]>([]);
const loadingEmployees = ref(false);
const listError = ref('');
let listGeneration = 0;
let disposed = false;
const scope = createEmployeeRequestScope();
const employeeDrawerVisible = ref(false);
const loadingDetail = ref(false);
const detailError = ref('');
const employeeDetail = ref<EmployeeDetail | null>(null);
const employeeExceptions = ref<EmployeeAuthorizationExceptions | null>(null);
const exceptionsError = ref('');
const assignableProjects = ref<AssignableProject[]>([]);
const selectedProjectIds = ref<number[]>([]);
const identityDraft = ref<SimpleEmployeeIdentity>('employee');
const projectSearch = ref('');
const savingIdentity = ref(false);
const savingProjects = ref(false);
const savingEmployee = computed(() => savingIdentity.value || savingProjects.value);
const saveError = ref('');
const busyAccountIds = reactive(new Set<number>());
const createDialogVisible = ref(false);
const creating = ref(false);
const createError = ref('');
const createForm = reactive({ username: '', phoneNumber: '', displayName: '', departmentName: '', password: '' });
const isSuperAdmin = computed(() => isAdministrator(authStore.currentUser?.systemRoleCodes ?? []));
const employeeIsAdmin = computed(() => isAdministrator(employeeDetail.value?.systemRoleCodes ?? []));
const canEditIdentity = computed(() => isSuperAdmin.value && employeeDetail.value?.status === 'ACTIVE' && !savingProjects.value && !busyAccountIds.has(employeeDetail.value.userId));
const canEditProjects = computed(() => employeeDetail.value?.status === 'ACTIVE' && !employeeIsAdmin.value && !savingIdentity.value && !busyAccountIds.has(employeeDetail.value.userId));
const identityChanged = computed(() => employeeDetail.value && identityDraft.value !== simpleEmployeeIdentity(employeeDetail.value.systemRoleCodes));
const projectsChanged = computed(() => JSON.stringify(membershipPayload(selectedProjectIds.value)) !== JSON.stringify(membershipPayload(employeeDetail.value?.projectRoles.map((item) => item.projectId) ?? [])));
const hasHistoricalRestrictions = computed(() => Boolean(employeeExceptions.value?.projectDenials.length || employeeExceptions.value?.permissionDenials.length));
// Keep existing assignments visible even if the assignable list has changed.
const projectOptions = computed(() => {
  const options = new Map(assignableProjects.value.map((project) => [project.id, { id: project.id, code: project.code, name: project.name }]));
  employeeDetail.value?.projectRoles.forEach((item) => { if (!options.has(item.projectId)) options.set(item.projectId, { id: item.projectId, code: item.projectCode, name: item.projectName }); });
  return [...options.values()];
});
const visibleProjects = computed(() => projectOptions.value.filter((item) => `${item.name} ${item.code}`.toLocaleLowerCase().includes(projectSearch.value.toLocaleLowerCase())));
watch(employeeDrawerVisible, (visible) => { if (!visible) scope.close(); }, { flush: 'sync' });
onMounted(loadEmployees);
onBeforeUnmount(() => { disposed = true; scope.close(); listGeneration++; });

async function loadEmployees() {
  const generation = ++listGeneration;
  loadingEmployees.value = true; listError.value = '';
  try {
    const rows = await fetchEmployees({ keyword: filters.keyword || undefined, status: filters.status, accountType: 'COMPANY' });
    if (!disposed && generation === listGeneration) employees.value = rows;
  } catch (error) { if (!disposed && generation === listGeneration) listError.value = errorText(error, '员工列表加载失败'); }
  finally { if (!disposed && generation === listGeneration) loadingEmployees.value = false; }
}
function applyDetail(detail: EmployeeDetail, preserve?: 'identity' | 'projects') {
  employeeDetail.value = detail;
  if (preserve !== 'identity') identityDraft.value = simpleEmployeeIdentity(detail.systemRoleCodes);
  if (preserve !== 'projects') selectedProjectIds.value = [...new Set(detail.projectRoles.map((item) => item.projectId))];
}
async function openEmployee(userId: number) {
  const token = scope.open(userId);
  employeeDrawerVisible.value = true; loadingDetail.value = true; employeeDetail.value = null;
  employeeExceptions.value = null; exceptionsError.value = ''; detailError.value = ''; saveError.value = '';
  savingIdentity.value = false; savingProjects.value = false; assignableProjects.value = []; projectSearch.value = '';
  const [detail, projects, exceptions] = await Promise.allSettled([fetchEmployeeDetail(userId), fetchAssignableProjects(), fetchEmployeeAuthorizationExceptions(userId)]);
  if (!scope.isCurrent(token)) return;
  loadingDetail.value = false;
  if (detail.status === 'rejected' || projects.status === 'rejected') {
    detailError.value = errorText(detail.status === 'rejected' ? detail.reason : projects.status === 'rejected' ? projects.reason : null, '员工设置加载失败，请重新打开');
    return;
  }
  if (detail.value.userId !== userId) { detailError.value = '员工数据不匹配，请重新打开'; return; }
  applyDetail(detail.value); assignableProjects.value = projects.value;
  if (exceptions.status === 'fulfilled' && exceptions.value.userId === userId) employeeExceptions.value = exceptions.value;
  else exceptionsError.value = '历史限制读取失败';
}
async function saveProjects() {
  const token = scope.current(); const detail = employeeDetail.value;
  if (!token || !detail || savingEmployee.value || !canEditProjects.value || !projectsChanged.value) return;
  const payload = membershipPayload([...selectedProjectIds.value]);
  savingProjects.value = true; saveError.value = '';
  try {
    const applied = await saveForCurrentEmployee(scope, token,
      () => ElMessageBox.confirm(`${detail.displayName}将加入 ${payload.assignments.length} 个项目。未勾选的项目访问权将移除；历史个人限制会保留。`, '确认所属项目', { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' }),
      () => updateEmployeeProjectRoles(token.userId, payload),
      (updated) => { if (updated.userId !== token.userId) throw new Error('员工数据不匹配，请刷新'); applyDetail(updated, 'identity'); });
    if (applied) { ElMessage.success('所属项目已保存'); await loadEmployees(); }
  } catch (error) { if (scope.isCurrent(token)) mutationError(error); }
  finally { if (scope.isCurrent(token)) savingProjects.value = false; }
}
async function saveIdentity() {
  const token = scope.current(); const detail = employeeDetail.value;
  if (!token || !detail || savingEmployee.value || !canEditIdentity.value || !identityChanged.value) return;
  const change = identityChange(token.userId, identityDraft.value);
  const label = identityDraft.value === 'admin' ? '管理员，可管理全部项目' : '普通员工，只可访问已加入的项目';
  let changeToken = '';
  savingIdentity.value = true; saveError.value = '';
  try {
    const applied = await saveForCurrentEmployee(scope, token, async () => {
      const preview = await previewAuthorizationChange(change);
      if (!scope.isCurrent(token)) return;
      changeToken = preview.changeToken;
      await ElMessageBox.confirm(`将${detail.displayName}设为${label}。历史个人限制会保留。`, '确认账号身份', { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' });
    }, () => commitAuthorizationChange<EmployeeDetail>(changeToken, change),
    (updated) => { if (updated.userId !== token.userId) throw new Error('员工数据不匹配，请刷新'); applyDetail(updated, 'projects'); });
    if (applied) { ElMessage.success('账号身份已保存'); await loadEmployees(); }
  } catch (error) { if (scope.isCurrent(token)) mutationError(error); }
  finally { if (scope.isCurrent(token)) savingIdentity.value = false; }
}
function mutationError(error: unknown) {
  if (error === 'cancel' || error === 'close') return;
  saveError.value = error instanceof ApiRequestError && error.apiCode === 'CORE_AUTHORIZATION_VERSION_CONFLICT'
    ? '权限已被其他管理员更新，请重新打开员工设置后再确认' : errorText(error, '保存失败');
}
function openCreateDialog() {
  if (creating.value) return;
  Object.assign(createForm, { username: '', phoneNumber: '', displayName: '', departmentName: '', password: '' });
  createError.value = ''; createDialogVisible.value = true;
}
async function createAccount() {
  if (creating.value) return;
  if (!/^[A-Za-z][A-Za-z0-9._-]{2,31}$/.test(createForm.username)) { createError.value = '用户名需以字母开头，使用3–32位字母、数字或 . _ -'; return; }
  if (!/^1[3-9]\d{9}$/.test(createForm.phoneNumber)) { createError.value = '请输入有效手机号'; return; }
  if (!createForm.displayName || createForm.password.length < 6) { createError.value = '请填写姓名，初始密码至少6位'; return; }
  const previous = scope.current(); creating.value = true; createError.value = '';
  try {
    const created = await createEmployee({ ...createForm, departmentName: createForm.departmentName || undefined });
    if (disposed) return;
    createDialogVisible.value = false; createForm.password = '';
    ElMessage.success('员工已创建');
    if (scope.current() === previous) await openEmployee(created.userId);
    await loadEmployees();
  } catch (error) { if (!disposed) createError.value = errorText(error, '员工创建失败'); }
  finally { if (!disposed) creating.value = false; }
}
async function handleEmployeeCommand(command: string | number | object, row: EmployeeSummary) {
  if (!['delete', 'enable', 'disable'].includes(String(command)) || busyAccountIds.has(row.userId) || row.userId === authStore.currentUser?.userId) return;
  const token = scope.current();
  if (token?.userId === row.userId && savingEmployee.value) return;
  busyAccountIds.add(row.userId);
  try {
    if (command === 'delete') {
      await ElMessageBox.confirm(`删除${row.displayName}的账号？账号将被软删除，项目数据和文件不会删除。`, '删除员工账号', { type: 'warning', confirmButtonText: '删除账号', cancelButtonText: '取消' });
      await deleteEmployee(row.userId);
      if (!disposed && token && scope.isCurrent(token) && token.userId === row.userId) employeeDrawerVisible.value = false;
    } else {
      const status = command === 'disable' ? 'DISABLED' : 'ACTIVE';
      await ElMessageBox.confirm(status === 'DISABLED' ? `停用后${row.displayName}不能继续登录。` : `启用后${row.displayName}可重新登录。`, status === 'DISABLED' ? '停用员工' : '启用员工', { type: 'warning', confirmButtonText: '确认', cancelButtonText: '取消' });
      const updated = await updateEmployeeStatus(row.userId, status);
      if (!disposed && token && scope.isCurrent(token) && token.userId === row.userId) applyDetail(updated);
    }
    if (!disposed) await loadEmployees();
  } catch (error) { if (!disposed && error !== 'cancel' && error !== 'close') ElMessage.error(errorText(error, '账号操作失败')); }
  finally { busyAccountIds.delete(row.userId); }
}
function isAdministrator(codes: string[]) { return simpleEmployeeIdentity(codes) === 'admin'; }
function identityLabel(codes: string[]) { return isAdministrator(codes) ? '管理员' : '普通员工'; }
function statusText(status: EmployeeStatus) { return status === 'ACTIVE' ? '启用' : '停用'; }
function statusTagType(status: EmployeeStatus) { return status === 'ACTIVE' ? 'success' : 'info'; }
function errorText(error: unknown, fallback: string) { return error instanceof Error ? error.message : fallback; }
</script>

<style scoped>
.employee-page { min-width: 0; }
.toolbar-row, .section-heading, .mobile-actions { display: flex; align-items: center; gap: 10px; }
.toolbar-row { justify-content: flex-end; }
.employee-search { width: min(360px, 100%); }
.employee-status-filter { width: 140px; }
.primary-cell { display: grid; gap: 3px; min-width: 0; }
.primary-cell strong { color: var(--zy-text-strong); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.primary-cell span, .source-note, .project-code { color: var(--zy-text-muted); font-size: var(--zy-fs-xs); }
.source-note { margin: 0; line-height: 1.7; }
.mobile-only { display: none; }
.mobile-list { gap: 10px; }
.mobile-item { display: grid; gap: 12px; padding: 14px; border: 1px solid var(--zy-border); border-radius: 8px; background: var(--zy-surface); min-width: 0; }
.mobile-item__heading, .employee-heading { display: flex; justify-content: space-between; gap: 12px; }
.mobile-actions :deep(.el-button) { min-height: 44px; margin: 0; flex: 1; }
.drawer-content { display: grid; gap: 20px; min-width: 0; }
.employee-heading h2, .settings-section h3 { margin: 0; color: var(--zy-text-strong); }
.employee-heading h2 { font-size: 20px; }
.employee-heading p { margin: 6px 0 0; color: var(--zy-text-muted); }
.settings-section { display: grid; gap: 12px; border-top: 1px solid var(--zy-border); padding-top: 18px; }
.settings-section > .el-button { justify-self: start; }
.section-heading { justify-content: space-between; font-variant-numeric: tabular-nums; }
.project-options { display: grid; max-height: 360px; overflow-y: auto; }
.project-options :deep(.el-checkbox) { margin: 0; min-height: 44px; height: auto; padding-block: 8px; }
.project-options :deep(.el-checkbox__label) { white-space: normal; overflow-wrap: anywhere; line-height: 1.5; }
.project-code { display: block; line-height: 1.4; margin-top: 2px; }
.historical-restrictions { color: var(--zy-text-secondary); font-size: var(--zy-fs-xs); }
.historical-restrictions summary { cursor: pointer; }
.historical-restrictions ul { padding-left: 20px; line-height: 1.7; }
@media (max-width: 900px) { .desktop-only { display: none !important; } .mobile-only { display: grid; } }
@media (max-width: 760px) { .toolbar-row { align-items: stretch; flex-direction: column; } .employee-search, .employee-status-filter { width: 100%; } }
</style>
