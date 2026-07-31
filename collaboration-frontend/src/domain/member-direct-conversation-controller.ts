import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type { DirectConversationResponse } from '@/types/messages';

export type DirectConversationControllerState = {
  busyTarget: string | null;
  errorTarget: string | null;
  errorMessage: string;
  retryable: boolean;
};

export type DirectConversationSuccess = {
  projectId: number;
  directTarget: string;
  response: DirectConversationResponse;
};

export type MemberDirectConversationControllerOptions = {
  startRequest: (
    workspace: ActiveCollaborationWorkspace,
    directTarget: string,
    signal: AbortSignal
  ) => Promise<DirectConversationResponse>;
  onSuccess: (
    result: DirectConversationSuccess
  ) => void | Promise<void>;
  onUnauthorized?: (error: unknown) => void | Promise<void>;
  onForbidden?: (error: unknown) => void | Promise<void>;
  onNotFound?: (error: unknown) => void | Promise<void>;
  onStateChange?: (state: DirectConversationControllerState) => void;
};

type InFlightRequest = {
  projectId: number;
  directTarget: string;
  sessionGeneration: number;
  intentGeneration: number;
  abortController: AbortController;
  promise: Promise<void>;
};

export function createMemberDirectConversationController(
  options: MemberDirectConversationControllerOptions
) {
  const inFlight = new Map<string, InFlightRequest>();
  let sessionGeneration = 0;
  let intentGeneration = 0;
  let currentState: DirectConversationControllerState = emptyState();

  function start(
    workspace: ActiveCollaborationWorkspace,
    directTarget: string
  ): Promise<void> {
    const normalizedTarget = directTarget.trim();
    if (!normalizedTarget) return Promise.resolve();

    const nextIntentGeneration = ++intentGeneration;
    currentState = {
      busyTarget: normalizedTarget,
      errorTarget: null,
      errorMessage: '',
      retryable: false
    };
    notify();

    const existing = inFlight.get(normalizedTarget);
    if (
      existing
      && existing.projectId === workspace.projectId
      && existing.sessionGeneration === sessionGeneration
    ) {
      existing.intentGeneration = nextIntentGeneration;
      return existing.promise;
    }

    const abortController = new AbortController();
    const flight: InFlightRequest = {
      projectId: workspace.projectId,
      directTarget: normalizedTarget,
      sessionGeneration,
      intentGeneration: nextIntentGeneration,
      abortController,
      promise: Promise.resolve()
    };
    let request: Promise<DirectConversationResponse>;
    try {
      request = options.startRequest(
        workspace,
        normalizedTarget,
        abortController.signal
      );
    } catch (error) {
      request = Promise.reject(error);
    }
    flight.promise = request
      .then(async (response) => {
        if (
          response.projectId !== flight.projectId
          || response.conversation.type !== 'DIRECT'
          || response.conversation.counterpart?.memberId !== flight.directTarget
          || !isCurrent(flight)
        ) {
          if (response.projectId !== flight.projectId && isCurrent(flight)) {
            setError(flight, '新对话与当前项目不一致', false);
          }
          return;
        }
        await options.onSuccess({
          projectId: flight.projectId,
          directTarget: flight.directTarget,
          response
        });
      })
      .catch(async (error: unknown) => {
        if (!isCurrent(flight) || isAbortError(error)) return;
        const status = httpStatus(error);
        if (status === 401) {
          await options.onUnauthorized?.(error);
          return;
        }
        if (status === 403) {
          await options.onForbidden?.(error);
          if (isCurrent(flight)) {
            setError(flight, '权限已更新，请重新选择成员', false);
          }
          return;
        }
        if (status === 404) {
          await options.onNotFound?.(error);
          if (isCurrent(flight)) {
            setError(flight, '成员资料已更新，请重新选择', false);
          }
          return;
        }
        const retryable = error instanceof TypeError || status >= 500;
        setError(
          flight,
          retryable
            ? '暂时无法发起对话，请重试'
            : error instanceof Error && error.message
              ? error.message
              : '暂时无法发起对话',
          retryable
        );
      })
      .finally(() => {
        if (inFlight.get(normalizedTarget) === flight) {
          inFlight.delete(normalizedTarget);
        }
        if (
          flight.sessionGeneration === sessionGeneration
          && flight.intentGeneration === intentGeneration
          && currentState.busyTarget === normalizedTarget
        ) {
          currentState = { ...currentState, busyTarget: null };
          notify();
        }
      });
    inFlight.set(normalizedTarget, flight);
    return flight.promise;
  }

  function invalidate(): void {
    sessionGeneration += 1;
    intentGeneration += 1;
    for (const flight of inFlight.values()) {
      flight.abortController.abort();
    }
    inFlight.clear();
    currentState = emptyState();
    notify();
  }

  function state(): DirectConversationControllerState {
    return { ...currentState };
  }

  function isCurrent(flight: InFlightRequest): boolean {
    return flight.sessionGeneration === sessionGeneration
      && flight.intentGeneration === intentGeneration
      && flight.projectId > 0;
  }

  function setError(
    flight: InFlightRequest,
    message: string,
    retryable: boolean
  ): void {
    if (!isCurrent(flight)) return;
    currentState = {
      busyTarget: currentState.busyTarget,
      errorTarget: flight.directTarget,
      errorMessage: message,
      retryable
    };
    notify();
  }

  function notify(): void {
    options.onStateChange?.(state());
  }

  return { start, invalidate, state };
}

function emptyState(): DirectConversationControllerState {
  return {
    busyTarget: null,
    errorTarget: null,
    errorMessage: '',
    retryable: false
  };
}

function httpStatus(error: unknown): number {
  if (error instanceof ApiError) {
    if (error.status > 0) return error.status;
    const match = /^HTTP_(\d{3})$/.exec(error.code);
    return match ? Number(match[1]) : 0;
  }
  return 0;
}

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException
    ? error.name === 'AbortError'
    : error instanceof Error && error.name === 'AbortError';
}
