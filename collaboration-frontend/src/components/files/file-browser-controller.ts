import {
  validateFileBrowserDirectoryChildren,
  validateFileBrowserPage
} from '@/api/file-manager-read';
import { ApiError } from '@/lib/api';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import type {
  FileBrowserDirectory,
  FileBrowserPage,
  FileBrowserReadPort
} from '@/types/file-manager';
import {
  FileBrowserRequestGate,
  createFileDirectoryTree,
  createFileBrowserHistory,
  fileBrowserQueryKey,
  mergeFileDirectoryChildren,
  moveFileBrowserHistory,
  normalizeFileBrowserQuery,
  updateFileBrowserQuery,
  visitFileBrowserLocation,
  type FileDirectoryNode,
  type FileDirectoryTree,
  type FileBrowserBreadcrumb,
  type FileBrowserHistory,
  type FileBrowserLocation,
  type FileBrowserQuery,
  type FileSearchScope
} from './file-browser-state';

export class FileBrowserController {
  query: FileBrowserQuery;
  page: FileBrowserPage;
  history: FileBrowserHistory;
  tree: FileDirectoryTree = createFileDirectoryTree();
  expandedDirectoryIds: string[] = [];
  loadingDirectoryIds: string[] = [];
  loading = false;
  error: unknown = null;

  private readonly requestGate = new FileBrowserRequestGate();
  private readonly directoryRequests = new Map<string, symbol>();

  constructor(
    private workspace: ActiveCollaborationWorkspace,
    private readonly port: FileBrowserReadPort
  ) {
    this.query = normalizeFileBrowserQuery({
      projectId: workspace.projectId
    });
    this.page = emptyFileBrowserPage(workspace.projectId);
    this.history = createFileBrowserHistory(this.page.location);
  }

  async initialize(): Promise<void> {
    await Promise.all([
      this.loadPage(),
      this.loadRootDirectories()
    ]);
  }

  async loadPage(): Promise<void> {
    const query = this.query;
    const request = this.requestGate.begin(fileBrowserQueryKey(query));
    this.loading = true;
    this.error = null;
    try {
      const page = validateFileBrowserPage(
        this.workspace,
        query,
        await this.port.readPage(this.workspace, query)
      );
      if (!this.requestGate.isCurrent(request)) return;
      this.page = page;
      this.syncCurrentHistoryLocation(page);
    } catch (error) {
      if (!this.requestGate.isCurrent(request)) return;
      this.error = error;
      throw error;
    } finally {
      if (this.requestGate.isCurrent(request)) this.loading = false;
    }
  }

  setPage(page: number): Promise<void> {
    return this.transition(
      updateFileBrowserQuery(this.query, { page }),
      this.history
    );
  }

  setPageSize(pageSize: 25 | 50 | 100): Promise<void> {
    return this.transition(
      updateFileBrowserQuery(this.query, { pageSize }),
      this.history
    );
  }

  search(
    keyword: string,
    searchScope: FileSearchScope,
    fileKind: string
  ): Promise<void> {
    return this.transition(
      updateFileBrowserQuery(this.query, {
        keyword,
        searchScope,
        fileKind
      }),
      this.history
    );
  }

  openDirectory(directory: FileBrowserDirectory): Promise<void> {
    const directoryId = directory.access.identity.directoryId;
    if (!directoryId) {
      throw new ApiError(
        'COLLAB_RESOURCE_NOT_FOUND',
        '目标资源不存在或已无权访问'
      );
    }
    const location = {
      directoryId,
      breadcrumbs: [
        ...this.page.location.breadcrumbs,
        { directoryId, name: directory.name }
      ]
    };
    return this.openLocation(location);
  }

  openTreeDirectory(directory: FileDirectoryNode): Promise<void> {
    return this.openLocation(this.treeLocation(directory));
  }

