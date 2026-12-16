import assert from 'node:assert/strict';
import test from 'node:test';

import {
  animateAmbientOrbs,
  animateAppleEntrance,
  animateGlassCardReveal,
  animateRouteLift,
  attachApplePressFeedback,
  prefersReducedMotion,
  syncAppleTabIndicator
} from '@/modules/core/motion/appleMotion';

test('appleMotion helpers fail safe in non-browser test environments', () => {
  assert.equal(prefersReducedMotion(), true);
  assert.doesNotThrow(() => animateGlassCardReveal(null)());
  assert.doesNotThrow(() => animateAppleEntrance(null, '.card')());
  assert.doesNotThrow(() => animateRouteLift(null)());
  assert.doesNotThrow(() => animateAmbientOrbs(null)());
  assert.doesNotThrow(() => attachApplePressFeedback(null, '.btn')());
  assert.doesNotThrow(() => syncAppleTabIndicator(null, null, null));
});
