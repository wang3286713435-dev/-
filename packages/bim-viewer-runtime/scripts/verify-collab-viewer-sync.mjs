import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { buildSharedViewer } from './build-shared.mjs';

const scriptsDir = dirname(fileURLToPath(import.meta.url));
const defaultRepoRoot = resolve(scriptsDir, '../../..');
const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

const PARITY_PAIRS = [
  [
    'packages/bim-viewer-runtime/src/viewer-access-validity.mjs',
    'workers/bim-fragments-worker/viewer-preview/share-host/frontend/assets/viewer-access-validity.mjs',
  ],
  [
    'workers/bim-fragments-worker/viewer-preview/share-host/backend/team_review.py',
    'scripts/dev/mobile-ifc-preview/team_review.py',
  ],
  [
    'workers/bim-fragments-worker/viewer-preview/share-host/backend/branch_api.py',
    'scripts/dev/mobile-ifc-preview/branch_api.py',
  ],
  [
    'workers/bim-fragments-worker/viewer-preview/share-host/backend/branch_worker.py',
    'scripts/dev/mobile-ifc-preview/branch_worker.py',
  ],
  [
    'workers/bim-fragments-worker/viewer-preview/share-host/backend/branch_cos.py',
    'scripts/dev/mobile-ifc-preview/branch_cos.py',
  ],
];

function extractStringField(source, field) {
  const match = source.match(new RegExp(`${field}\\s*:\\s*'([^']+)'`));
  assert.ok(match, `Missing string field ${field} in employee-viewer-release-input.ts`);
  return match[1];
}

/** Enforce single-source Viewer runtime wiring across Collab, DataHub, and share-host copies. */
export async function verifyCollabViewerSync({ repoRoot = defaultRepoRoot } = {}) {
  const root = resolve(repoRoot);

  const collabPkg = JSON.parse(await readFile(join(root, 'collaboration-frontend/package.json'), 'utf8'));
  assert.equal(
    collabPkg.dependencies?.['@zhuoyu/bim-viewer-runtime'],
    'file:../packages/bim-viewer-runtime',
    'collaboration-frontend must depend on workspace packages/bim-viewer-runtime',
  );

  const frontendPkg = JSON.parse(await readFile(join(root, 'frontend/package.json'), 'utf8'));
  if (frontendPkg.dependencies?.['@zhuoyu/bim-viewer-runtime']) {
    assert.equal(
      frontendPkg.dependencies['@zhuoyu/bim-viewer-runtime'],
      'file:../packages/bim-viewer-runtime',
      'frontend must depend on workspace packages/bim-viewer-runtime',
    );
  }

  const runtimeChannelBytes = await readFile(join(root, 'packages/bim-viewer-runtime/src/viewer-bootstrap-channel.mjs'));
  const collabChannelBytes = await readFile(join(root, 'collaboration-frontend/src/lib/employee-viewer-channel.mjs'));
  const runtimeChannelSha = sha256(runtimeChannelBytes);
  const collabChannelSha = sha256(collabChannelBytes);
  assert.equal(
    collabChannelSha,
    runtimeChannelSha,
    `Collab sealed channel SHA mismatch: collab=${collabChannelSha} vs runtime=${runtimeChannelSha}`,
  );

  const releaseInputSource = await readFile(join(root, 'collaboration-frontend/src/lib/employee-viewer-release-input.ts'), 'utf8');
  const buildId = extractStringField(releaseInputSource, 'buildId');
  const frameUrl = extractStringField(releaseInputSource, 'frameUrl');
  const receiverReceiptSha256 = extractStringField(releaseInputSource, 'receiverReceiptSha256');
  const receiverTreeSha256 = extractStringField(releaseInputSource, 'receiverTreeSha256');
  const channelSha256 = extractStringField(releaseInputSource, 'channelSha256');

  assert.match(buildId, /^viewer-[a-zA-Z0-9][a-zA-Z0-9._-]{0,100}$/);
  assert.equal(frameUrl, `https://viewer.zhuoyusmart.top/employee-viewer/${buildId}/bim-viewer.html`);
  assert.match(receiverReceiptSha256, /^[0-9a-f]{64}$/);
  assert.match(receiverTreeSha256, /^[0-9a-f]{64}$/);
  assert.equal(channelSha256, runtimeChannelSha);

  const buildInputs = await buildSharedViewer({ checkInputs: true });
  assert.equal(buildInputs.channelSha256, runtimeChannelSha);

  const checkedPairs = [];
  for (const [srcRel, dstRel] of PARITY_PAIRS) {
    const [srcBytes, dstBytes] = await Promise.all([
      readFile(join(root, srcRel)),
      readFile(join(root, dstRel)),
    ]);
    const srcSha = sha256(srcBytes);
    const dstSha = sha256(dstBytes);
    assert.equal(dstSha, srcSha, `Share-host copy drifted: ${srcRel} (${srcSha}) != ${dstRel} (${dstSha})`);
    checkedPairs.push({ source: srcRel, mirror: dstRel, sha256: srcSha });
  }

  return {
    result: 'OK',
    runtimeVersion: buildInputs.runtimeVersion,
    channelSha256: runtimeChannelSha,
    workerSha256: buildInputs.workerSha256,
    collabPinnedBuildId: buildId,
    checkedPairs,
  };
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  try {
    const report = await verifyCollabViewerSync();
    console.log(JSON.stringify(report, null, 2));
  } catch (error) {
    console.error(JSON.stringify({ result: 'FAILED', error: error.message }));
    process.exitCode = 1;
  }
}
