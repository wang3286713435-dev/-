import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import * as prototype from '../src/viewer-exploded-picking-prototype.mjs';
import { createRealSdkGeometryFixture } from './fixtures/exploded-picking-fixture.mjs';

test('route B reads actual locked SDK geometry and intersects its displayed triangles', async () => {
  const fixture = await createRealSdkGeometryFixture();
  const { model, bytes, three } = fixture;
  const before = createHash('sha256').update(bytes).digest('hex');
  try {
    const ids = model.getItemsIdsWithGeometry();
    assert.deepEqual(ids, [16]);
    const geometries = model.getItemsGeometry([ids[0]]);
    const mesh = geometries[0][0];
    assert.ok(mesh.positions.length > 0 && mesh.indices.length > 0);
    assert.equal(mesh.localId, 16);
    assert.ok(Number.isInteger(mesh.sampleId));
    assert.ok(Number.isInteger(mesh.representationId));
    const vertices = [0, 1, 2].map((offset) => new three.Vector3()
      .fromArray(mesh.positions, mesh.indices[offset] * 3)
      .applyMatrix4(mesh.transform));
    const center = vertices.reduce((sum, point) => sum.add(point), new three.Vector3())
      .divideScalar(3);
    const normal = new three.Vector3().subVectors(vertices[1], vertices[0])
      .cross(new three.Vector3().subVectors(vertices[2], vertices[0])).normalize();
    const origin = center.clone().addScaledVector(normal, 10);
    const hit = await prototype.pickSdkCandidates({
      ray: { origin: origin.toArray(), direction: normal.clone().negate().toArray() },
      candidates: [{ localId: 16, worldFromModel: new three.Matrix4().elements }],
      loadGeometry: (localIds) => model.getItemsGeometry(localIds),
    });
    assert.equal(hit.localId, 16);
    assert.ok(new three.Vector3().fromArray(hit.point).distanceTo(center) < 1e-9);
    assert.equal(createHash('sha256').update(bytes).digest('hex'), before);
  } finally {
    model.dispose();
  }
});

test('GPU ID bytes decode without color conversion and map through the actual public SDK API', async () => {
  const fixture = await createRealSdkGeometryFixture();
  try {
    assert.equal(prototype.decodeGpuItemId(new Uint8Array([0, 0, 0, 0])), null);
    const internalId = prototype.decodeGpuItemId(new Uint8Array([0, 0, 0, 1]));
    assert.equal(internalId, 0);
    assert.deepEqual(fixture.model.getLocalIdsFromItemIds([internalId]), [16]);
    assert.equal(prototype.decodeGpuItemId(new Uint8Array([1, 2, 3, 4])), 16909059);
  } finally {
    fixture.model.dispose();
  }
});

test('browser fixture B has an independent geometric representation instead of aliasing A solid', async () => {
  const fixture = await createRealSdkGeometryFixture({ multipleParts: true });
  try {
    const [first, second] = fixture.model.getItemsGeometry([16, 27]);
    assert.equal(first.length, 2);
    assert.equal(second.length, 1);
    assert.notEqual(first[0].representationId, second[0].representationId);
  } finally {
    fixture.model.dispose();
  }
});
