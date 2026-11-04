import assert from 'node:assert/strict';
import test from 'node:test';
import { readFile } from 'node:fs/promises';
import { assertNasCopyCleanupOperations, renderNasCopyCleanupContracts, type OpenApiDocument } from '../scripts/openapi-generator.js';

function fixture(): OpenApiDocument {
  const names = ['PlanRequest', 'CommandRequest', 'PauseRequest', 'PlanItem', 'ItemCounts', 'PlanSummary', 'PlanResult', 'CommandReceipt', 'CommandResult'];
  const paths: NonNullable<OpenApiDocument['paths']> = {};
  for (const [suffix, method, operationId] of [
    ['/plans', 'post', 'prepareNasCopyCleanupPlan'], ['/plans/{planHandle}', 'get', 'getNasCopyCleanupPlan'],
    ['/plans/{planHandle}:execute', 'post', 'executeNasCopyCleanupPlan'],
    ['/plans/{planHandle}:pause', 'post', 'pauseNasCopyCleanupPlan'],
    ['/plans/{planHandle}:retry', 'post', 'retryNasCopyCleanupPlan']
  ] as const) paths['/api/data-steward/storage-copy-cleanup' + suffix] = { [method]: {
    operationId, parameters: [{ name: 'Idempotency-Key', in: 'header', required: true, schema: { type: 'string' } }],
    requestBody: { required: true }
  } };
  return { paths, components: { schemas: Object.fromEntries(names.map(name => ['NasCopyCleanup' + name, {
    type: 'object', required: ['rowVersion'], properties: { rowVersion: { type: 'integer' } }
  }])) } };
}

test('freezes all five operations and required idempotency without inventing missing routes', () => {
  const api = fixture();
  assertNasCopyCleanupOperations(api);
  assert.match(renderNasCopyCleanupContracts(api), /export interface NasCopyCleanupPlanResult/);
  delete api.paths!['/api/data-steward/storage-copy-cleanup/plans/{planHandle}:execute'];
  assert.throws(() => assertNasCopyCleanupOperations(api), /operation drift/);
});

test('rejects private cleanup identity, lease and intent material in generated contracts', () => {
  for (const field of ['bucket', 'objectKey', 'physicalVersion', 'sourcePath', 'leaseToken', 'intentDigest', 'commandId']) {
    const api = fixture();
    api.components!.schemas!.NasCopyCleanupPlanResult!.properties![field] = { type: 'string' };
    assert.throws(() => renderNasCopyCleanupContracts(api), /private NAS copy cleanup field/);
  }
});

test('checks the actual backend OpenAPI export', { skip: !process.env.NAS_CLEANUP_CONTRACT_FIXTURE }, async () => {
  const path = process.env.NAS_CLEANUP_CONTRACT_FIXTURE;
  const api = JSON.parse(await readFile(path!, 'utf8')) as OpenApiDocument;
  assertNasCopyCleanupOperations(api);
  assert.match(renderNasCopyCleanupContracts(api), /export interface NasCopyCleanupPlanResult/);
  const command = api.paths!['/api/data-steward/storage-copy-cleanup/plans/{planHandle}:retry']!.post!;
  command.parameters = [];
  assert.throws(() => assertNasCopyCleanupOperations(api), /Idempotency-Key/);
});
