import { z } from 'zod';
import type {
  TemporaryWorkspace, TemporaryWorkspaceCapabilities,
  TemporaryWorkspaceCreateResult, TemporaryWorkspaceEmployee
} from '@zhuoyu/platform-contracts';

export const TemporaryWorkspaceErrorSchema = z.object({
  code: z.enum(['INVALID_INPUT', 'INVALID_RESPONSE', 'AUTH_REQUIRED', 'FORBIDDEN', 'CONFLICT', 'NOT_FOUND', 'UNAVAILABLE']),
  message: z.string(),
  recoverable: z.boolean(),
  cause: z.unknown().optional()
});
export type TemporaryWorkspaceError = z.infer<typeof TemporaryWorkspaceErrorSchema>;
export type TemporaryWorkspaceResult<T> =
  | { ok: true; value: T }
  | { ok: false; error: TemporaryWorkspaceError };

export const WorkspaceCapabilitiesSchema = z.object({
  identity: z.enum(['SUPER_ADMIN', 'EMPLOYEE']),
  canCreateTemporaryWorkspace: z.boolean(),
  modelUploadFormats: z.array(z.string().min(1).max(32).regex(/^[A-Z0-9_-]+$/)).max(50)
}).strict().refine(value => value.identity === 'SUPER_ADMIN' || !value.canCreateTemporaryWorkspace);

const workspaceName = z.string().trim().min(1).max(255).refine(value => !/[\u0000-\u001f\u007f-\u009f]/.test(value));
export const WorkspaceIdSchema = z.number().int().positive().safe();
export const CreateTemporaryWorkspaceInputSchema = z.object({
  name: workspaceName,
  idempotencyKey: z.string().regex(/^[A-Za-z0-9._:-]{8,128}$/)
}).strict();
export const TemporaryWorkspaceSchema = z.object({
  projectId: WorkspaceIdSchema,
  projectType: z.literal('TEMPORARY'),
  name: workspaceName,
  readiness: z.literal('READY')
}).strict();
export const TemporaryWorkspaceCreateResultSchema = z.object({
  workspace: TemporaryWorkspaceSchema,
  reused: z.boolean()
}).strict();
export const TemporaryWorkspaceEmployeesSchema = z.array(z.object({
  userId: WorkspaceIdSchema,
  displayName: z.string().min(1).max(2048)
}).strict()).max(500).refine(value => new Set(value.map(member => member.userId)).size === value.length);
export const TemporaryWorkspaceCandidateQuerySchema = z.object({
  query: z.string().trim().max(100),
  limit: z.number().int().min(1).max(50)
}).strict();
export const TemporaryWorkspaceMemberInputSchema = z.object({
  projectId: WorkspaceIdSchema,
  userId: WorkspaceIdSchema,
  assigned: z.boolean()
}).strict();

/** Catalog capabilities are presentation hints; every write is checked by the server. */
export interface TemporaryWorkspaceApi {
  capabilities(): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceCapabilities>>;
  create(input: { name: string; idempotencyKey: string }): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceCreateResult>>;
  read(projectId: number): Promise<TemporaryWorkspaceResult<TemporaryWorkspace>>;
  members(projectId: number): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceEmployee[]>>;
  candidates(input: { query: string; limit: number }): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceEmployee[]>>;
  setMember(input: { projectId: number; userId: number; assigned: boolean }): Promise<TemporaryWorkspaceResult<TemporaryWorkspaceEmployee[]>>;
}
