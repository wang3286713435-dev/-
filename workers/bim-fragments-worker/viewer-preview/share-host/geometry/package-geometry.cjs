const { SingleThreadedFragmentsModel } = require('@thatopen/fragments');
const { sectionPlanes, localPlanes } = require('./clipping.cjs');
const fs = require('node:fs'), path = require('node:path'), crypto = require('node:crypto');
const { validateViewpointSnapshot } = require('@local/viewpoint');
const { renderFragmentsSurfacePreview } = require('@local/preview');

const sha = b => crypto.createHash('sha256').update(b).digest('hex');
const read = p => JSON.parse(fs.readFileSync(p, 'utf8'));
function write(p, data) { fs.writeFileSync(p, JSON.stringify(data) + '\n', { flag: 'wx', mode: 0o600 }); }

function matchesSource(ref, source) {
  return ref && ref.modelId === source.modelId && ref.revisionId === source.revisionId;
}

function visibleIds(snapshot, index, rel, source = snapshot.binding.sources[0]) {
  if (snapshot.visibility.models.some(m => matchesSource(m, source) && !m.visible)) return new Set();
  const hidden = new Set(snapshot.visibility.manualHidden.filter(r => matchesSource(r, source)).map(r => r.sourceStableId));
  for (const tool of snapshot.visibility.tools) {
    if (tool.kind === 'hide') {
      for (const ref of tool.targets) {
        if (matchesSource(ref, source)) hidden.add(ref.sourceStableId);
      }
    }
  }
  const allowed = new Set(index.components.filter(c => !hidden.has(c.sourceStableId)).map(c => c.localId));
  if (snapshot.floor.kind === 'all') return allowed;
  const wanted = new Set(
    (snapshot.floor.sources || [])
      .filter(x => !x.modelId || matchesSource(x, source))
      .map(x => JSON.stringify([x.buildingGuid, x.storeyGuid]))
  );
  const include = new Set(), assigned = new Set();
  function visit(node, building, storey) {
    if (node.ifcClass === 'IfcBuilding') building = node.sourceStableId;
    if (node.ifcClass === 'IfcBuildingStorey') storey = node.sourceStableId;
    if (storey && allowed.has(node.localId)) {
      assigned.add(node.localId);
      if (wanted.has(JSON.stringify([building, storey]))) include.add(node.localId);
    }
    for (const child of node.children || []) visit(child, building, storey);
  }
  for (const node of rel.spatialTree) visit(node, null, null);
  return snapshot.floor.kind === 'unassigned' ? new Set([...allowed].filter(x => !assigned.has(x))) : include;
}

function fileSlot(dir, name, slot, mimeType = 'application/json') {
  const bytes = fs.readFileSync(path.join(dir, name));
  return { slot, path: name, sizeBytes: bytes.length, checksum: sha(bytes), mimeType };
}

function verifyGeometry(bytes, snapshot, ids, byId, advance, placement = snapshot.binding.sources[0].placement) {
  const model = new SingleThreadedFragmentsModel('branch', bytes), bounds = { minimum: [Infinity, Infinity, Infinity], maximum: [-Infinity, -Infinity, -Infinity] };
  let triangleCount = 0, worstError = 0, maxMagnitude = 0, coordinates = [];
  try {
    const actual = model.getItemsIdsWithGeometry().sort((a, b) => a - b);
    if (JSON.stringify(actual) !== JSON.stringify([...ids].sort((a, b) => a - b))) throw Error('REOPEN_ID_MISMATCH');
    const guids = model.getGuidsByLocalIds(actual);
    if (actual.some((id, i) => byId.get(id).sourceStableId !== guids[i])) throw Error('REOPEN_GUID_MISMATCH');
    coordinates = [...model.getCoordinates()];
    const p = localPlanes(sectionPlanes(snapshot.sections), placement);
    for (let j = 0; j < actual.length; j += 32) {
      for (const shapes of model.getItemsGeometry(actual.slice(j, j + 32))) {
        for (const mesh of shapes) {
          const v = mesh.positions, m = mesh.transform.elements; if (!v) continue;
          triangleCount += Math.floor((mesh.indices?.length ?? v.length / 3) / 3);
          for (let i = 0; i < v.length; i += 3) {
            const pos = [0, 1, 2].map(k => m[k] * v[i] + m[k + 4] * v[i + 1] + m[k + 8] * v[i + 2] + m[k + 12]);
            for (let k = 0; k < 3; k++) {
              bounds.minimum[k] = Math.min(bounds.minimum[k], pos[k]);
              bounds.maximum[k] = Math.max(bounds.maximum[k], pos[k]);
              maxMagnitude = Math.max(maxMagnitude, Math.abs(pos[k]));
            }
            for (const h of p) worstError = Math.max(worstError, -(h[0] * pos[0] + h[1] * pos[1] + h[2] * pos[2] + h[3]));
          }
        }
      }
      advance(Math.min(32, actual.length - j));
    }
  } finally { model.dispose(); }
  if (!triangleCount || !Number.isFinite(worstError) || worstError > Math.min(.001, Math.max(.000005, 2e-7 * maxMagnitude))) {
    throw Error('REOPEN_PLANE_MISMATCH ' + worstError);
  }
  return { bounds, triangleCount, worstError, coordinates };
}

