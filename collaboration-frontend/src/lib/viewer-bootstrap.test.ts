import assert from 'node:assert/strict';
import test from 'node:test';

import { parsePositiveJobId, validateViewerBootstrapUrls } from './viewer-bootstrap';

test('validateViewerBootstrapUrls accepts only same-origin HTTPS model and engine URLs', () => {
  assert.deepEqual(
    validateViewerBootstrapUrls(
      {
        modelAccessAddress: '/api/collaboration/viewer-assets/handle-1/root.glt',
        engineStaticBase: 'https://collab.zhuoyusmart.top/api/collaboration/viewer-engine'
      },
      'https://collab.zhuoyusmart.top/p/503/bim'
    ),
    {
      modelAccessAddress: 'https://collab.zhuoyusmart.top/api/collaboration/viewer-assets/handle-1/root.glt',
      engineStaticBase: 'https://collab.zhuoyusmart.top/api/collaboration/viewer-engine'
    }
  );

  assert.throws(
    () =>
      validateViewerBootstrapUrls(
        {
          modelAccessAddress: 'https://storage.example.com/private/root.glt',
          engineStaticBase: '/api/collaboration/viewer-engine'
        },
        'https://collab.zhuoyusmart.top/p/503/bim'
      ),
    /同一安全域名/
  );
});

test('parsePositiveJobId accepts only positive safe integer route values', () => {
  assert.equal(parsePositiveJobId('123'), 123);
  assert.equal(parsePositiveJobId(503), 503);
  assert.equal(parsePositiveJobId('1.5'), null);
  assert.equal(parsePositiveJobId('0'), null);
  assert.equal(parsePositiveJobId('12x'), null);
  assert.equal(parsePositiveJobId(['123']), null);
});
