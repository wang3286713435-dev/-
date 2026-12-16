import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { copyFile, mkdir, readFile, readdir, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

const shareHostDir = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(shareHostDir, '../../../..');
const runtimeScriptsDir = join(repoRoot, 'packages/bim-viewer-runtime/scripts');
const { buildSharedViewer } = await import(join(runtimeScriptsDir, 'build-shared.mjs'));

const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

function escapeHtmlAttr(value) {
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('"', '&quot;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;');
}

function escapeHtmlText(value) {
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;');
}

function parseArgs(argv) {
  const opts = {
    outDir: null,
    mode: 'federation',
    title: '模型预览',
    projectId: '2026120901',
    shareId: null,
    codePublicPrefix: null,
    hostPublicPrefix: null,
    codeDiskDir: null,
    geometryUnitJson: null,
    reviewEnabled: true,
    systemOverlay: false,
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--out-dir') opts.outDir = resolve(argv[++i] ?? '');
    else if (arg === '--mode') opts.mode = argv[++i] ?? '';
    else if (arg === '--title') opts.title = argv[++i] ?? '';
    else if (arg === '--project-id') opts.projectId = argv[++i] ?? '';
    else if (arg === '--share-id') opts.shareId = argv[++i] ?? '';
    else if (arg === '--code-public-prefix') opts.codePublicPrefix = argv[++i] ?? '';
    else if (arg === '--host-public-prefix') opts.hostPublicPrefix = argv[++i] ?? '';
    else if (arg === '--code-disk-dir') opts.codeDiskDir = argv[++i] ?? '';
    else if (arg === '--geometry-unit') opts.geometryUnitJson = argv[++i] ?? '';
    else if (arg === '--no-review') opts.reviewEnabled = false;
    else if (arg === '--system-overlay') opts.systemOverlay = true;
    else throw new Error(`Unknown argument: ${arg}`);
  }
  if (!opts.outDir) throw new Error('--out-dir is required');
  if (!['single', 'federation'].includes(opts.mode)) throw new Error('--mode must be single or federation');
  if (!/^\d+$/.test(opts.projectId)) throw new Error('--project-id must be numeric');
  return opts;
}

async function listFiles(dir, prefix = '') {
  const result = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
    if (entry.isDirectory()) {
      result.push(...await listFiles(join(dir, entry.name), rel));
    } else if (entry.isFile()) {
      result.push(rel);
    }
  }
  return result.sort();
}

function mimeForNginx(relPath) {
  if (relPath.endsWith('.css')) return 'text/css';
  if (relPath.endsWith('.js') || relPath.endsWith('.mjs')) return 'application/javascript';
  return 'application/octet-stream';
}

