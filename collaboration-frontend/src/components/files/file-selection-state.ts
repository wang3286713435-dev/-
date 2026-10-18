import type { FileAction } from '@zhuoyu/platform-contracts';

import { fileBrowserAvailability } from './file-browser-resource';
import type { FileBrowserDirectory, FileBrowserFile } from '@/types/file-manager';

export type FileSelectableResource = FileBrowserDirectory | FileBrowserFile;
export type FileBatchAction = Extract<FileAction, 'MOVE' | 'COPY' | 'TRASH' | 'ZIP'>;

const BATCH_ACTIONS: readonly FileBatchAction[] = ['MOVE', 'COPY', 'TRASH', 'ZIP'];

export class FileSelectionController {
  private projectId: number;
  private readonly resources = new Map<string, FileSelectableResource>();
  private anchorKey: string | null = null;

  constructor(projectId: number) {
    this.projectId = projectId;
  }

  get selected(): FileSelectableResource[] {
    return [...this.resources.values()];
  }

  get selectedKeys(): string[] {
    return [...this.resources.keys()];
  }

  get actionIntersection(): FileBatchAction[] {
    const selected = this.selected;
    if (!selected.length) return [];
    return BATCH_ACTIONS.filter((action) =>
      selected.every((resource) => selectableActions(resource).includes(action))
    );
  }

  replaceProject(projectId: number): void {
    if (this.projectId === projectId) return;
    this.projectId = projectId;
    this.clear();
  }

  clear(): void {
    this.resources.clear();
    this.anchorKey = null;
  }

  toggle(
    resource: FileSelectableResource,
    currentPage: readonly FileSelectableResource[],
    extendRange = false
  ): boolean {
    if (!isSelectable(resource, this.projectId)) return false;
    const key = resourceKey(resource);
    if (!key) return false;

    if (extendRange && this.anchorKey) {
      const anchorIndex = currentPage.findIndex(
        (candidate) => resourceKey(candidate) === this.anchorKey
      );
      const targetIndex = currentPage.findIndex(
        (candidate) => resourceKey(candidate) === key
      );
      if (anchorIndex >= 0 && targetIndex >= 0) {
        const [start, end] = anchorIndex <= targetIndex
          ? [anchorIndex, targetIndex]
          : [targetIndex, anchorIndex];
        for (const candidate of currentPage.slice(start, end + 1)) {
          this.add(candidate);
        }
        return true;
      }
    }

    if (this.resources.has(key)) {
      this.resources.delete(key);
    } else {
      this.resources.set(key, resource);
    }
    this.anchorKey = key;
    return true;
  }

  selectPage(resources: readonly FileSelectableResource[]): number {
    for (const resource of resources) this.add(resource);
    return this.resources.size;
  }

  private add(resource: FileSelectableResource): void {
    if (!isSelectable(resource, this.projectId)) return;
    const key = resourceKey(resource);
    if (!key) return;
    this.resources.set(key, resource);
    this.anchorKey = key;
  }
}

export function resourceKey(resource: FileSelectableResource): string | null {
  if (resource.access.resourceType === 'FILE') {
    const fileId = resource.access.identity.fileId;
    return fileId ? `file:${fileId}` : null;
  }
  const directoryId = resource.access.identity.directoryId;
  return directoryId ? `directory:${directoryId}` : null;
}

export function selectableActions(resource: FileSelectableResource): FileBatchAction[] {
  if (!Number.isSafeInteger(resource.access.rowVersion)) return [];
  if (resource.access.lifecycleState !== 'ACTIVE') return [];
  if (
    resource.access.resourceType === 'FILE'
    && fileBrowserAvailability(resource as FileBrowserFile) !== 'AVAILABLE'
  ) return [];
  return resource.access.allowedActions.filter(
    (action): action is FileBatchAction => BATCH_ACTIONS.includes(action as FileBatchAction)
  );
}

function isSelectable(resource: FileSelectableResource, projectId: number): boolean {
  return resource.access.projectId === String(projectId)
    && selectableActions(resource).length > 0;
}
