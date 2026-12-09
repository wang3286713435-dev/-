import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

test('public mount sections support strict discriminated readonly TypeScript consumption',()=>{
  // Use the existing pinned preview compiler; never install a test dependency.
  const previewRequire=createRequire(new URL('../../../workers/bim-fragments-worker/viewer-preview/package.json',import.meta.url));
  const compiler=previewRequire.resolve('typescript/lib/tsc.js');
  const project=fileURLToPath(new URL('./fixtures/viewer-section-consumer.tsconfig.json',import.meta.url));
  const result=spawnSync(process.execPath,[compiler,'--project',project],{encoding:'utf8',timeout:30000});
  assert.equal(result.status,0,[result.stdout,result.stderr,result.error?.message].filter(Boolean).join('\n'));
});
