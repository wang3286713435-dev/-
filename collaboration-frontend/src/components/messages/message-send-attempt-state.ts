import { ApiError } from '@/lib/api';
import type { SendCollaborationMessageRequest } from '@/types/messages';
import type { SendMessagePayload } from './message-composer-state';

type PendingAttempt = {
  fingerprint: string;
  clientMessageKey: string;
};

export function createMessageSendAttemptTracker(options: {
  createKey: () => string;
}) {
  let pending: PendingAttempt | null = null;

  return {
    prepare(
      payload: SendMessagePayload,
      scopeKey = 'message-scope'
    ): SendCollaborationMessageRequest {
      const fingerprint = createFingerprint(scopeKey, payload);
      const clientMessageKey = pending?.fingerprint === fingerprint
        ? pending.clientMessageKey
        : requireClientMessageKey(options.createKey());
      pending = { fingerprint, clientMessageKey };
      return { clientMessageKey, ...payload };
    },

    succeed(request: SendCollaborationMessageRequest): void {
      if (pending?.clientMessageKey === request.clientMessageKey) pending = null;
    },

    fail(request: SendCollaborationMessageRequest, error: unknown): void {
      if (
        pending?.clientMessageKey === request.clientMessageKey
        && isDefinitiveClientRejection(error)
      ) pending = null;
    },

    reset(): void {
      pending = null;
    }
  };
}

function createFingerprint(scopeKey: string, payload: SendMessagePayload): string {
  return JSON.stringify([
    scopeKey,
    payload.type,
    payload.text,
    [...new Set(payload.mentionedMemberIds)].sort()
  ]);
}

function requireClientMessageKey(value: string): string {
  const normalized = value.trim();
  if (!/^[A-Za-z0-9_-]{8,160}$/.test(normalized)) {
    throw new Error('消息请求标识无效');
  }
  return normalized;
}

function isDefinitiveClientRejection(error: unknown): boolean {
  return error instanceof ApiError
    && error.status >= 400
    && error.status < 500;
}
