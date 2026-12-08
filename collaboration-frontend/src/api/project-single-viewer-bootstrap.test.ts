import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import test from 'node:test';
import type { ViewerArtifact, ViewerArtifactCatalog, ViewerSession } from '@zhuoyu/platform-contracts';
import { projectSingleViewerBootstrap, validateProjectSingleViewerSession } from './project-single-viewer-bootstrap';

const scope = { projectId: '713', modelId: '194', revisionId: '520', artifactSetDigest: 'a'.repeat(64) };
function session(overrides: Partial<ViewerSession> = {}): ViewerSession {
  return { ...scope, sessionHandle: 'bimsession_single_test', expiresAt: new Date(Date.now() + 30_000).toISOString(),
    allowedActions: ['VIEW_MODEL'], ...overrides };
}
const artifact = (artifactCode: ViewerArtifact['artifactCode'], digit: string): ViewerArtifact => ({
  artifactCode, artifactHandle: 'bimart_' + digit.repeat(64), contentType: 'application/octet-stream',
  sizeBytes: 8, checksum: digit.repeat(64), rangeSupported: true,
});
const fragment = { ...artifact('FRAGMENTS_MODEL', 'b'), checksum: 'c1'.repeat(32) };
const componentIndex = artifact('COMPONENT_INDEX', 'c');
const relations = artifact('RELATIONS', 'd');
const properties = artifact('PROPERTIES', 'e');
const catalog = (extra: ViewerArtifact[] = []): ViewerArtifactCatalog =>
  ({ ...scope, artifacts: [fragment, componentIndex, relations, ...extra] });
const opaqueId = (kind: 'model' | 'revision', id: string) =>
  (kind === 'model' ? 'bmm_' : 'bmr_') + createHash('sha256').update(kind + ':' + id).digest('hex');

