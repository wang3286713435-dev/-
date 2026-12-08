import { z } from 'zod';
import { COLLABORATION_WORKSPACE_CAPABILITIES_PATH, COLLABORATION_TEMPORARY_WORKSPACES_PATH, COLLABORATION_TEMPORARY_EMPLOYEES_PATH,
  collaborationTemporaryWorkspacePath, collaborationTemporaryWorkspaceMembersPath,
  collaborationTemporaryWorkspaceMemberPath } from '@zhuoyu/platform-contracts';
import { ApiError } from '@/lib/api';
import { collaborationRequest, type CollaborationRequestOptions } from './client';
import { WorkspaceCapabilitiesSchema, CreateTemporaryWorkspaceInputSchema,
  TemporaryWorkspaceCreateResultSchema, TemporaryWorkspaceSchema, WorkspaceIdSchema,
  TemporaryWorkspaceEmployeesSchema, TemporaryWorkspaceCandidateQuerySchema,
  TemporaryWorkspaceMemberInputSchema, type TemporaryWorkspaceApi,
  type TemporaryWorkspaceResult } from './temporary-workspaces.spec';

export type { TemporaryWorkspaceApi, TemporaryWorkspaceResult, TemporaryWorkspaceError } from './temporary-workspaces.spec';

export function createTemporaryWorkspaceApi(fetcher: typeof fetch = globalThis.fetch): TemporaryWorkspaceApi {
  async function execute<T>(path: string, options: CollaborationRequestOptions, schema: z.ZodType<T>): Promise<TemporaryWorkspaceResult<T>> {
    try {
      const data = await collaborationRequest<unknown>(path, options, fetcher);
      const parsed = schema.safeParse(data);
      if (!parsed.success) return invalidResponse();
      return { ok: true, value: parsed.data };
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) {
        return { ok: false, error: { code: 'AUTH_REQUIRED', message: '登录状态已失效，请在协同平台重新登录。', recoverable: false, cause } };
      }
      if (cause instanceof ApiError && cause.status === 403) {
        return { ok: false, error: { code: 'FORBIDDEN', message: '你无权执行此操作，请联系管理员。', recoverable: false, cause } };
      }
      if (cause instanceof ApiError && cause.status === 409) {
        return { ok: false, error: { code: 'CONFLICT', message: '项目或请求状态已变化，请刷新或重新开始该操作。', recoverable: false, cause } };
      }
      if (cause instanceof ApiError && cause.status === 404) {
        return { ok: false, error: { code: 'NOT_FOUND', message: '临时项目或员工已不可用，请刷新列表。', recoverable: false, cause } };
      }
      return { ok: false, error: { code: 'UNAVAILABLE', message: '协同服务暂时不可用，请稍后重试。', recoverable: true, cause } };
    }
  }
  return {
    capabilities: () => execute(COLLABORATION_WORKSPACE_CAPABILITIES_PATH, { method: 'GET' }, WorkspaceCapabilitiesSchema),
    async create(input: { name: string; idempotencyKey: string }) {
      const parsed = CreateTemporaryWorkspaceInputSchema.safeParse(input);
      if (!parsed.success) return invalidInput();
      const result = await execute(COLLABORATION_TEMPORARY_WORKSPACES_PATH,
        { method: 'POST', body: { name: parsed.data.name }, idempotencyKey: parsed.data.idempotencyKey }, TemporaryWorkspaceCreateResultSchema);
      if (result.ok && result.value.workspace.name !== parsed.data.name) return invalidResponse();
      return result;
    },
    async read(projectId: number) {
      if (!WorkspaceIdSchema.safeParse(projectId).success) return invalidInput();
      const result = await execute(collaborationTemporaryWorkspacePath(String(projectId)),
        { method: 'GET' }, TemporaryWorkspaceSchema);
      if (result.ok && result.value.projectId !== projectId) return invalidResponse();
      return result;
    },
    async members(projectId: number) {
      if (!WorkspaceIdSchema.safeParse(projectId).success) return invalidInput();
      return execute(collaborationTemporaryWorkspaceMembersPath(String(projectId)), { method: 'GET' }, TemporaryWorkspaceEmployeesSchema);
    },
    async candidates(input: { query: string; limit: number }) {
      const parsed = TemporaryWorkspaceCandidateQuerySchema.safeParse(input);
      if (!parsed.success) return invalidInput();
      const query = new URLSearchParams({ query: parsed.data.query, limit: String(parsed.data.limit) });
      const result = await execute(`${COLLABORATION_TEMPORARY_EMPLOYEES_PATH}?${query}`, { method: 'GET' }, TemporaryWorkspaceEmployeesSchema);
      if (result.ok && result.value.length > parsed.data.limit) return invalidResponse();
      return result;
    },
    async setMember(input: { projectId: number; userId: number; assigned: boolean }) {
      const parsed = TemporaryWorkspaceMemberInputSchema.safeParse(input);
      if (!parsed.success) return invalidInput();
      return execute(collaborationTemporaryWorkspaceMemberPath(String(parsed.data.projectId), String(parsed.data.userId)),
        { method: parsed.data.assigned ? 'PUT' : 'DELETE' }, TemporaryWorkspaceEmployeesSchema);
    }
  };
}

function invalidInput(): TemporaryWorkspaceResult<never> {
  return { ok: false, error: { code: 'INVALID_INPUT', message: '临时项目请求参数无效，请检查后重试。', recoverable: false } };
}

function invalidResponse(): TemporaryWorkspaceResult<never> {
  return { ok: false, error: { code: 'INVALID_RESPONSE', message: '临时项目响应无效，请刷新后重试。', recoverable: true } };
}