  navigateBreadcrumb(breadcrumb: FileBrowserBreadcrumb): Promise<void> {
    const index = this.page.location.breadcrumbs.findIndex(
      (candidate) => candidate.directoryId === breadcrumb.directoryId
    );
    if (index < 0) {
      throw new ApiError(
        'COLLAB_RESOURCE_NOT_FOUND',
        '目标资源不存在或已无权访问'
      );
    }
    return this.openLocation({
      directoryId: breadcrumb.directoryId,
      breadcrumbs: this.page.location.breadcrumbs
        .slice(0, index + 1)
        .map((candidate) => ({ ...candidate }))
    });
  }

  openRoot(): Promise<void> {
    return this.openLocation({
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    });
  }

  back(): Promise<void> {
    return this.moveHistory(-1);
  }

  forward(): Promise<void> {
    return this.moveHistory(1);
  }

  get canBack(): boolean {
    return this.history.index > 0;
  }

  get canForward(): boolean {
    return this.history.index < this.history.entries.length - 1;
  }

  async toggleDirectory(directoryId: string): Promise<void> {
    if (this.expandedDirectoryIds.includes(directoryId)) {
      this.expandedDirectoryIds = this.expandedDirectoryIds
        .filter((id) => id !== directoryId);
      return;
    }
    this.expandedDirectoryIds = [...this.expandedDirectoryIds, directoryId];
    if (this.tree.has(directoryId)) return;

    const request = Symbol(directoryId);
    const workspace = this.workspace;
    this.directoryRequests.set(directoryId, request);
    this.loadingDirectoryIds = [
      ...new Set([...this.loadingDirectoryIds, directoryId])
    ];
    this.error = null;
    try {
      const rawResponse = await this.port.readDirectoryChildren(
        workspace,
        directoryId
      );
      if (this.directoryRequests.get(directoryId) !== request) return;
      const response = validateFileBrowserDirectoryChildren(
        workspace,
        rawResponse,
        directoryId
      );
      this.tree = mergeFileDirectoryChildren(
        this.tree,
        directoryId,
        response.directories.map((directory) =>
          toDirectoryNode(directory, directoryId)
        )
      );
    } catch (error) {
      if (this.directoryRequests.get(directoryId) !== request) return;
      this.expandedDirectoryIds = this.expandedDirectoryIds
        .filter((id) => id !== directoryId);
      this.error = error;
      throw error;
    } finally {
      if (this.directoryRequests.get(directoryId) === request) {
        this.directoryRequests.delete(directoryId);
        this.loadingDirectoryIds = this.loadingDirectoryIds
          .filter((id) => id !== directoryId);
      }
    }
  }

  async loadRootDirectories(): Promise<void> {
    const requestKey = 'root';
    const request = Symbol(requestKey);
    const workspace = this.workspace;
    this.directoryRequests.set(requestKey, request);
    this.loadingDirectoryIds = [
      ...new Set([...this.loadingDirectoryIds, requestKey])
    ];
    this.error = null;
    try {
      const rawResponse = await this.port.readDirectoryChildren(
        workspace,
        null
      );
      if (this.directoryRequests.get(requestKey) !== request) return;
      const response = validateFileBrowserDirectoryChildren(
        workspace,
        rawResponse,
        null
      );
      this.tree = mergeFileDirectoryChildren(
        this.tree,
        null,
        response.directories.map((directory) =>
          toDirectoryNode(directory, null)
        )
      );
    } catch (error) {
      if (this.directoryRequests.get(requestKey) !== request) return;
      this.error = error;
      throw error;
    } finally {
      if (this.directoryRequests.get(requestKey) === request) {
        this.directoryRequests.delete(requestKey);
        this.loadingDirectoryIds = this.loadingDirectoryIds
          .filter((id) => id !== requestKey);
      }
    }
  }

  replaceWorkspace(
    workspace: ActiveCollaborationWorkspace
  ): Promise<void> {
    this.invalidate();
    this.workspace = workspace;
    this.query = normalizeFileBrowserQuery({
      projectId: workspace.projectId
    });
    this.page = emptyFileBrowserPage(workspace.projectId);
    this.history = createFileBrowserHistory(this.page.location);
    this.tree = createFileDirectoryTree();
    this.expandedDirectoryIds = [];
    this.error = null;
    return this.initialize();
  }

