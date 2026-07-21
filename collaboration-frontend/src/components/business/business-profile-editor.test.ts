import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(new URL('./BusinessProfileEditor.vue', import.meta.url), 'utf8');

test('owner business editor exposes exact-text money fields and server-derived payment facts', () => {
  assert.match(source, /inputmode="decimal"/);
  assert.match(source, /v-model="draft\.contractAmount"/);
  assert.match(source, /v-model="draft\.receivedAmount"/);
  assert.match(source, /profile\.outstandingAmount/);
  assert.match(source, /profile\.paymentProgressPercent/);
  assert.match(source, /createBusinessUpdateRequest\(draft, expectedVersion\.value\)/);
});

test('every business field has a keyboard label and mobile controls stay touchable', () => {
  for (const field of [
    'business-budget',
    'business-contract',
    'business-received',
    'business-client',
    'business-project-progress',
    'business-payment-status',
    'business-payment-date',
    'business-delivery-date',
    'business-remark'
  ]) {
    assert.match(source, new RegExp(`<label for="${field}">`));
    assert.match(source, new RegExp(`id="${field}"`));
  }
  assert.match(source, /min-height:\s*44px/);
  assert.match(source, /@media \(max-width:\s*640px\)/);
  assert.doesNotMatch(source, /overflow-x:\s*(?:auto|scroll)/);
});

test('payment status uses the authoritative fixed catalog with Chinese labels', () => {
  assert.match(source, /<select\s+id="business-payment-status"/);
  assert.match(source, /v-for="option in BUSINESS_PAYMENT_STATUS_OPTIONS"/);
  assert.doesNotMatch(source, /<input\s+id="business-payment-status"/);
});

test('409 state shows the latest ledger and requires an explicit second save', () => {
  assert.match(source, /latestProfile/);
  assert.match(source, /服务器上的最新数据/);
  assert.match(source, /useLatestProfile/);
  assert.match(source, /keepDraftForResubmit/);
  assert.match(source, /再次确认保存/);
  for (const field of [
    'latestProfile.budgetAmount',
    'latestProfile.contractAmount',
    'latestProfile.receivedAmount',
    'latestProfile.contractClientName',
    'latestProfile.projectProgressPercent',
    'latestProfile.paymentStatus',
    'latestProfile.expectedPaymentDate',
    'latestProfile.plannedDeliveryDate',
    'latestProfile.businessRemark'
  ]) {
    assert.match(source, new RegExp(field.replace('.', '\\.')));
  }
  assert.doesNotMatch(source, /watch\([^)]*latestProfile[^)]*resetDraft/s);
});
