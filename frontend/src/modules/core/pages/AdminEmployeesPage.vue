<template>
  <section class="mvp-page authorization-page">
    <div class="mvp-page__header">
      <div>
        <h1>角色与权限</h1>
        <p>在 DataHub 统一管理公司身份、项目角色和个人禁用项，协同平台与移动端复用同一结论。</p>
      </div>
      <div class="mvp-page__actions">
        <el-button :icon="Refresh" @click="refreshActiveTab">刷新</el-button>
        <el-button v-if="activeTab === 'employees'" type="primary" :icon="Plus" @click="openCreateDialog">
          新增员工
        </el-button>
        <el-button v-if="activeTab === 'templates'" type="primary" :icon="Plus" @click="openTemplateEditor()">
          新建角色
        </el-button>
      </div>
    </div>

    <el-tabs v-model="activeTab" class="authorization-tabs" @tab-change="onTabChange">
      <el-tab-pane label="员工授权" name="employees" />
      <el-tab-pane label="角色模板" name="templates" />
      <el-tab-pane label="部门与管理层" name="organizations" />
    </el-tabs>

    <section v-show="activeTab === 'employees'" class="authorization-panel">
      <div class="toolbar-row">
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
      </div>

      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="一个员工可以在同一项目拥有多个角色；角色权限取并集，个人禁用项最后扣减。"
      />

      <el-table v-loading="loadingEmployees" :data="employees" class="master-table desktop-only" empty-text="暂无员工账号">
        <el-table-column label="员工" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            <div class="primary-cell">
              <strong>{{ row.displayName }}</strong>
              <span>{{ row.username }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="phoneNumber" label="手机号" width="145">
          <template #default="{ row }">{{ row.phoneNumber || '-' }}</template>
        </el-table-column>
        <el-table-column prop="departmentName" label="部门" min-width="150">
          <template #default="{ row }">{{ row.departmentName || '-' }}</template>
        </el-table-column>
        <el-table-column label="公司身份" min-width="185">
          <template #default="{ row }">
            <div class="tag-line">
              <el-tag v-for="code in row.systemRoleCodes" :key="code" size="small" :type="systemRoleTagType(code)">
                {{ systemRoleName(code) }}
              </el-tag>
              <span v-if="!row.systemRoleCodes.length" class="muted-text">普通员工</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="项目 / 角色" width="120" align="right">
          <template #default="{ row }">{{ row.projectCount }} / {{ row.projectRoleCount }}</template>
        </el-table-column>
        <el-table-column label="状态" width="88">
          <template #default="{ row }">
            <el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <el-button text :icon="Edit" @click="openEmployee(row.userId)">配置权限</el-button>
            <el-dropdown trigger="click" @command="(command) => handleEmployeeCommand(command, row)">
              <el-button text :icon="MoreFilled" aria-label="更多员工操作" />
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item :command="row.status === 'ACTIVE' ? 'disable' : 'enable'" :disabled="row.userId === authStore.currentUser?.userId">
                    {{ row.status === 'ACTIVE' ? '停用账号' : '启用账号' }}
                  </el-dropdown-item>
                  <el-dropdown-item command="delete" divided :disabled="row.userId === authStore.currentUser?.userId">删除账号</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>

      <div v-loading="loadingEmployees" class="mobile-list mobile-only">
        <article v-for="row in employees" :key="row.userId" class="mobile-item">
          <div class="mobile-item__heading">
            <div class="primary-cell">
              <strong>{{ row.displayName }}</strong>
              <span>{{ row.departmentName || '未设置部门' }} · {{ row.phoneNumber || row.username }}</span>
            </div>
            <el-tag size="small" :type="statusTagType(row.status)">{{ statusText(row.status) }}</el-tag>
          </div>
          <div class="tag-line">
            <el-tag v-for="code in row.systemRoleCodes" :key="code" size="small" :type="systemRoleTagType(code)">
              {{ systemRoleName(code) }}
            </el-tag>
            <span v-if="!row.systemRoleCodes.length" class="muted-text">普通员工</span>
          </div>
          <div class="mobile-item__meta">{{ row.projectCount }} 个项目 · {{ row.projectRoleCount }} 项角色</div>
          <el-button class="mobile-item__action" type="primary" plain :icon="Edit" @click="openEmployee(row.userId)">配置权限</el-button>
        </article>
        <el-empty v-if="!loadingEmployees && !employees.length" description="暂无员工账号" />
      </div>
    </section>

    <section v-show="activeTab === 'templates'" class="authorization-panel">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="系统默认角色保持只读；需要调整时先复制为自定义角色，再配置逐项权限。"
      />
      <el-table v-loading="loadingTemplates" :data="roleTemplates" class="master-table desktop-only" empty-text="暂无角色模板">
        <el-table-column label="角色" min-width="220">
          <template #default="{ row }">
            <div class="primary-cell">
              <strong>{{ row.name }}</strong>
              <span>{{ row.code }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="类型" width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="row.protected ? 'info' : 'success'">{{ row.protected ? '系统默认' : '自定义' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="说明" min-width="240" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '-' }}</template>
        </el-table-column>
        <el-table-column label="权限数" width="90" align="right">
          <template #default="{ row }">{{ row.permissions.length }}</template>
        </el-table-column>
        <el-table-column prop="assignmentCount" label="使用人数" width="100" align="right" />
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">{{ row.status === 'ACTIVE' ? '启用' : '停用' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.protected" text :icon="CopyDocument" @click="openTemplateEditor(row, true)">复制</el-button>
            <el-button v-else text :icon="Edit" @click="openTemplateEditor(row)">编辑</el-button>
            <el-button v-if="!row.protected && row.status === 'ACTIVE'" text type="warning" @click="disableTemplate(row)">停用</el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-loading="loadingTemplates" class="mobile-list mobile-only">
        <article v-for="role in roleTemplates" :key="role.code" class="mobile-item">
          <div class="mobile-item__heading">
            <div class="primary-cell"><strong>{{ role.name }}</strong><span>{{ role.code }}</span></div>
            <el-tag size="small" :type="role.protected ? 'info' : 'success'">{{ role.protected ? '默认' : '自定义' }}</el-tag>
          </div>
          <p class="mobile-item__description">{{ role.description || '暂无说明' }}</p>
          <div class="mobile-item__meta">{{ role.permissions.length }} 项权限 · {{ role.assignmentCount }} 人使用</div>
          <el-button class="mobile-item__action" type="primary" plain :icon="role.protected ? CopyDocument : Edit" @click="openTemplateEditor(role, role.protected)">
            {{ role.protected ? '复制角色' : '编辑角色' }}
          </el-button>
        </article>
      </div>
    </section>

    <section v-show="activeTab === 'organizations'" class="authorization-panel">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="管理部门的直属在职员工自动获得全部有效项目访问权；个人禁用项仍可单独扣减。"
      />
      <el-table v-loading="loadingOrganizations" :data="organizations" class="master-table desktop-only" empty-text="暂无部门">
        <el-table-column label="部门" min-width="240">
          <template #default="{ row }">
            <div class="primary-cell"><strong>{{ row.name }}</strong><span>{{ row.code }}</span></div>
          </template>
        </el-table-column>
        <el-table-column prop="activeMemberCount" label="在职员工" width="120" align="right" />
        <el-table-column label="授权方式" min-width="220">
          <template #default="{ row }">
            <span v-if="row.managementDepartment">全项目系统授权</span>
            <span v-else class="muted-text">按员工项目角色授权</span>
          </template>
        </el-table-column>
        <el-table-column label="管理部门" width="140" align="center">
          <template #default="{ row }">
            <el-switch
              :model-value="row.managementDepartment"
              :disabled="!isSuperAdmin || changingOrganizationId === row.organizationUnitId"
              :loading="changingOrganizationId === row.organizationUnitId"
              @change="(value) => changeOrganizationManagement(row, Boolean(value))"
            />
          </template>
        </el-table-column>
      </el-table>

      <div v-loading="loadingOrganizations" class="mobile-list mobile-only">
        <article v-for="row in organizations" :key="row.organizationUnitId" class="mobile-item">
          <div class="mobile-item__heading">
            <div class="primary-cell"><strong>{{ row.name }}</strong><span>{{ row.code }} · {{ row.activeMemberCount }} 名在职员工</span></div>
            <el-switch
              :model-value="row.managementDepartment"
              :disabled="!isSuperAdmin || changingOrganizationId === row.organizationUnitId"
              :loading="changingOrganizationId === row.organizationUnitId"
              @change="(value) => changeOrganizationManagement(row, Boolean(value))"
            />
          </div>
          <div class="mobile-item__meta">{{ row.managementDepartment ? '全项目系统授权' : '按员工项目角色授权' }}</div>
        </article>
      </div>
    </section>

    <el-dialog v-model="createDialogVisible" title="新增员工" width="min(520px, 94vw)">
      <el-form label-position="top" class="employee-create-form">
        <el-form-item label="用户名"><el-input v-model.trim="createForm.username" maxlength="32" /></el-form-item>
        <el-form-item label="手机号"><el-input v-model.trim="createForm.phoneNumber" maxlength="11" /></el-form-item>
        <el-form-item label="姓名"><el-input v-model.trim="createForm.displayName" maxlength="128" /></el-form-item>
        <el-form-item label="部门"><el-input v-model.trim="createForm.departmentName" placeholder="可选" maxlength="128" /></el-form-item>
        <el-form-item label="初始密码"><el-input v-model="createForm.password" type="password" show-password maxlength="64" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="createAccount">创建员工</el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="employeeDrawerVisible" title="员工授权" size="820px" class="authorization-drawer">
      <div v-if="employeeDetail" class="drawer-content">
        <header class="employee-heading">
          <div>
            <h2>{{ employeeDetail.displayName }}</h2>
            <p>{{ employeeDetail.departmentName || '未设置部门' }} · {{ employeeDetail.phoneNumber || employeeDetail.username }}</p>
          </div>
          <el-tag :type="statusTagType(employeeDetail.status)">{{ statusText(employeeDetail.status) }}</el-tag>
        </header>

        <el-tabs v-model="employeeSection" class="drawer-tabs">
          <el-tab-pane label="项目角色" name="projects">
            <el-alert v-if="employeeHasManagementAccess" type="success" :closable="false" show-icon title="该员工拥有全项目系统授权；下方手工项目角色用于具体岗位权限。" />
            <div class="batch-toolbar">
              <el-select v-model="selectedProjectIds" multiple filterable collapse-tags collapse-tags-tooltip placeholder="选择项目" class="batch-projects">
                <el-option v-for="project in assignableProjects" :key="project.id" :label="`${project.code} ${project.name}`" :value="project.id" />
              </el-select>
              <el-select v-model="batchRoleCode" placeholder="选择角色" class="batch-role">
                <el-option v-for="role in roleOptions" :key="role.code" :label="role.name" :value="role.code" />
              </el-select>
              <el-segmented v-model="batchMode" :options="batchModeOptions" />
              <el-button :disabled="!selectedProjectIds.length || !batchRoleCode" @click="applyBatchRole">应用</el-button>
            </div>

            <el-table :data="assignableProjects" class="master-table project-role-table desktop-only" max-height="430">
              <el-table-column label="项目" min-width="240">
                <template #default="{ row }"><div class="primary-cell"><strong>{{ row.name }}</strong><span>{{ row.code }}</span></div></template>
              </el-table-column>
              <el-table-column label="角色（可多选）" min-width="420">
                <template #default="{ row }">
                  <el-checkbox-group :model-value="roleCodesForProject(row.id)" @change="(codes) => setProjectRoles(row.id, codes as string[])">
                    <el-checkbox v-for="role in roleOptions" :key="role.code" :value="role.code">{{ role.name }}</el-checkbox>
                  </el-checkbox-group>
                </template>
              </el-table-column>
            </el-table>

            <div class="project-role-mobile mobile-only">
              <article v-for="project in assignableProjects" :key="project.id" class="mobile-item">
                <div class="primary-cell"><strong>{{ project.name }}</strong><span>{{ project.code }}</span></div>
                <el-checkbox-group :model-value="roleCodesForProject(project.id)" @change="(codes) => setProjectRoles(project.id, codes as string[])">
                  <el-checkbox v-for="role in roleOptions" :key="role.code" :value="role.code">{{ role.name }}</el-checkbox>
                </el-checkbox-group>
              </article>
            </div>
            <div class="drawer-actions"><el-button type="primary" :loading="savingEmployee" @click="saveProjectRoles">预览并保存项目角色</el-button></div>
          </el-tab-pane>

          <el-tab-pane label="公司身份" name="identity">
            <section class="identity-section">
              <h3>生效身份</h3>
              <div class="tag-line">
                <el-tag v-for="code in employeeDetail.systemRoleCodes" :key="code" :type="systemRoleTagType(code)">{{ systemRoleName(code) }}</el-tag>
                <span v-if="!employeeDetail.systemRoleCodes.length" class="muted-text">普通员工</span>
              </div>
              <p v-if="inheritedSystemRoles.length" class="source-note">部门继承：{{ inheritedSystemRoles.map(systemRoleName).join('、') }}</p>
            </section>
            <section class="identity-section">
              <h3>直属系统角色</h3>
              <el-checkbox-group v-model="directSystemRoleDraft" :disabled="!isSuperAdmin">
                <el-checkbox v-for="role in systemRoleOptions" :key="role.code" :value="role.code">{{ role.name }}</el-checkbox>
              </el-checkbox-group>
              <p class="source-note">只有超级管理员可以修改。超级管理员拥有平台最高权限；公司管理层拥有全部项目权限，但仍受个人禁用项约束。</p>
              <div class="drawer-actions"><el-button type="primary" :disabled="!isSuperAdmin" :loading="savingEmployee" @click="saveSystemRoles">预览并保存系统角色</el-button></div>
            </section>
          </el-tab-pane>

          <el-tab-pane label="个人禁用项" name="denials">
            <el-alert :type="employeeDenialsEditable ? 'info' : 'warning'" :closable="false" show-icon :title="denialBoundaryMessage" />
            <section class="denial-section">
              <div class="section-heading"><div><h3>禁用项目</h3><p>员工将无法进入所选项目。</p></div><el-button :icon="Plus" :disabled="!employeeDenialsEditable" @click="addProjectDenial">添加</el-button></div>
              <div v-for="(item, index) in projectDenialDrafts" :key="`project-${index}`" class="denial-row">
                <el-select v-model="item.projectId" :disabled="!employeeDenialsEditable" filterable placeholder="选择项目">
                  <el-option v-for="project in assignableProjects" :key="project.id" :label="`${project.code} ${project.name}`" :value="project.id" />
                </el-select>
                <el-input v-model.trim="item.reason" :disabled="!employeeDenialsEditable" maxlength="512" placeholder="填写禁用原因" />
                <el-button :icon="Delete" :disabled="!employeeDenialsEditable" circle plain aria-label="移除项目禁用" @click="projectDenialDrafts.splice(index, 1)" />
              </div>
              <el-empty v-if="!projectDenialDrafts.length" :image-size="52" description="未设置项目禁用" />
            </section>
            <section class="denial-section">
              <div class="section-heading"><div><h3>禁用功能</h3><p>可全局禁用，也可只禁用某个项目中的功能。</p></div><el-button :icon="Plus" :disabled="!employeeDenialsEditable" @click="addPermissionDenial">添加</el-button></div>
              <div v-for="(item, index) in permissionDenialDrafts" :key="`permission-${index}`" class="denial-row denial-row--permission">
                <el-select v-model="item.permissionCode" :disabled="!employeeDenialsEditable" filterable placeholder="选择功能">
                  <el-option v-for="permission in projectPermissions" :key="permission.permissionCode" :label="`${moduleName(permission.moduleCode)} · ${permission.name}`" :value="permission.permissionCode" />
                </el-select>
                <el-select v-model="item.projectId" :disabled="!employeeDenialsEditable" clearable filterable placeholder="全部项目">
                  <el-option v-for="project in assignableProjects" :key="project.id" :label="project.name" :value="project.id" />
                </el-select>
                <el-input v-model.trim="item.reason" :disabled="!employeeDenialsEditable" maxlength="512" placeholder="填写禁用原因" />
                <el-button :icon="Delete" :disabled="!employeeDenialsEditable" circle plain aria-label="移除功能禁用" @click="permissionDenialDrafts.splice(index, 1)" />
              </div>
              <el-empty v-if="!permissionDenialDrafts.length" :image-size="52" description="未设置功能禁用" />
            </section>
            <div class="drawer-actions"><el-button type="primary" :disabled="!employeeDenialsEditable" :loading="savingEmployee" @click="saveDenials">预览并保存禁用项</el-button></div>
          </el-tab-pane>
        </el-tabs>
      </div>
    </el-drawer>

    <el-drawer v-model="templateDrawerVisible" :title="templateEditorTitle" size="820px" class="authorization-drawer">
      <div class="drawer-content">
        <el-form label-position="top" class="template-form">
          <div class="form-grid">
            <el-form-item label="角色代码"><el-input v-model.trim="templateDraft.code" :disabled="editingTemplateCode !== null" maxlength="64" placeholder="例如 COST_MANAGER" /></el-form-item>
            <el-form-item label="角色名称"><el-input v-model.trim="templateDraft.name" maxlength="128" /></el-form-item>
          </div>
          <el-form-item label="角色说明"><el-input v-model.trim="templateDraft.description" maxlength="255" /></el-form-item>
          <el-form-item label="状态"><el-switch v-model="templateDraft.active" active-text="启用" inactive-text="停用" /></el-form-item>
        </el-form>

        <section class="permission-editor">
          <div class="section-heading"><div><h3>逐项权限</h3><p>勾选功能并设置数据范围，角色会把这些权限作为一个可复用权限包。</p></div></div>
          <section v-for="group in permissionGroups" :key="group.moduleCode" class="permission-group">
            <h4>{{ moduleName(group.moduleCode) }}</h4>
            <div v-for="permission in group.permissions" :key="permission.permissionCode" class="permission-row">
              <el-checkbox :model-value="templatePermissionSelected(permission.permissionCode)" @change="(checked) => toggleTemplatePermission(permission.permissionCode, Boolean(checked))">
                {{ permission.name }}
              </el-checkbox>
              <el-select v-if="templatePermissionSelected(permission.permissionCode)" :model-value="templatePermissionScope(permission.permissionCode)" @change="(scope) => setTemplatePermissionScope(permission.permissionCode, String(scope))">
                <el-option v-for="scope in dataScopeOptions" :key="scope.value" :label="scope.label" :value="scope.value" />
              </el-select>
            </div>
          </section>
        </section>
        <div class="drawer-actions">
          <el-button @click="templateDrawerVisible = false">取消</el-button>
          <el-button type="primary" :loading="savingTemplate" @click="saveTemplate">预览并保存角色</el-button>
        </div>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CopyDocument, Delete, Edit, MoreFilled, Plus, Refresh, Search } from '@element-plus/icons-vue';

import { ApiRequestError } from '@/app/http';
import {
  commitAuthorizationChange,
  fetchEmployeeAuthorizationExceptions,
  fetchOrganizationAuthorizations,
  fetchProjectPermissions,
  fetchProjectRoleTemplates,
  previewAuthorizationChange
} from '@/modules/core/api/authorization';
import {
  createEmployee,
  deleteEmployee,
  fetchAssignableProjects,
  fetchEmployeeDetail,
  fetchEmployees,
  fetchProjectRoleOptions,
  updateEmployeeStatus
} from '@/modules/core/api/employees';
import type {
  AssignableProject,
  AuthorizationChange,
  EmployeeAuthorizationExceptions,
  EmployeeDetail,
  EmployeePermissionDenial,
  EmployeeProjectDenial,
  EmployeeSummary,
  OrganizationUnitAuthorization,
  ProjectPermission,
  ProjectRoleOption,
  ProjectRoleTemplate
} from '@/modules/core/api/types';
import {
  applyRoleToProjects,
  formatAuthorizationChangeSummary,
  groupProjectRoleAssignments,
  inheritedSystemRoleCodes,
  type ProjectRoleGroup
} from '@/modules/core/utils/authorizationCenter';
import { useAuthStore } from '@/stores/auth';

type ActiveTab = 'employees' | 'templates' | 'organizations';
type EmployeeStatus = 'ACTIVE' | 'DISABLED';
type BatchMode = 'ADD' | 'REMOVE';

const authStore = useAuthStore();
const activeTab = ref<ActiveTab>('employees');
const filters = reactive({ keyword: '', status: '' as '' | EmployeeStatus });
const employees = ref<EmployeeSummary[]>([]);
const assignableProjects = ref<AssignableProject[]>([]);
const roleOptions = ref<ProjectRoleOption[]>([]);
const roleTemplates = ref<ProjectRoleTemplate[]>([]);
const projectPermissions = ref<ProjectPermission[]>([]);
const organizations = ref<OrganizationUnitAuthorization[]>([]);
const loadingEmployees = ref(false);
const loadingTemplates = ref(false);
const loadingOrganizations = ref(false);
const creating = ref(false);
const savingEmployee = ref(false);
const savingTemplate = ref(false);
const changingOrganizationId = ref<number | null>(null);
const createDialogVisible = ref(false);
const employeeDrawerVisible = ref(false);
const templateDrawerVisible = ref(false);
const employeeSection = ref('projects');
const employeeDetail = ref<EmployeeDetail | null>(null);
const employeeExceptions = ref<EmployeeAuthorizationExceptions | null>(null);
const projectRoleDrafts = ref<ProjectRoleGroup[]>([]);
const directSystemRoleDraft = ref<string[]>([]);
const projectDenialDrafts = ref<Array<{ projectId: number | null; reason: string }>>([]);
const permissionDenialDrafts = ref<Array<{ permissionCode: string; projectId: number | null; reason: string }>>([]);
const selectedProjectIds = ref<number[]>([]);
const batchRoleCode = ref('');
const batchMode = ref<BatchMode>('ADD');
const editingTemplateCode = ref<string | null>(null);
const templateDraft = reactive({
  code: '',
  name: '',
  description: '',
  active: true,
  permissions: [] as Array<{ permissionCode: string; dataScope: string }>
});
const createForm = reactive({ username: '', phoneNumber: '', displayName: '', departmentName: '', password: '' });

const batchModeOptions = [
  { label: '添加', value: 'ADD' },
  { label: '移除', value: 'REMOVE' }
];
const systemRoleOptions = [
  { code: 'SUPER_ADMIN', name: '超级管理员' },
  { code: 'COMPANY_MANAGEMENT', name: '公司管理层' }
];
const dataScopeOptions = [
  { value: 'SELF', label: '本人' },
  { value: 'UNIT', label: '本单位' },
  { value: 'DISCIPLINE', label: '本专业' },
  { value: 'SHARED', label: '共享范围' },
  { value: 'PROJECT', label: '当前项目' }
];

const isSuperAdmin = computed(() => (authStore.currentUser?.systemRoleCodes ?? []).includes('SUPER_ADMIN'));
const employeeHasManagementAccess = computed(() => employeeDetail.value?.systemRoleCodes.includes('COMPANY_MANAGEMENT') ?? false);
const employeeIsSuperAdmin = computed(() => employeeDetail.value?.systemRoleCodes.includes('SUPER_ADMIN') ?? false);
const employeeDenialsEditable = computed(() => Boolean(employeeDetail.value)
  && !employeeIsSuperAdmin.value
  && (isSuperAdmin.value || !employeeHasManagementAccess.value));
const denialBoundaryMessage = computed(() => {
  if (employeeIsSuperAdmin.value) return '超级管理员不适用个人禁用项，平台最高权限仍受资源完整性规则约束。';
  if (employeeHasManagementAccess.value && !isSuperAdmin.value) return '只有超级管理员可以修改公司管理层的个人禁用项。';
  return '禁用项只做减法，不会给员工增加任何原本没有的权限。';
});
const inheritedSystemRoles = computed(() => employeeDetail.value
  ? inheritedSystemRoleCodes(employeeDetail.value.systemRoleCodes, employeeDetail.value.directSystemRoleCodes)
  : []);
const templateEditorTitle = computed(() => editingTemplateCode.value ? '编辑自定义角色' : '新建自定义角色');
const permissionGroups = computed(() => {
  const grouped = new Map<string, ProjectPermission[]>();
  projectPermissions.value.forEach((permission) => {
    const list = grouped.get(permission.moduleCode) ?? [];
    list.push(permission);
    grouped.set(permission.moduleCode, list);
  });
  return [...grouped.entries()].map(([moduleCode, permissions]) => ({ moduleCode, permissions }));
});

onMounted(async () => {
  await Promise.all([loadEmployees(), loadEmployeeOptions()]);
});

async function onTabChange(name: string | number) {
  if (name === 'templates') await loadTemplates();
  if (name === 'organizations') await loadOrganizations();
}

async function refreshActiveTab() {
  if (activeTab.value === 'employees') await Promise.all([loadEmployees(), loadEmployeeOptions()]);
  if (activeTab.value === 'templates') await loadTemplates(true);
  if (activeTab.value === 'organizations') await loadOrganizations(true);
}

async function loadEmployees() {
  loadingEmployees.value = true;
  try {
    employees.value = await fetchEmployees({ keyword: filters.keyword || undefined, status: filters.status });
  } catch (error) {
    showError(error, '员工列表加载失败');
  } finally {
    loadingEmployees.value = false;
  }
}

async function loadEmployeeOptions() {
  try {
    const [projects, roles] = await Promise.all([fetchAssignableProjects(), fetchProjectRoleOptions()]);
    assignableProjects.value = projects;
    roleOptions.value = roles;
    if (!batchRoleCode.value) batchRoleCode.value = roles[0]?.code ?? '';
  } catch (error) {
    showError(error, '授权选项加载失败');
  }
}

async function loadTemplates(force = false) {
  if (roleTemplates.value.length && projectPermissions.value.length && !force) return;
  loadingTemplates.value = true;
  try {
    [roleTemplates.value, projectPermissions.value] = await Promise.all([
      fetchProjectRoleTemplates(),
      fetchProjectPermissions()
    ]);
  } catch (error) {
    showError(error, '角色模板加载失败');
  } finally {
    loadingTemplates.value = false;
  }
}

async function loadOrganizations(force = false) {
  if (organizations.value.length && !force) return;
  loadingOrganizations.value = true;
  try {
    organizations.value = await fetchOrganizationAuthorizations();
  } catch (error) {
    showError(error, '部门授权加载失败');
  } finally {
    loadingOrganizations.value = false;
  }
}

async function openEmployee(userId: number) {
  try {
    const [detail, exceptions] = await Promise.all([
      fetchEmployeeDetail(userId),
      fetchEmployeeAuthorizationExceptions(userId)
    ]);
    employeeDetail.value = detail;
    employeeExceptions.value = exceptions;
    projectRoleDrafts.value = groupProjectRoleAssignments(detail.projectRoles);
    directSystemRoleDraft.value = [...detail.directSystemRoleCodes];
    projectDenialDrafts.value = exceptions.projectDenials.map(toProjectDenialDraft);
    permissionDenialDrafts.value = exceptions.permissionDenials.map(toPermissionDenialDraft);
    selectedProjectIds.value = [];
    employeeSection.value = 'projects';
    employeeDrawerVisible.value = true;
  } catch (error) {
    showError(error, '员工授权加载失败');
  }
}

function roleCodesForProject(projectId: number) {
  return projectRoleDrafts.value.find((item) => item.projectId === projectId)?.roleCodes ?? [];
}

function setProjectRoles(projectId: number, roleCodes: string[]) {
  const next = projectRoleDrafts.value.filter((item) => item.projectId !== projectId);
  const normalized = [...new Set(roleCodes)].sort();
  if (normalized.length) next.push({ projectId, roleCodes: normalized });
  projectRoleDrafts.value = next.sort((left, right) => left.projectId - right.projectId);
}

function applyBatchRole() {
  projectRoleDrafts.value = applyRoleToProjects(
    projectRoleDrafts.value,
    selectedProjectIds.value,
    batchRoleCode.value,
    batchMode.value === 'ADD'
  );
  ElMessage.success('已更新草稿，确认保存后生效');
}

async function saveProjectRoles() {
  if (!employeeDetail.value) return;
  savingEmployee.value = true;
  const change = emptyChange('EMPLOYEE_PROJECT_ROLES');
  change.targetUserId = employeeDetail.value.userId;
  change.assignments = projectRoleDrafts.value.map((item) => ({ projectId: item.projectId, roleCodes: item.roleCodes }));
  try {
    await confirmAndCommit(change, '确认项目角色变更');
    await reloadOpenEmployee();
    ElMessage.success('项目角色已更新');
  } catch (error) {
    handleMutationError(error, '项目角色保存失败');
  } finally {
    savingEmployee.value = false;
  }
}

async function saveSystemRoles() {
  if (!employeeDetail.value) return;
  savingEmployee.value = true;
  const change = emptyChange('EMPLOYEE_SYSTEM_ROLES');
  change.targetUserId = employeeDetail.value.userId;
  change.systemRoleCodes = [...directSystemRoleDraft.value];
  try {
    await confirmAndCommit(change, '确认系统角色变更');
    await reloadOpenEmployee();
    ElMessage.success('系统角色已更新');
  } catch (error) {
    handleMutationError(error, '系统角色保存失败');
  } finally {
    savingEmployee.value = false;
  }
}

function addProjectDenial() {
  projectDenialDrafts.value.push({ projectId: null, reason: '' });
}

function addPermissionDenial() {
  permissionDenialDrafts.value.push({ permissionCode: '', projectId: null, reason: '' });
}

async function saveDenials() {
  if (!employeeDetail.value) return;
  if (projectDenialDrafts.value.some((item) => !item.projectId || !item.reason.trim())
    || permissionDenialDrafts.value.some((item) => !item.permissionCode || !item.reason.trim())) {
    ElMessage.error('请补齐禁用对象和原因');
    return;
  }
  savingEmployee.value = true;
  const change = emptyChange('EMPLOYEE_DENIALS');
  change.targetUserId = employeeDetail.value.userId;
  change.projectDenials = projectDenialDrafts.value.map((item) => ({ projectId: Number(item.projectId), reason: item.reason.trim() }));
  change.permissionDenials = permissionDenialDrafts.value.map((item) => ({
    permissionCode: item.permissionCode,
    projectId: item.projectId,
    reason: item.reason.trim()
  }));
  try {
    await confirmAndCommit(change, '确认个人禁用项变更');
    await reloadOpenEmployee();
    ElMessage.success('个人禁用项已更新');
  } catch (error) {
    handleMutationError(error, '个人禁用项保存失败');
  } finally {
    savingEmployee.value = false;
  }
}

async function reloadOpenEmployee() {
  if (!employeeDetail.value) return;
  const userId = employeeDetail.value.userId;
  const section = employeeSection.value;
  await openEmployee(userId);
  employeeSection.value = section;
  await loadEmployees();
}

async function changeOrganizationManagement(row: OrganizationUnitAuthorization, enabled: boolean) {
  changingOrganizationId.value = row.organizationUnitId;
  const change = emptyChange('ORGANIZATION_MANAGEMENT');
  change.targetOrganizationUnitId = row.organizationUnitId;
  change.managementEnabled = enabled;
  try {
    await confirmAndCommit(change, enabled ? '设为管理部门' : '取消管理部门');
    await loadOrganizations(true);
    ElMessage.success(enabled ? '已设为管理部门' : '已取消管理部门');
  } catch (error) {
    handleMutationError(error, '部门授权更新失败');
    await loadOrganizations(true);
  } finally {
    changingOrganizationId.value = null;
  }
}

async function openTemplateEditor(template?: ProjectRoleTemplate, copy = false) {
  await loadTemplates();
  editingTemplateCode.value = template && !copy ? template.code : null;
  templateDraft.code = template && !copy ? template.code : '';
  templateDraft.name = template ? (copy ? `${template.name}副本` : template.name) : '';
  templateDraft.description = template?.description ?? '';
  templateDraft.active = template ? template.status === 'ACTIVE' : true;
  templateDraft.permissions = template?.permissions.map((permission) => ({
    permissionCode: permission.permissionCode,
    dataScope: permission.dataScope
  })) ?? [];
  templateDrawerVisible.value = true;
}

function templatePermissionSelected(permissionCode: string) {
  return templateDraft.permissions.some((item) => item.permissionCode === permissionCode);
}

function templatePermissionScope(permissionCode: string) {
  return templateDraft.permissions.find((item) => item.permissionCode === permissionCode)?.dataScope ?? 'PROJECT';
}

function toggleTemplatePermission(permissionCode: string, selected: boolean) {
  templateDraft.permissions = templateDraft.permissions.filter((item) => item.permissionCode !== permissionCode);
  if (selected) templateDraft.permissions.push({ permissionCode, dataScope: 'PROJECT' });
}

function setTemplatePermissionScope(permissionCode: string, dataScope: string) {
  const item = templateDraft.permissions.find((permission) => permission.permissionCode === permissionCode);
  if (item) item.dataScope = dataScope;
}

async function saveTemplate() {
  const code = templateDraft.code.trim().toUpperCase();
  if (!/^[A-Z][A-Z0-9_]{2,63}$/.test(code)) {
    ElMessage.error('角色代码需以字母开头，仅使用大写字母、数字和下划线');
    return;
  }
  if (!templateDraft.name.trim()) {
    ElMessage.error('请输入角色名称');
    return;
  }
  savingTemplate.value = true;
  const change = emptyChange('PROJECT_ROLE_TEMPLATE');
  change.roleTemplate = {
    code,
    name: templateDraft.name.trim(),
    description: templateDraft.description.trim(),
    status: templateDraft.active ? 'ACTIVE' : 'DISABLED',
    permissions: [...templateDraft.permissions].sort((left, right) => left.permissionCode.localeCompare(right.permissionCode))
  };
  try {
    await confirmAndCommit(change, '确认角色模板变更');
    templateDrawerVisible.value = false;
    await loadTemplates(true);
    await loadEmployeeOptions();
    ElMessage.success('角色模板已更新');
  } catch (error) {
    handleMutationError(error, '角色模板保存失败');
  } finally {
    savingTemplate.value = false;
  }
}

async function disableTemplate(template: ProjectRoleTemplate) {
  const change = emptyChange('PROJECT_ROLE_TEMPLATE');
  change.roleTemplate = {
    code: template.code,
    name: template.name,
    description: template.description ?? '',
    status: 'DISABLED',
    permissions: template.permissions.map((permission) => ({ permissionCode: permission.permissionCode, dataScope: permission.dataScope }))
  };
  try {
    await confirmAndCommit(change, '停用自定义角色');
    await loadTemplates(true);
    await loadEmployeeOptions();
    ElMessage.success('角色已停用');
  } catch (error) {
    handleMutationError(error, '角色停用失败');
  }
}

async function confirmAndCommit<T>(change: AuthorizationChange, title: string) {
  const preview = await previewAuthorizationChange(change);
  await ElMessageBox.confirm(
    formatAuthorizationChangeSummary(preview.summary),
    title,
    { type: 'warning', confirmButtonText: '确认应用', cancelButtonText: '取消' }
  );
  return commitAuthorizationChange<T>(preview.changeToken, change);
}

function emptyChange(changeType: AuthorizationChange['changeType']): AuthorizationChange {
  return {
    changeType,
    targetUserId: null,
    assignments: [],
    projectDenials: [],
    permissionDenials: [],
    targetOrganizationUnitId: null,
    managementEnabled: null,
    systemRoleCodes: [],
    roleTemplate: null
  };
}

function handleMutationError(error: unknown, fallback: string) {
  if (error === 'cancel' || error === 'close') return;
  if (error instanceof ApiRequestError && error.apiCode === 'CORE_AUTHORIZATION_VERSION_CONFLICT') {
    ElMessage.error('权限已被其他管理员更新，请刷新后重新确认');
    return;
  }
  showError(error, fallback);
}

function showError(error: unknown, fallback: string) {
  ElMessage.error(error instanceof Error ? error.message : fallback);
}

function openCreateDialog() {
  Object.assign(createForm, { username: '', phoneNumber: '', displayName: '', departmentName: '', password: '' });
  createDialogVisible.value = true;
}

async function createAccount() {
  if (!/^[A-Za-z][A-Za-z0-9._-]{2,31}$/.test(createForm.username)) return void ElMessage.error('用户名格式不正确');
  if (!/^1[3-9]\d{9}$/.test(createForm.phoneNumber)) return void ElMessage.error('请输入有效手机号');
  if (!createForm.displayName || createForm.password.length < 6) return void ElMessage.error('请填写姓名，初始密码至少 6 位');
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
    ElMessage.success('员工已创建');
  } catch (error) {
    showError(error, '员工创建失败');
  } finally {
    creating.value = false;
  }
}

