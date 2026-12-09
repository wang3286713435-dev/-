const fs = require('node:fs'), path = require('node:path'), crypto = require('node:crypto');
const cp = require('node:child_process');
const { buildGeometry } = require('./geometry-build.cjs');
const { assemble, visibleIds, read } = require('./package-geometry.cjs');
const { validateViewpointSnapshot } = require('@local/viewpoint');
const { createProgress } = require('./progress.cjs');

const args = new Map();
for (let i = 2; i < process.argv.length; i += 2) args.set(process.argv[i], process.argv[i + 1]);

function checkSourceContract(manifest, sourceBinding) {
  if (sourceBinding.fragmentSha256 !== manifest.geometryUnit.fragmentSha256 ||
    sourceBinding.modelId !== 'sample-' + manifest.source.checksum ||
    sourceBinding.revisionId !== 'snapshot-' + manifest.source.checksum + '-' + manifest.source.sizeBytes ||
    sourceBinding.geometryScale !== manifest.geometryUnit.metersPerUnit) {
    throw Error('SOURCE_BINDING_MISMATCH');
  }
}

function resolveMemberArtifactsDir(fedPath, memberDir) {
  if (path.isAbsolute(memberDir)) return memberDir;
  const base = path.dirname(fedPath);
  const direct = path.resolve(base, memberDir);
  if (fs.existsSync(direct)) return direct;
  const parent = path.resolve(base, '..', memberDir);
  if (fs.existsSync(parent)) return parent;
  return direct;
}

function runSinglePhase(old, stage, snapshot, phase, sourceBinding, writeDescriptor) {
  const src = read(path.join(old, 'manifest.json'));
  checkSourceContract(src, sourceBinding);
  const selectionFile = path.join(stage, 'selection.tmp.json'), dir = path.join(stage, 'artifacts');
  if (phase === 'geometry') {
    const index = read(path.join(old, 'component-index.json')), rel = read(path.join(old, 'relations.json'));
    const f = path.join(old, 'model.frag');
    if (crypto.createHash('sha256').update(fs.readFileSync(f)).digest('hex') !== sourceBinding.fragmentSha256) throw Error('GEOMETRY_INTEGRITY');
    const eligible = visibleIds(snapshot, index, rel, sourceBinding);
    if (!eligible.size) throw Error('EMPTY_SELECTION');
    const advance = createProgress('geometry', eligible.size + 1), output = path.join(dir, 'model.frag');
    const full = !snapshot.sections.length && eligible.size === index.components.length;
    const cache = process.env.ZHUOYU_BRANCH_FULL_GEOMETRY_CACHE_DIR;
    const receipt = full && cache && path.join(cache, sourceBinding.fragmentSha256 + '.json');
    let subset;
    if (receipt && fs.existsSync(receipt)) {
      const entry = read(receipt), compact = fs.readFileSync(path.join(cache, sourceBinding.fragmentSha256 + '.frag'));
      if (entry.parentSha256 !== sourceBinding.fragmentSha256 || entry.componentCount !== eligible.size ||
        crypto.createHash('sha256').update(compact).digest('hex') !== entry.fragmentSha256) throw Error('FULL_CACHE_INTEGRITY');
      fs.writeFileSync(output, compact, { flag: 'wx', mode: 0o600 });
      subset = { ids: [...eligible], cutSamples: 0, cutTriangles: 0, keptSamples: entry.keptSamples };
      advance(eligible.size);
    } else {
      subset = buildGeometry(f, output, index.components, eligible, snapshot, advance, sourceBinding.placement);
    }
    if (full) subset.completeSource = true;
    fs.writeFileSync(selectionFile, JSON.stringify(subset), { flag: 'wx', mode: 0o600 });
    advance(1);
    return null;
  }
  if (phase === 'package') {
    const subset = read(selectionFile);
    const advance = createProgress('packaging', (subset.completeSource ? subset.ids.length : 2 * subset.ids.length) + 10);
    const result = assemble(old, stage, snapshot, subset, advance, { sourceBinding, writeDescriptor });
    fs.unlinkSync(selectionFile);
    advance(1);
    return result;
  }
  throw Error('UNKNOWN_PHASE');
}