  invalidate(): void {
    this.requestGate.invalidate();
    this.directoryRequests.clear();
    this.loadingDirectoryIds = [];
    this.loading = false;
  }

  private moveHistory(offset: -1 | 1): Promise<void> {
    const next = moveFileBrowserHistory(this.history, offset);
    if (next.index === this.history.index) return Promise.resolve();
    return this.transition(
      updateFileBrowserQuery(this.query, {
        directoryId: next.current.directoryId
      }),
      next
    );
  }

  private async transition(
    query: FileBrowserQuery,
    history: FileBrowserHistory
  ): Promise<void> {
    const previousQuery = this.query;
    const previousHistory = this.history;
    const transitionKey = fileBrowserQueryKey(query);
    this.query = query;
    this.history = history;
    try {
      await this.loadPage();
    } catch (error) {
      if (fileBrowserQueryKey(this.query) === transitionKey) {
        this.query = previousQuery;
        this.history = previousHistory;
      }
      throw error;
    }
  }

  private openLocation(location: FileBrowserLocation): Promise<void> {
    return this.transition(
      updateFileBrowserQuery(this.query, {
        directoryId: location.directoryId
      }),
      visitFileBrowserLocation(this.history, location)
    );
  }

  private treeLocation(directory: FileDirectoryNode): FileBrowserLocation {
    const nodes = new Map<string, FileDirectoryNode>();
    this.tree.forEach((children) => {
      children.forEach((child) => nodes.set(child.directoryId, child));
    });
    const path: FileBrowserBreadcrumb[] = [];
    const visited = new Set<string>();
    let current: FileDirectoryNode | undefined = directory;
    while (current) {
      if (visited.has(current.directoryId)) {
        throw new ApiError(
          'COLLAB_RESOURCE_NOT_FOUND',
          '目标资源不存在或已无权访问'
        );
      }
      visited.add(current.directoryId);
      path.push({
        directoryId: current.directoryId,
        name: current.name
      });
      if (current.parentId === null) break;
      current = nodes.get(current.parentId);
      if (!current) {
        throw new ApiError(
          'COLLAB_RESOURCE_NOT_FOUND',
          '目标资源不存在或已无权访问'
        );
      }
    }
    return {
      directoryId: directory.directoryId,
      breadcrumbs: [
        { directoryId: null, name: '项目文件' },
        ...path.reverse()
      ]
    };
  }

  private syncCurrentHistoryLocation(page: FileBrowserPage): void {
    if (this.history.current.directoryId !== page.location.directoryId) return;
    const location = {
      directoryId: page.location.directoryId,
      breadcrumbs: page.location.breadcrumbs.map((crumb) => ({ ...crumb }))
    };
    const entries = this.history.entries.map((entry, index) =>
      index === this.history.index ? location : entry
    );
    this.history = {
      entries,
      index: this.history.index,
      current: location
    };
  }
}

function toDirectoryNode(
  directory: FileBrowserDirectory,
  parentId: string | null
): FileDirectoryNode {
  const directoryId = directory.access.identity.directoryId;
  if (!directoryId) {
    throw new ApiError(
      'COLLAB_RESOURCE_NOT_FOUND',
      '目标资源不存在或已无权访问'
    );
  }
  return {
    directoryId,
    parentId,
    name: directory.name,
    hasChildren: directory.hasChildren,
    fileCount: directory.fileCount,
    totalSizeBytes: directory.totalSizeBytes
  };
}

function emptyFileBrowserPage(projectId: number): FileBrowserPage {
  return {
    projectId: String(projectId),
    location: {
      directoryId: null,
      breadcrumbs: [{ directoryId: null, name: '项目文件' }]
    },
    directories: [],
    files: [],
    page: 1,
    pageSize: 50,
    total: 0,
    fileKinds: []
  };
}
