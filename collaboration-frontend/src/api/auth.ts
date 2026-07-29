import { ApiError } from '@/lib/api';
import { clearCollaborationCsrf, setCollaborationCsrf } from '@/lib/session';
import type {
  ActiveCollaborationWorkspace,
  CollaborationLaunchExchangeSession,
  CollaborationLoginSession,
  PasswordLoginRequest,
  WebInvitationActivationRequest,
  WebInvitationActivationResult,
  WebInvitationPreview,
  CollaborationLoginSessionWire
} from '@/types/collaboration';
import { collaborationRequest } from './client';

export { bootstrapCollaborationCsrf } from './client';

export async function exchangeLaunchId(
  launchId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ActiveCollaborationWorkspace> {
  const response = await collaborationRequest<CollaborationLaunchExchangeSession>(
    '/api/collaboration/auth/exchange',
    { method: 'POST', body: { launchId }, csrf: 'omit' },
    fetcher
  );
  installCollaborationCsrfGrant(response.csrfToken, response.csrfExpiresAt);
  return {
    projectId: response.projectId,
    projectName: response.projectName,
    roleCode: response.roleCode,
    roleName: response.roleName,
    targetPath: response.targetPath,
    expiresAt: response.expiresAt
  };
}

export function passwordLogin(
  request: PasswordLoginRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationLoginSession> {
  return collaborationRequest<CollaborationLoginSessionWire>(
    '/api/collaboration/auth/password-login',
    { method: 'POST', body: request, csrf: 'omit' },
    fetcher
  ).then((response) => {
    installCollaborationCsrfGrant(response.csrfToken, response.csrfExpiresAt);
    return {
      userId: response.userId,
      displayName: response.displayName,
      accountType: response.accountType,
      expiresAt: response.expiresAt
    };
  });
}

export function previewWebInvitation(
  activationId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<WebInvitationPreview> {
  return collaborationRequest(
    '/api/collaboration/auth/web-invitations/preview',
    { method: 'POST', body: { activationId } },
    fetcher
  );
}

export function activateWebInvitation(
  request: WebInvitationActivationRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<WebInvitationActivationResult> {
  return collaborationRequest(
    '/api/collaboration/auth/web-invitations/activate',
    { method: 'POST', body: request },
    fetcher
  );
}

export async function logoutCollaboration(
  fetcher: typeof fetch = globalThis.fetch
): Promise<void> {
  await collaborationRequest<null>(
    '/api/collaboration/auth/logout',
    { method: 'POST' },
    fetcher
  );
  clearCollaborationCsrf();
}

function installCollaborationCsrfGrant(csrfToken: string, expiresAt: string): void {
  if (
    typeof csrfToken !== 'string'
    || csrfToken.length === 0
    || typeof expiresAt !== 'string'
    || !Number.isFinite(Date.parse(expiresAt))
  ) {
    clearCollaborationCsrf();
    throw new ApiError(
      'COLLAB_RESPONSE_INVALID',
      '协同服务未返回有效的 CSRF 凭据'
    );
  }
  setCollaborationCsrf({ csrfToken, expiresAt });
}
