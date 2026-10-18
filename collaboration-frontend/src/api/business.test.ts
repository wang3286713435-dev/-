import assert from 'node:assert/strict';
import test from 'node:test';

import {
  getProjectBusinessProfile,
  updateProjectBusinessProfile
} from './business';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';

const workspace: ActiveCollaborationWorkspace = new Proxy({
  projectId: 503,
  projectName: 'C 塔项目',
  roleCode: 'PROJECT_OWNER',
  roleName: '项目负责人',
  targetPath: '/p/503/business',
  expiresAt: '2099-07-20T00:00:00Z'
}, {
  get(target, property, receiver) {
    assert.notEqual(property, 'token');
    assert.notEqual(property, 'sessionToken');
    return Reflect.get(target, property, receiver);
  }
});

test('business profile GET uses only public workspace scope and the Cookie session', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      projectId: 503,
      budgetAmount: '1200000.00',
      contractAmount: '1000000.00',
      receivedAmount: '400000.00',
      outstandingAmount: '600000.00',
      paymentProgressPercent: 40,
      paymentStatus: 'IN_PROGRESS',
      expectedPaymentDate: '2026-08-31',
      contractClientName: '建设单位',
      projectProgressPercent: 65,
      plannedDeliveryDate: '2026-12-31',
      businessRemark: '按计划推进',
      rowVersion: 8
    });
  };

  const profile = await getProjectBusinessProfile(workspace, fetcher);

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/business-profile'
  );
  assert.equal(capturedInit?.method ?? 'GET', 'GET');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.equal(profile.rowVersion, 8);
});

test('business profile PUT sends expectedVersion without repeating projectId or derived amounts', async () => {
  let capturedInput: RequestInfo | URL | undefined;
  let capturedInit: RequestInit | undefined;
  const fetcher: typeof fetch = async (input, init) => {
    capturedInput = input;
    capturedInit = init;
    return apiResponse({
      projectId: 503,
      budgetAmount: '1200000.00',
      contractAmount: '1000000.00',
      receivedAmount: '500000.00',
      outstandingAmount: '500000.00',
      paymentProgressPercent: 50,
      paymentStatus: 'IN_PROGRESS',
      expectedPaymentDate: '2026-08-31',
      contractClientName: '建设单位',
      projectProgressPercent: 70,
      plannedDeliveryDate: '2026-12-31',
      businessRemark: '更新回款',
      rowVersion: 9
    });
  };
  const request = {
    expectedVersion: 8,
    budgetAmount: '1200000.00',
    contractAmount: '1000000.00',
    receivedAmount: '500000.00',
    paymentStatus: 'IN_PROGRESS',
    expectedPaymentDate: '2026-08-31',
    contractClientName: '建设单位',
    projectProgressPercent: 70,
    plannedDeliveryDate: '2026-12-31',
    businessRemark: '更新回款'
  };

  const updated = await updateProjectBusinessProfile(workspace, request, fetcher);
  const body = JSON.parse(String(capturedInit?.body)) as Record<string, unknown>;

  assert.equal(
    capturedInput,
    '/api/collaboration/projects/503/business-profile'
  );
  assert.equal(capturedInit?.method, 'PUT');
  assert.equal(capturedInit?.credentials, 'include');
  assert.equal(
    new Headers(capturedInit?.headers).get('X-Collaboration-Session'),
    null
  );
  assert.deepEqual(body, request);
  assert.equal('projectId' in body, false);
  assert.equal('outstandingAmount' in body, false);
  assert.equal(updated.rowVersion, 9);
});

function apiResponse(data: unknown): Promise<Response> {
  return Promise.resolve(new Response(JSON.stringify({
    code: 'OK',
    message: 'success',
    data,
    traceId: 'trace-business',
    timestamp: '2026-07-20T00:00:00Z'
  }), { status: 200, headers: { 'Content-Type': 'application/json' } }));
}
