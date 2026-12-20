import { createHash } from 'node:crypto';
import { mkdir, mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { buildSharedViewer } from './build-shared.mjs';

const WORKER_SHA256 = 'b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b';
const CHANNEL_SHA256 = '42e8761fe73ce98c5900c708c855d964c5ee331a0282c75550bc4e6e3cb8f462';
const COLLAB_ORIGIN = 'https://collab.zhuoyusmart.top';
const VIEWER_ORIGIN = 'https://viewer.zhuoyusmart.top';
const HOST_ENTRY = 'collab-employee-entry.mjs';
const HTML = 'bim-viewer.html';
const assetPath = /^(?:assets\/)?[A-Za-z0-9][A-Za-z0-9._-]*\.(?:m?js|css)$/;
const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');
const integrity = (bytes) => `sha256-${createHash('sha256').update(bytes).digest('base64')}`;
const sketch = ([path, bytes]) => ({ path, sizeBytes: bytes.length, sha256: sha256(bytes) });
const treeDigest = (assets) => sha256(JSON.stringify(
  assets.map(({ path, sizeBytes, sha256: digest }) => [path, sizeBytes, digest]),
));
const CSP = [
  "default-src 'none'",
  "script-src 'self'",
  "style-src 'self' 'unsafe-inline'",
  "font-src 'self'",
  "img-src 'self' data: blob:",
  `connect-src 'self' ${COLLAB_ORIGIN}`,
  "worker-src 'self' blob:",
  "object-src 'none'",
  "base-uri 'none'",
  "form-action 'none'",
  "frame-src 'none'",
];

async function listDist(root) {
  const paths = [];
  const walk = async (dir, prefix = '') => {
    for (const item of await readdir(dir, { withFileTypes: true })) {
      const path = prefix + item.name;
      if (item.isDirectory() && path === 'assets') await walk(join(dir, item.name), 'assets/');
      else if (item.isFile() && assetPath.test(path)) paths.push(path);
      else throw new Error('COMMON_VIEWER_UNEXPECTED_ASSET');
    }
  };
  await walk(root);
  return paths.sort();
}

/** Package an immutable SRI+CSP Collab employee-viewer receiver directly from unified shared Viewer sources. */
export async function packageCollabViewerReceiver({ sharedDir = null, receiptPath = null, outputParent }) {
  if (!outputParent) throw new Error('outputParent is required');
  if (Boolean(sharedDir) !== Boolean(receiptPath)) {
    throw new Error('Provide both sharedDir and receiptPath, or omit both to build from runtime sources');
  }
  const resolvedParent = resolve(outputParent);
  await mkdir(resolvedParent, { recursive: true });

  let stageDir = null;
  let distDir = sharedDir ? resolve(sharedDir) : null;
  let resolvedReceiptPath = receiptPath ? resolve(receiptPath) : null;
  try {
    if (!distDir) {
      stageDir = await mkdtemp(join(resolvedParent, '.shared-stage-'));
      distDir = join(stageDir, 'dist');
      resolvedReceiptPath = join(stageDir, 'static-digests.json');
      await buildSharedViewer({ outDir: distDir, receiptPath: resolvedReceiptPath });
    }

    const receiptBytes = await readFile(resolvedReceiptPath);
    const sharedReceiptSha256 = sha256(receiptBytes);
    const pin = JSON.parse(receiptBytes.toString('utf8'));
    const { entry, buildId } = pin;
    if (pin.schemaVersion !== 'unified-viewer-build/1'
      || !['LOCAL_UNIFIED_SHARED_BUILD', 'LOCAL_SHARED_CANDIDATE'].includes(pin.status)
      || !Array.isArray(pin.trustedEmployeeParents)
      || !pin.trustedEmployeeParents.includes(COLLAB_ORIGIN)
      || pin.apiOrigins?.collaboration !== COLLAB_ORIGIN
      || entry?.module !== 'viewer-core.mjs'
      || entry?.fragmentsWorker !== 'fragments-worker.mjs'
      || entry?.bootstrapChannel !== 'bootstrap-channel.mjs'
      || !assetPath.test(entry?.stylesheet ?? '')
      || !Array.isArray(pin.assets)
      || pin.assets.length !== 11) {
      throw new Error('COMMON_VIEWER_CONTRACT_MISMATCH');
    }

    const paths = await listDist(distDir);
    if (paths.length !== pin.assets.length || paths.some((path, index) => path !== pin.assets[index].path)) {
      throw new Error('COMMON_VIEWER_TREE_MISMATCH');
    }

    const files = new Map();
    for (const record of pin.assets) {
      const bytes = await readFile(join(distDir, record.path));
      if (bytes.length !== record.sizeBytes || sha256(bytes) !== record.sha256) {
        throw new Error(`COMMON_VIEWER_ASSET_MISMATCH: ${record.path}`);
      }
      files.set(record.path, bytes);
    }

    const measured = treeDigest([...files].map(sketch));
    if (measured !== pin.treeSha256
      || buildId !== `viewer-${pin.runtimeVersion}-${measured.slice(0, 16)}`
      || !Object.values(entry).every((path) => files.has(path))
      || sha256(files.get(entry.fragmentsWorker)) !== WORKER_SHA256
      || sha256(files.get(entry.bootstrapChannel)) !== CHANNEL_SHA256) {
      throw new Error('COMMON_VIEWER_TREE_MISMATCH');
    }

    const host = Buffer.from([
      "import { mountUnifiedViewer } from './viewer-core.mjs';",
      'try {',
      '  mountUnifiedViewer({',
      "    mode: 'session',",
      '    employeeTreeDiagnostics: true,',
      '    employeeSingleModelPropertiesDeadline: true,',
      '    employeeFederatedPropertiesDeadline: true,',
      '  });',
      '} catch {',
      "  const message = document.createElement('p');",
      "  message.setAttribute('role', 'alert');",
      "  message.textContent = '模型预览暂时无法启动，请刷新后重试。';",
      "  document.querySelector('#app')?.replaceChildren(message);",
      '}',
      '',
    ].join('\n'));
    const html = Buffer.from([
      '<!doctype html>',
      `<html lang="zh-CN" data-viewer-build="${buildId}">`,
      '<head>',
      '<meta charset="utf-8">',
      '<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">',
      '<meta name="referrer" content="no-referrer">',
      '<meta name="robots" content="noindex, nofollow">',
      `<meta http-equiv="Content-Security-Policy" content="${CSP.join('; ')}">`,
      '<title>模型预览</title>',
      `<link rel="stylesheet" crossorigin="anonymous" href="./${entry.stylesheet}" integrity="${integrity(files.get(entry.stylesheet))}">`,
      `<script type="module" crossorigin="anonymous" src="./${HOST_ENTRY}" integrity="${integrity(host)}"></script>`,
      '</head>',
      '<body><div id="app"></div></body>',
      '</html>',
      '',
    ].join('\n'));
    files.set(HTML, html);
    files.set(HOST_ENTRY, host);

    const outputDir = join(resolvedParent, buildId);
    await mkdir(outputDir, { mode: 0o700 });
    await mkdir(join(outputDir, 'assets'), { mode: 0o700 });
    for (const [path, bytes] of files) {
      await writeFile(join(outputDir, path), bytes, { flag: 'wx', mode: 0o600 });
    }
    const staticReceiverAssets = [...files.keys()].sort().map((path) => sketch([path, files.get(path)]));
    const receipt = {
      status: 'LOCAL_CANDIDATE_NOT_DEPLOYED',
      scope: 'COLLAB_UNIFIED_VIEWER_RECEIVER',
      buildId,
      outputDir,
      plannedFrameUrl: `${VIEWER_ORIGIN}/employee-viewer/${buildId}/${HTML}`,
      expectedParent: COLLAB_ORIGIN,
      requiredHeaders: {
        'Content-Security-Policy': [...CSP, `frame-ancestors ${COLLAB_ORIGIN}`].join('; '),
        'Referrer-Policy': 'no-referrer',
        'X-Content-Type-Options': 'nosniff',
      },
      requiredMime: { '.html': 'text/html', '.mjs': 'text/javascript', '.js': 'text/javascript', '.css': 'text/css' },
      sharedReceiptSha256,
      sharedTreeSha256: measured,
      staticReceiverTreeSha256: treeDigest(staticReceiverAssets),
      staticReceiverAssets,
    };
    const receiptFile = join(dirname(outputDir), `${buildId}.collab-receiver.json`);
    const receiptJsonBytes = Buffer.from(`${JSON.stringify(receipt, null, 2)}\n`, 'utf8');
    await writeFile(receiptFile, receiptJsonBytes, { flag: 'wx', mode: 0o600 });
    const receiptSha256 = sha256(receiptJsonBytes);

    return {
      receipt,
      receiptFile,
      receiptSha256,
      releaseInput: {
        buildId,
        frameUrl: receipt.plannedFrameUrl,
        receiverReceiptSha256: receiptSha256,
        receiverTreeSha256: receipt.staticReceiverTreeSha256,
        channelSha256: CHANNEL_SHA256,
      },
    };
  } finally {
    if (stageDir) {
      await rm(stageDir, { recursive: true, force: true });
    }
  }
}

function parseCliArgs(argv) {
  let sharedDir = null;
  let receiptPath = null;
  let outputParent = null;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--out-parent') outputParent = argv[++i] ?? null;
    else if (arg === '--shared-dir') sharedDir = argv[++i] ?? null;
    else if (arg === '--receipt') receiptPath = argv[++i] ?? null;
    else throw new Error('Usage: node package-collab-receiver.mjs --out-parent <dir> [--shared-dir <dir> --receipt <file>]');
  }
  if (!outputParent) {
    throw new Error('Usage: node package-collab-receiver.mjs --out-parent <dir> [--shared-dir <dir> --receipt <file>]');
  }
  return { sharedDir, receiptPath, outputParent };
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const opts = parseCliArgs(process.argv.slice(2));
  const packaged = await packageCollabViewerReceiver(opts);
  console.log(JSON.stringify({
    result: 'PACKAGED',
    buildId: packaged.receipt.buildId,
    outputDir: packaged.receipt.outputDir,
    receiptFile: packaged.receiptFile,
    ...packaged.releaseInput,
  }));
}
