const { SingleThreadedFragmentsModel, Model, EditUtils, EditRequestType: T, RepresentationClass, ShellType } = require('@thatopen/fragments');
const { ByteBuffer } = require('flatbuffers');
const { inflateSync, deflateSync } = require('node:zlib');
const { clipSample, sectionPlanes } = require('./clipping.cjs');
const fs = require('node:fs');

function triangleShell(triangles) {
  const unique = new Map(), points = [], faces = new Map(), lo = [Infinity, Infinity, Infinity], hi = [-Infinity, -Infinity, -Infinity];
  for (const tri of triangles) {
    const face = tri.map(v => {
      const p = v.map(Math.fround), key = p.join(',');
      if (unique.has(key)) return unique.get(key);
      const id = points.length; unique.set(key, id); points.push(p);
      for (let k = 0; k < 3; k++) { lo[k] = Math.min(lo[k], p[k]); hi[k] = Math.max(hi[k], p[k]); }
      return id;
    });
    if (new Set(face).size === 3) faces.set(faces.size, face);
  }
  if (!faces.size) return null;
  const big = points.length > 65535;
  return {
    bbox: [...lo, ...hi],
    representationClass: RepresentationClass.SHELL,
    geometry: {
      points, type: big ? ShellType.BIG : ShellType.NONE, profiles: big ? new Map() : faces, bigProfiles: big ? faces : new Map(),
      holes: new Map(), bigHoles: new Map(), profilesFaceIds: [...faces.keys()]
    }
  };
}

function allTriangles(mesh) {
  const result = [], p = mesh.positions, idx = mesh.indices;
  for (let i = 0; i + 2 < (idx ? idx.length : p.length / 3); i += 3) {
    result.push([0, 1, 2].map(k => {
      const n = 3 * (idx ? idx[i + k] : i + k);
      return [p[n], p[n + 1], p[n + 2]];
    }));
  }
  return result;
}

