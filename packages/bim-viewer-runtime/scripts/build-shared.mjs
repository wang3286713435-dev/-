import { existsSync } from 'node:fs';
import { lstat, mkdir, readFile, readdir, writeFile } from 'node:fs/promises';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { channel, describeSharedBuild, entry, sha256, worker } from './build-manifest.mjs';

const scriptsDir = dirname(fileURLToPath(import.meta.url));
const runtime = resolve(scriptsDir, '..');
const repoRoot = resolve(runtime, '../..');

const WORKER_SHA256 = 'b943c3bfd31793b9fdac0a2eca94176447d44624173b51c60bcb45834e62050b';
const API_ORIGINS = Object.freeze({
  collaboration: 'https://collab.zhuoyusmart.top',
  dataHub: 'https://datahub.zhuoyusmart.top',
  mobile: 'https://datahub.zhuoyusmart.top',
});
const TRUSTED_EMPLOYEE_PARENTS = [API_ORIGINS.collaboration, API_ORIGINS.dataHub];

function resolveFirst(candidates, label) {
  for (const candidate of candidates) {
    if (existsSync(candidate)) return candidate;
  }
  throw new Error(`Missing required build dependency (${label}): checked ${candidates.join(', ')}`);
}

function resolveDependencies() {
  const deps = resolveFirst([
    join(runtime, 'node_modules'),
    '/Users/vc/.codex/worktrees/a31f/数字化交付平台/packages/bim-viewer-runtime/node_modules',
  ], 'runtime node_modules');
  const viteNodeModules = resolveFirst([
    join(repoRoot, 'workers/bim-fragments-worker/viewer-preview/node_modules/vite/dist/node/index.js'),
    '/Users/vc/.codex/worktrees/a31f/数字化交付平台/workers/bim-fragments-worker/viewer-preview/node_modules/vite/dist/node/index.js',
  ], 'vite');
  return {
    deps,
    vite: viteNodeModules,
    workerFile: join(deps, '@thatopen/fragments/dist/Worker/worker.mjs'),
    three: join(deps, 'three/build/three.module.js'),
    fragments: join(deps, '@thatopen/fragments/dist/index.mjs'),
    channelFile: join(runtime, 'src/viewer-bootstrap-channel.mjs'),
  };
}

async function readTree(folder, prefix = '') {
  const files = new Map();
  for (const file of await readdir(folder, { withFileTypes: true })) {
    const key = prefix + file.name;
    if (file.isDirectory()) {
      for (const [name, bytes] of await readTree(join(folder, file.name), `${key}/`)) files.set(name, bytes);
    } else if (file.isFile()) {
      files.set(key, await readFile(join(folder, file.name)));
    } else {
      throw new Error(`Unexpected Viewer tree item: ${key}`);
    }
  }
  return files;
}

async function requireAbsent(path) {
  try { await lstat(path); } catch (error) { if (error.code === 'ENOENT') return; throw error; }
  throw new Error(`An immutable Viewer output already exists: ${path}`);
}

function parseArgs(argv) {
  let outDir = null;
  let receiptPath = null;
  let checkInputs = false;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--check-inputs') checkInputs = true;
    else if (arg === '--out-dir') {
      outDir = resolve(argv[++i] ?? '');
    } else if (arg === '--receipt') {
      receiptPath = resolve(argv[++i] ?? '');
    } else {
      throw new Error('Usage: node build-shared.mjs [--check-inputs] [--out-dir <dir>] [--receipt <file>]');
    }
  }
  if (!outDir) outDir = join(runtime, 'dist/shared');
  if (!receiptPath) receiptPath = join(dirname(outDir), 'static-digests.json');
  return { checkInputs, outDir, receiptPath };
}

