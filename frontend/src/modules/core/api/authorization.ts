import { http } from '@/app/http';
import type {
  ApiResponse,
  AuthorizationChange,
  AuthorizationChangePreview,
  EmployeeAuthorizationExceptions,
  OrganizationUnitAuthorization,
  ProjectPermission,
  ProjectRoleTemplate
} from './types';

export async function fetchEmployeeAuthorizationExceptions(userId: number) {
  const { data } = await http.get<ApiResponse<EmployeeAuthorizationExceptions>>(
    `/api/core/users/${userId}/authorization-exceptions`
  );
  return data.data;
}

export async function fetchProjectRoleTemplates() {
  const { data } = await http.get<ApiResponse<ProjectRoleTemplate[]>>(
    '/api/core/project-role-templates'
  );
  return data.data;
}

export async function fetchProjectPermissions() {
  const { data } = await http.get<ApiResponse<ProjectPermission[]>>(
    '/api/core/project-permissions'
  );
  return data.data;
}

export async function fetchOrganizationAuthorizations() {
  const { data } = await http.get<ApiResponse<OrganizationUnitAuthorization[]>>(
    '/api/core/organization-units/authorization'
  );
  return data.data;
}

export async function previewAuthorizationChange(change: AuthorizationChange) {
  const { data } = await http.post<ApiResponse<AuthorizationChangePreview>>(
    '/api/core/authorization-changes:preview',
    change
  );
  return data.data;
}

export async function commitAuthorizationChange<T = unknown>(
  changeToken: string,
  change: AuthorizationChange
) {
  const { data } = await http.post<ApiResponse<T>>(
    '/api/core/authorization-changes:commit',
    { changeToken, change }
  );
  return data.data;
}
