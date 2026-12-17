import assert from 'node:assert/strict';
import test from 'node:test';

import { consumeLaunchIdFromHash, normalizeProjectTargetPath } from './launch';

test('consumeLaunchIdFromHash reads one opaque launch id without accepting query parameters', () => {
  const launchId = `${'A'.repeat(41)}-_`;
  assert.deepEqual(consumeLaunchIdFromHash(`#launchId=${encodeURIComponent(launchId)}`), {
    launchId,
    clearedUrl: '/launch'
  });
  assert.deepEqual(consumeLaunchIdFromHash('?launchId=query-value'), {
    launchId: null,
    clearedUrl: '/launch'
  });
  assert.deepEqual(
    consumeLaunchIdFromHash(`#launchId=${launchId}`, '/mobile-launch'),
    {
      launchId,
      clearedUrl: '/mobile-launch'
    }
  );
  assert.deepEqual(
    consumeLaunchIdFromHash(`#launchId=${launchId}`, '/launch', '?launchId=leaked'),
    { launchId: null, clearedUrl: '/launch' }
  );
});

test('normalizeProjectTargetPath keeps navigation inside the exchanged project and defaults to files', () => {
  assert.equal(normalizeProjectTargetPath('/p/503/messages?directTarget=1', 503), '/p/503/messages?directTarget=1');
  assert.equal(normalizeProjectTargetPath('/p/503/overview', 503), '/p/503/files');
  assert.equal(normalizeProjectTargetPath('/p/503/bim?jobId=ready-1', 503), '/p/503/files');
  assert.equal(normalizeProjectTargetPath('/p/504/files', 503), '/p/503/files');
  assert.equal(normalizeProjectTargetPath('//evil.example/p/503/files', 503), '/p/503/files');
});

test('launch compatibility wrapper fails closed for an ambiguous fragment', () => {
  const launchId = 'H'.repeat(43);

  assert.deepEqual(
    consumeLaunchIdFromHash(`#launchId=${launchId}&activationId=${'I'.repeat(43)}`),
    { launchId: null, clearedUrl: '/launch' }
  );
});
