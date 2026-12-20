import assert from 'node:assert/strict';
import test from 'node:test';

import {
  animateAmbientOrbs,
  animateGlassReveal,
  animatePopoverEnter,
  animateRouteCrossLift,
  animateSegmentedPill,
  animateSideSheetEnter,
  animateStaggerReveal,
  bindTactilePress,
  createMotionScope,
  loadGsap,
  prefersReducedMotion
} from './apple-motion';

test('apple-motion is SSR/Node safe when window is undefined', async () => {
  assert.equal(prefersReducedMotion(), true);
  assert.equal(await loadGsap(), null);

  const scope = createMotionScope(() => null);
  scope.run(() => {
    throw new Error('effect must never run in reduced-motion / SSR mode');
  });
  scope.revert();

  const cleanups = [
    animateGlassReveal(null),
    animateStaggerReveal(null, '.card'),
    animateRouteCrossLift(null),
    animatePopoverEnter(null),
    animateSideSheetEnter(null),
    animateSegmentedPill(null, null),
    bindTactilePress(null),
    animateAmbientOrbs(null, '.orb')
  ];
  for (const cleanup of cleanups) {
    assert.equal(typeof cleanup, 'function');
    cleanup();
  }
});

test('animateSegmentedPill positions indicator synchronously in reduced-motion mode', () => {
  const indicator = { style: { transform: '', width: '', opacity: '' } } as unknown as HTMLElement;
  const target = { offsetLeft: 84, offsetWidth: 76 } as unknown as HTMLElement;

  const cleanup = animateSegmentedPill(indicator, target);
  assert.equal(indicator.style.transform, 'translateX(84px)');
  assert.equal(indicator.style.width, '76px');
  assert.equal(indicator.style.opacity, '1');
  cleanup();
});
