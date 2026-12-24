import { inject, type InjectionKey, type ShallowRef } from 'vue';
import type { UnifiedFileFileTask } from '@zhuoyu/platform-contracts';

import type { useProjectWorkspace } from '@/composables/useProjectWorkspace';
import type { ProjectUploadQueue } from './upload/project-upload-queue';
import type { ProjectDownloadQueue } from './transfer-download';

export type ProjectLongTaskQueue = {
  readonly tasks: readonly UnifiedFileFileTask[];
  readonly busyTaskId: string | null;
  readonly errorMessage: string | null;
  add(task: UnifiedFileFileTask): void;
  refresh(taskId: string): Promise<void>;
  cancel(taskId: string): Promise<void>;
  downloadZip(taskId: string): Promise<void>;
};

export type ProjectTransfers = {
  uploads: ProjectUploadQueue;
  downloads: ProjectDownloadQueue;
  longTasks?: ProjectLongTaskQueue;
  cancelUploadSession?: (sessionId: string) => Promise<void>;
};

export type ProjectTransferDirectoryBinding = {
  directory: { id: string; rowVersion: number } | null;
  locateDirectory: (directoryId: string) => void;
  highlightFile?: (target: { fileId: string; directoryId?: string; fileName: string }) => void;
};

export const projectTransferKey: InjectionKey<{
  authority: ReturnType<typeof useProjectWorkspace>;
  transfers: ShallowRef<ProjectTransfers | null>;
  directoryBinding?: ShallowRef<ProjectTransferDirectoryBinding | null>;
}> = Symbol('collab-project-file-transfers');

export function useProjectTransfers() {
  return inject(projectTransferKey, null);
}
