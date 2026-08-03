import assert from 'node:assert/strict';
import test from 'node:test';

import {
  FilePreviewSessionCache,
  previewSourceIdentity
} from './filePreviewSessionCache.ts';

test('reuses a preview only for the same immutable file source identity before expiry', () => {
  const disposed: string[] = [];
  const cache = new FilePreviewSessionCache<string, string>(2, value => disposed.push(value));
  const identity = previewSourceIdentity(12, 'sha-12', 2048, '2026-08-04T00:00:00Z');

  cache.set(12, identity, 'preview', 'ticket', 'blob:12', 2_000);

  assert.deepEqual(cache.get(12, identity, 1_000), {
    preview: 'preview',
    ticket: 'ticket',
    objectUrl: 'blob:12'
  });
  assert.equal(cache.get(12, previewSourceIdentity(12, 'sha-new', 2048, '2026-08-04T00:00:00Z'), 1_000), null);
  assert.equal(cache.get(12, identity, 2_001), null);
  assert.deepEqual(disposed, ['blob:12']);
});

test('evicts old object URLs and clears all retained preview resources', () => {
  const disposed: string[] = [];
  const cache = new FilePreviewSessionCache<string, string>(1, value => disposed.push(value));

  cache.set(1, 'one', 'preview-1', 'ticket-1', 'blob:1', 5_000);
  cache.set(2, 'two', 'preview-2', 'ticket-2', 'blob:2', 5_000);
  cache.clear();

  assert.deepEqual(disposed, ['blob:1', 'blob:2']);
});
