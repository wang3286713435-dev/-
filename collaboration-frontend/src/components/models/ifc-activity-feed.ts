export type IfcActivityFeedState<Data> = {
  data: Data | null;
  loading: boolean;
  unavailable: boolean;
};

export function createIfcActivityFeed<Scope, Data>(
  read: (scope: Scope, signal: AbortSignal) => Promise<Data>,
  publish: (state: IfcActivityFeedState<Data>) => void,
  timeoutMs = 10_000
) {
  let scope: Scope | null = null;
  let pending: AbortController | undefined;
  let state: IfcActivityFeedState<Data> = { data: null, loading: false, unavailable: false };

  function update(next: IfcActivityFeedState<Data>) {
    state = next;
    publish(state);
  }

  function setScope(next: Scope | null) {
    if (scope === next) return;
    pending?.abort();
    pending = undefined;
    scope = next;
    update({ data: null, loading: false, unavailable: false });
  }

  async function refresh(replace = false): Promise<void> {
    if (scope === null || (pending && !replace)) return;
    pending?.abort();
    const request = new AbortController();
    pending = request;
    update({ ...state, loading: true, unavailable: false });
    const abort = () => request.abort();
    const deadline = setTimeout(abort, timeoutMs);
    try {
      const cancelled = new Promise<never>((_, reject) => {
        request.signal.addEventListener('abort', () => reject(request.signal.reason), { once: true });
      });
      const data = await Promise.race([cancelled, read(scope, request.signal)]);
      if (pending === request) update({ data, loading: false, unavailable: false });
    } catch {
      if (pending === request) update({ data: null, loading: false, unavailable: true });
    } finally {
      clearTimeout(deadline);
      if (pending === request) pending = undefined;
    }
  }

  return { get state() { return state; }, setScope, refresh };
}

/** Temporary cue, not a durable read receipt. Store only opaque outcome keys. */
export function createIfcOutcomeTracker() {
  type ProjectOutcomes = { keys: Set<string>; pending: boolean };
  const projects = new Map<number, ProjectOutcomes>();
  let authEpoch: number | undefined;

  function useEpoch(epoch: number) {
    if (authEpoch === epoch) return;
    authEpoch = epoch;
    projects.clear();
  }

  return {
    observe<Row extends { id: string; status: string }>(epoch: number, projectId: number, rows: readonly Row[]) {
      useEpoch(epoch);
      const previous = projects.get(projectId);
      const terminal = rows.filter((row) => row.status === 'READY' || row.status === 'FAILED');
      const key = (row: Row) => `${row.id}:${row.status}`;
      const changed = previous ? terminal.filter((row) => !previous.keys.has(key(row))) : [];
      const keys = new Set([...(previous?.keys ?? []), ...terminal.map(key)].slice(-200));
      const pending = Boolean(previous?.pending || changed.length);
      projects.delete(projectId);
      projects.set(projectId, { keys, pending });
      if (projects.size > 16) projects.delete(projects.keys().next().value!);
      return { changed, pending };
    },
    acknowledge(epoch: number, projectId: number) {
      useEpoch(epoch);
      const current = projects.get(projectId);
      if (current) current.pending = false;
    }
  };
}

export const projectIfcOutcomeTracker = createIfcOutcomeTracker();
