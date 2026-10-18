import assert from 'node:assert/strict';
import test from 'node:test';

import {
  buildDataHubCatalogUrl,
  PRODUCTION_DATAHUB_ROOT,
  requireProductionDataHubRoot,
  resolveDataHubRoot
} from './datahub-link';

test('production accepts only the exact credential-free DataHub root', () => {
  assert.equal(
    resolveDataHubRoot(PRODUCTION_DATAHUB_ROOT, 'production'),
    PRODUCTION_DATAHUB_ROOT
  );
  assert.equal(
    buildDataHubCatalogUrl(PRODUCTION_DATAHUB_ROOT, 'production'),
    'https://datahub.zhuoyusmart.top/data-steward/catalog'
  );
  assert.equal(
    resolveDataHubRoot('https://datahub.zhuoyusmart.top', 'production'),
    PRODUCTION_DATAHUB_ROOT
  );
  assert.equal(
    buildDataHubCatalogUrl('https://datahub.zhuoyusmart.top', 'production'),
    'https://datahub.zhuoyusmart.top/data-steward/catalog'
  );
  for (const value of [
    undefined,
    'https://datahub.zhuoyusmart.top/path',
    'https://user:secret@datahub.zhuoyusmart.top/',
    'https://datahub.zhuoyusmart.top/?token=secret',
    'https://datahub.zhuoyusmart.top/#catalog',
    'http://datahub.zhuoyusmart.top/',
    'https://datahub.zhuoyusmart.top.evil.example/',
    'http://127.0.0.1:18080/'
  ]) {
    assert.equal(resolveDataHubRoot(value, 'production'), null);
    assert.equal(buildDataHubCatalogUrl(value, 'production'), null);
    assert.throws(() => requireProductionDataHubRoot(value));
  }
});

test('development additionally accepts only a loopback origin root', () => {
  assert.equal(
    resolveDataHubRoot('http://127.0.0.1:18080/', 'development'),
    'http://127.0.0.1:18080/'
  );
  assert.equal(
    resolveDataHubRoot('http://localhost:5173/', 'development'),
    'http://localhost:5173/'
  );
  assert.equal(
    resolveDataHubRoot('http://192.168.1.8:18080/', 'development'),
    null
  );
  assert.equal(
    resolveDataHubRoot('http://localhost:5173/catalog', 'development'),
    null
  );
});
