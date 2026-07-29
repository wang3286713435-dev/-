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
