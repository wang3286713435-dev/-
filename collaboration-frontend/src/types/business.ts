import type { DecimalText } from './protocol';

export type CollaborationProjectBusinessProfile = {
  projectId: number;
  budgetAmount: DecimalText | null;
  contractAmount: DecimalText | null;
  receivedAmount: DecimalText | null;
  outstandingAmount: DecimalText;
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
  budgetAmount: DecimalText | null;
  contractAmount: DecimalText | null;
  receivedAmount: DecimalText | null;
  paymentStatus: string | null;
  expectedPaymentDate: string | null;
  contractClientName: string | null;
  projectProgressPercent: number | null;
  plannedDeliveryDate: string | null;
  businessRemark: string | null;
};
