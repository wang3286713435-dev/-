import type {
  CollaborationProjectBusinessProfile,
  UpdateProjectBusinessProfileRequest
} from '@/types/business';

export const BUSINESS_PAYMENT_STATUS_OPTIONS = [
  { value: 'UNSET', label: '未设置' },
  { value: 'NOT_STARTED', label: '未回款' },
  { value: 'PARTIAL', label: '部分回款' },
  { value: 'COMPLETED', label: '已回款完成' },
  { value: 'OVERDUE', label: '回款逾期' }
] as const;

export type BusinessProfileDraft = {
  budgetAmount: string;
  contractAmount: string;
  receivedAmount: string;
  paymentStatus: string;
  expectedPaymentDate: string;
  contractClientName: string;
  projectProgressPercent: string;
  plannedDeliveryDate: string;
  businessRemark: string;
};

export type BusinessProfileDraftErrors = Partial<Record<
  'budgetAmount' | 'contractAmount' | 'receivedAmount' | 'projectProgressPercent',
  string
>>;

export function createBusinessDraft(
  profile: CollaborationProjectBusinessProfile
): BusinessProfileDraft {
  return {
    budgetAmount: profile.budgetAmount ?? '',
    contractAmount: profile.contractAmount ?? '',
    receivedAmount: profile.receivedAmount ?? '',
    paymentStatus: profile.paymentStatus ?? '',
    expectedPaymentDate: profile.expectedPaymentDate ?? '',
    contractClientName: profile.contractClientName ?? '',
    projectProgressPercent: profile.projectProgressPercent?.toString() ?? '',
    plannedDeliveryDate: profile.plannedDeliveryDate ?? '',
    businessRemark: profile.businessRemark ?? ''
  };
}

export function createBusinessUpdateRequest(
  draft: BusinessProfileDraft,
  expectedVersion: number
): UpdateProjectBusinessProfileRequest {
  return {
    expectedVersion,
    budgetAmount: optionalText(draft.budgetAmount),
    contractAmount: optionalText(draft.contractAmount),
    receivedAmount: optionalText(draft.receivedAmount),
    paymentStatus: optionalText(draft.paymentStatus),
    expectedPaymentDate: optionalText(draft.expectedPaymentDate),
    contractClientName: optionalText(draft.contractClientName),
    projectProgressPercent: optionalNumber(draft.projectProgressPercent),
    plannedDeliveryDate: optionalText(draft.plannedDeliveryDate),
    businessRemark: optionalText(draft.businessRemark)
  };
}

export function validateBusinessDraft(
  draft: BusinessProfileDraft
): BusinessProfileDraftErrors {
  const errors: BusinessProfileDraftErrors = {};
  for (const field of ['budgetAmount', 'contractAmount', 'receivedAmount'] as const) {
    const value = draft[field].trim();
    if (value && !/^\d+(?:\.\d{1,2})?$/.test(value)) {
      errors[field] = '请输入最多两位小数的金额';
    }
  }
  const progress = draft.projectProgressPercent.trim();
  if (progress && (
    !/^\d+(?:\.\d{1,2})?$/.test(progress)
    || Number(progress) < 0
    || Number(progress) > 100
  )) {
    errors.projectProgressPercent = '请输入 0 到 100 之间的进度';
  }
  return errors;
}

function optionalText(value: string): string | null {
  const normalized = value.trim();
  return normalized || null;
}

function optionalNumber(value: string): number | null {
  const normalized = value.trim();
  return normalized ? Number(normalized) : null;
}