function shiftCamera(camera, delta) {
  return {
    ...camera,
    position: camera.position.map((v, i) => v - delta[i]),
    target: camera.target.map((v, i) => v - delta[i]),
  };
}

function shiftPlacement(placement, delta) {
  const next = [...placement];
  next[12] -= delta[0];
  next[13] -= delta[1];
  next[14] -= delta[2];
  return next;
}

function runFederation(fedPath, stage, snapshot) {
  const fed = read(fedPath);
  if (!Array.isArray(fed.members) || fed.members.length < 2 || fed.members.length !== snapshot.binding.sources.length) {
    throw Error('FEDERATION_SOURCE_COUNT_MISMATCH');
  }
  const memberInfos = fed.members.map((member, idx) => {
    const artDir = resolveMemberArtifactsDir(fedPath, member.artifactsDirectory);
    const index = read(path.join(artDir, 'component-index.json'));
    const rel = read(path.join(artDir, 'relations.json'));
    const sourceBinding = snapshot.binding.sources[idx];
    const manifest = read(path.join(artDir, 'manifest.json'));
    checkSourceContract(manifest, sourceBinding);
    const eligible = visibleIds(snapshot, index, rel, sourceBinding);
    return { member, artDir, sourceBinding, eligibleCount: eligible.size, totalCount: index.components.length };
  });

  const totalGeoWork = memberInfos.reduce((s, m) => s + (m.eligibleCount > 0 ? m.eligibleCount + 1 : 0), 0);
  if (!totalGeoWork) throw Error('EMPTY_SELECTION');

  fs.mkdirSync(stage, { mode: 0o700 });
  const modelsRoot = path.join(stage, 'models');
  fs.mkdirSync(modelsRoot, { mode: 0o700 });

  const surviving = [];
  let sawEmptyRegion = false;
  let geoDone = 0;

  for (let idx = 0; idx < memberInfos.length; idx++) {
    const info = memberInfos[idx];
    if (!info.eligibleCount) continue;
    const memberStage = path.join(modelsRoot, info.member.key);
    const memberArts = path.join(memberStage, 'artifacts');
    fs.mkdirSync(memberStage, { mode: 0o700 });
    fs.mkdirSync(memberArts, { mode: 0o700 });
    const child = cp.spawnSync(
      process.execPath,
      ['--max-old-space-size=1450', __filename, '--federation', fedPath, '--snapshot', args.get('--snapshot'), '--output', memberStage, '--phase', 'member-geometry', '--member-index', String(idx)],
      {
        stdio: 'inherit',
        env: {
          ...process.env,
          ZHUOYU_BRANCH_PROGRESS_BASE: String(geoDone),
          ZHUOYU_BRANCH_PROGRESS_TOTAL: String(totalGeoWork),
        },
      }
    );
    geoDone += info.eligibleCount + 1;
    if (child.status === 3) { fs.rmSync(memberStage, { recursive: true, force: true }); continue; }
    if (child.status === 4) { sawEmptyRegion = true; fs.rmSync(memberStage, { recursive: true, force: true }); continue; }
    if (child.status !== 0) throw Error('GEOMETRY_FAILED');
    const subset = read(path.join(memberStage, 'selection.tmp.json'));
    const pkgSteps = (subset.completeSource ? subset.ids.length : 2 * subset.ids.length) + 10;
    surviving.push({ idx, info, memberStage, pkgSteps });
  }

  if (!surviving.length) {
    throw Error(sawEmptyRegion ? 'EMPTY_REGION' : 'EMPTY_SELECTION');
  }

  const totalPkgWork = surviving.reduce((s, m) => s + m.pkgSteps, 0);
  let pkgDone = 0;
  const packaged = [];
  for (const item of surviving) {
    const summaryFile = path.join(item.memberStage, 'member-summary.json');
    const child = cp.spawnSync(
      process.execPath,
      ['--max-old-space-size=1450', __filename, '--federation', fedPath, '--snapshot', args.get('--snapshot'), '--output', item.memberStage, '--phase', 'member-package', '--member-index', String(item.idx), '--summary-out', summaryFile],
      {
        stdio: 'inherit',
        env: {
          ...process.env,
          ZHUOYU_BRANCH_PROGRESS_BASE: String(pkgDone),
          ZHUOYU_BRANCH_PROGRESS_TOTAL: String(totalPkgWork),
        },
      }
    );
    pkgDone += item.pkgSteps;
    if (child.status !== 0) throw Error('PACKAGE_FAILED');
    packaged.push({ ...item, summary: read(summaryFile) });
    fs.unlinkSync(summaryFile);
  }

  // Determine coordinate re-anchoring offset if the original base source (index 0) did not survive.
  const firstPlacement = packaged[0].info.sourceBinding.placement;
  const cameraOffset = [firstPlacement[12], firstPlacement[13], firstPlacement[14]];
  const shiftedCamera = shiftCamera(snapshot.camera, cameraOffset);
  const tools = snapshot.visibility.tools
    .filter(t => t.kind === 'isolate')
    .map(t => ({
      ...t,
      targets: t.targets.filter(r => packaged.some(p => p.info.sourceBinding.modelId === r.modelId && p.info.sourceBinding.revisionId === r.revisionId && p.summary.guids.includes(r.sourceStableId)))
    }))
    .filter(t => t.targets.length);

  if (packaged.length === 1) {
    const only = packaged[0];
    // Expose single surviving member at stage/artifacts as well as stage/models/<key>/artifacts (link/rename to avoid duplication)
    fs.renameSync(path.join(only.memberStage, 'artifacts'), path.join(stage, 'artifacts'));
    fs.rmSync(modelsRoot, { recursive: true, force: true });
    const unit = only.summary.unit;
    const singleSource = {
      ...only.info.sourceBinding,
      fragmentSha256: unit.fragmentSha256,
      placement: [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1],
    };
    const binding = { ...snapshot.binding, sources: [singleSource] };
    const initialSnapshot = validateViewpointSnapshot({
      ...snapshot,
      binding,
      camera: shiftedCamera,
      sections: [],
      floor: { kind: 'all' },
      visibility: {
        models: [{ modelId: singleSource.modelId, revisionId: singleSource.revisionId, visible: true }],
        manualHidden: [],
        tools,
      },
    });
    fs.writeFileSync(path.join(stage, 'branch.json'), JSON.stringify({
      mode: 'single',
      sourceKey: only.info.member.key,
      cameraOffset,
      binding,
      initialSnapshot,
      geometryUnit: unit,
      componentCount: only.summary.componentCount,
      proof: only.summary.proof,
    }) + '\n', { flag: 'wx', mode: 0o600 });
    return;
  }

  // Multi-member federation branch (>= 2 surviving members)
  const sources = packaged.map(item => ({
    ...item.info.sourceBinding,
    fragmentSha256: item.summary.unit.fragmentSha256,
    placement: shiftPlacement(item.info.sourceBinding.placement, cameraOffset),
  }));
  const binding = { ...snapshot.binding, sources };
  const initialSnapshot = validateViewpointSnapshot({
    ...snapshot,
    binding,
    camera: shiftedCamera,
    sections: [],
    floor: { kind: 'all' },
    visibility: {
      models: sources.map(s => ({ modelId: s.modelId, revisionId: s.revisionId, visible: true })),
      manualHidden: [],
      tools,
    },
  });

  const fedMembers = packaged.map(item => ({
    key: item.info.member.key,
    name: item.info.member.name,
    discipline: item.info.member.discipline,
    fileName: item.info.member.fileName,
    resourcePrefix: `/models/${item.info.member.key}`,
    sourceSha256: item.summary.sourceMeta.checksum,
    manifestSha256: item.summary.manifestSha,
    geometryUnit: item.summary.unit,
    ...(item.info.member.sourceFrame ? { sourceFrame: item.info.member.sourceFrame } : {}),
  }));
  fs.writeFileSync(path.join(stage, 'federation.json'), JSON.stringify({
    schemaVersion: 'bim-viewer-federation-preview/1',
    publicationState: 'LOCAL_PREVIEW_ONLY',
    coordinateSystemKey: fed.coordinateSystemKey || 'EPSG:4547|IFC4|source-model-coordinate-frame',
    members: fedMembers,
  }) + '\n', { flag: 'wx', mode: 0o600 });

  fs.writeFileSync(path.join(stage, 'branch.json'), JSON.stringify({
    mode: 'federation',
    cameraOffset,
    binding,
    initialSnapshot,
    memberKeys: packaged.map(item => item.info.member.key),
    componentCount: packaged.reduce((s, item) => s + item.summary.componentCount, 0),
    proofs: Object.fromEntries(packaged.map(item => [item.info.member.key, item.summary.proof])),
  }) + '\n', { flag: 'wx', mode: 0o600 });
}

