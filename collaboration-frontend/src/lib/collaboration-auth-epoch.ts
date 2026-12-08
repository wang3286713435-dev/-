/** Local isolation marker only, never an identity or authorization credential. */
let epoch = 0;
const listeners = new Set<() => void>();
export function getCollaborationAuthEpoch(): number { return epoch; }
export function advanceCollaborationAuthEpoch(): number {
  epoch += 1;
  for (const listener of [...listeners]) {
    try { listener(); } catch { /* One stale view cannot prevent other invalidations. */ }
  }
  return epoch;
}
export function subscribeCollaborationAuthEpoch(listener: () => void): () => void {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}
