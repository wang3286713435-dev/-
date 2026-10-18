import assert from 'node:assert/strict';
import test from 'node:test';

import { projectSidebarMode } from './projectSidebarMode.ts';

test('uses the off-canvas desktop sidebar inside a project workspace', () => {
  assert.equal(projectSidebarMode(503), 'OFF_CANVAS');
});

test('keeps the desktop sidebar expanded on platform-level pages', () => {
  assert.equal(projectSidebarMode(null), 'STATIC');
});
