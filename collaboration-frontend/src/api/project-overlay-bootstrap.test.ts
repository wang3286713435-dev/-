import assert from 'node:assert/strict';
import test from 'node:test';
import type { ReadyModelSummary, ViewerAction, ViewerArtifactCode } from '@zhuoyu/platform-contracts';
import { createProjectOverlayBootstrap } from './project-overlay-bootstrap';

const workspace = { projectId: 844 };
const members = [
  { modelId: '9007199254740993', revisionId: '116068', artifactSetDigest: 'a'.repeat(64),
    modelName: '机电', originalName: '机电.ifc', revisionLabel: 'V1', componentCount: 1,
    readyAt: '2026-11-20T10:00:00Z' },
  { modelId: '9007199254740994', revisionId: '116069', artifactSetDigest: 'b'.repeat(64),
    modelName: '结构', originalName: '结构.ifc', revisionLabel: 'V3', componentCount: 2,
    readyAt: '2026-11-20T10:30:00Z' },
] satisfies ReadyModelSummary[];
const selection = { members, reference: members[1]! };

test('builds each selected member proof from its own manifest, bytes and digest without inheriting access', async () => {
  for (const firstMayInspect of [true, false]) {
    const payload = await createProjectOverlayBootstrap(workspace, selection, { authorize: async (_, member) => {
      const first = member.modelId === members[0]!.modelId;
      return { ...authorization(member, first && !firstMayInspect ? ['VIEW_MODEL'] : ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES']),
        manifest: artifact('MANIFEST', first ? 'a' : 'b', first ? 301 : 502) };
    } });
    for (const { bootstrap } of payload.modelSources) {
      const first = bootstrap.modelId === members[0]!.modelId;
      if (first && !firstMayInspect) { assert.equal('propertyRecordProof' in bootstrap, false); continue; }
      assert.deepEqual(bootstrap.propertyRecordProof, { manifest: artifact('MANIFEST', first ? 'a' : 'b').artifactHandle,
        manifestSizeBytes: first ? 301 : 502, manifestSha256: (first ? 'a' : 'b').repeat(64),
        fragmentSha256: (first ? '1' : '5').repeat(64), propertiesSha256: (first ? '4' : '8').repeat(64),
        artifactSetDigest: (first ? members[0]! : members[1]!).artifactSetDigest });
    }
    assert.deepEqual(payload.propertyRecordProof, payload.modelSources[0]!.bootstrap.propertyRecordProof);
  }
  for (const badManifest of [artifact('PROPERTIES', 'a'), artifact('MANIFEST', '1'), artifact('MANIFEST', 'a', 0),
    { ...artifact('MANIFEST', 'a'), checksum: 'bad' }, { ...artifact('MANIFEST', 'a'), artifactHandle: 'https://example.invalid' }]) {
    await assert.rejects(createProjectOverlayBootstrap(workspace, selection, { authorize: async (_, member) => ({
      ...authorization(member, ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES']), manifest: badManifest,
    }) }), { code: 'OVERLAY_SOURCE_RESPONSE_INVALID' });
  }
});

const artifact = (artifactCode: ViewerArtifactCode, digit: string, sizeBytes = 507) => ({
  artifactCode, artifactHandle: `bimart_${digit.repeat(64)}`, checksum: digit.repeat(64), sizeBytes,
  contentType: 'application/octet-stream', rangeSupported: true,
});

function authorization(member: ReadyModelSummary, allowedActions: ViewerAction[] = ['VIEW_MODEL']) {
  const hasProperties = allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
  const base = member.modelId === members[0]!.modelId ? 1 : member.modelId === members[1]!.modelId ? 5 : 9;
  return {
    projectId: String(workspace.projectId), modelId: member.modelId, revisionId: member.revisionId,
    artifactSetDigest: member.artifactSetDigest, sessionHandle: `bimsession_model_${member.modelId}`,
    expiresAt: '2099-01-01T00:00:00Z', allowedActions,
    fragment: artifact('FRAGMENTS_MODEL', base.toString(16)),
    componentIndex: artifact('COMPONENT_INDEX', (base + 1).toString(16)),
    relations: artifact('RELATIONS', (base + 2).toString(16)),
    ...(hasProperties ? { properties: artifact('PROPERTIES', (base + 3).toString(16)) } : {}),
  };
}

test('authorizes in selection order but sends the exact chosen reference first without unioning actions', async () => {
  const calls: string[] = [];
  const { signal } = new AbortController();
  const payload = await createProjectOverlayBootstrap(workspace, selection, {
    signal,
    authorize: async (scope, member, passedSignal) => {
      assert.equal(scope.projectId, workspace.projectId);
      assert.equal(passedSignal, signal);
      calls.push(member.modelId);
      return authorization(member, calls.length === 2 ? ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'] : ['VIEW_MODEL']);
    },
  });
  const { modelSources, ...reference } = payload;
  assert.deepEqual(calls, members.map(member => member.modelId));
  assert.deepEqual(modelSources.map(member => member.bootstrap.modelId), [members[1]!.modelId, members[0]!.modelId]);
  assert.deepEqual(reference, modelSources[0]!.bootstrap);
  assert.equal(reference.revisionId, selection.reference.revisionId);
  assert.equal(reference.surface, 'collaboration');
  assert.equal(reference.projectId, '844');
  assert.deepEqual(modelSources[1]!.bootstrap.allowedActions, ['VIEW_MODEL']);
  assert.equal(modelSources[1]!.bootstrap.properties, undefined);
  assert.equal(reference.properties, artifact('PROPERTIES', '8').artifactHandle);
  assert.equal(reference.propertiesSizeBytes, 507);
  assert.equal(reference.fragmentSizeBytes, 507);
  for (const member of modelSources) {
    assert.equal(member.discipline, '项目模型');
    assert.equal('geometryUnit' in member, false);
    assert.equal('sourceTransform' in member, false);
  }
});

test('rejects invalid selection shape, duplicate fixed identities and out-of-range count before authorization', async () => {
  const repeated = { ...members[0]!, artifactSetDigest: 'e'.repeat(64) };
  const thirteen = Array.from({ length: 13 }, (_, index) => ({ ...members[0]!, modelId: String(index + 1) }));
  const badName = { ...members[0]!, originalName: 'not\nalabel.ifc' };
  const badId = { ...members[0]!, modelId: '09223372036854775807' };
  const invalid = [
    { members: members.slice(0, 1), reference: members[0]! },
    { members: thirteen, reference: thirteen[0]! },
    { members: [members[0]!, repeated], reference: members[0]! },
    { members: [badName, members[1]!], reference: members[1]! },
    { members: [badId, members[1]!], reference: members[1]! },
    { members, reference: { ...members[1]!, artifactSetDigest: 'f'.repeat(64) } },
  ];
  let authorizations = 0;
  for (const chosen of invalid) {
    await assert.rejects(createProjectOverlayBootstrap(workspace, chosen, {
      authorize: async (_, member) => { authorizations++; return authorization(member); },
    }), { code: 'OVERLAY_SELECTION_INVALID' });
  }
  assert.equal(authorizations, 0);
});

test('rejects authorization for another project, changed revision or changed artifact digest', async () => {
  const changes = [
    { projectId: '845' },
    { revisionId: '116071' },
    { artifactSetDigest: 'e'.repeat(64) },
  ];
  for (const change of changes) {
    const calls: string[] = [];
    await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
      authorize: async (_, member) => {
        calls.push(member.modelId);
        return { ...authorization(member), ...change };
      },
    }), { code: 'OVERLAY_SOURCE_CHANGED' });
    assert.deepEqual(calls, [members[0]!.modelId]);
  }
});