export async function buildShareHost(opts) {
  if (existsSync(opts.outDir)) {
    throw new Error(`Immutable output directory already exists: ${opts.outDir}`);
  }
  const coreStageDir = join(opts.outDir, '_core-stage');
  const sharedReceiptPath = join(opts.outDir, 'shared-static-digests.json');
  const sharedReceipt = await buildSharedViewer({ outDir: coreStageDir, receiptPath: sharedReceiptPath });
  const treeSha = sharedReceipt.treeSha256;

  // Materialize immutable pre-gzipped code directory under code/<treeSha>/
  const codeDir = join(opts.outDir, 'code', treeSha);
  const codeFiles = await listFiles(coreStageDir);
  const codeManifest = [];
  for (const rel of codeFiles) {
    const src = join(coreStageDir, rel);
    const dst = join(codeDir, rel);
    await mkdir(dirname(dst), { recursive: true });
    const raw = await readFile(src);
    await writeFile(dst, raw);
    const gz = gzipSync(raw, { level: 9 });
    await writeFile(`${dst}.gz`, gz);
    codeManifest.push({
      path: rel,
      sizeBytes: raw.length,
      wireBytes: gz.length,
      sha256: sha256(raw),
    });
  }

  const codeBase = opts.codePublicPrefix
    ? `${opts.codePublicPrefix.replace(/\/$/, '')}/${treeSha}`
    : (opts.shareId ? `/p/${opts.shareId}/_code/${treeSha}` : `./_code/${treeSha}`);

  const viewerDir = join(opts.outDir, 'viewer');
  const viewerAssetsDir = join(viewerDir, 'assets');
  await mkdir(viewerAssetsDir, { recursive: true });

  // Also keep a copy of core assets inside viewer/_code/<treeSha> if local-only fallback is desired,
  // and copy fragments-worker.mjs to viewer/fragments-worker.mjs for origin allowlist compatibility.
  await copyFile(join(codeDir, 'fragments-worker.mjs'), join(viewerDir, 'fragments-worker.mjs'));

  const frontendAssetsDir = join(shareHostDir, 'frontend/assets');
  const frontendAssetFiles = await listFiles(frontendAssetsDir);
  const hostFilesData = await Promise.all(frontendAssetFiles.map(async (rel) => {
    const src = join(frontendAssetsDir, rel);
    await copyFile(src, join(viewerAssetsDir, rel));
    const raw = await readFile(src);
    return { rel, raw, gz: gzipSync(raw, { level: 9 }), sha256: sha256(raw) };
  }));
  const hostTreeSha = sha256(hostFilesData.map((item) => `${item.rel}\0${item.sha256}\n`).join(''));
  const hostDir = join(opts.outDir, 'host', hostTreeSha);
  const hostManifest = [];
  for (const item of hostFilesData) {
    const dst = join(hostDir, item.rel);
    await mkdir(dirname(dst), { recursive: true });
    await writeFile(dst, item.raw);
    await writeFile(`${dst}.gz`, item.gz);
    hostManifest.push({
      path: item.rel,
      sizeBytes: item.raw.length,
      wireBytes: item.gz.length,
      sha256: item.sha256,
    });
  }
  const hostBase = opts.hostPublicPrefix
    ? `${opts.hostPublicPrefix.replace(/\/$/, '')}/${hostTreeSha}`
    : (opts.shareId ? `/p/${opts.shareId}/_host/${hostTreeSha}` : './assets');

  let html = await readFile(join(shareHostDir, 'frontend/index.html'), 'utf8');
  const geometryAttr = opts.geometryUnitJson
    ? ` data-geometry-unit="${escapeHtmlAttr(opts.geometryUnitJson)}"`
    : '';
  html = html
    .replaceAll('__VIEWER_MODE__', escapeHtmlAttr(opts.mode))
    .replaceAll('__REVIEW_PROJECT_ID__', escapeHtmlAttr(opts.projectId))
    .replaceAll('__REVIEW_ENABLED__', opts.reviewEnabled === false ? 'false' : 'true')
    .replaceAll('__SYSTEM_OVERLAY__', opts.systemOverlay === true ? 'true' : 'false')
    .replaceAll('__GEOMETRY_UNIT_ATTR__', geometryAttr)
    .replaceAll('__CODE_BASE__', escapeHtmlAttr(codeBase))
    .replaceAll('__HOST_BASE__', escapeHtmlAttr(hostBase))
    .replaceAll('__CORE_CSS__', escapeHtmlAttr(sharedReceipt.entry.stylesheet))
    .replaceAll('__TITLE__', escapeHtmlText(opts.title));
  await writeFile(join(viewerDir, 'index.html'), html, 'utf8');

  // Generate Nginx static-locations.conf for _code/<treeSha>/ and _host/<hostTreeSha>/
  const nginxPublicBase = opts.shareId ? `/p/${opts.shareId}/_code/${treeSha}` : `/_code/${treeSha}`;
  const diskRoot = opts.codeDiskDir
    ? `${opts.codeDiskDir.replace(/\/$/, '')}/${treeSha}`
    : `/var/www/zhuoyu-viewer-code/${opts.shareId || 'share'}/${treeSha}`;
  const nginxHostBase = opts.shareId ? `/p/${opts.shareId}/_host/${hostTreeSha}` : `/_host/${hostTreeSha}`;
  const hostDiskRoot = opts.codeDiskDir
    ? `${opts.codeDiskDir.replace(/\/$/, '')}/host/${hostTreeSha}`
    : `/var/www/zhuoyu-viewer-code/${opts.shareId || 'share'}/host/${hostTreeSha}`;
  const locationBlock = (publicUrl, filePath, rel) => [
    `location = ${publicUrl} {`,
    `  alias ${filePath};`,
    `  access_log off;`,
    `  types { }`,
    `  default_type ${mimeForNginx(rel)};`,
    `  gzip_static on;`,
    `  gzip_vary on;`,
    `  add_header Cache-Control "public, max-age=31536000, immutable" always;`,
    `  add_header X-Content-Type-Options nosniff always;`,
    `}`,
  ].join('\n');
  const nginxConfLines = [
    ...codeFiles.map((rel) => locationBlock(`${nginxPublicBase}/${rel}`, `${diskRoot}/${rel}`, rel)),
    ...frontendAssetFiles.map((rel) => locationBlock(`${nginxHostBase}/${rel}`, `${hostDiskRoot}/${rel}`, rel)),
  ];
  await writeFile(join(opts.outDir, 'static-locations.conf'), `${nginxConfLines.join('\n')}\n`, 'utf8');

  // Record all viewer files + code files in share-host-receipt.json
  const viewerFiles = await listFiles(viewerDir);
  const viewerInventory = await Promise.all(viewerFiles.map(async (rel) => {
    const bytes = await readFile(join(viewerDir, rel));
    return { path: rel, sizeBytes: bytes.length, sha256: sha256(bytes) };
  }));

  const receipt = {
    schemaVersion: 'share-host-build/1',
    mode: opts.mode,
    projectId: opts.projectId,
    shareId: opts.shareId,
    title: opts.title,
    codeBase,
    hostBase,
    coreBuildId: sharedReceipt.buildId,
    coreTreeSha256: treeSha,
    hostTreeSha256: hostTreeSha,
    workerSha256: sharedReceipt.workerSha256,
    coreAssets: codeManifest,
    hostAssets: hostManifest,
    viewerFiles: viewerInventory,
  };
  const receiptPath = join(opts.outDir, 'share-host-receipt.json');
  await writeFile(receiptPath, `${JSON.stringify(receipt, null, 2)}\n`, 'utf8');
  return receipt;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const opts = parseArgs(process.argv.slice(2));
  const receipt = await buildShareHost(opts);
  console.log(JSON.stringify({
    result: 'BUILT',
    coreBuildId: receipt.coreBuildId,
    coreTreeSha256: receipt.coreTreeSha256,
    hostTreeSha256: receipt.hostTreeSha256,
    viewerFileCount: receipt.viewerFiles.length,
    coreAssetCount: receipt.coreAssets.length,
    hostAssetCount: receipt.hostAssets.length,
  }));
}
