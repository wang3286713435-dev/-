import assert from 'node:assert/strict';
import test from 'node:test';
import { createEmployeeTreeDiagnostics } from '../src/viewer-employee-tree-diagnostics.mjs';

const employee = { surface: 'collaboration', allowedActions: ['VIEW_COMPONENT_LIST'] };

test('an employee directory read publishes only allowlisted slots and error categories', () => {
  const dataset = {};
  const diagnostics = createEmployeeTreeDiagnostics(dataset);
  const publish = diagnostics.begin(employee, new AbortController().signal);
  publish([
    'RELATIONS_BODY_STREAM_INTERRUPTED',
    'COMPONENT_INDEX_HTTP_502',
    'RELATIONS_TIMEOUT',
    'RELATIONS_BODY_STREAM_INTERRUPTED https://example.invalid/session',
    'PROPERTIES_TIMEOUT',
    { slot: 'RELATIONS', category: 'sensitive', url: 'https://example.invalid/session' },
  ]);
  assert.deepEqual(JSON.parse(dataset.employeeTreeDiagnostics), [
    { slot: 'RELATIONS', category: 'BODY_STREAM_INTERRUPTED' },
    { slot: 'COMPONENT_INDEX', category: 'HTTP_ERROR' },
  ]);
});

test('retry, successful reads, cancellation and model teardown clear the previous diagnostics', () => {
  const dataset = { employeeTreeDiagnostics: 'old viewer' };
  const diagnostics = createEmployeeTreeDiagnostics(dataset);
  const signal = new AbortController();
  const first = diagnostics.begin(employee, signal.signal);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
  first(['RELATIONS_TIMEOUT']);
  assert.deepEqual(JSON.parse(dataset.employeeTreeDiagnostics), [{ slot: 'RELATIONS', category: 'TIMEOUT' }]);

  const retry = diagnostics.begin(employee, signal.signal);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
  first(['RELATIONS_BODY_STREAM_INTERRUPTED']);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
  retry(['COMPONENT_INDEX_PARSE_FAILED']);
  signal.abort();
  retry(['RELATIONS_TIMEOUT']);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);

  const refreshed = diagnostics.begin(employee, new AbortController().signal);
  refreshed([]);
  refreshed(['RELATIONS_TIMEOUT']);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);

  const pending = diagnostics.begin(employee, new AbortController().signal);
  diagnostics.reset();
  pending(['RELATIONS_TIMEOUT']);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
});

test('ungranted and non-single-employee reads do not get a diagnostic publisher', () => {
  const dataset = {};
  const diagnostics = createEmployeeTreeDiagnostics(dataset);
  const { signal } = new AbortController();
  const pending = diagnostics.begin(employee, signal);
  pending(['RELATIONS_TIMEOUT']);

  for (const request of [
    { ...employee, surface: 'datahub' },
    { ...employee, surface: 'sample' },
    { ...employee, federation: {} },
    { ...employee, modelSources: [{}] },
    { ...employee, allowedActions: ['VIEW_MODEL'] },
  ]) assert.equal(diagnostics.begin(request, signal), null);

  pending(['RELATIONS_TIMEOUT']);
  assert.equal(dataset.employeeTreeDiagnostics, undefined);
});
