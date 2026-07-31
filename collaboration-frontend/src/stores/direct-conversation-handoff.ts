import type { ConversationSummary } from '@/types/messages';

export type DirectConversationHandoff = {
  projectId: number;
  directTarget: string;
  conversation: ConversationSummary;
};

export type DirectConversationHandoffVersion = number;

type DirectConversationHandoffStoreOptions = {
  now?: () => number;
  ttlMs?: number;
};

const DEFAULT_HANDOFF_TTL_MS = 15_000;

export function createDirectConversationHandoffStore(
  options: DirectConversationHandoffStoreOptions = {}
) {
  const now = options.now ?? Date.now;
  const ttlMs = options.ttlMs ?? DEFAULT_HANDOFF_TTL_MS;
  let current: {
    expiresAt: number;
    handoff: DirectConversationHandoff;
    version: DirectConversationHandoffVersion;
  } | null = null;
  let nextVersion = 0;

  return {
    write(
      handoff: DirectConversationHandoff
    ): DirectConversationHandoffVersion {
      const version = ++nextVersion;
      current = {
        expiresAt: now() + ttlMs,
        handoff: cloneHandoff(handoff),
        version
      };
      return version;
    },
    take(projectId: number, directTarget: string): DirectConversationHandoff | null {
      if (current && now() >= current.expiresAt) {
        current = null;
        return null;
      }
      if (
        current?.handoff.projectId !== projectId
        || current.handoff.directTarget !== directTarget
      ) {
        return null;
      }
      const handoff = current.handoff;
      current = null;
      return handoff;
    },
    clear(version?: DirectConversationHandoffVersion): void {
      if (version !== undefined && current?.version !== version) return;
      current = null;
    }
  };
}

export const directConversationHandoffStore =
  createDirectConversationHandoffStore();

function cloneHandoff(
  handoff: DirectConversationHandoff
): DirectConversationHandoff {
  return {
    ...handoff,
    conversation: {
      ...handoff.conversation,
      counterpart: handoff.conversation.counterpart
        ? { ...handoff.conversation.counterpart }
        : null
    }
  };
}
