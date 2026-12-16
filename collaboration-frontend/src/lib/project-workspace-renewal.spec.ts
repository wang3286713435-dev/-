/** Local coordination only. A successful result is not itself server authority. */
export type WorkspaceRenewalFailureCode =
  | 'SCOPE_CHANGED'
  | 'REQUEST_FAILED'
  | 'AUTHORIZATION_INVALID'
  | 'RENEWAL_INVALID'
  | 'TIMEOUT';

export type WorkspaceRenewalResult =
  | { readonly ok: true }
  | { readonly ok: false; readonly code: WorkspaceRenewalFailureCode; readonly cause?: unknown };

export interface WorkspaceRenewalCoordinatorOptions {
  isCurrent(): boolean;
  isRenewalDue(): boolean;
  renew(): Promise<WorkspaceRenewalResult>;
  onPending(pending: boolean): void;
  drainTimeoutMs?: number;
  schedule?: (callback: () => void, delay: number) => unknown;
  cancel?: (handle: unknown) => void;
}
