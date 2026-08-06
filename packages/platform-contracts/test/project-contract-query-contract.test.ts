import assert from 'node:assert/strict';
import test from 'node:test';

import {
  PROJECT_CONTRACT_ACTIONS,
  PROJECT_CONTRACT_QUERY_OPERATIONS,
  collaborationProjectContractProfilePath,
  dataHubProjectContractProfilePath,
  mobileProjectContractProfilePath,
  type ProjectContractProfile
} from '../src/index.js';
import {
  assertProjectContractQueryOperations,
  renderProjectContractContracts,
  type OpenApiDocument
} from '../scripts/openapi-generator.js';

function contractDocument(): OpenApiDocument {
  const nullableNumber = { type: 'number', nullable: true } as const;
  const nullableString = { type: 'string', nullable: true } as const;
  return {
    components: {
      schemas: {
        ProjectContractPaymentStatus: {
          type: 'string',
          enum: ['UNSET', 'NOT_STARTED', 'PARTIAL', 'COMPLETED', 'OVERDUE']
        },
        ProjectContractAction: {
          type: 'string',
          enum: ['VIEW', 'MANAGE']
        },
        ProjectContractStage: {
          type: 'object',
          required: [
            'stageNo', 'stageName', 'plannedPercent', 'receivedPercent',
            'plannedAmount', 'receivedAmount', 'outstandingAmount', 'rowVersion'
          ],
          properties: {
            stageNo: { type: 'integer' },
            stageName: { type: 'string' },
            plannedPercent: nullableNumber,
            receivedPercent: nullableNumber,
            plannedAmount: nullableNumber,
            receivedAmount: nullableNumber,
            outstandingAmount: nullableNumber,
            rowVersion: { type: 'integer' }
          }
        },
        ProjectContractLegacySummary: {
          type: 'object',
          required: [
            'contractAmount', 'receivedAmount', 'paymentProgressPercent',
            'requiresAllocation'
          ],
          properties: {
            contractAmount: nullableNumber,
            receivedAmount: nullableNumber,
            paymentProgressPercent: nullableNumber,
            requiresAllocation: { type: 'boolean' }
          }
        },
        ProjectContractProfile: {
          type: 'object',
          required: [
            'contractVersion', 'projectId', 'projectCode', 'projectName',
            'contractClientName', 'contractAmount', 'receivedAmount',
            'outstandingAmount', 'paymentProgressPercent', 'paymentStatus',
            'expectedPaymentDate', 'paymentReminderLeadDays', 'businessRemark',
            'stages', 'nextIncompleteStageNo', 'nextIncompleteStageName',
            'legacySummary', 'editable', 'availableActions', 'rowVersion'
          ],
          properties: {
            contractVersion: {
              type: 'string',
              enum: ['PROJECT_CONTRACT_QUERY_V1']
            },
            projectId: { type: 'integer' },
            projectCode: { type: 'string' },
            projectName: { type: 'string' },
            contractClientName: nullableString,
            contractAmount: nullableNumber,
            receivedAmount: { type: 'number' },
            outstandingAmount: nullableNumber,
            paymentProgressPercent: { type: 'number' },
            paymentStatus: {
              $ref: '#/components/schemas/ProjectContractPaymentStatus'
            },
            expectedPaymentDate: nullableString,
            paymentReminderLeadDays: { type: 'integer' },
            businessRemark: nullableString,
            stages: {
              type: 'array',
              items: { $ref: '#/components/schemas/ProjectContractStage' }
            },
            nextIncompleteStageNo: { type: 'integer', nullable: true },
            nextIncompleteStageName: nullableString,
            legacySummary: {
              $ref: '#/components/schemas/ProjectContractLegacySummary',
              nullable: true
            },
            editable: { type: 'boolean' },
            availableActions: {
              type: 'array',
              items: { $ref: '#/components/schemas/ProjectContractAction' }
            },
            rowVersion: { type: 'integer' }
          }
        },
        ApiResponseProjectContractProfile: {
          type: 'object',
          required: ['code', 'message', 'data', 'traceId', 'timestamp'],
          properties: {
            code: { type: 'string' },
            message: { type: 'string' },
            data: { $ref: '#/components/schemas/ProjectContractProfile' },
            traceId: { type: 'string' },
            timestamp: { type: 'string' }
          }
        }
      }
    },
    paths: {
      '/api/data-steward/projects/{projectId}/contract-profile': {
        get: { operationId: 'getDataHubProjectContractProfile' }
      },
      '/api/collaboration/projects/{projectId}/contract-profile': {
        get: { operationId: 'getCollaborationProjectContractProfile' }
      },
      '/api/mobile/v1/projects/{projectId}/contract-profile': {
        get: { operationId: 'getMobileProjectContractProfile' }
      }
    }
  };
}

test('generates one nullable-safe project contract profile for all clients', () => {
  const generated = renderProjectContractContracts(contractDocument());

  assert.match(generated, /export interface ProjectContractProfile/);
  assert.match(generated, /contractAmount: number \| null/);
  assert.match(generated, /plannedPercent: number \| null/);
  assert.match(generated, /legacySummary: ProjectContractLegacySummary \| null/);

  const profile = {
    contractVersion: 'PROJECT_CONTRACT_QUERY_V1',
    projectId: 503,
    projectCode: 'P-503',
    projectName: '测试项目',
    contractClientName: null,
    contractAmount: null,
    receivedAmount: 0,
    outstandingAmount: null,
    paymentProgressPercent: 0,
    paymentStatus: 'UNSET',
    expectedPaymentDate: null,
    paymentReminderLeadDays: 7,
    businessRemark: null,
    stages: [],
    nextIncompleteStageNo: null,
    nextIncompleteStageName: null,
    legacySummary: null,
    editable: false,
    availableActions: ['VIEW'],
    rowVersion: 0
  } satisfies ProjectContractProfile;
  assert.equal(profile.contractAmount, null);
  assert.deepEqual(PROJECT_CONTRACT_ACTIONS, ['VIEW', 'MANAGE']);
});

test('freezes operation ids and encoded project contract paths', () => {
  const document = contractDocument();
  assert.doesNotThrow(() => assertProjectContractQueryOperations(document));
  document.paths!['/api/mobile/v1/projects/{projectId}/contract-profile']!
    .get!.operationId = 'unsafeDrift';
  assert.throws(
    () => assertProjectContractQueryOperations(document),
    /project contract query operation drift/
  );

  assert.equal(
    dataHubProjectContractProfilePath('项目/503'),
    '/api/data-steward/projects/%E9%A1%B9%E7%9B%AE%2F503/contract-profile'
  );
  assert.equal(
    collaborationProjectContractProfilePath('503'),
    '/api/collaboration/projects/503/contract-profile'
  );
  assert.equal(
    mobileProjectContractProfilePath('503'),
    '/api/mobile/v1/projects/503/contract-profile'
  );
  assert.equal(
    PROJECT_CONTRACT_QUERY_OPERATIONS.mobile,
    'getMobileProjectContractProfile'
  );
});