async function handleEmployeeCommand(command: string | number | object, row: EmployeeSummary) {
  if (command === 'delete') await deleteAccount(row);
  if (command === 'enable' || command === 'disable') await toggleStatus(row);
}

async function toggleStatus(row: EmployeeSummary) {
  const nextStatus: EmployeeStatus = row.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE';
  try {
    await ElMessageBox.confirm(nextStatus === 'DISABLED' ? '停用后该员工不能继续登录。' : '启用后该员工可重新登录。', nextStatus === 'DISABLED' ? '停用员工' : '启用员工', { type: 'warning' });
    await updateEmployeeStatus(row.userId, nextStatus);
    await loadEmployees();
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') showError(error, '账号状态更新失败');
  }
}

async function deleteAccount(row: EmployeeSummary) {
  try {
    await ElMessageBox.confirm('账号将被软删除，项目数据和文件不会删除。', '删除员工账号', { type: 'warning', confirmButtonText: '删除账号' });
    await deleteEmployee(row.userId);
    await loadEmployees();
    ElMessage.success('员工账号已删除');
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') showError(error, '删除失败');
  }
}

function toProjectDenialDraft(item: EmployeeProjectDenial) {
  return { projectId: item.projectId as number | null, reason: item.reason };
}

function toPermissionDenialDraft(item: EmployeePermissionDenial) {
  return { permissionCode: item.permissionCode, projectId: item.projectId, reason: item.reason };
}