function main() {
  const snapshotPath = path.resolve(args.get('--snapshot'));
  const snapshot = validateViewpointSnapshot(read(snapshotPath));
  const stage = path.resolve(args.get('--output'));
  const phase = args.get('--phase');
  const fedArg = args.get('--federation');

  if (fedArg) {
    const fedPath = path.resolve(fedArg);
    if (phase === 'member-geometry' || phase === 'member-package') {
      const fed = read(fedPath);
      const idx = Number(args.get('--member-index'));
      const member = fed.members[idx];
      const artDir = resolveMemberArtifactsDir(fedPath, member.artifactsDirectory);
      const sourceBinding = snapshot.binding.sources[idx];
      const subPhase = phase === 'member-geometry' ? 'geometry' : 'package';
      const result = runSinglePhase(artDir, stage, snapshot, subPhase, sourceBinding, false);
      if (subPhase === 'package' && args.get('--summary-out')) {
        fs.writeFileSync(path.resolve(args.get('--summary-out')), JSON.stringify({
          unit: result.unit,
          proof: result.proof,
          manifestSha: result.manifestSha,
          sourceMeta: result.sourceMeta,
          componentCount: result.componentCount,
          guids: result.guids,
        }), { flag: 'wx', mode: 0o600 });
      }
      return;
    }
    runFederation(fedPath, stage, snapshot);
    return;
  }

  const old = path.resolve(args.get('--source'));
  if (snapshot.binding.sources.length !== 1) throw Error('SOURCE_BINDING_MISMATCH');
  const sourceBinding = snapshot.binding.sources[0];
  if (sourceBinding.placement.some((v, i) => Math.abs(v - (i % 5 === 0 ? 1 : 0)) > 1e-12)) {
    throw Error('UNSUPPORTED_SAMPLE_PLACEMENT');
  }
  if (phase) {
    runSinglePhase(old, stage, snapshot, phase, sourceBinding, true);
    return;
  }
  const dir = path.join(stage, 'artifacts');
  fs.mkdirSync(stage, { mode: 0o700 });
  fs.mkdirSync(dir, { mode: 0o700 });
  for (const step of ['geometry', 'package']) {
    const child = cp.spawnSync(process.execPath, ['--max-old-space-size=1450', __filename, ...process.argv.slice(2), '--phase', step], { stdio: 'inherit' });
    if (child.status === 3) throw Error('EMPTY_SELECTION');
    if (child.status === 4) throw Error('EMPTY_REGION');
    if (child.status !== 0) throw Error(step.toUpperCase() + '_FAILED');
  }
}

try {
  main();
} catch (e) {
  console.error(e.message);
  process.exitCode = e.message === 'EMPTY_SELECTION' ? 3 : e.message === 'EMPTY_REGION' ? 4 : 1;
}
