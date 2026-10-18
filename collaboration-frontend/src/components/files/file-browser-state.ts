export type FileSearchScope = 'CURRENT' | 'DESCENDANTS' | 'PROJECT';

export type FileBrowserQuery = {
  projectId: number;
  directoryId: string | null;
  page: number;
  pageSize: 25 | 50 | 100;
  keyword: string;
  searchScope: FileSearchScope;
  fileKind: string;
};

export type FileBrowserBreadcrumb = {
  directoryId: string | null;
  name: string;
};

export type FileBrowserLocation = {
  directoryId: string | null;
  breadcrumbs: FileBrowserBreadcrumb[];
};

export type FileBrowserHistory = {
  entries: FileBrowserLocation[];
  index: number;
  current: FileBrowserLocation;
};

export type FileDirectoryNode = {
  access: import('@zhuoyu/platform-contracts').UnifiedFileResourceAccess;
  directoryId: string;
  parentId: string | null;
  name: string;
  hasChildren: boolean;
  fileCount: number | null;
  totalSizeBytes: number | null;
};

export type FileDirectoryTree = ReadonlyMap<
  string | null,
  readonly FileDirectoryNode[]
>;

export type VisibleFileDirectory = FileDirectoryNode & {
  depth: number;
};

export type FileBrowserRequest = {
  id: number;
  queryKey: string;
};

export class FileBrowserRequestGate {
  private requestId = 0;
  private currentQueryKey = '';

  begin(queryKey: string): FileBrowserRequest {
    this.currentQueryKey = queryKey;
    return { id: ++this.requestId, queryKey };
  }

  isCurrent(request: FileBrowserRequest): boolean {
    return request.id === this.requestId
      && request.queryKey === this.currentQueryKey;
  }

  invalidate(): void {
    this.requestId += 1;
    this.currentQueryKey = '';
  }
}

export function normalizeFileBrowserQuery(
  input: Partial<Omit<FileBrowserQuery, 'pageSize'>>
    & Pick<FileBrowserQuery, 'projectId'>
    & { pageSize?: number }
): FileBrowserQuery {
  return {
    projectId: input.projectId,
    directoryId: normalizedOptional(input.directoryId),
    page: positiveInteger(input.page, 1),
    pageSize: normalizedPageSize(input.pageSize),
    keyword: input.keyword?.trim() ?? '',
    searchScope: normalizedSearchScope(input.searchScope),
    fileKind: input.fileKind?.trim().toUpperCase() ?? ''
  };
}

export function fileBrowserQueryKey(query: FileBrowserQuery): string {
  return JSON.stringify([
    query.projectId,
    query.directoryId,
    query.page,
    query.pageSize,
    query.keyword,
    query.searchScope,
    query.fileKind
  ]);
}

export function updateFileBrowserQuery(
  current: FileBrowserQuery,
  patch: Partial<FileBrowserQuery>
): FileBrowserQuery {
  const changesContent = Object.keys(patch).some((field) => field !== 'page');
  return normalizeFileBrowserQuery({
    ...current,
    ...patch,
    projectId: current.projectId,
    page: changesContent ? 1 : patch.page ?? current.page
  });
}

export function createFileBrowserHistory(
  location: FileBrowserLocation
): FileBrowserHistory {
  const current = cloneLocation(location);
  return { entries: [current], index: 0, current };
}

export function visitFileBrowserLocation(
  history: FileBrowserHistory,
  location: FileBrowserLocation
): FileBrowserHistory {
  if (history.current.directoryId === location.directoryId) return history;
  const next = cloneLocation(location);
  const entries = [...history.entries.slice(0, history.index + 1), next];
  return {
    entries,
    index: entries.length - 1,
    current: next
  };
}

export function moveFileBrowserHistory(
  history: FileBrowserHistory,
  offset: -1 | 1
): FileBrowserHistory {
  const index = Math.max(
    0,
    Math.min(history.entries.length - 1, history.index + offset)
  );
  return {
    ...history,
    index,
    current: history.entries[index] ?? history.current
  };
}

export function createFileDirectoryTree(): FileDirectoryTree {
  return new Map();
}

export function mergeFileDirectoryChildren(
  tree: FileDirectoryTree,
  parentId: string | null,
  children: FileDirectoryNode[]
): FileDirectoryTree {
  const unique = new Map<string, FileDirectoryNode>();
  children.forEach((child) => {
    if (child.parentId === parentId && !unique.has(child.directoryId)) {
      unique.set(child.directoryId, { ...child });
    }
  });
  const next = new Map(tree);
  next.set(
    parentId,
    [...unique.values()].sort((left, right) =>
      left.name.localeCompare(right.name, 'zh-CN')
    )
  );
  return next;
}

export function fileDirectoryChildren(
  tree: FileDirectoryTree,
  parentId: string | null
): readonly FileDirectoryNode[] {
  return tree.get(parentId) ?? [];
}

export function visibleFileDirectories(
  tree: FileDirectoryTree,
  expandedDirectoryIds: ReadonlySet<string>
): VisibleFileDirectory[] {
  const result: VisibleFileDirectory[] = [];
  const visited = new Set<string>();

  function append(parentId: string | null, depth: number): void {
    fileDirectoryChildren(tree, parentId).forEach((directory) => {
      if (visited.has(directory.directoryId)) return;
      visited.add(directory.directoryId);
      result.push({ ...directory, depth });
      if (expandedDirectoryIds.has(directory.directoryId)) {
        append(directory.directoryId, depth + 1);
      }
    });
  }

  append(null, 0);
  return result;
}

export function isDirectoryMoveTargetAllowed(
  tree: FileDirectoryTree,
  sourceDirectoryId: string,
  targetDirectoryId: string | null
): boolean {
  if (!sourceDirectoryId || targetDirectoryId === sourceDirectoryId) return false;
  if (targetDirectoryId === null) return true;
  const nodes = new Map<string, FileDirectoryNode>();
  tree.forEach((children) => {
    children.forEach((child) => nodes.set(child.directoryId, child));
  });
  const visited = new Set<string>();
  let current = nodes.get(targetDirectoryId);
  while (current) {
    if (current.directoryId === sourceDirectoryId) return false;
    if (visited.has(current.directoryId)) return false;
    visited.add(current.directoryId);
    current = current.parentId === null ? undefined : nodes.get(current.parentId);
  }
  return true;
}

function cloneLocation(location: FileBrowserLocation): FileBrowserLocation {
  return {
    directoryId: location.directoryId,
    breadcrumbs: location.breadcrumbs.map((crumb) => ({ ...crumb }))
  };
}

function normalizedOptional(value: string | null | undefined): string | null {
  const normalized = value?.trim() ?? '';
  return normalized || null;
}

function positiveInteger(value: number | undefined, fallback: number): number {
  return Number.isSafeInteger(value) && Number(value) > 0
    ? Number(value)
    : fallback;
}

function normalizedPageSize(value: number | undefined): 25 | 50 | 100 {
  if (value === 25 || value === 100) return value;
  return 50;
}

function normalizedSearchScope(
  value: FileSearchScope | undefined
): FileSearchScope {
  return value === 'DESCENDANTS' || value === 'PROJECT'
    ? value
    : 'CURRENT';
}
