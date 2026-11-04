import type { AxiosRequestConfig } from 'axios';
import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';

export type FileMaintenanceMode = 'OPEN' | 'DRAINING' | 'QUIESCENT' | 'RECOVERY_REQUIRED';
export type FileMaintenanceAction = 'drain' | 'resume';
export interface FileMaintenanceStatus {
  recoveryBlocker?: { code: string; message: string } | null;
  runId: string;
  buildSha256: string;
  work: { mode: FileMaintenanceMode; rowVersion: number; activeWork: number; activeByKind: Record<string, number> };
}
export interface FileMaintenanceCommand { runId: string; buildSha256: string; expectedVersion: number }
const base = '/api/data-steward/file-maintenance';
const options = (signal?: AbortSignal): AxiosRequestConfig & { _skipAuthRefresh: true } => ({ signal, _skipAuthRefresh: true });

export function parseFileMaintenance(value: unknown): FileMaintenanceStatus {
  const status = value as Partial<FileMaintenanceStatus> | null;
  const work = status?.work;
  if (!status || typeof status.runId !== 'string' || !status.runId.trim()
    || typeof status.buildSha256 !== 'string' || !/^[a-f0-9]{64}$/.test(status.buildSha256)
    || status.recoveryBlocker != null && (typeof status.recoveryBlocker.code !== 'string' || typeof status.recoveryBlocker.message !== 'string' || status.recoveryBlocker.message.length > 2000)
    || !work || !['OPEN', 'DRAINING', 'QUIESCENT', 'RECOVERY_REQUIRED'].includes(work.mode)
    || !Number.isSafeInteger(work.rowVersion) || work.rowVersion < 1
    || !Number.isSafeInteger(work.activeWork) || work.activeWork < 0) {
    throw new Error('文件维护状态无效，请刷新后重试');
  }
  return status as FileMaintenanceStatus;
}
function result(response: ApiResponse<unknown>) {
  if (response?.code !== 'OK') throw new Error('文件维护服务返回无效结果，请刷新后重试');
  return parseFileMaintenance(response.data);
}
export async function getFileMaintenance(signal?: AbortSignal) {
  return result((await http.get<ApiResponse<unknown>>(base, options(signal))).data);
}
export async function changeFileMaintenance(action: FileMaintenanceAction, command: FileMaintenanceCommand, signal?: AbortSignal) {
  if (!['drain', 'resume'].includes(action)) throw new Error('文件维护操作无效');
  return result((await http.post<ApiResponse<unknown>>(`${base}:${action}`, command, options(signal))).data);
}
