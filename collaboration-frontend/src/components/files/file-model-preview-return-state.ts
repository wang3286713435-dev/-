import type {
  FileBrowserLocation,
  FileBrowserQuery
} from './file-browser-state';

const KEY_PREFIX = 'zhuoyu.collab.fileModelPreview.return.';
const MAX_AGE_MS = 30 * 60 * 1000;

export interface FileModelPreviewReturnState {
  projectId: number;
  fileId: string;
  fileName: string;
  query: FileBrowserQuery;
  location: FileBrowserLocation;
  scrollY: number;
  savedAt: number;
}

export function saveFileModelPreviewReturnState(
  storage: Pick<Storage, 'setItem'>,
  state: FileModelPreviewReturnState
): void {
  if (!isValid(state, state.projectId)) return;
  try {
    storage.setItem(key(state.projectId), JSON.stringify(state));
  } catch {
    // Navigation remains available when session storage is unavailable.
  }
}

export function readFileModelPreviewReturnState(
  storage: Pick<Storage, 'getItem' | 'removeItem'>,
  projectId: number,
  now = Date.now()
): FileModelPreviewReturnState | null {
  const storageKey = key(projectId);
  const raw = storage.getItem(storageKey);
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw) as unknown;
    if (
      !isValid(parsed, projectId)
      || now - parsed.savedAt > MAX_AGE_MS
      || parsed.savedAt > now + 60_000
    ) {
      storage.removeItem(storageKey);
      return null;
    }
    return parsed;
  } catch {
    storage.removeItem(storageKey);
    return null;
  }
}

export function takeFileModelPreviewReturnState(
  storage: Pick<Storage, 'getItem' | 'removeItem'>,
  projectId: number,
  now = Date.now()
): FileModelPreviewReturnState | null {
  const state = readFileModelPreviewReturnState(storage, projectId, now);
  if (state) storage.removeItem(key(projectId));
  return state;
}

function isValid(
  value: unknown,
  projectId: number
): value is FileModelPreviewReturnState {
  if (!value || typeof value !== 'object') return false;
  const state = value as Partial<FileModelPreviewReturnState>;
  return state.projectId === projectId
    && Number.isSafeInteger(projectId)
    && projectId > 0
    && typeof state.fileId === 'string'
    && state.fileId.trim().length > 0
    && typeof state.fileName === 'string'
    && state.fileName.trim().length > 0
    && isQuery(state.query, projectId)
    && isLocation(state.location)
    && Number.isFinite(state.scrollY)
    && Number(state.scrollY) >= 0
    && Number.isFinite(state.savedAt);
}

function isQuery(value: unknown, projectId: number): value is FileBrowserQuery {
  if (!value || typeof value !== 'object') return false;
  const query = value as Partial<FileBrowserQuery>;
  return query.projectId === projectId
    && (query.directoryId === null || typeof query.directoryId === 'string')
    && Number.isSafeInteger(query.page)
    && Number(query.page) > 0
    && (query.pageSize === 25 || query.pageSize === 50 || query.pageSize === 100)
    && typeof query.keyword === 'string'
    && (query.searchScope === 'CURRENT'
      || query.searchScope === 'DESCENDANTS'
      || query.searchScope === 'PROJECT')
    && typeof query.fileKind === 'string';
}

function isLocation(value: unknown): value is FileBrowserLocation {
  if (!value || typeof value !== 'object') return false;
  const location = value as Partial<FileBrowserLocation>;
  return (location.directoryId === null || typeof location.directoryId === 'string')
    && Array.isArray(location.breadcrumbs)
    && location.breadcrumbs.length > 0
    && location.breadcrumbs.every((breadcrumb) =>
      breadcrumb
      && (breadcrumb.directoryId === null || typeof breadcrumb.directoryId === 'string')
      && typeof breadcrumb.name === 'string'
      && breadcrumb.name.trim().length > 0
    );
}

function key(projectId: number): string {
  return `${KEY_PREFIX}${projectId}`;
}
