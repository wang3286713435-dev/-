/** Display metadata only. None of these fields authorizes or verifies a file. */
export interface RecoveryEntryView {
  entryOrdinal: number;
  originalName: string;
  relativePath: string;
  sizeBytes: number;
  receivedParts: number;
  partCount: number;
  verifiable: boolean;
}

export interface RecoveryFileSelection {
  entryOrdinal: number;
  file: File;
}

export interface RecoverySelectionView {
  selections: RecoveryFileSelection[];
  missingFileCount: number;
  canContinue: boolean;
  blockedReason: 'INVALID_SCOPE' | 'UNVERIFIABLE_SOURCE' | null;
}

export function createUploadRecoverySelectionModel(
  sessionId: string,
  entries: readonly RecoveryEntryView[]
) {
  const selected = new Map<number, File>();
  let currentSessionId = sessionId;
  let currentEntries = entries.map(entry => ({ ...entry }));
  return {
    replace(nextSessionId: string, nextEntries: readonly RecoveryEntryView[]): void {
      if (nextSessionId !== currentSessionId || scopeSignature(nextEntries) !== scopeSignature(currentEntries)) {
        selected.clear();
      }
      currentSessionId = nextSessionId;
      currentEntries = nextEntries.map(entry => ({ ...entry }));
    },
    select(entryOrdinal: number, file: File | null): boolean {
      if (!validScope(currentSessionId, currentEntries)) return false;
      if (!currentEntries.some(entry => entry.entryOrdinal === entryOrdinal && entry.verifiable)) return false;
      if (file) selected.set(entryOrdinal, file);
      else selected.delete(entryOrdinal);
      return true;
    },
    snapshot(busy = false): RecoverySelectionView {
      const invalidScope = !validScope(currentSessionId, currentEntries);
      const selections = invalidScope ? [] : currentEntries.flatMap(entry => {
        const file = selected.get(entry.entryOrdinal);
        return file ? [{ entryOrdinal: entry.entryOrdinal, file }] : [];
      });
      const missingFileCount = currentEntries.length - selections.length;
      const blockedReason = invalidScope ? 'INVALID_SCOPE'
        : currentEntries.some(entry => !entry.verifiable) ? 'UNVERIFIABLE_SOURCE' : null;
      return { selections, missingFileCount, canContinue: !busy && !blockedReason && currentEntries.length > 0 && missingFileCount === 0, blockedReason };
    }
  };
}

function scopeSignature(entries: readonly RecoveryEntryView[]): string {
  return JSON.stringify([...entries].sort((a, b) => a.entryOrdinal - b.entryOrdinal).map(entry => [
    entry.entryOrdinal, entry.originalName, entry.relativePath, entry.sizeBytes, entry.partCount, entry.verifiable
  ]));
}

function validScope(sessionId: string, entries: readonly RecoveryEntryView[]): boolean {
  return typeof sessionId === 'string' && sessionId.trim().length > 0 && sessionId.length <= 200
    && entries.length > 0
    && new Set(entries.map(entry => entry.entryOrdinal)).size === entries.length
    && entries.every(entry => Number.isSafeInteger(entry.entryOrdinal) && entry.entryOrdinal > 0
      && typeof entry.originalName === 'string' && entry.originalName.trim().length > 0
      && typeof entry.relativePath === 'string' && entry.relativePath.trim().length > 0
      && Number.isSafeInteger(entry.sizeBytes) && entry.sizeBytes >= 0
      && Number.isSafeInteger(entry.receivedParts) && entry.receivedParts >= 0
      && Number.isSafeInteger(entry.partCount) && entry.partCount >= 0
      && entry.receivedParts <= entry.partCount
      && typeof entry.verifiable === 'boolean');
}
