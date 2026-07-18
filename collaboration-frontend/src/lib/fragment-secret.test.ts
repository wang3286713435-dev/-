import assert from 'node:assert/strict';
import test from 'node:test';

import {
  consumeActivationFragment,
  consumeFragmentSecret,
  consumeLaunchFragment
} from './fragment-secret';

test('fragment secret reads one launch id and returns a URL that removes it immediately', () => {
  const launchId = 'A'.repeat(43);

  assert.deepEqual(
    consumeFragmentSecret(
      { pathname: '/launch', search: '', hash: `#launchId=${launchId}` },
      'launchId'
    ),
    { secret: launchId, clearedUrl: '/launch' }
  );
});

test('fragment secret rejects activation material when any query string is present', () => {
  const activationId = 'B'.repeat(43);

  assert.deepEqual(
    consumeFragmentSecret(
      {
        pathname: '/activate',
        search: `?activationId=${activationId}`,
        hash: `#activationId=${activationId}`
      },
      'activationId'
    ),
    { secret: null, clearedUrl: '/activate' }
  );
});

test('fragment secret rejects duplicate or additional fragment parameters', () => {
  const launchId = 'C'.repeat(43);
  const base = { pathname: '/launch', search: '' };

  assert.equal(
    consumeFragmentSecret(
      { ...base, hash: `#launchId=${launchId}&launchId=${launchId}` },
      'launchId'
    ).secret,
    null
  );
  assert.equal(
    consumeFragmentSecret(
      { ...base, hash: `#launchId=${launchId}&activationId=${'D'.repeat(43)}` },
      'launchId'
    ).secret,
    null
  );
});

test('fragment secret accepts only a 43-character URL-safe opaque value', () => {
  const base = { pathname: '/activate', search: '' };

  assert.equal(
    consumeFragmentSecret({ ...base, hash: '#activationId=too-short' }, 'activationId').secret,
    null
  );
  assert.equal(
    consumeFragmentSecret(
      { ...base, hash: `#activationId=${encodeURIComponent(`${'E'.repeat(42)}+`)}` },
      'activationId'
    ).secret,
    null
  );
});

test('launch and activation wrappers expose only their own named secret', () => {
  const launchId = 'F'.repeat(43);
  const activationId = 'G'.repeat(43);

  assert.deepEqual(
    consumeLaunchFragment({ pathname: '/launch', search: '', hash: `#launchId=${launchId}` }),
    { launchId, clearedUrl: '/launch' }
  );
  assert.deepEqual(
    consumeActivationFragment({
      pathname: '/activate',
      search: '',
      hash: `#activationId=${activationId}`
    }),
    { activationId, clearedUrl: '/activate' }
  );
});
