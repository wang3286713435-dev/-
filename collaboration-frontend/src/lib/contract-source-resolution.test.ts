import assert from 'node:assert/strict';
import { realpathSync } from 'node:fs';
import { dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import ts from 'typescript';
import { resolveConfig } from 'vite';

const importer = fileURLToPath(import.meta.url);
const sourceIndex = realpathSync(fileURLToPath(new URL('../../../packages/platform-contracts/src/index.ts', import.meta.url)));

test('TypeScript resolves the platform contract root to the current repository source, not an installed file snapshot', () => {
  const configPath = fileURLToPath(new URL('../../tsconfig.json', import.meta.url));
  const config = ts.readConfigFile(configPath, ts.sys.readFile);
  assert.equal(config.error, undefined);
  const parsed = ts.parseJsonConfigFileContent(config.config, ts.sys, dirname(configPath));
  assert.deepEqual(parsed.errors, []);
  const result = ts.resolveModuleName('@zhuoyu/platform-contracts', importer, parsed.options, ts.sys).resolvedModule;
  assert.ok(result, 'the contract package must resolve');
  assert.equal(realpathSync(result.resolvedFileName), sourceIndex);
});

test('Vite resolves the same exact contract root to repository source without building the application', async () => {
  const config = await resolveConfig({
    configFile: fileURLToPath(new URL('../../vite.config.ts', import.meta.url)),
    logLevel: 'silent'
  }, 'build', 'test');
  const resolved = await config.createResolver()('@zhuoyu/platform-contracts', importer);
  assert.ok(resolved, 'the contract package must resolve in the application bundler');
  assert.equal(realpathSync(resolved), sourceIndex);
});
