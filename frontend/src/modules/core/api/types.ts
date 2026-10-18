export interface ApiResponse<T> {
  code: string;
  message: string;
  data: T;
  traceId: string;
  timestamp: string;
}

export interface ProjectSummary {
  id: number;
  code: string;
  name: string;
  industryType: string;
  status: string;
  projectManagerName: string | null;
  roleCode: string;
  roleName: string;
}

export interface MenuItem {
  key: string;
  label: string;
  path: string;
  icon: string;
  children?: MenuItem[];
}

export interface CurrentUser {
  userId: number;
  username: string;
  displayName: string;
  phoneNumber: string | null;
  departmentName: string | null;
  lastLoginAt: string | null;
  currentProject: ProjectSummary | null;
  projects: ProjectSummary[];
  permissions: string[];
  menus: MenuItem[];
  systemRoleCodes: string[];
}

export interface SessionTokenResponse {
  tokenType: string;
  accessToken: string;
  accessTokenExpiresAt: string;
  refreshToken: string;
  refreshTokenExpiresAt: string;
  currentProjectId: number | null;
}

export interface HomeMetric {
  label: string;
  value: number;
  unit: string;
}

export interface HomeOverview {
  projectId: number;
  projectCode: string;
  projectName: string;
  metrics: HomeMetric[];
  notices: string[];
}

export interface RegisterResponse {
  userId: number;
  username: string;
  phoneNumber: string;
  displayName: string;
  departmentName: string | null;
  status: 'ACTIVE' | 'DISABLED';
  projectAuthorized: boolean;
}

export interface EmployeeSummary {
  userId: number;
  username: string;
  phoneNumber: string | null;
  displayName: string;
  departmentName: string | null;
  status: 'ACTIVE' | 'DISABLED';
  projectCount: number;
  projectRoleCount: number;
  systemRoleCodes: string[];
  directSystemRoleCodes: string[];
  lastLoginAt: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface EmployeeProjectRoleAssignment {
  projectId: number;
  projectCode: string;
  projectName: string;
  roleCode: string;
  roleName: string;
}

export interface EmployeeDetail {
  userId: number;
  username: string;
  phoneNumber: string | null;
  displayName: string;
  departmentName: string | null;
  status: 'ACTIVE' | 'DISABLED';
  lastLoginAt: string | null;
  createdAt: string;
  updatedAt: string;
  projectRoles: EmployeeProjectRoleAssignment[];
  systemRoleCodes: string[];
  directSystemRoleCodes: string[];
}

export interface EmployeeProjectRoleUpdatePayload {
  assignments: Array<{
    projectId: number;
    roleCode: string;
  }>;
  confirmed: true;
}

export interface EmployeeCreatePayload {
  username: string;
  phoneNumber: string;
  displayName: string;
  departmentName?: string;
  password: string;
}

export interface AssignableProject {
  id: number;
  code: string;
  name: string;
  industryType: string;
  status: string;
}

export interface ProjectRoleOption {
  code: string;
  name: string;
  description: string;
}

export interface EmployeeProjectDenial {
  projectId: number;
  projectCode: string;
  projectName: string;
  reason: string;
}

export interface EmployeePermissionDenial {
  permissionCode: string;
  permissionName: string;
  moduleKey: string;
  projectId: number | null;
  projectCode: string | null;
  projectName: string | null;
  reason: string;
}

export interface EmployeeAuthorizationExceptions {
  userId: number;
  authVersion: number;
  projectDenials: EmployeeProjectDenial[];
  permissionDenials: EmployeePermissionDenial[];
}

export interface OrganizationUnitAuthorization {
  organizationUnitId: number;
  code: string;
  name: string;
  status: string;
  activeMemberCount: number;
  managementDepartment: boolean;
  rowVersion: number;
}

export interface ProjectPermission {
  permissionCode: string;
  name: string;
  moduleCode: string;
  actionCode: string;
}

export interface ProjectRolePermission extends ProjectPermission {
  dataScope: string;
}

export interface ProjectRoleTemplate {
  code: string;
  name: string;
  description: string;
  type: string;
  status: string;
  protected: boolean;
  sortOrder: number;
  permissions: ProjectRolePermission[];
  assignmentCount: number;
  rowVersion: number;
}

export interface AuthorizationProjectRoleAssignment {
  projectId: number;
  roleCodes: string[];
}

export interface AuthorizationProjectDenialInput {
  projectId: number;
  reason: string;
}

export interface AuthorizationPermissionDenialInput {
  permissionCode: string;
  projectId: number | null;
  reason: string;
}

export interface ProjectRoleTemplateChange {
  code: string;
  name: string;
  description: string;
  status: string;
  permissions: Array<{
    permissionCode: string;
    dataScope: string;
  }>;
}

export interface AuthorizationChange {
  changeType:
    | 'EMPLOYEE_PROJECT_ROLES'
    | 'EMPLOYEE_DENIALS'
    | 'ORGANIZATION_MANAGEMENT'
    | 'EMPLOYEE_SYSTEM_ROLES'
    | 'PROJECT_ROLE_TEMPLATE';
  targetUserId: number | null;
  assignments: AuthorizationProjectRoleAssignment[];
  projectDenials: AuthorizationProjectDenialInput[];
  permissionDenials: AuthorizationPermissionDenialInput[];
  targetOrganizationUnitId: number | null;
  managementEnabled: boolean | null;
  systemRoleCodes: string[];
  roleTemplate: ProjectRoleTemplateChange | null;
}

export interface AuthorizationChangeSummary {
  changeType: AuthorizationChange['changeType'];
  targetUserId: number | null;
  targetDisplayName: string | null;
  projectCount: number;
  roleAssignmentCount: number;
  roleCodes: string[];
  targetType: string;
  targetOrganizationUnitId: number | null;
  affectedUserCount: number | null;
  managementEnabled: boolean | null;
}

export interface AuthorizationChangePreview {
  changeToken: string;
  expiresAt: string;
  targetAuthVersion: number;
  summary: AuthorizationChangeSummary;
}
