export interface SessionTokens {
  accessToken: string;
  accessTokenExpiresAt: string;
  refreshToken: string;
  refreshTokenExpiresAt: string;
  currentProjectId: number | null;
}

export interface SessionAuthContext {
  sessionId: string;
  subject: string;
  authVersion: string;
  projectId: string | null;
}

export function sessionTokensFromResponse(response: SessionTokens): SessionTokens {
  if (!isSessionTokens(response)) {
    throw new Error('令牌响应缺少有效期');
  }
  return {
    accessToken: response.accessToken,
    accessTokenExpiresAt: response.accessTokenExpiresAt,
    refreshToken: response.refreshToken,
    refreshTokenExpiresAt: response.refreshTokenExpiresAt,
    currentProjectId: response.currentProjectId
  };
}

function isSessionTokens(value: unknown): value is SessionTokens {
  if (!value || typeof value !== 'object') return false;
  const candidate = value as Partial<SessionTokens>;
  return typeof candidate.accessToken === 'string'
    && candidate.accessToken.length > 0
    && typeof candidate.accessTokenExpiresAt === 'string'
    && !Number.isNaN(Date.parse(candidate.accessTokenExpiresAt))
    && typeof candidate.refreshToken === 'string'
    && candidate.refreshToken.length > 0
    && typeof candidate.refreshTokenExpiresAt === 'string'
    && !Number.isNaN(Date.parse(candidate.refreshTokenExpiresAt))
    && (candidate.currentProjectId === null
      || typeof candidate.currentProjectId === 'number');
}

function decodeAccessTokenContext(token: string): SessionAuthContext | null {
  const parts = token.split('.');
  if (parts.length !== 3) return null;
  try {
    const normalized = parts[1]
      .replace(/-/g, '+')
      .replace(/_/g, '/');
    const padded = normalized.padEnd(
      normalized.length + ((4 - normalized.length % 4) % 4),
      '='
    );
    const binary = atob(padded);
    const payload = JSON.parse(new TextDecoder().decode(
      Uint8Array.from(binary, (character) => character.charCodeAt(0))
    )) as Record<string, unknown>;
    const sessionId = payload.sid;
    const subject = payload.sub;
    const authVersion = payload.authVersion;
    const projectId = payload.projectId;
    if (
      payload.tokenType !== 'ACCESS'
      || typeof sessionId !== 'string'
      || sessionId.length === 0
      || (typeof subject !== 'string' && typeof subject !== 'number')
      || (typeof authVersion !== 'string' && typeof authVersion !== 'number')
      || (projectId !== null
        && typeof projectId !== 'string'
        && typeof projectId !== 'number')
    ) return null;
    return {
      sessionId,
      subject: String(subject),
      authVersion: String(authVersion),
      projectId: projectId === null ? null : String(projectId)
    };
  } catch {
    return null;
  }
}

export function sessionAuthContext(
  session: SessionTokens
): SessionAuthContext | null {
  const context = decodeAccessTokenContext(session.accessToken);
  if (!context) return null;
  const persistedProjectId = session.currentProjectId === null
    ? null
    : String(session.currentProjectId);
  return context.projectId === persistedProjectId ? context : null;
}

export function sameSessionAuthContext(
  left: SessionAuthContext | null | undefined,
  right: SessionAuthContext | null | undefined
) {
  return Boolean(
    left
    && right
    && left.sessionId === right.sessionId
    && left.subject === right.subject
    && left.authVersion === right.authVersion
    && left.projectId === right.projectId
  );
}

export function sameSessionIdentity(
  left: SessionAuthContext | null | undefined,
  right: SessionAuthContext | null | undefined
) {
  return Boolean(
    left
    && right
    && left.sessionId === right.sessionId
    && left.subject === right.subject
    && left.authVersion === right.authVersion
  );
}

const SESSION_KEY = 'delivery-platform/session';
let sessionGeneration = 0;
export type SessionChangeSource = 'LOCAL' | 'STORAGE';
type SessionListener = (
  session: SessionTokens | null,
  source: SessionChangeSource
) => void;
const sessionListeners = new Set<SessionListener>();
let storageListenerInstalled = false;

export function advanceSessionGeneration() {
  sessionGeneration += 1;
  return sessionGeneration;
}

export function readSessionGeneration() {
  return sessionGeneration;
}

function notifySession(
  session: SessionTokens | null,
  source: SessionChangeSource
) {
  sessionListeners.forEach((listener) => listener(session, source));
}

function parseSession(raw: string | null): SessionTokens | null {
  if (!raw) return null;
  try {
    const parsed: unknown = JSON.parse(raw);
    return isSessionTokens(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

function ensureStorageListener() {
  if (
    storageListenerInstalled
    || typeof window === 'undefined'
    || typeof window.addEventListener !== 'function'
  ) return;
  window.addEventListener('storage', (event) => {
    if (event.key !== null && event.key !== SESSION_KEY) return;
    const session = parseSession(event.newValue);
    if (event.newValue !== null && !session) {
      window.localStorage.removeItem(SESSION_KEY);
    }
    advanceSessionGeneration();
    notifySession(session, 'STORAGE');
  });
  storageListenerInstalled = true;
}

export function subscribeSession(listener: SessionListener) {
  ensureStorageListener();
  sessionListeners.add(listener);
  return () => sessionListeners.delete(listener);
}

export function readSession(): SessionTokens | null {
  const raw = window.localStorage.getItem(SESSION_KEY);
  if (!raw) {
    return null;
  }

  const session = parseSession(raw);
  if (session) return session;
  window.localStorage.removeItem(SESSION_KEY);
  advanceSessionGeneration();
  notifySession(null, 'LOCAL');
  return null;
}

export function writeSession(session: SessionTokens | null) {
  const previous = window.localStorage.getItem(SESSION_KEY);
  if (!session) {
    window.localStorage.removeItem(SESSION_KEY);
    if (previous !== null) advanceSessionGeneration();
    notifySession(null, 'LOCAL');
    return;
  }
  const serialized = JSON.stringify(session);
  window.localStorage.setItem(SESSION_KEY, serialized);
  if (previous !== serialized) advanceSessionGeneration();
  notifySession(session, 'LOCAL');
}