test('rejects expired or unviewable capabilities and misbound or non-private handles', async () => {
  const base = authorization(members[0]!);
  for (const changed of [
    { expiresAt: '1970-01-01T00:00:00Z' },
    { expiresAt: 'undefined' },
    { allowedActions: [] },
    { allowedActions: ['VIEW_MODEL', 'VIEW_MODEL'] as ViewerAction[] },
    { sessionHandle: '/public/preview' },
    { fragment: { ...base.fragment, artifactHandle: 'https://other.invalid/object/1' } },
    { relations: { ...base.relations, artifactHandle: base.fragment.artifactHandle } },
    { componentIndex: { ...base.componentIndex, artifactCode: 'RELATIONS' as const } },
  ]) {
    await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
      authorize: async (_, member) => ({ ...authorization(member), ...changed }),
    }), { code: 'OVERLAY_SOURCE_RESPONSE_INVALID' });
  }
});

test('does not accept a session reused for another model', async () => {
  await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
    authorize: async (_, member) => ({ ...authorization(member), sessionHandle: 'bimsession_reused' }),
  }), { code: 'OVERLAY_SOURCE_SESSION_DUPLICATE' });
});

test('does not send a batch when a granted property artifact is missing from one member', async () => {
  await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
    authorize: async (_, member) => {
      const granted = authorization(member, ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES']);
      return member.modelId === members[1]!.modelId
        ? { ...granted, properties: undefined } : granted;
    },
  }), { code: 'OVERLAY_SOURCE_RESPONSE_INVALID' });
});