function reuseVisiblePackage(old, stage, snapshot, processed, advance, source, hash, sourceBinding, writeDescriptor = true) {
  const dir = path.join(stage, 'artifacts'), indices = read(path.join(old, 'component-index.json'));
  const byId = new Map(indices.components.map(c => [c.localId, c.sourceStableId]));
  const kept = new Set(processed.ids);
  if (byId.size !== kept.size || processed.ids.some(id => !byId.has(id))) throw Error('SOURCE_GEOMETRY_INDEX_MISMATCH');
  const assets = [fileSlot(dir, 'model.frag', 'FRAGMENTS_MODEL', 'application/vnd.zhuoyu.bim.fragments')];
  function copyChecked(file, record) {
    if (!record || record.path !== file) throw Error('SOURCE_ASSET_IDENTITY');
    const bytes = fs.readFileSync(path.join(old, file));
    if (bytes.length !== record.sizeBytes || sha(bytes) !== record.checksum) throw Error('SOURCE_ASSET_INTEGRITY');
    fs.writeFileSync(path.join(dir, file), bytes, { flag: 'wx', mode: 0o600 });
  }
  for (const name of ['component-index.json', 'relations.json', 'model-metadata.json', 'properties.json', 'preview.png', 'thumbnail.png']) {
    const asset = source.artifacts.find(a => a.path === name);
    copyChecked(name, asset); assets.push(asset); advance(1);
  }
  const layout = source.localPreview.properties, seen = new Set();
  fs.mkdirSync(path.join(dir, 'properties'), { mode: 0o700 });
  for (let n = 0; n < layout.shards.length; n++) {
    const r = layout.shards[n];
    if (byId.get(r.localId) !== r.sourceStableId || seen.has(r.localId)) throw Error('SHARD_IDENTITY');
    seen.add(r.localId); copyChecked('properties/component-' + r.localId + '.json', r);
    if ((n + 1) % 32 === 0 || n + 1 === layout.shards.length) advance(n % 32 + 1);
  }
  if (seen.size !== kept.size) throw Error('INCOMPLETE_SHARDS');
  const metadata = read(path.join(dir, 'model-metadata.json'));
  const quality = read(path.join(old, 'quality-report.json')), images = {};
  for (const kind of ['preview', 'thumbnail']) {
    const { width, height, visiblePixelCount, renderedTriangleCount } = quality.images[kind];
    images[kind] = { width, height, renderedTriangleCount, visiblePixelCount };
  }
  const unit = { ...source.geometryUnit, fragmentSha256: hash };
  const proof = {
    profile: 'MATERIALIZED_VIEWPOINT_BRANCH', sourceFramePreserved: true, componentCount: kept.size,
    triangleCount: metadata.triangleCount, intersectedSamples: 0, keptSamples: processed.keptSamples, validatedMaxOutsideDistance: 0, images
  };
  write(path.join(dir, 'quality-report.json'), proof); advance(1);
  assets.push(fileSlot(dir, 'quality-report.json', 'QUALITY_REPORT'));
  const manifestObj = {
    manifestSchemaVersion: source.manifestSchemaVersion, profile: source.profile, modelId: source.modelId, source: source.source,
    binding: { state: 'LOCAL_UNBOUND_PREVIEW', artifactSetId: null, revisionId: null }, checksumAlgorithm: 'SHA-256', publicationState: 'LOCAL_PREVIEW_ONLY',
    readyForBimView: false, standardCandidateCompliant: false,
    localPreview: { independentGeometryValidation: 'NOT_COMPLETED', validationProfile: 'SEMANTIC_REPRESENTATION_COVERAGE', properties: layout },
    geometryUnit: unit,
    geometryFrameEvidence: { ...source.geometryFrameEvidence, fragmentSha256: hash, derivedFromFragmentSha256: source.geometryUnit.fragmentSha256 },
    artifacts: assets
  };
  write(path.join(dir, 'manifest.json'), manifestObj);
  advance(1);
  const manifestSha = sha(fs.readFileSync(path.join(dir, 'manifest.json')));
  if (writeDescriptor) {
    writeBranchDescriptor(stage, snapshot, processed.ids, byId, unit, proof);
    advance(1);
  }
  return { unit, proof, manifestSha, sourceMeta: source.source, componentCount: kept.size, ids: processed.ids, guids: processed.ids.map(id => byId.get(id)), sourceBinding };
}

