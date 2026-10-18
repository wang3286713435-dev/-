import type { DirectConversationHandoff } from '@/stores/direct-conversation-handoff';
import { ApiError } from '@/lib/api';
import { isValidMemberDirectConversationTarget } from '@/domain/member-directory-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  ConversationSummary,
  DirectConversationResponse
} from '@/types/messages';

export type MessageDirectTargetOutcome =
  | 'opened'
  | 'discarded'
  | 'retryable'
  | 'unauthorized'
  | 'stale';

export type MessageDirectTargetState = {
  busyTarget: string | null;
  errorTarget: string | null;
  error: unknown | null;
  retryable: boolean;
};

export type MessageDirectTargetOpenIntent = {
  signal: AbortSignal;
  isCurrent: () => boolean;
};

export type MessageDirectTargetControllerOptions = {
  takeHandoff: (
    projectId: number,
    directTarget: string
  ) => DirectConversationHandoff | null;
  startRequest: (
    workspace: ActiveCollaborationWorkspace,
    directTarget: string,
    signal: AbortSignal
  ) => Promise<DirectConversationResponse>;
  onOpen: (
    conversation: ConversationSummary,
    intent: MessageDirectTargetOpenIntent
  ) => void | Promise<void>;
  onRemoveIntent: (directTarget: string) => void | Promise<void>;
  onUnauthorized?: (error: unknown) => void | Promise<void>;
  onForbidden?: (error: unknown) => void | Promise<void>;
  onNotFound?: (error: unknown) => void | Promise<void>;
  onStateChange?: (state: MessageDirectTargetState) => void;
};

export function normalizeMessageDirectTarget(value: unknown): string | null {
  const candidate = typeof value === 'string' ? value : null;
  return isValidMemberDirectConversationTarget(candidate) ? candidate : null;
}

