import assert from 'node:assert/strict';
import test from 'node:test';
import { assertNasInitializationOperations, renderNasInitializationContracts, type OpenApiDocument } from '../scripts/openapi-generator.js';
import { nasInitializationCandidatePath, nasInitializationRunPath, NAS_INITIALIZATION_OPERATIONS } from '../src/paths.js';
import type { NasProjectPreflight } from '../src/index.js';

const names = ['NasProjectCreationKind', 'NasProjectAttributes', 'NasInitializationMode', 'NasInitializationStatus', 'NasInitializationPhase', 'NasInitializationRoot',
  'NasInitializationProgress', 'NasInitializationRun', 'NasInitializationDeferred', 'NasInitializationDeferredReason',
  'NasInitializationCapacityDetail', 'NasProjectCandidate', 'NasProjectDiscovery', 'NasProjectPreflight',
  'NasInitializationStartRequest', 'NasInitializationResumeRequest', 'NasRootRebindRequest', 'NasInitializationVersionRequest',
  'NasInitializationRunPage', 'NasProjectInitializationCurrent', 'NasProjectInitializationSummary',
  'NasProjectInitializationBatch', 'NasProjectInitializationBatchRequest'];

test('an unstarted project has no fabricated current run', () => {
  const empty: Pick<NasProjectPreflight, 'projectHandle' | 'rootRowVersion' | 'currentRun'> = {
    projectHandle: null, rootRowVersion: null, currentRun: null
  };
  assert.equal(empty.currentRun, null);
});

function document(): OpenApiDocument {
  const base = '/api/data-steward/nas-initialization';
  const paths: NonNullable<OpenApiDocument['paths']> = {};
  for (const [suffix, method, operationId] of [
    ['/discoveries', 'post', 'discoverNasProjectRoots'],
    ['/candidates/{candidateHandle}:preflight', 'post', 'preflightNasProject'],
    ['/candidates/{candidateHandle}:initialize', 'post', 'initializeNasProject'],
    ['/candidates/{candidateHandle}:rebind', 'post', 'rebindNasProjectRoot'],
    ['/projects/{projectHandle}/runs/{runHandle}', 'get', 'readNasProjectInitialization'],
    ['/projects/{projectHandle}/runs', 'get', 'listNasProjectInitializations'],
    ['/projects/by-id/{projectId}/current', 'get', 'readCurrentNasProjectInitialization'],
    ['/projects:current', 'post', 'readCurrentNasProjectInitializationBatch'],
    ['/projects/{projectHandle}/runs/{runHandle}:pause', 'post', 'pauseNasProjectInitialization'],
    ['/projects/{projectHandle}/runs/{runHandle}:retry-failed', 'post', 'retryFailedNasProjectInitialization'],
    ['/projects/{projectHandle}/runs/{runHandle}:cancel', 'post', 'cancelNasProjectInitialization'],
    ['/projects/{projectHandle}/runs/{runHandle}:resume', 'post', 'resumeNasProjectInitialization']
  ] as const) paths[base + suffix] = { [method]: { operationId } };
  paths[base + '/candidates/{candidateHandle}:initialize']!.post!.parameters = [
    { name: 'Idempotency-Key', in: 'header', required: true, schema: { type: 'string' } }
  ];
  return {
    paths,
    components: { schemas: Object.fromEntries(names.map(name => [name, {
      type: 'object', required: ['rowVersion'], properties: { rowVersion: { type: 'integer' } }
    }])) }
  };
}

test('freezes proof-bound initialization routes and required idempotency', () => {
  const api = document();
  assertNasInitializationOperations(api);
  assert.equal(NAS_INITIALIZATION_OPERATIONS.initialize, 'initializeNasProject');
  assert.equal(nasInitializationCandidatePath('nsc/a', 'initialize'), '/api/data-steward/nas-initialization/candidates/nsc%2Fa:initialize');
  assert.equal(nasInitializationRunPath('nsp/a', 'nsr/b', 'resume'), '/api/data-steward/nas-initialization/projects/nsp%2Fa/runs/nsr%2Fb:resume');
  assert.equal(nasInitializationRunPath('p', 'r'), '/api/data-steward/nas-initialization/projects/p/runs/r');
  api.paths!['/api/data-steward/nas-initialization/candidates/{candidateHandle}:initialize']!.post!.parameters = [];
  assert.throws(() => assertNasInitializationOperations(api), /Idempotency-Key/);
});

test('rejects missing operations and renders only safe NAS contracts', () => {
  const api = document();
  assert.match(renderNasInitializationContracts(api), /export interface NasInitializationRun/);
  delete api.paths!['/api/data-steward/nas-initialization/discoveries'];
  assert.throws(() => assertNasInitializationOperations(api), /NAS initialization operation drift/);
});

test('rejects source locations and private proof or lease material in schemas', () => {
  for (const field of ['sourcePath', 'nasPath', 'mappingId', 'identityDigest', 'rootIdentityDigest', 'leaseToken', 'leaseTokenDigest', 'objectKey', 'bucket']) {
    const api = document();
    api.components!.schemas!.NasInitializationRun!.properties![field] = { type: 'string' };
    assert.throws(() => renderNasInitializationContracts(api), /private NAS initialization field/);
  }
  const api = document();
  delete api.components!.schemas!.NasInitializationProgress;
  assert.throws(() => renderNasInitializationContracts(api), /missing NAS initialization schemas/);
});