function buildGeometry(file, output, componentIndex, allowed, snapshot, onScanned, placement = snapshot.binding.sources[0].placement, triangleBudget = 1200000) {
  const raw = inflateSync(fs.readFileSync(file)), doc = Model.getRootAsModel(new ByteBuffer(raw));
  const src = snapshot.sections.length ? new SingleThreadedFragmentsModel('source', raw, true) : null;
  const table = doc.meshes(), planes = sectionPlanes(snapshot.sections);
  const requests = [], kept = new Set(), useRep = new Set(), useMaterial = new Set(), useGlobal = new Set(), useLocal = new Set(), useSample = new Set();
  const catalog = new Map(componentIndex.map(c => [c.localId, c]));
  const sampleIndex = new Map([...table.sampleIdsArray()].map((id, i) => [id, i]));
  let next = doc.maxLocalId() + 1, cutTriangles = 0, numberCut = 0;
  if (!src) {
    for (let i = 0; i < table.samplesLength(); i++) {
      const sample = table.samples(i), item = doc.localIds(table.meshesItems(sample.item()));
      if (!allowed.has(item)) continue;
      kept.add(item); useSample.add(table.sampleIds(i));
      useGlobal.add(table.globalTransformIds(sample.item())); useLocal.add(table.localTransformIds(sample.localTransform()));
      useMaterial.add(table.materialIds(sample.material())); useRep.add(table.representationIds(sample.representation()));
    }
    if (kept.size !== allowed.size) throw Error('SOURCE_GEOMETRY_INDEX_MISMATCH');
    onScanned(kept.size);
    if (kept.size === componentIndex.length && doc.localIdsLength() === kept.size && doc.guidsLength() === kept.size &&
      !doc.indexesLength() && !doc.relationsLength() && !doc.uniqueAttributesLength() &&
      table.samplesLength() === useSample.size && table.globalTransformsLength() === useGlobal.size &&
      table.localTransformsLength() === useLocal.size && table.materialsLength() === useMaterial.size &&
      table.representationsLength() === useRep.size && table.shellsLength() + table.circleExtrusionsLength() === useRep.size &&
      JSON.parse(doc.metadata() || '{}').profile === 'VIEWPOINT_BRANCH') {
      fs.copyFileSync(file, output, fs.constants.COPYFILE_EXCL | fs.constants.COPYFILE_FICLONE);
      return { ids: [...kept], cutSamples: 0, keptSamples: useSample.size, cutTriangles: 0 };
    }
  } else try {
    const ids = [...allowed];
    for (let a = 0; a < ids.length; a += 32) {
      const batch = ids.slice(a, a + 32), pack = src.getItemsGeometry(batch);
      for (let j = 0; j < batch.length; j++) {
        const grouped = new Map();
        for (const mesh of pack[j]) {
          const arr = grouped.get(mesh.sampleId) || []; arr.push(mesh); grouped.set(mesh.sampleId, arr);
        }
        for (const [sid, meshes] of grouped) {
          const parts = meshes.map(mesh => clipSample(mesh, planes, placement));
          if (parts.every(p => p.kind === 'outside')) continue;
          const samp = table.samples(sampleIndex.get(sid));
          const data = {
            item: table.globalTransformIds(samp.item()),
            localTransform: table.localTransformIds(samp.localTransform()),
            material: table.materialIds(samp.material()),
            representation: table.representationIds(samp.representation())
          };
          if (parts.every(p => p.kind === 'inside')) {
            useRep.add(data.representation);
          } else {
            const tris = [];
            parts.forEach((p, k) => {
              const faces = p.kind === 'inside' ? allTriangles(meshes[k]) : (p.triangles || []);
              for (const f of faces) tris.push(f);
            });
            cutTriangles += tris.length;
            if (cutTriangles > triangleBudget) throw Error('BRANCH_TRIANGLE_BUDGET');
            const representation = triangleShell(tris); if (!representation) continue;
            const rep = next++; requests.push({ type: T.CREATE_REPRESENTATION, localId: rep, data: representation });
            data.representation = rep; requests.push({ type: T.UPDATE_SAMPLE, localId: sid, data }); numberCut++;
          }
          useGlobal.add(data.item); useLocal.add(data.localTransform); useMaterial.add(data.material); useSample.add(sid); kept.add(batch[j]);
        }
      }
      onScanned(batch.length);
    }
  } finally { src.dispose(); }
  if (!kept.size) throw Error('EMPTY_REGION');
  function prune(ids, used, type) { for (const id of ids) if (!used.has(id)) requests.push({ type, localId: id }); }
  prune(table.representationIdsArray(), useRep, T.DELETE_REPRESENTATION);
  prune(table.globalTransformIdsArray(), useGlobal, T.DELETE_GLOBAL_TRANSFORM);
  prune(table.localTransformIdsArray(), useLocal, T.DELETE_LOCAL_TRANSFORM);
  prune(table.materialIdsArray(), useMaterial, T.DELETE_MATERIAL);
  prune(table.sampleIdsArray(), useSample, T.DELETE_SAMPLE);
  prune(doc.localIdsArray(), kept, T.DELETE_ITEM);
  for (const id of kept) {
    const c = catalog.get(id);
    requests.push({ type: T.UPDATE_ITEM, localId: id, data: { category: c.ifcClass.toUpperCase(), guid: c.sourceStableId, data: {} } });
  }
  for (const id of (doc.relationsItemsArray() || [])) requests.push({ type: T.DELETE_RELATION, localId: id });
  for (let i = 0; i < doc.indexesLength(); i++) requests.push({ type: T.DELETE_INDEX, data: { name: doc.indexes(i).name() } });
  requests.push(
    { type: T.UPDATE_SPATIAL_STRUCTURE, data: { category: 'IFCPROJECT', children: [...kept].map(localId => ({ localId })) } },
    { type: T.UPDATE_METADATA, data: { schema: 'IFC', profile: 'VIEWPOINT_BRANCH' } },
    { type: T.UPDATE_MAX_LOCAL_ID, localId: next }
  );
  const packed = EditUtils.edit(doc, requests, { raw: true, delta: false }).model;
  const result = Model.getRootAsModel(new ByteBuffer(packed)), m = result.meshes();
  if (result.localIdsLength() !== kept.size || result.guidsLength() !== kept.size || result.indexesLength() || result.relationsLength() || result.uniqueAttributesLength() ||
    m.samplesLength() !== useSample.size || m.globalTransformsLength() !== useGlobal.size || m.localTransformsLength() !== useLocal.size || m.materialsLength() !== useMaterial.size ||
    m.representationsLength() !== useRep.size + numberCut || m.shellsLength() + m.circleExtrusionsLength() !== m.representationsLength()) {
    throw Error('UNREACHABLE_SOURCE_TABLE');
  }
  fs.writeFileSync(output, deflateSync(packed, { level: 9 }), { flag: 'wx', mode: 0o600 });
  return { ids: [...kept], cutSamples: numberCut, keptSamples: useSample.size, cutTriangles };
}

module.exports = { buildGeometry };