export function createMessageDirectTargetController(
  options: MessageDirectTargetControllerOptions
) {
  let inFlight: {
    key: string;
    generation: number;
    abortController: AbortController;
    promise: Promise<MessageDirectTargetOutcome>;
  } | null = null;
  let generation = 0;
  let currentState = emptyState();

  function activate(
    workspace: ActiveCollaborationWorkspace,
    directTarget: string
  ): Promise<MessageDirectTargetOutcome> {
    const key = requestKey(workspace, directTarget);
    if (inFlight?.key === key) return inFlight.promise;
    const owner = ++generation;
    inFlight?.abortController.abort();
    inFlight = null;
    currentState = {
      busyTarget: directTarget,
      errorTarget: null,
      error: null,
      retryable: false
    };
    notify();

    const abortController = new AbortController();
    const flight = {
      key,
      generation: owner,
      abortController,
      promise: Promise.resolve<MessageDirectTargetOutcome>('stale')
    };
    const handoff = options.takeHandoff(workspace.projectId, directTarget);
    let operation: Promise<MessageDirectTargetOutcome>;
    if (handoff) {
      operation = acceptConversation(
        handoff.conversation,
        directTarget,
        owner,
        abortController.signal
      );
    } else {
      let request: Promise<DirectConversationResponse>;
      try {
        request = options.startRequest(
          workspace,
          directTarget,
          abortController.signal
        );
      } catch (error) {
        request = Promise.reject(error);
      }
      operation = request.then((response) => {
        if (!isCurrent(owner)) return 'stale';
        if (
          response.projectId !== workspace.projectId
          || !isMatchingDirectConversation(response.conversation, directTarget)
        ) {
          return removeDiscardedIntent(directTarget, owner);
        }
        return acceptConversation(
          response.conversation,
          directTarget,
          owner,
          abortController.signal
        );
      });
    }
    flight.promise = operation
      .catch((error: unknown) => handleError(error, directTarget, owner))
      .finally(() => {
        if (inFlight === flight) inFlight = null;
        finish(directTarget, owner);
      });
    inFlight = flight;
    return flight.promise;
  }

  async function acceptConversation(
    conversation: ConversationSummary,
    directTarget: string,
    owner: number,
    signal: AbortSignal
  ): Promise<MessageDirectTargetOutcome> {
    if (!isCurrent(owner)) return 'stale';
    if (!isMatchingDirectConversation(conversation, directTarget)) {
      return removeDiscardedIntent(directTarget, owner);
    }
    await options.onOpen(conversation, {
      signal,
      isCurrent: () => isCurrent(owner) && !signal.aborted
    });
    if (!isCurrent(owner)) return 'stale';
    await options.onRemoveIntent(directTarget);
    return 'opened';
  }

  async function removeDiscardedIntent(
    directTarget: string,
    owner: number
  ): Promise<MessageDirectTargetOutcome> {
    if (!isCurrent(owner)) return 'stale';
    if (currentState.errorTarget !== directTarget) {
      currentState = {
        ...currentState,
        errorTarget: directTarget,
        retryable: false
      };
      notify();
    }
    await options.onRemoveIntent(directTarget);
    return 'discarded';
  }

  async function handleError(
    error: unknown,
    directTarget: string,
    owner: number
  ): Promise<MessageDirectTargetOutcome> {
    if (!isCurrent(owner) || isAbortError(error)) return 'stale';
    const status = httpStatus(error);
    if (status === 401) {
      setError(directTarget, error, false, owner);
      await options.onUnauthorized?.(error);
      return 'unauthorized';
    }
    if (status === 403) {
      setError(directTarget, error, false, owner);
      const outcome = await removeDiscardedIntent(directTarget, owner);
      if (outcome === 'stale') return outcome;
      await options.onForbidden?.(error);
      return 'discarded';
    }
    if (status === 404) {
      setError(directTarget, error, false, owner);
      const outcome = await removeDiscardedIntent(directTarget, owner);
      if (outcome === 'stale') return outcome;
      await options.onNotFound?.(error);
      return 'discarded';
    }
    if (status >= 400 && status < 500) {
      setError(directTarget, error, false, owner);
      return removeDiscardedIntent(directTarget, owner);
    }
    setError(directTarget, error, true, owner);
    return 'retryable';
  }

  function setError(
    directTarget: string,
    error: unknown,
    retryable: boolean,
    owner: number
  ): void {
    if (!isCurrent(owner)) return;
    currentState = {
      ...currentState,
      errorTarget: directTarget,
      error,
      retryable
    };
    notify();
  }

  function finish(directTarget: string, owner: number): void {
    if (!isCurrent(owner) || currentState.busyTarget !== directTarget) return;
    currentState = { ...currentState, busyTarget: null };
    notify();
  }

  function state(): MessageDirectTargetState {
    return { ...currentState };
  }

  function invalidate(): void {
    generation += 1;
    inFlight?.abortController.abort();
    inFlight = null;
    currentState = emptyState();
    notify();
  }

  async function cancel(directTarget: string): Promise<void> {
    invalidate();
    await options.onRemoveIntent(directTarget);
  }

  function notify(): void {
    options.onStateChange?.(state());
  }

  function isCurrent(owner: number): boolean {
    return owner === generation;
  }

  return { activate, invalidate, cancel, state };
}

function isMatchingDirectConversation(
  conversation: ConversationSummary,
  directTarget: string
): boolean {
  return conversation.type === 'DIRECT'
    && conversation.counterpart?.memberId === directTarget;
}

function requestKey(
  workspace: ActiveCollaborationWorkspace,
  directTarget: string
): string {
  return [
    workspace.projectId,
    workspace.roleCode,
    workspace.expiresAt,
    directTarget
  ].map(encodeURIComponent).join(':');
}

function emptyState(): MessageDirectTargetState {
  return {
    busyTarget: null,
    errorTarget: null,
    error: null,
    retryable: false
  };
}

function httpStatus(error: unknown): number {
  if (!(error instanceof ApiError)) return 0;
  if (error.status > 0) return error.status;
  const match = /^HTTP_(\d{3})$/.exec(error.code);
  return match ? Number(match[1]) : 0;
}

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException
    ? error.name === 'AbortError'
    : error instanceof Error && error.name === 'AbortError';
}
