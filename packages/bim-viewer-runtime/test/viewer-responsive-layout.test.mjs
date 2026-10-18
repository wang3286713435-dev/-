import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const styles = await readFile(
  new URL('../src/style.css', import.meta.url),
  'utf8'
);

test('narrow Viewer toolbar wraps every command instead of clipping commands', () => {
  const narrowLayout = styles.match(/@media \(max-width: 900px\) \{([\s\S]*?)\n\}/)?.[1] ?? '';

  assert.match(narrowLayout, /\.toolbar\s*\{[^}]*overflow:\s*visible/);
  assert.match(narrowLayout, /\.tool-group\s*\{[^}]*flex-wrap:\s*wrap/);
  assert.doesNotMatch(narrowLayout, /\.tool-group\s*\{[^}]*overflow-x:\s*auto/);
});
