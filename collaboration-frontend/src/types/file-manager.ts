import type {
  FileSearchMatchType,
  UnifiedFileThumbnail,
  UnifiedFileResourceAccess
} from '@zhuoyu/platform-contracts';

import type {
  FileBrowserBreadcrumb,
  FileBrowserLocation,
  FileBrowserQuery
} from '@/components/files/file-browser-state';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

export type FileBrowserSearchMatchType = FileSearchMatchType;

export type FileBrowserSearchMetadata = {
  locationLabel?: string | null;
  platformAssetCode?: string | null;
  searchMatch?: {
    type: FileBrowserSearchMatchType;
    value: string;
  } | null;
  searchBreadcrumbs?: FileBrowserBreadcrumb[] | null;
};

export type FileBrowserFile = {
  access: UnifiedFileResourceAccess;
  name: string;
  fileKind: string;
  mimeType: string | null;
  sizeBytes: number;
  updatedAt: string | null;
  bimPreviewReadyRevisionId?: string;
  currentRevisionNumber?: number | null;
  versionLabel?: string | null;
  disciplineCode?: string | null;
  disciplineName?: string | null;
  storeyLabel?: string | null;
  createdByName?: string | null;
  modifiedByName?: string | null;
  previewState?: string | null;
  modelState?: string | null;
  thumbnail?: UnifiedFileThumbnail | null;
} & FileBrowserSearchMetadata;

export type FileBrowserDirectory = {
  access: UnifiedFileResourceAccess;
  name: string;
  hasChildren: boolean;
  fileCount: number | null;
  totalSizeBytes: number | null;
} & FileBrowserSearchMetadata;

export type FileBrowserPage = {
  projectId: string;
  currentDirectoryAccess: UnifiedFileResourceAccess;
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
  parentDirectoryAccess: UnifiedFileResourceAccess;
  directories: FileBrowserDirectory[];
};

export interface FileBrowserReadPort {
  readPage(
    workspace: ActiveCollaborationWorkspace,
    query: FileBrowserQuery,
    signal?: AbortSignal
  ): Promise<FileBrowserPage>;

  readDirectoryChildren(
    workspace: ActiveCollaborationWorkspace,
    parentDirectoryId: string | null
  ): Promise<FileBrowserDirectoryChildren>;
}
