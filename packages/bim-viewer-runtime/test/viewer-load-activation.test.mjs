import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import test from 'node:test';
import vm from 'node:vm';

const source = await readFile(new URL('../src/main.js', import.meta.url), 'utf8');
const retry = source.slice(source.indexOf('function retryViewerLoad()'), source.indexOf("on(document.querySelector('#retry'), 'click', retryViewerLoad);"));

test('reopening a lost graphics context works during initialization while another in-place load is blocked', () => {
  let reloaded = 0;
  let started = 0;
  const context = vm.createContext({
    loadRecoveryAction: 'reload', initializing: true, viewerDisposed: false,
    window: {location: {reload: () => { reloaded++; }}},
    graphicsRecovery: {reset: () => true}, start: () => { started++; },
  });
  vm.runInContext(retry, context);
  assert.equal(context.retryViewerLoad(), true);
  assert.equal(reloaded, 1);
  context.loadRecoveryAction = 'retry';
  assert.equal(context.retryViewerLoad(), false);
  assert.equal(started, 0);
  context.initializing = false;
  assert.equal(context.retryViewerLoad(), true);
  assert.equal(started, 1);
});
