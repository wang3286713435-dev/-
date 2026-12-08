import assert from 'node:assert/strict';
import test from 'node:test';
import type { TemporaryWorkspaceApi } from '@/api/temporary-workspaces';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { TemporaryModelUploadPolicy } from './temporary-model-upload-policy';

const workspace = {
  projectId: 503, projectName: '临时协作', roleCode: 'PROJECT_MEMBER',
  roleName: '员工', targetPath: '/p/503/files', expiresAt: '2099-01-01T00:00:00Z'
} satisfies ActiveCollaborationWorkspace;

function api(overrides: Partial<TemporaryWorkspaceApi> = {}): Pick<TemporaryWorkspaceApi, 'read' | 'capabilities'> {
  return {
    read: async (projectId) => ({ ok: true, value: { projectId, projectType: 'TEMPORARY', readiness: 'READY', name: '临时协作' } }),
    capabilities: async () => ({ ok: true, value: { identity: 'EMPLOYEE', canCreateTemporaryWorkspace: false, modelUploadFormats: ['IFC', 'OBJ'] } }),
    ...overrides
  };
}

test('assigned employees receive only server-supported temporary model formats for the exact workspace reference', async () => {
  const policy = new TemporaryModelUploadPolicy(api());
  assert.equal(policy.grantFor(workspace), null);
  assert.equal(await policy.load(workspace), null);
  assert.deepEqual(policy.grantFor(workspace), { projectId: 503, modelUploadFormats: ['IFC', 'OBJ'] });
  assert.equal(policy.grantFor({ ...workspace }), null);
  assert.equal(policy.loading, false);
});

test('mismatched, ordinary or unready projects and unknown identities fail closed without authorizing other formats', async () => {
  for (const project of [
    { projectId: 504, projectType: 'TEMPORARY', readiness: 'READY', name: '其他项目' },
    { projectId: 503, projectType: 'STANDARD', readiness: 'READY', name: '普通项目' },
    { projectId: 503, projectType: 'TEMPORARY', readiness: 'PENDING', name: '准备中' }
  ]) {
    const policy = new TemporaryModelUploadPolicy(api({ read: async () => ({ ok: true, value: project }) }));
    await policy.load(workspace);
    assert.equal(policy.grantFor(workspace), null);
  }
  const unknown = new TemporaryModelUploadPolicy(api({ capabilities: async () => ({
    ok: true, value: { identity: 'UNKNOWN', canCreateTemporaryWorkspace: true, modelUploadFormats: ['IFC'] }
  }) }));
  await unknown.load(workspace);
  assert.equal(unknown.grantFor(workspace), null);
  const limited = new TemporaryModelUploadPolicy(api({ capabilities: async () => ({
    ok: true, value: { identity: 'EMPLOYEE', canCreateTemporaryWorkspace: false, modelUploadFormats: ['OBJ', 'RVT', 'GLB', 'OBJ'] }
  }) }));
  await limited.load(workspace);
  assert.deepEqual(limited.grantFor(workspace), { projectId: 503, modelUploadFormats: ['OBJ'] });
});

test('late results and authentication failures cannot change a newer workspace, even when its project ID is unchanged', async () => {
  for (const projectId of [503, 504]) {
    let settle!: (value: Awaited<ReturnType<TemporaryWorkspaceApi['read']>>) => void;
    const pending = new Promise<Awaited<ReturnType<TemporaryWorkspaceApi['read']>>>((resolve) => { settle = resolve; });
    let reads = 0;
    const policy = new TemporaryModelUploadPolicy(api({ read: async (id) => {
      if (++reads === 1) return pending;
      return { ok: true, value: { projectId: id, projectType: 'TEMPORARY', readiness: 'READY', name: '新会话' } };
    } }));
    const old = policy.load(workspace);
    const next = { ...workspace, projectId };
    await policy.load(next);
    settle({ ok: false, error: { code: 'AUTH_REQUIRED', message: '旧会话过期', recoverable: false } });
    assert.equal(await old, null);
    assert.equal(policy.error, null);
    assert.equal(policy.loading, false);
    assert.equal(policy.grantFor(workspace), null);
    assert.deepEqual(policy.grantFor(next), { projectId, modelUploadFormats: ['IFC', 'OBJ'] });
  }
});

test('capability failures return scoped error values instead of authorizing models or rejecting the caller', async () => {
  const failure = { code: 'AUTH_REQUIRED' as const, message: '当前登录已过期', recoverable: false };
  const auth = new TemporaryModelUploadPolicy(api({ capabilities: async () => ({ ok: false, error: failure }) }));
  assert.equal(await auth.load(workspace), failure);
  assert.equal(auth.grantFor(workspace), null);
  const broken = new TemporaryModelUploadPolicy(api({ read: async () => { throw new TypeError('offline'); } }));
  const result = await broken.load(workspace);
  assert.equal(result?.code, 'UNAVAILABLE');
  assert.equal(broken.loading, false);
  assert.equal(broken.grantFor(workspace), null);
});

test('reset and disposal invalidate in-flight capability grants and late errors', async () => {
  for (const action of ['reset', 'dispose'] as const) {
    let settle!: (value: Awaited<ReturnType<TemporaryWorkspaceApi['read']>>) => void;
    const pending = new Promise<Awaited<ReturnType<TemporaryWorkspaceApi['read']>>>((resolve) => { settle = resolve; });
    const policy = new TemporaryModelUploadPolicy(api({ read: async () => pending }));
    const loading = policy.load(workspace);
    policy[action]();
    settle({ ok: false, error: { code: 'AUTH_REQUIRED', message: '旧错误', recoverable: false } });
    assert.equal(await loading, null);
    assert.equal(policy.error, null);
    assert.equal(policy.loading, false);
    assert.equal(policy.grantFor(workspace), null);
  }
});

test('an existing grant also fails closed if its workspace reference is mutated to another project ID', async () => {
  const mutable = { ...workspace };
  const policy = new TemporaryModelUploadPolicy(api());
  await policy.load(mutable);
  mutable.projectId = 504;
  assert.equal(policy.grantFor(mutable), null);
});

test('an in-flight read cannot publish an old authentication error after its workspace ID is mutated', async () => {
  let settle!: (value: Awaited<ReturnType<TemporaryWorkspaceApi['read']>>) => void;
  const pending = new Promise<Awaited<ReturnType<TemporaryWorkspaceApi['read']>>>((resolve) => { settle = resolve; });
  const mutable = { ...workspace };
  const policy = new TemporaryModelUploadPolicy(api({ read: async () => pending }));
  const loading = policy.load(mutable);
  mutable.projectId = 504;
  settle({ ok: false, error: { code: 'AUTH_REQUIRED', message: '旧项目登录失效', recoverable: false } });
  assert.equal(await loading, null);
  assert.equal(policy.error, null);
  assert.equal(policy.grantFor(mutable), null);
});

test('a current capability authentication failure is not masked by an ordinary-project lookup miss', async () => {
  const auth = { code: 'AUTH_REQUIRED' as const, message: '请重新登录', recoverable: false };
  const policy = new TemporaryModelUploadPolicy(api({
    read: async () => ({ ok: false, error: { code: 'NOT_FOUND', message: '不是临时项目', recoverable: false } }),
    capabilities: async () => ({ ok: false, error: auth })
  }));
  assert.equal(await policy.load(workspace), auth);
  assert.equal(policy.grantFor(workspace), null);
});
