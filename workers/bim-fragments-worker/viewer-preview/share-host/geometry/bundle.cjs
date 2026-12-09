const path = require('node:path');
const { existsSync } = require('node:fs');
const { createRequire } = require('node:module');

const geomDir = __dirname;
const repoRoot = path.resolve(geomDir, '../../../../..');
const vpRoot = path.join(repoRoot, 'workers/bim-fragments-worker/viewer-preview');
const a31fVpRoot = '/Users/vc/.codex/worktrees/a31f/数字化交付平台/workers/bim-fragments-worker/viewer-preview';
const depsVpRoot = existsSync(path.join(vpRoot, 'node_modules')) ? vpRoot : a31fVpRoot;

const esbuildPath = path.join(depsVpRoot, 'node_modules/.pnpm/esbuild@0.28.2/node_modules/esbuild');
const esbuild = require(esbuildPath);
const workerRequire = createRequire(path.join(depsVpRoot, 'package.json'));
const sdkRequire = createRequire(workerRequire.resolve('@thatopen/fragments'));

const outFile = process.argv[2] ? path.resolve(process.argv[2]) : path.join(geomDir, 'derive-branch.cjs');

esbuild.buildSync({
  entryPoints: [path.join(geomDir, 'cli-src.cjs')],
  platform: 'node',
  target: 'node22',
  format: 'cjs',
  bundle: true,
  minify: true,
  outfile: outFile,
  legalComments: 'eof',
  alias: {
    '@local/viewpoint': path.join(repoRoot, 'packages/bim-viewer-runtime/src/viewer-viewpoint-state.mjs'),
    '@local/preview': path.join(repoRoot, 'workers/bim-fragments-worker/src/surface-preview.ts'),
    '@thatopen/fragments': workerRequire.resolve('@thatopen/fragments'),
    'flatbuffers': sdkRequire.resolve('flatbuffers'),
  },
});

console.log(JSON.stringify({ result: 'BUNDLED', outFile }));
