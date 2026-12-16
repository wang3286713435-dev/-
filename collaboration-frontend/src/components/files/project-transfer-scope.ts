import { inject, type InjectionKey, type ShallowRef } from 'vue';

import type { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import type { ProjectUploadQueue } from './upload/project-upload-queue';
import type { ProjectDownloadQueue } from './transfer-download';

export type ProjectTransfers = {
  uploads: ProjectUploadQueue;
  downloads: ProjectDownloadQueue;
};

export type ProjectTransferDirectoryBinding = {
  directory: { id: string; rowVersion: number } | null;
  locateDirectory: (directoryId: string) => void;
};

export const projectTransferKey: InjectionKey<{
  authority: ReturnType<typeof useProjectWorkspace>;
  transfers: ShallowRef<ProjectTransfers | null>;
  directoryBinding?: ShallowRef<ProjectTransferDirectoryBinding | null>;
}> = Symbol('collab-project-file-transfers');

export function useProjectTransfers() {
  return inject(projectTransferKey, null);
}