test('rejects a resource handle reused under another model session, but allows identical source bytes', async () => {
  const firstFragment = authorization(members[0]!).fragment;
  await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
    authorize: async (_, member) => {
      const source = authorization(member);
      return member.modelId === members[0]!.modelId
        ? source : { ...source, fragment: firstFragment };
    },
  }), { code: 'OVERLAY_SOURCE_RESPONSE_INVALID' });

  const sameBytes = await createProjectOverlayBootstrap(workspace, selection, {
    authorize: async (_, member) => {
      const source = authorization(member);
      return { ...source, fragment: { ...source.fragment, checksum: firstFragment.checksum } };
    },
  });
  assert.notEqual(sameBytes.modelSources[0]!.bootstrap.fragment, sameBytes.modelSources[1]!.bootstrap.fragment);
});

test('caps exact fragment bytes at 128 MiB per model and 256 MiB per set', async () => {
  const limit = 128 * 1024 * 1024;
  const more = [...members, { ...members[0]!, modelId: '9' }, { ...members[1]!, modelId: '10' }];
  const cases = [
    { sizes: [limit + 1], authorized: 1 },
    { sizes: [limit, limit, 1], authorized: 3 },
  ];
  for (const candidate of cases) {
    let calls = 0;
    await assert.rejects(createProjectOverlayBootstrap(workspace, { ...selection, members: more }, {
      authorize: async (_, member) => {
        const source = authorization(member);
        return { ...source, fragment: { ...source.fragment, sizeBytes: candidate.sizes[calls++] ?? 1 } };
      },
    }), { code: 'OVERLAY_FRAGMENT_BUDGET_EXCEEDED' });
    assert.equal(calls, candidate.authorized);
  }
  const result = await createProjectOverlayBootstrap(workspace, selection, {
    authorize: async (_, member) => {
      const source = authorization(member);
      return { ...source, fragment: { ...source.fragment, sizeBytes: limit } };
    },
  });
  assert.equal(result.modelSources.reduce((bytes, source) => bytes + source.bootstrap.fragmentSizeBytes, 0), 2 * limit);
});

test('cancellation stops authorization and does not expose the caller’s cancel reason', async () => {
  for (const initiallyAborted of [true, false]) {
    const controller = new AbortController();
    if (initiallyAborted) controller.abort('bimsession_should_not_escape');
    let calls = 0;
    await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
      signal: controller.signal,
      authorize: async () => {
        calls++;
        controller.abort('bimsession_should_not_escape');
        throw controller.signal.reason;
      },
    }), { name: 'AbortError', message: '已取消准备叠图预览' });
    assert.equal(calls, initiallyAborted ? 0 : 1);
  }
});

test('fixes the authorization order, labels and reference before awaiting a model authorization', async () => {
  const chosen = members.map(member => ({ ...member }));
  const mutable = { members: chosen, reference: chosen[1]! };
  const calls: string[] = [];
  const payload = await createProjectOverlayBootstrap(workspace, mutable, {
    authorize: async (_, member) => {
      const source = authorization(member);
      calls.push(member.modelId);
      if (calls.length === 1) {
        mutable.reference.modelName = '已被界面改名';
        mutable.reference.modelId = '10';
        mutable.members.reverse();
      }
      return source;
    },
  });
  assert.deepEqual(calls, members.map(member => member.modelId));
  assert.equal(payload.modelId, members[1]!.modelId);
  assert.deepEqual(payload.modelSources.map(member => member.name), [members[1]!.modelName, members[0]!.modelName]);
  assert.equal(payload.modelSources[0]!.bootstrap.session, payload.session);
});

test('publishes no partial payload if a member session expires while later sources authorize', async t => {
  let now = Date.parse('2026-11-20T10:00:00Z');
  t.mock.method(Date, 'now', () => now);
  const expiresAt = new Date(now + 1000).toISOString();
  let calls = 0;
  await assert.rejects(createProjectOverlayBootstrap(workspace, selection, {
    authorize: async (_, member) => {
      if (calls++ === 0) return { ...authorization(member), expiresAt };
      now += 2000;
      return authorization(member);
    },
  }), { code: 'OVERLAY_SOURCE_NOT_AUTHORIZED' });
  assert.equal(calls, 2);
});