function writeBranchDescriptor(stage, snapshot, ids, byId, unit, proof) {
  const binding = { ...snapshot.binding, sources: snapshot.binding.sources.map(s => ({ ...s, fragmentSha256: unit.fragmentSha256 })) };
  const guids = new Set(ids.map(id => byId.get(id)));
  const tools = snapshot.visibility.tools.filter(t => t.kind === 'isolate').map(t => ({ ...t, targets: t.targets.filter(r => guids.has(r.sourceStableId)) })).filter(t => t.targets.length);
  const initialSnapshot = validateViewpointSnapshot({ ...snapshot, binding, sections: [], floor: { kind: 'all' }, visibility: { ...snapshot.visibility, manualHidden: [], tools } });
  write(path.join(stage, 'branch.json'), { mode: 'single', binding, initialSnapshot, geometryUnit: unit, componentCount: ids.length, proof });
}

function assemble(old, stage, snapshot, processed, advance, { sourceBinding = snapshot.binding.sources[0], writeDescriptor = true } = {}) {
  const dir = path.join(stage, 'artifacts'), source = read(path.join(old, 'manifest.json'));
  const bytes = fs.readFileSync(path.join(dir, 'model.frag')), hash = sha(bytes);
  if (processed.completeSource) return reuseVisiblePackage(old, stage, snapshot, processed, advance, source, hash, sourceBinding, writeDescriptor);
  const parentIndex = read(path.join(old, 'component-index.json')), geoIds = new Set(parentIndex.components.map(c => c.localId)), kept = new Set(processed.ids);
  const index = { ...parentIndex, components: parentIndex.components.filter(c => kept.has(c.localId)) }, byId = new Map(index.components.map(c => [c.localId, c]));
  const audit = verifyGeometry(bytes, snapshot, kept, byId, advance, sourceBinding.placement);
  write(path.join(dir, 'component-index.json'), index);
  advance(1);
  const rel = read(path.join(old, 'relations.json')), treeIds = new Set();
  function tree(nodes) {
    return nodes.flatMap(n => {
      const children = tree(n.children || []);
      if (!kept.has(n.localId) && (!children.length || geoIds.has(n.localId))) return children;
      treeIds.add(n.localId); return [{ ...n, children }];
    });
  }
  rel.spatialTree = tree(rel.spatialTree); const inScope = new Set([...kept, ...treeIds]);
  rel.relations = rel.relations.filter(r => inScope.has(r.fromLocalId)).map(r => ({ ...r, toLocalIds: r.toLocalIds.filter(id => inScope.has(id)) })).filter(r => r.toLocalIds.length);
  write(path.join(dir, 'relations.json'), rel);
  advance(1);
  const metadata = read(path.join(old, 'model-metadata.json'));
  write(path.join(dir, 'model-metadata.json'), { ...metadata, bounds: audit.bounds, triangleCount: audit.triangleCount, componentCount: kept.size, geometricComponentCount: kept.size });
  advance(1);
  const props = read(path.join(old, 'properties.json'));
  props.records = props.records.filter(r => kept.has(r.localId));
  if (props.records.length !== kept.size) throw Error('INCOMPLETE_PROPERTIES');
  write(path.join(dir, 'properties.json'), props);
  advance(1);
  fs.mkdirSync(path.join(dir, 'properties'), { mode: 0o700 }); const origLayout = source.localPreview.properties;
  const shards = origLayout.shards.filter(r => kept.has(r.localId)); if (shards.length !== kept.size) throw Error('INCOMPLETE_SHARDS');
  let wholeSize = 0, totalShardBytes = 0, maxShardSizeBytes = 0; const wholeHash = crypto.createHash('sha256');
  const feed = text => { wholeSize += Buffer.byteLength(text); wholeHash.update(text); };
  feed('{"schemaVersion":"bim-lw-properties/1","records":[');
  for (const [n, r] of shards.entries()) {
    const name = 'properties/component-' + r.localId + '.json';
    if (r.path !== name || r.sourceStableId !== byId.get(r.localId).sourceStableId) throw Error('SHARD_IDENTITY');
    const content = fs.readFileSync(path.join(old, name));
    if (sha(content) !== r.checksum || content.length !== r.sizeBytes) throw Error('SHARD_INTEGRITY');
    if (n) feed(','); feed(JSON.stringify(JSON.parse(content).record)); totalShardBytes += content.length; maxShardSizeBytes = Math.max(maxShardSizeBytes, content.length);
    fs.writeFileSync(path.join(dir, name), content, { flag: 'wx', mode: 0o600 });
    if ((n + 1) % 32 === 0 || n + 1 === shards.length) advance(n % 32 + 1);
  }
  feed(']}\n'); const wholeDigest = wholeHash.digest('hex');
  const images = {};
  for (const [kind, width, height] of [['preview', 960, 540], ['thumbnail', 320, 320]]) {
    const image = renderFragmentsSurfacePreview('branch', bytes, { width, height });
    fs.writeFileSync(path.join(dir, kind + '.png'), image.png, { flag: 'wx', mode: 0o600 });
    advance(1);
    images[kind] = { width, height, renderedTriangleCount: image.renderedTriangleCount, visiblePixelCount: image.visiblePixelCount };
  }
  const unit = { ...source.geometryUnit, fragmentSha256: hash };
  const proof = { profile: 'MATERIALIZED_VIEWPOINT_BRANCH', sourceFramePreserved: true, componentCount: kept.size, triangleCount: audit.triangleCount, intersectedSamples: processed.cutSamples, keptSamples: processed.keptSamples, validatedMaxOutsideDistance: audit.worstError, images };
  write(path.join(dir, 'quality-report.json'), proof);
  advance(1);
  const spec = [['model.frag', 'FRAGMENTS_MODEL', 'application/vnd.zhuoyu.bim.fragments'], ['component-index.json', 'COMPONENT_INDEX'], ['relations.json', 'RELATIONS'], ['model-metadata.json', 'MODEL_METADATA'], ['properties.json', 'LOCAL_PROPERTIES_SUMMARY'], ['preview.png', 'PREVIEW_IMAGE', 'image/png'], ['thumbnail.png', 'THUMBNAIL_IMAGE', 'image/png'], ['quality-report.json', 'QUALITY_REPORT']];
  const arts = spec.map(([name, slot, mime]) => fileSlot(dir, name, slot, mime));
  const prop = arts.find(a => a.slot === 'LOCAL_PROPERTIES_SUMMARY');
  const manifest = {
    manifestSchemaVersion: source.manifestSchemaVersion, profile: source.profile, modelId: source.modelId, source: source.source,
    binding: { state: 'LOCAL_UNBOUND_PREVIEW', artifactSetId: null, revisionId: null }, checksumAlgorithm: 'SHA-256', publicationState: 'LOCAL_PREVIEW_ONLY', readyForBimView: false, standardCandidateCompliant: false,
    localPreview: { independentGeometryValidation: 'NOT_COMPLETED', validationProfile: 'SEMANTIC_REPRESENTATION_COVERAGE', properties: { layout: 'PER_COMPONENT', totalShardBytes, maxShardSizeBytes, standardPropertiesBudgetBytes: 134217728, originalPropertiesJsonBytes: wholeSize, originalPropertiesJsonSha256: wholeDigest, summary: { path: prop.path, checksum: prop.checksum, sizeBytes: prop.sizeBytes }, recordCount: kept.size, shardSchemaVersion: origLayout.shardSchemaVersion, shards } },
    geometryUnit: unit,
    geometryFrameEvidence: { ...source.geometryFrameEvidence, fragmentSha256: hash, derivedFromFragmentSha256: source.geometryUnit.fragmentSha256 },
    artifacts: arts
  };
  write(path.join(dir, 'manifest.json'), manifest);
  advance(1);
  const manifestSha = sha(fs.readFileSync(path.join(dir, 'manifest.json')));
  if (writeDescriptor) {
    writeBranchDescriptor(stage, snapshot, processed.ids, new Map(index.components.map(c => [c.localId, c.sourceStableId])), unit, proof);
    advance(1);
  }
  return { unit, proof, manifestSha, sourceMeta: source.source, componentCount: kept.size, ids: processed.ids, guids: index.components.map(c => c.sourceStableId), sourceBinding, coordinates: audit.coordinates };
}

module.exports = { assemble, visibleIds, read };
