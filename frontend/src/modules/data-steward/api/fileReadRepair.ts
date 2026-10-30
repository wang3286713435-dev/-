import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';

export interface ReadRepairPreview {
  requestId: string;
  fileId: number;
  revisionId: number;
  oldObjectVersionId: number;
  targetObjectVersionId: number;
  currentBindingId: number;
  fileRowVersion: number;
  sourceRowVersion: number;
  sizeBytes: number;
  checksum: string;
  previewHash: string;
  expiresAt: string;
  sourceObservedAt: string;
}

export interface ReadRepairExecution {
  requestId: string;
  status: string;
  reused: boolean;
  fileId: number;
  revisionId: number;
  bindingId: number;
  objectVersionId: number;
  fileRowVersion: number;
  sourceObservedAt: string | null;
}

export interface ReadRepairTarget {projectId: number; fileId: number; targetObjectVersionId: number}
export interface ReadRepairPreviewCommand {requestId: string; fileId: number; targetObjectVersionId: number}
export interface ReadRepairExecuteCommand {requestId: string; previewRequestId: string; previewHash: string; confirmed: boolean}
export interface ReadRepairRollbackCommand {requestId: string; executionRequestId: string; confirmed: boolean}

async function post<T>(projectId: number, action: string, command: unknown): Promise<T> {
  if (!Number.isSafeInteger(projectId) || projectId <= 0) throw new Error('项目编号无效');
  const response = await http.post<ApiResponse<T>>(
    `/api/data-steward/projects/${projectId}/file-read-repairs:${action}`, command, {timeout: 120000}
  );
  return response.data.data;
}

export const fileReadRepairApi = {
  preview: (projectId: number, command: ReadRepairPreviewCommand) => post<ReadRepairPreview>(projectId, 'preview', command),
  execute: (projectId: number, command: ReadRepairExecuteCommand) => post<ReadRepairExecution>(projectId, 'execute', command),
  rollback: (projectId: number, command: ReadRepairRollbackCommand) => post<ReadRepairExecution>(projectId, 'rollback', command)
};
