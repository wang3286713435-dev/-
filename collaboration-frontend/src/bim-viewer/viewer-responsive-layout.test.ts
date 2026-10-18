import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const styles = readFileSync(
  new URL('../../../packages/bim-viewer-runtime/src/style.css', import.meta.url),
  'utf8'
);

test('mobile Viewer keeps every horizontal tool label visible in wrapped 44px controls', () => {
  assert.match(styles, /white-space:\s*nowrap/);
  assert.match(styles, /\.tool-group\s*\{[^}]*flex-wrap:\s*wrap/);
  assert.doesNotMatch(styles, /\.tool-group\s*\{[^}]*overflow-x:\s*auto/);
  assert.match(styles, /\.tool-group button\s*\{[^}]*min-height:\s*44px/);
});
