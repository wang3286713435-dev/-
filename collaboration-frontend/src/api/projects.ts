import { collaborationRequest } from './client';
import { ApiError } from '@/lib/api';
import type {
  ActiveCollaborationWorkspace,
  CollaborationProjectContext,
  CollaborationProjectSummary
} from '@/types/collaboration';

export type ProjectWorkspaceRequestOptions = { fetcher?: typeof fetch; signal?: AbortSignal };

function requestOptions(request: typeof fetch | ProjectWorkspaceRequestOptions) {
  const options: ProjectWorkspaceRequestOptions = typeof request === 'function' ? { fetcher: request } : request;
  const fetcher: typeof fetch = options.fetcher ?? ((input, init) => globalThis.fetch(input, init));
  const signal = options.signal;
  const boundedFetcher: typeof fetch = signal
    ? (input, init) => signal.aborted
      ? Promise.reject(signal.reason ?? new DOMException('Project request aborted', 'AbortError'))
      : fetcher(input, { ...init, signal })
    : fetcher;
  return { fetcher: boundedFetcher, signal };
}

export async function listMyCollaborationProjects(
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationProjectSummary[]> {
  const projects = await collaborationRequest<unknown>(
    '/api/collaboration/me/projects', {}, fetcher
  );
  if (!Array.isArray(projects)) throw invalidProjects();
  const parsed = projects.map(parseProjectSummary);
  if (new Set(parsed.map((project) => project.projectId)).size !== parsed.length) throw invalidProjects();
  return parsed;
}

function parseProjectSummary(value: unknown): CollaborationProjectSummary {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw invalidProjects();
  const { projectId, projectName, projectCode, projectType, roleNames } = value as Record<string, unknown>;
  if (!Number.isSafeInteger(projectId) || (projectId as number) < 1
    || typeof projectName !== 'string' || !projectName.trim()
    || !Array.isArray(roleNames) || !roleNames.every((role): role is string => typeof role === 'string')
    || (projectCode != null && typeof projectCode !== 'string')
    || (projectType != null && typeof projectType !== 'string')) throw invalidProjects();
  return {
    projectId: projectId as number,
    projectName,
    roleNames: [...roleNames],
    ...(projectCode == null ? {} : { projectCode: projectCode }),
    ...(projectType == null ? {} : { projectType })
  };
}

function invalidProjects(): ApiError {
  return new ApiError('COLLAB_RESPONSE_INVALID', '项目列表响应无效，请重新加载。');
}

export async function enterCollaborationProject(
  projectId: number,
  request: typeof fetch | ProjectWorkspaceRequestOptions = {}
): Promise<ActiveCollaborationWorkspace> {
  const { fetcher, signal } = requestOptions(request);
  const response = await collaborationRequest<ActiveCollaborationWorkspace>(
    `/api/collaboration/projects/${projectId}:enter`,
    { method: 'POST', signal },
    fetcher
  );
  return {
    projectId: response.projectId,
    projectName: response.projectName,
    roleCode: response.roleCode,
    roleName: response.roleName,
    targetPath: response.targetPath,
    expiresAt: response.expiresAt
  };
}

export function fetchCollaborationProjectContext(
  projectId: number,
  request: typeof fetch | ProjectWorkspaceRequestOptions = {}
): Promise<CollaborationProjectContext> {
  const { fetcher, signal } = requestOptions(request);
  return collaborationRequest(
    `/api/collaboration/projects/${projectId}/context`,
    { signal },
    fetcher
  );
}
