import assert from 'node:assert/strict';
import test from 'node:test';
import { createEmployeePropertyDiagnostics, employeePropertyFailure } from '../src/viewer-employee-property-diagnostics.mjs';

const employee = { surface: 'collaboration', allowedActions: ['VIEW_COMPONENT_PROPERTIES'] };

test('employee properties keep only a fixed stage and category for the active selection', () => {
  const dataset = {};
  const diagnostics = createEmployeePropertyDiagnostics(dataset);
  const signal = new AbortController();
  const first = diagnostics.begin(employee, signal.signal);
  first(employeePropertyFailure('DOWNLOAD', new Error('INSPECTION_READ_TIMEOUT')));
  assert.deepEqual(JSON.parse(dataset.employeePropertyDiagnostics), { stage: 'DOWNLOAD', category: 'READ_TIMEOUT' });

  const next = diagnostics.begin(employee, signal.signal);
  assert.equal(dataset.employeePropertyDiagnostics, undefined);
  first(employeePropertyFailure('DOWNLOAD', new Error('INSPECTION_SIZE_MISMATCH')));
  assert.equal(dataset.employeePropertyDiagnostics, undefined);
  next(employeePropertyFailure('WORKER_INITIALIZE', Object.assign(new Error('secret'), { code: 'PROPERTIES_SCHEMA_INVALID' })));
  assert.deepEqual(JSON.parse(dataset.employeePropertyDiagnostics), { stage: 'WORKER_INITIALIZE', category: 'SCHEMA_INVALID' });

  signal.abort();
  next(new Error('https://example.invalid/private'));
  assert.equal(dataset.employeePropertyDiagnostics, undefined);
});

test('download failures never surface response details, and worker query has its own stage', () => {
  const dataset = {};
  const diagnostics = createEmployeePropertyDiagnostics(dataset);
  const publish = diagnostics.begin(employee, new AbortController().signal);
  for (const [message, category] of [
    ['INSPECTION_SIZE_MISMATCH', 'SIZE_MISMATCH'],
    ['INSPECTION_FETCH_FAILED', 'HTTP_ERROR'],
    ['INSPECTION_BODY_STREAM_INTERRUPTED', 'BODY_STREAM_INTERRUPTED'],
    ['https://example.invalid/private', 'FETCH_FAILED'],
  ]) {
    publish(employeePropertyFailure('DOWNLOAD', Object.assign(new Error(message), { status: 502 })));
    assert.deepEqual(JSON.parse(dataset.employeePropertyDiagnostics), { stage: 'DOWNLOAD', category });
  }
  publish(Object.assign(new Error('private worker details'), { code: 'PROPERTIES_TIMEOUT' }));
  assert.deepEqual(JSON.parse(dataset.employeePropertyDiagnostics), { stage: 'WORKER_QUERY', category: 'TIMEOUT' });
  publish(new DOMException('cancelled', 'AbortError'));
  assert.equal(dataset.employeePropertyDiagnostics, undefined);
});

test('only authorized employee single models can publish properties diagnostics', () => {
  const dataset = {};
  const diagnostics = createEmployeePropertyDiagnostics(dataset);
  const { signal } = new AbortController();
  for (const request of [
    { ...employee, surface: 'sample' },
    { ...employee, surface: 'datahub' },
    { ...employee, federation: {} },
    { ...employee, modelSources: [{}] },
    { ...employee, allowedActions: ['VIEW_COMPONENT_LIST'] },
  ]) assert.equal(diagnostics.begin(request, signal), null);
  assert.equal(dataset.employeePropertyDiagnostics, undefined);
});
