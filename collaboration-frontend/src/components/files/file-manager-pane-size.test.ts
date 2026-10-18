import assert from 'node:assert/strict';
import test from 'node:test';

import {
  DEFAULT_DIRECTORY_PANE_WIDTH,
  clampDirectoryPaneWidth
} from './file-manager-pane-size';

test('directory pane width follows the shared 320px default and clamps to 240-640px plus 45 percent', () => {
  assert.equal(DEFAULT_DIRECTORY_PANE_WIDTH, 320);
  assert.equal(clampDirectoryPaneWidth(100, 1600), 240);
  assert.equal(clampDirectoryPaneWidth(900, 1600), 640);
  assert.equal(clampDirectoryPaneWidth(500, 1000), 450);
  assert.equal(clampDirectoryPaneWidth(360, 1200), 360);
});
