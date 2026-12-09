import test from 'node:test';
import assert from 'node:assert/strict';
import * as prototype from '../src/viewer-exploded-picking-prototype.mjs';
import {
  downwardRay, identityMatrix, lShapedMesh, translationMatrix,
} from './fixtures/exploded-picking-fixture.mjs';

test('requires a real triangle hit rather than accepting the component AABB', () => {
  const mesh = lShapedMesh();
  const hit = prototype.pickDisplayedTriangles({
    ray: downwardRay(0.2, 0.2), mesh, worldFromGeometry: identityMatrix(),
  });
  assert.equal(hit.localId, 101);
  assert.deepEqual(hit.point, [0.2, 0.2, 0]);
  assert.equal(prototype.pickDisplayedTriangles({
    ray: downwardRay(1.5, 1.5), mesh, worldFromGeometry: identityMatrix(),
  }), null);
});

test('does not let a hidden source-space occluder win over the visible member of a shared tile', async () => {
  const hidden = lShapedMesh();
  const visible = { ...lShapedMesh(), localId: 202 };
  const requests = [];
  const hit = await prototype.pickSdkCandidates({
    ray: downwardRay(0.2, 0.2),
    candidates: [
      { tileId: 7, localId: 101, visible: false, worldFromModel: translationMatrix(0, 0, 3) },
      { tileId: 7, localId: 202, visible: true, worldFromModel: identityMatrix() },
    ],
    loadGeometry: (ids) => {
      requests.push(ids);
      return ids.map((id) => [id === 101 ? hidden : visible]);
    },
  });
  assert.deepEqual(requests, [[202]]);
  assert.equal(hit.localId, 202);
});

test('keeps distinct sample transforms for one component spread across display pieces', async () => {
  const first = lShapedMesh();
  const second = {
    ...lShapedMesh(), sampleId: 13, representationId: 130,
    transform: { elements: translationMatrix(4, 0, 0) },
  };
  const candidates = [
    { localId: 101, sampleId: 12, representationId: 120, worldFromModel: translationMatrix(10, 0, 0) },
    { localId: 101, sampleId: 13, representationId: 130, worldFromModel: translationMatrix(-10, 0, 0) },
  ];
  const pick = (x) => prototype.pickSdkCandidates({
    ray: downwardRay(x, 0.2), candidates, loadGeometry: () => [[first, second]],
  });
  assert.equal(await pick(-9.8), null, 'another sample must not acquire this piece offset');
  assert.equal((await pick(10.2)).localId, 101);
  assert.equal((await pick(-5.8)).localId, 101);
  assert.equal(await pick(0.2), null, 'source-only position must not be a ghost target');
});

test('returns source-part identity and sorts hits by displayed world distance, not source depth', async () => {
  const nearSource = {
    ...lShapedMesh(), transform: { elements: translationMatrix(0, 0, 5) },
  };
  const farSource = { ...lShapedMesh(), localId: 202, sampleId: 22, representationId: 220 };
  const hit = await prototype.pickSdkCandidates({
    ray: downwardRay(0.2, 0.2),
    candidates: [
      { localId: 101, worldFromModel: translationMatrix(0, 0, -15) },
      { localId: 202, worldFromModel: translationMatrix(0, 0, 5) },
    ],
    loadGeometry: () => [[nearSource], [farSource]],
  });
  assert.equal(hit.localId, 202);
  assert.equal(hit.distance, 5);
  assert.deepEqual(hit.point, [0.2, 0.2, 5]);
  assert.equal(hit.sampleId, 22);
  assert.equal(hit.representationId, 220);
});

test('handles rotated and non-uniformly scaled roots and rejects non-finite transforms', () => {
  const root = [0, 2, 0, 0, -3, 0, 0, 0, 0, 0, 4, 0, 5, 6, 7, 1];
  const mesh = lShapedMesh();
  const hit = prototype.pickDisplayedTriangles({
    ray: downwardRay(4.4, 6.4, 20), mesh, worldFromGeometry: root,
  });
  assert.equal(hit.localId, 101);
  assert.ok(Math.abs(hit.distance - 13) < 1e-12);
  const invalid = identityMatrix(); invalid[0] = NaN;
  assert.throws(() => prototype.pickDisplayedTriangles({
    ray: downwardRay(0.2, 0.2), mesh, worldFromGeometry: invalid,
  }), /INVALID_WORLD_TRANSFORM/);
});
