import type {
  UnifiedFileResourceAccess
} from '@zhuoyu/platform-contracts';

import type {
  FileBrowserLocation,
  FileBrowserQuery
} from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

export type FileBrowserFile = {
  access: UnifiedFileResourceAccess;
  name: string;
  fileKind: string;
  mimeType: string | null;
  sizeBytes: number;
  updatedAt: string | null;
  versionLabel?: string | null;
  disciplineCode?: string | null;
  locationLabel?: string | null;
  createdByName?: string | null;
  modifiedByName?: string | null;
  previewState?: string | null;
  modelState?: string | null;
};

export type FileBrowserDirectory = {
  access: UnifiedFileResourceAccess;
  name: string;
  hasChildren: boolean;
  fileCount: number | null;
  totalSizeBytes: number | null;
};

export type FileBrowserPage = {
  projectId: string;
  location: FileBrowserLocation;
  directories: FileBrowserDirectory[];
  files: FileBrowserFile[];
  page: number;
  pageSize: 25 | 50 | 100;
  total: number;
  fileKinds: string[];
};

export type FileBrowserDirectoryChildren = {
  projectId: string;
  parentDirectoryId: string | null;
  directories: FileBrowserDirectory[];
};

export interface FileBrowserReadPort {
  readPage(
    workspace: ActiveCollaborationWorkspace,
    query: FileBrowserQuery
  ): Promise<FileBrowserPage>;

  readDirectoryChildren(
    workspace: ActiveCollaborationWorkspace,
    parentDirectoryId: string | null
  ): Promise<FileBrowserDirectoryChildren>;
}
