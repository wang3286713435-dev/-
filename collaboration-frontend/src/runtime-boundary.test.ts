import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { extname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

function sourceFiles(directory: string): string[] {
  return readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const path = join(directory, entry.name);
    if (entry.isDirectory()) return sourceFiles(path);
    return ['.ts', '.vue'].includes(extname(entry.name)) ? [path] : [];
  });
}

test('collaboration development server is pinned to the isolated G1C ports', () => {
  const source = readFileSync(new URL('../vite.config.ts', import.meta.url), 'utf8');

  assert.match(source, /http:\/\/127\.0\.0\.1:18081/);
  assert.match(source, /port:\s*15174/);
  assert.match(source, /strictPort:\s*true/);
  assert.doesNotMatch(source, /127\.0\.0\.1:8080/);
});

test('collaboration development proxy preserves the configured browser origin', () => {
  const source = readFileSync(new URL('../vite.config.ts', import.meta.url), 'utf8');

  assert.match(source, /VITE_API_PROXY_TARGET/);
  assert.match(source, /VITE_COLLABORATION_ORIGIN/);
  assert.match(source, /http:\/\/127\.0\.0\.1:15174/);
  assert.match(source, /proxyReq\.setHeader\(['"]Origin['"],\s*collaborationOrigin\)/);
  assert.doesNotMatch(source, /new URL\(apiProxyTarget\)\.origin/);
});

test('visible collaboration copy consistently names the upstream project management platform', () => {
  const retiredName = String.fromCodePoint(0x6570, 0x636e, 0x4e2d, 0x53f0);
  const sources = [
    ...sourceFiles(fileURLToPath(new URL('./', import.meta.url))),
    fileURLToPath(new URL('../README.md', import.meta.url))
  ];

  for (const path of sources) {
    assert.doesNotMatch(readFileSync(path, 'utf8'), new RegExp(retiredName), path);
  }
});

test('production build validates the exact DataHub root and runtime icons remain local', () => {
  const config = readFileSync(new URL('../vite.config.ts', import.meta.url), 'utf8');
  const shell = readFileSync(new URL('./components/WorkspaceShell.vue', import.meta.url), 'utf8');
  const icon = readFileSync(new URL('./components/CollaborationIcon.vue', import.meta.url), 'utf8');
  const license = readFileSync(
    new URL('./assets/icons/lucide/SOURCE_AND_LICENSE.md', import.meta.url),
    'utf8'
  );

  assert.match(config, /mode === ['"]production['"]/);
  assert.match(config, /requireProductionDataHubRoot\(environment\.VITE_DATAHUB_BASE_URL\)/);
  assert.match(shell, /<CollaborationIcon/);
  assert.doesNotMatch(shell + icon, /https?:\/\/|cdn|emoji|@fortawesome|material-icons/i);
  assert.match(license, /ISC License/);
  assert.match(license, /npx better-icons get lucide/);
});

test('the seven local Lucide assets remain linear stroke icons without forced fills', () => {
  const iconDirectory = fileURLToPath(new URL('./assets/icons/lucide/', import.meta.url));
  const svgFiles = readdirSync(iconDirectory)
    .filter((name) => name.endsWith('.svg'))
    .sort();
  const component = readFileSync(
    new URL('./components/CollaborationIcon.vue', import.meta.url),
    'utf8'
  );

  assert.equal(svgFiles.length, 7);
  for (const name of svgFiles) {
    assert.doesNotMatch(
      readFileSync(join(iconDirectory, name), 'utf8'),
      /fill="currentColor"/,
      name
    );
  }
  assert.doesNotMatch(component, /fill="currentColor"/);
});
