/**
 * Minimum owner-only business DTO for FE-CONTRACT.
 * CONTRACT-0 pending: the collaboration facade must freeze the exact Java DTO
 * field names and decimal serialization before a form is connected.
 */
export type CollaborationProjectBusinessProfile = {
  projectId: number;
  budgetAmount: number | null;
  contractAmount: number | null;
  receivedAmount: number | null;
  outstandingAmount: number;
  paymentProgressPercent: number;
  paymentStatus: string | null;
  expectedPaymentDate: string | null;
  contractClientName: string | null;
  projectProgressPercent: number | null;
  plannedDeliveryDate: string | null;
  businessRemark: string | null;
  rowVersion: number;
};

export type UpdateProjectBusinessProfileRequest = {
  expectedVersion: number;
  budgetAmount: number | null;
  contractAmount: number | null;
  receivedAmount: number | null;
  paymentStatus: string | null;
  expectedPaymentDate: string | null;
  contractClientName: string | null;
  projectProgressPercent: number | null;
  plannedDeliveryDate: string | null;
  businessRemark: string | null;
};
