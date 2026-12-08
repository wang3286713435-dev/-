import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const source = readFileSync(
  new URL('./BimProgressStrip.vue', import.meta.url),
  'utf8'
);

test('renders determinate and indeterminate progress without a fake fallback percentage', () => {
  assert.match(source, /presentation\.determinate/);
  assert.match(source, /<progress/);
  assert.match(source, /:value="presentation\.percent/);
  assert.match(source, /:aria-valuenow="presentation\.percent \?\? undefined"/);
  assert.match(source, /bim-progress-strip__indeterminate/);
  assert.doesNotMatch(source, /Math\.random|estimated|预计|假定/);
});

test('announces the current conversion phase and exposes its real update time', () => {
  assert.match(source, /role="status"/);
  assert.match(source, /aria-live="polite"/);
  assert.match(source, /presentation\.label/);
  assert.match(source, /presentation\.detail/);
  assert.match(source, /<time/);
  assert.match(source, /presentation\.updatedAt/);
});

test('refreshes freshness copy and cleans up its local clock', () => {
  assert.match(source, /window\.setInterval/);
  assert.match(source, /window\.clearInterval/);
  assert.match(source, /onBeforeUnmount/);
});

test('respects reduced motion for the indeterminate animation', () => {
  assert.match(source, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(source, /animation: none/);
});
