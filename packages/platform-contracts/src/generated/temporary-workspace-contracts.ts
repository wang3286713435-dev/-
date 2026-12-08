// Generated from the backend OpenAPI document. Do not edit by hand.
import type { UnifiedFileBrowserEntry } from './unified-file-contracts.js';
import type { ProjectBimLwItem } from './bim-lw-viewer-contracts.js';

export interface TemporaryWorkspaceCreateRequest {
  name: string;
}

export interface TemporaryWorkspace {
  projectId: number;
  projectType: string;
  name: string;
  readiness: string;
}

export interface TemporaryWorkspaceCreateResult {
  workspace: TemporaryWorkspace;
  reused: boolean;
}

export interface TemporaryWorkspaceCapabilities {
  identity: string;
  canCreateTemporaryWorkspace: boolean;
  modelUploadFormats: string[];
}

export interface TemporaryWorkspaceEmployee {
  userId: number;
  displayName: string;
}

export const MODEL_FILE_INVENTORY_STATES = ['SOURCE_NOT_READY', 'NOT_LIGHTWEIGHTED', 'QUEUED', 'RUNNING', 'READY', 'FAILED', 'UNSUPPORTED'] as const;
export type ModelFileInventoryState = (typeof MODEL_FILE_INVENTORY_STATES)[number];

export interface ModelFileInventorySummary {
  total: number;
  ifc: number;
  rvt: number;
  other: number;
  notLightweighted: number;
  formats: Record<string, number>;
  states: Record<string, number>;
}
export interface ModelFileInventoryItem {
  file: UnifiedFileBrowserEntry;
  sourceFormat: string;
  conversionSupported: boolean;
  state: 'SOURCE_NOT_READY' | 'NOT_LIGHTWEIGHTED' | 'QUEUED' | 'RUNNING' | 'READY' | 'FAILED' | 'UNSUPPORTED';
  conversion?: ProjectBimLwItem | null;
}

export interface ModelFileInventoryPage {
  projectId: string;
  summary: ModelFileInventorySummary;
  items: ModelFileInventoryItem[];
  nextCursor?: string | null;
  hasMore: boolean;
}
