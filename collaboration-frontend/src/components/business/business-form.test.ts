import assert from 'node:assert/strict';
import test from 'node:test';

import {
  BUSINESS_PAYMENT_STATUS_OPTIONS,
  createBusinessDraft,
  createBusinessUpdateRequest,
  validateBusinessDraft
} from './business-form';

test('business form keeps money as exact text and carries the loaded row version', () => {
  const draft = createBusinessDraft({
    projectId: 503,
    budgetAmount: '1200000.00',
    contractAmount: '1000000.10',
    receivedAmount: '400000.01',
    outstandingAmount: '600000.09',
    paymentProgressPercent: 40,
    paymentStatus: 'PARTIAL',
    expectedPaymentDate: '2026-08-31',
    contractClientName: '建设单位',
    projectProgressPercent: 65,
    plannedDeliveryDate: '2026-12-31',
    businessRemark: '按计划推进',
    rowVersion: 8
  });

  draft.contractAmount = '1000000.19';
  draft.receivedAmount = '400000.07';
  const request = createBusinessUpdateRequest(draft, 8);

  assert.equal(request.contractAmount, '1000000.19');
  assert.equal(request.receivedAmount, '400000.07');
  assert.equal(request.expectedVersion, 8);
  assert.equal('outstandingAmount' in request, false);
  assert.equal('paymentProgressPercent' in request, false);
});

test('business form rejects rounded or ambiguous money and out-of-range progress', () => {
  const draft = createBusinessDraft({
    projectId: 503,
    budgetAmount: null,
    contractAmount: '1,000.00',
    receivedAmount: '2.345',
    outstandingAmount: '0.00',
    paymentProgressPercent: 0,
    paymentStatus: null,
    expectedPaymentDate: null,
    contractClientName: null,
    projectProgressPercent: null,
    plannedDeliveryDate: null,
    businessRemark: null,
    rowVersion: 3
  });
  draft.projectProgressPercent = '100.01';

  assert.deepEqual(validateBusinessDraft(draft), {
    contractAmount: '请输入最多两位小数的金额',
    receivedAmount: '请输入最多两位小数的金额',
    projectProgressPercent: '请输入 0 到 100 之间的进度'
  });
});

test('business form exposes only the authoritative payment status values', () => {
  assert.deepEqual(
    BUSINESS_PAYMENT_STATUS_OPTIONS.map((option) => option.value),
    ['UNSET', 'NOT_STARTED', 'PARTIAL', 'COMPLETED', 'OVERDUE']
  );
  assert.deepEqual(
    BUSINESS_PAYMENT_STATUS_OPTIONS.map((option) => option.label),
    ['未设置', '未回款', '部分回款', '已回款完成', '回款逾期']
  );
});
