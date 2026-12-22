import test from 'node:test';
import assert from 'node:assert/strict';
import { isBlockedByIntranetOnlyMode } from './intranet-only';

test('intranet-only mode blocks external origins and allows 192.168/localhost origins', () => {
  assert.equal(isBlockedByIntranetOnlyMode('https://collab.zhuoyusmart.top', false), false);
  assert.equal(isBlockedByIntranetOnlyMode('https://collab.zhuoyusmart.top', true), true);
  assert.equal(isBlockedByIntranetOnlyMode('http://192.168.1.22:15174', true), false);
  assert.equal(isBlockedByIntranetOnlyMode('http://localhost:15174', true), false);
  assert.equal(isBlockedByIntranetOnlyMode('http://127.0.0.1:15174', true), false);
  assert.equal(isBlockedByIntranetOnlyMode('https://viewer-preview.zhuoyusmart.top', true, '/public/model-preview'), false);
  assert.equal(isBlockedByIntranetOnlyMode('https://viewer-preview.zhuoyusmart.top', true, '/login'), true);
});