function buildViteConfig(paths, outDir, workerBytes, channelBytes, entryBytes) {
  return {
    root: scriptsDir,
    base: './',
    configFile: false,
    envFile: false,
    envPrefix: [],
    publicDir: false,
    mode: 'production',
    define: {
      'import.meta.env.VITE_BIM_VIEWER_PARENT_ORIGINS': JSON.stringify(TRUSTED_EMPLOYEE_PARENTS.join(',')),
      'import.meta.env.VITE_COLLABORATION_BASE_URL': JSON.stringify(API_ORIGINS.collaboration),
      'import.meta.env.VITE_DATAHUB_BASE_URL': JSON.stringify(API_ORIGINS.dataHub),
      'import.meta.env.VITE_MOBILE_API_BASE_URL': JSON.stringify(API_ORIGINS.mobile),
    },
    resolve: {
      alias: [
        { find: /^three$/, replacement: paths.three },
        { find: /^three\/(.*)$/, replacement: `${join(paths.deps, 'three')}/$1` },
        { find: /^@thatopen\/fragments$/, replacement: paths.fragments },
      ],
    },
    plugins: [{
      name: 'shared-viewer-pinned-dependencies',
      generateBundle() {
        this.emitFile({ type: 'asset', fileName: entry, source: entryBytes });
        this.emitFile({ type: 'asset', fileName: worker, source: workerBytes });
        this.emitFile({ type: 'asset', fileName: channel, source: channelBytes });
      },
    }],
    build: {
      target: 'es2022',
      outDir,
      emptyOutDir: false,
      cssCodeSplit: false,
      sourcemap: false,
      rollupOptions: {
        input: join(scriptsDir, 'viewer-engine.mjs'),
        preserveEntrySignatures: 'strict',
        output: {
          entryFileNames: 'viewer-engine.mjs',
          chunkFileNames: 'assets/[name]-[hash].mjs',
          assetFileNames: 'assets/[name]-[hash][extname]',
        },
      },
    },
  };
}

export async function buildSharedViewer({ outDir, receiptPath, checkInputs = false } = {}) {
  const paths = resolveDependencies();
  const [pkgBytes, workerBytes, channelBytes, entryBytes] = await Promise.all([
    readFile(join(runtime, 'package.json')),
    readFile(paths.workerFile),
    readFile(paths.channelFile),
    readFile(join(scriptsDir, entry)),
  ]);
  const pkg = JSON.parse(pkgBytes.toString('utf8'));
  if (sha256(workerBytes) !== WORKER_SHA256) {
    throw new Error(`Fragments worker digest mismatch: expected ${WORKER_SHA256}, got ${sha256(workerBytes)}`);
  }
  if (checkInputs) {
    return {
      runtimeVersion: pkg.version,
      workerSha256: WORKER_SHA256,
      channelSha256: sha256(channelBytes),
    };
  }
  await requireAbsent(outDir);
  await requireAbsent(receiptPath);
  await mkdir(dirname(outDir), { recursive: true });
  await mkdir(dirname(receiptPath), { recursive: true });

  process.env.NODE_ENV = 'production';
  const { build } = await import(pathToFileURL(paths.vite).href);
  await build(buildViteConfig(paths, outDir, workerBytes, channelBytes, entryBytes));

  const files = await readTree(outDir);
  const receipt = describeSharedBuild(files, pkg.version);
  if (!workerBytes.equals(files.get(worker)) || !channelBytes.equals(files.get(channel))) {
    throw new Error('Built Viewer does not contain the pinned Worker and channel bytes');
  }
  const moduleText = files.get(entry).toString('utf8');
  if (!entryBytes.equals(files.get(entry)) || !files.has('viewer-engine.mjs')
    || !moduleText.includes("from './viewer-engine.mjs'") || !moduleText.includes('mountUnifiedViewer')
    || !/workerPath:\s*new URL\([^)]*import\.meta\.url\)\.href/.test(moduleText)) {
    throw new Error('Built Viewer does not expose its shared entry and relative Worker binding');
  }
  const result = {
    ...receipt,
    status: 'LOCAL_UNIFIED_SHARED_BUILD',
    workerSha256: WORKER_SHA256,
    environment: { nodeVersion: process.version },
    apiOrigins: API_ORIGINS,
    trustedEmployeeParents: TRUSTED_EMPLOYEE_PARENTS,
  };
  await writeFile(receiptPath, `${JSON.stringify(result, null, 2)}\n`, { flag: 'wx', mode: 0o600 });
  return { ...result, outDir, receiptPath };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const opts = parseArgs(process.argv.slice(2));
  const res = await buildSharedViewer(opts);
  console.log(JSON.stringify(res));
}