function statusText(status: EmployeeStatus) { return status === 'ACTIVE' ? '启用' : '停用'; }
function statusTagType(status: EmployeeStatus) { return status === 'ACTIVE' ? 'success' : 'info'; }
function systemRoleName(code: string) {
  return ({ SUPER_ADMIN: '超级管理员', COMPANY_MANAGEMENT: '公司管理层' } as Record<string, string>)[code] ?? code;
}
function systemRoleTagType(code: string) { return code === 'SUPER_ADMIN' ? 'danger' : 'warning'; }
function moduleName(code: string) {
  return ({ CORE: '平台基础', DATA_STEWARD: '数据治理', COLLAB: '项目协同', VISUALIZATION: 'BIM 与模型', WORK_CENTER: '工作中心' } as Record<string, string>)[code] ?? code;
}
</script>

<style scoped>
.authorization-page { min-width: 0; }
.authorization-tabs { margin-top: -4px; }
.authorization-panel { display: grid; gap: 14px; min-width: 0; }
.toolbar-row { display: flex; gap: 10px; justify-content: flex-end; }
.employee-search { width: min(360px, 100%); }
.employee-status-filter { width: 140px; }
.primary-cell { display: grid; gap: 3px; min-width: 0; }
.primary-cell strong { color: var(--zy-text-strong); font-weight: var(--zy-fw-semi); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.primary-cell span, .muted-text, .source-note, .mobile-item__meta { color: var(--zy-text-muted); font-size: var(--zy-fs-xs); }
.tag-line { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.mobile-only { display: none; }
.mobile-list { gap: 10px; }
.mobile-item { display: grid; gap: 10px; padding: 14px; border: 1px solid var(--zy-border); border-radius: 8px; background: var(--zy-surface); min-width: 0; }
.mobile-item__heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; min-width: 0; }
.mobile-item__description { margin: 0; color: var(--zy-text-secondary); font-size: var(--zy-fs-sm); }
.mobile-item__action { width: 100%; min-height: 44px; }
.drawer-content { display: grid; gap: 18px; min-width: 0; padding-bottom: 18px; }
.employee-heading { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; padding-bottom: 14px; border-bottom: 1px solid var(--zy-border); }
.employee-heading h2, .identity-section h3, .denial-section h3, .section-heading h3, .permission-editor h3, .permission-group h4 { margin: 0; color: var(--zy-text-strong); letter-spacing: 0; }
.employee-heading h2 { font-size: 20px; }
.employee-heading p, .section-heading p { margin: 5px 0 0; color: var(--zy-text-muted); font-size: var(--zy-fs-sm); }
.drawer-tabs { min-width: 0; }
.batch-toolbar { display: grid; grid-template-columns: minmax(240px, 1fr) minmax(150px, 220px) auto auto; gap: 8px; align-items: center; margin: 14px 0; }
.batch-projects, .batch-role { width: 100%; }
.project-role-table :deep(.el-checkbox-group) { display: flex; flex-wrap: wrap; gap: 4px 12px; }
.drawer-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 18px; padding-top: 14px; border-top: 1px solid var(--zy-border); }
.identity-section, .denial-section, .permission-editor { padding: 16px 0; border-bottom: 1px solid var(--zy-border); }
.identity-section { display: grid; gap: 12px; }
.section-heading { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.denial-row { display: grid; grid-template-columns: minmax(180px, 0.8fr) minmax(220px, 1.2fr) 36px; gap: 8px; align-items: center; margin-bottom: 8px; }
.denial-row--permission { grid-template-columns: minmax(210px, 1fr) minmax(150px, 0.7fr) minmax(200px, 1fr) 36px; }
.form-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.permission-group { padding: 14px 0; border-top: 1px solid var(--zy-border); }
.permission-group h4 { margin-bottom: 10px; font-size: var(--zy-fs-sm); }
.permission-row { display: grid; grid-template-columns: minmax(220px, 1fr) 150px; gap: 12px; align-items: center; min-height: 44px; }
.project-role-mobile { gap: 10px; }
.project-role-mobile :deep(.el-checkbox-group) { display: grid; gap: 8px; margin-top: 8px; }

@media (max-width: 900px) {
  .desktop-only { display: none !important; }
  .mobile-only { display: grid; }
  .batch-toolbar { grid-template-columns: 1fr 1fr; }
  .denial-row, .denial-row--permission { grid-template-columns: 1fr 1fr 36px; }
  .denial-row--permission .el-input { grid-column: 1 / 3; }
}

@media (max-width: 760px) {
  .toolbar-row { align-items: stretch; flex-direction: column; }
  .employee-search, .employee-status-filter { width: 100%; }
  :global(.authorization-drawer.el-drawer),
  :global(.authorization-drawer .el-drawer) { width: 100% !important; max-width: 100%; }
  :global(.authorization-drawer .el-drawer__body) { padding: 14px; overflow-x: hidden; }
  .authorization-page :deep(.el-tabs__item) { min-height: 44px; padding-inline: 12px; }
  .batch-toolbar, .form-grid { grid-template-columns: 1fr; }
  .denial-row, .denial-row--permission { grid-template-columns: 1fr 36px; }
  .denial-row > :not(button), .denial-row--permission > :not(button) { grid-column: 1; }
  .denial-row > button, .denial-row--permission > button { grid-column: 2; grid-row: 1; }
  .denial-row--permission .el-input { grid-column: 1; }
  .permission-row { grid-template-columns: 1fr; gap: 4px; padding: 8px 0; }
  .drawer-actions { position: sticky; bottom: 0; z-index: 3; background: var(--zy-surface); padding-bottom: max(8px, env(safe-area-inset-bottom)); }
}
</style>