test('an authorized fixed revision opens with VIEW_MODEL alone and does not forward ungranted properties', async () => {
  const launch = { ...scope, modelId: opaqueId('model', scope.modelId),
    revisionId: opaqueId('revision', scope.revisionId), allowedActions: ['VIEW_MODEL'] };
  const validated = await validateProjectSingleViewerSession(scope.projectId, launch,
    session({ allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'] }));
  const payload = projectSingleViewerBootstrap(validated, catalog([properties]));
  assert.deepEqual(payload, { surface: 'collaboration', projectId: scope.projectId,
    modelId: scope.modelId, revisionId: scope.revisionId, session: 'bimsession_single_test',
    fragment: fragment.artifactHandle, fragmentSizeBytes: 8, fragmentSha256: fragment.checksum, allowedActions: ['VIEW_MODEL'] });
  assert.ok(Object.isFrozen(payload));
});

test('only an authorized, scope-matched catalog supplies exact selected-record proof', async () => {
  const granted = session({ allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'] });
  const valid = await validateProjectSingleViewerSession(scope.projectId, granted, granted);
  const manifest = { ...artifact('MANIFEST', 'f'), sizeBytes: 1394, checksum: '9'.repeat(64) };
  const full = catalog([properties, manifest]);
  const payload = projectSingleViewerBootstrap(valid, full);
  assert.deepEqual(payload.propertyRecordProof, {
    manifest: manifest.artifactHandle, manifestSizeBytes: 1394, manifestSha256: manifest.checksum,
    fragmentSha256: fragment.checksum, propertiesSha256: properties.checksum, artifactSetDigest: scope.artifactSetDigest,
  });
  assert.ok(Object.isFrozen(payload.propertyRecordProof));
  assert.equal('propertyRecordProof' in projectSingleViewerBootstrap(valid, catalog([properties])), false);
  const attenuated = await validateProjectSingleViewerSession(scope.projectId, session(), granted);
  assert.equal('propertyRecordProof' in projectSingleViewerBootstrap(attenuated, full), false);
  assert.throws(() => projectSingleViewerBootstrap(valid, { ...full, artifactSetDigest: '1'.repeat(64) }));
});

test('a recovered launch stays bound to the original pinned model, revision, digest and grants', async () => {
  const exchanged = session({ allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'] });
  const launch = { ...scope, allowedActions: exchanged.allowedActions };
  const pin = { ...scope, modelId: opaqueId('model', scope.modelId),
    revisionId: opaqueId('revision', scope.revisionId), allowedActions: ['VIEW_MODEL'] };
  for (const changed of [
    { ...pin, projectId: '714' },
    { ...pin, modelId: opaqueId('model', '199') },
    { ...pin, revisionId: opaqueId('revision', '521') },
    { ...pin, artifactSetDigest: 'f'.repeat(64) }
  ]) await assert.rejects(validateProjectSingleViewerSession(scope.projectId, launch, exchanged, { pin: changed }),
    /会话或轻量化产物无效/);
  const valid = await validateProjectSingleViewerSession(scope.projectId, launch, exchanged, { pin });
  assert.deepEqual(valid.allowedActions, ['VIEW_MODEL']);
  assert.equal(projectSingleViewerBootstrap(valid, catalog([properties])).properties, undefined);
});

test('cancellation before or during validation prevents a preview capability from being returned', async () => {
  const launch = { ...scope, modelId: opaqueId('model', scope.modelId), allowedActions: ['VIEW_MODEL'] };
  const validated = await validateProjectSingleViewerSession(scope.projectId, launch, session());
  const abort = new AbortController();
  const pending = validateProjectSingleViewerSession(scope.projectId, launch, session(), { signal: abort.signal });
  abort.abort(new Error('untrusted detail'));
  const canceled = (error: unknown) => error instanceof DOMException
    && error.name === 'AbortError' && !error.message.includes('untrusted detail');
  await assert.rejects(pending, canceled);
  await assert.rejects(validateProjectSingleViewerSession(scope.projectId, launch, session(), { signal: abort.signal }), canceled);
  assert.throws(() => projectSingleViewerBootstrap(validated, catalog(), abort.signal), canceled);
});

test('catalog must match the authorized scope, with well-formed unique mandatory artifacts', async () => {
  const granted = session({ allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_LIST'] });
  const validated = await validateProjectSingleViewerSession(scope.projectId, granted, granted);
  for (const foreign of [
    { ...catalog(), projectId: '714' },
    { ...catalog(), modelId: '195' },
    { ...catalog(), revisionId: '521' },
    { ...catalog(), artifactSetDigest: 'c'.repeat(64) },
    { ...catalog(), artifacts: [fragment, componentIndex] },
    catalog([{ ...fragment, artifactHandle: 'bimart_' + 'f'.repeat(64) }]),
    catalog([{ ...properties, artifactHandle: fragment.artifactHandle }]),
    { ...catalog(), artifacts: [{ ...fragment, sizeBytes: 0 }, componentIndex, relations] },
    { ...catalog(), artifacts: [{ ...fragment, checksum: 'not-a-hash' }, componentIndex, relations] },
  ]) assert.throws(() => projectSingleViewerBootstrap(validated, foreign), /会话或轻量化产物无效/);
});

test('only effective property permission forwards its handle and exact size', async () => {
  const granted = session({ allowedActions: ['VIEW_MODEL', 'VIEW_COMPONENT_PROPERTIES'] });
  const launch = { ...scope, allowedActions: granted.allowedActions };
  const validated = await validateProjectSingleViewerSession(scope.projectId, launch, granted);
  const bootstrap = projectSingleViewerBootstrap(validated, catalog([properties]));
  assert.equal(bootstrap.properties, properties.artifactHandle);
  assert.equal(bootstrap.propertiesSizeBytes, properties.sizeBytes);
  assert.throws(() => projectSingleViewerBootstrap(validated, catalog()), /会话或轻量化产物无效/);
  await assert.rejects(
    validateProjectSingleViewerSession(scope.projectId, launch, session({ allowedActions: ['VIEW_COMPONENT_PROPERTIES'] })),
    /会话或轻量化产物无效/
  );
  await assert.rejects(
    validateProjectSingleViewerSession(scope.projectId, launch, session({ expiresAt: '2000-01-01T00:00:00Z' })),
    /会话或轻量化产物无效/
  );
});
