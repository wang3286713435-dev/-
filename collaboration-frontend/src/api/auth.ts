import { collaborationRequest } from './client';
import type {
  ActiveCollaborationWorkspace,
  CollaborationLoginSession,
  PasswordLoginRequest,
  WebInvitationActivationRequest,
  WebInvitationActivationResult,
  WebInvitationPreview,
  WorkspaceSessionWire
} from '@/types/collaboration';

export async function exchangeLaunchId(
  launchId: string,
  fetcher: typeof fetch = globalThis.fetch
): Promise<ActiveCollaborationWorkspace> {
  const workspace = await collaborationRequest<WorkspaceSessionWire>(
    '/api/collaboration/auth/exchange',
    { method: 'POST', body: { launchId } },
    fetcher
  );
  return {
    ...workspace,
    token: workspace.sessionToken
  };
}

export function passwordLogin(
  request: PasswordLoginRequest,
  fetcher: typeof fetch = globalThis.fetch
): Promise<CollaborationLoginSession> {
  return collaborationRequest(
    '/api/collaboration/auth/password-login',
    { method: 'POST', body: request },
    fetcher
  );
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
}
