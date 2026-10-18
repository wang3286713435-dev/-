// Generated from the backend OpenAPI document. Do not edit by hand.

export const PROJECT_CONTRACT_PAYMENT_STATUSES = ['UNSET', 'NOT_STARTED', 'PARTIAL', 'COMPLETED', 'OVERDUE'] as const;
export type ProjectContractPaymentStatus = (typeof PROJECT_CONTRACT_PAYMENT_STATUSES)[number];

export const PROJECT_CONTRACT_ACTIONS = ['VIEW', 'MANAGE'] as const;
export type ProjectContractAction = (typeof PROJECT_CONTRACT_ACTIONS)[number];

export interface ProjectContractStage {
  stageNo: number;
  stageName: string;
  plannedPercent: number | null;
  receivedPercent: number | null;
  plannedAmount: number | null;
  receivedAmount: number | null;
  outstandingAmount: number | null;
  rowVersion: number;
}

export interface ProjectContractLegacySummary {
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentProgressPercent: number | null;
  requiresAllocation: boolean;
}

export interface ProjectContractProfile {
  contractVersion: 'PROJECT_CONTRACT_QUERY_V1';
  projectId: number;
  projectCode: string;
  projectName: string;
  contractClientName: string | null;
  contractAmount: number | null;
  receivedAmount: number;
  outstandingAmount: number | null;
  paymentProgressPercent: number;
  paymentStatus: ProjectContractPaymentStatus;
  expectedPaymentDate: string | null;
  paymentReminderLeadDays: number;
  businessRemark: string | null;
  stages: ProjectContractStage[];
  nextIncompleteStageNo: number | null;
  nextIncompleteStageName: string | null;
  legacySummary: ProjectContractLegacySummary | null;
  editable: boolean;
  availableActions: ProjectContractAction[];
  rowVersion: number;
}
