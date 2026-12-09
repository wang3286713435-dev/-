import test from 'node:test';
import assert from 'node:assert/strict';
import { createPointerTapGuard } from '../src/viewer-touch-guard.mjs';

test('a rotated touch gesture cannot become a synthetic component click', () => {
  const guard = createPointerTapGuard();
  guard.down({ pointerId: 1, clientX: 40, clientY: 40, pointerType: 'touch' });
  guard.move({ pointerId: 1, clientX: 64, clientY: 55 });
  guard.up({ pointerId: 1, clientX: 64, clientY: 55 });
  assert.equal(guard.consumeTap(), false);
});

test('pinch cannot select when the last remaining finger is released', () => {
  const guard = createPointerTapGuard();
  guard.down({ pointerId: 1, clientX: 40, clientY: 40 });
  guard.down({ pointerId: 2, clientX: 80, clientY: 80 });
  guard.up({ pointerId: 2, clientX: 80, clientY: 80 });
  guard.up({ pointerId: 1, clientX: 40, clientY: 40 });
  assert.equal(guard.consumeTap(), false);
  guard.down({ pointerId: 3, clientX: 40, clientY: 40 });
  guard.up({ pointerId: 3, clientX: 40, clientY: 40 });
  assert.equal(guard.consumeTap(), true);
  assert.equal(guard.consumeTap(), false);
});

test('cancelled gesture and long press cannot select; a fresh short tap can', () => {
  let time = 0;
  const guard = createPointerTapGuard({ now: () => time });
  guard.down({ pointerId: 1, clientX: 40, clientY: 40 });
  guard.cancel({ pointerId: 1 });
  assert.equal(guard.consumeTap(), false);
  guard.down({ pointerId: 2, clientX: 40, clientY: 40 });
  time = 600;
  guard.up({ pointerId: 2, clientX: 40, clientY: 40 });
  assert.equal(guard.consumeTap(), false);
  guard.down({ pointerId: 3, clientX: 40, clientY: 40 });
  guard.up({ pointerId: 3, clientX: 41, clientY: 41 });
  assert.equal(guard.consumeTap(), true);
});

test('backgrounding cancels all active pointers and a fresh foreground tap works', () => {
  const guard = createPointerTapGuard();
  guard.down({ pointerId: 1, clientX: 40, clientY: 40 });
  guard.down({ pointerId: 2, clientX: 80, clientY: 80 });
  guard.cancelAll();
  assert.equal(guard.consumeTap(), false);
  guard.down({ pointerId: 3, clientX: 40, clientY: 40 });
  guard.up({ pointerId: 3, clientX: 40, clientY: 40 });
  assert.equal(guard.consumeTap(), true);
});
