import assert from 'node:assert/strict';
import test from 'node:test';

import { createWorkspaceDrawerController } from './workspace-drawer-controller';

function fixture() {
  const calls: string[] = [];
  const controller = createWorkspaceDrawerController({
    setBackgroundInert: (value) => calls.push(`inert:${value}`),
    setScrollLocked: (value) => calls.push(`scroll:${value}`),
    focusInitial: () => calls.push('focus-initial'),
    restoreTriggerFocus: () => calls.push('focus-trigger'),
    trapFocus: (backwards) => {
      calls.push(`trap:${backwards}`);
      return true;
    }
  });
  return { calls, controller };
}

test('drawer applies modal isolation, focus and scroll ownership exactly once', () => {
  const { calls, controller } = fixture();
  controller.open();
  controller.open();
  assert.equal(controller.isOpen, true);
  assert.deepEqual(calls, ['inert:true', 'scroll:true', 'focus-initial']);
  controller.close('button');
  assert.deepEqual(calls.slice(-3), ['inert:false', 'scroll:false', 'focus-trigger']);
});

test('drawer traps Tab and closes/restores focus on Escape', () => {
  const { calls, controller } = fixture();
  let prevented = 0;
  controller.open();
  controller.handleKeydown({ key: 'Tab', shiftKey: true, preventDefault: () => prevented++ });
  controller.handleKeydown({ key: 'Escape', shiftKey: false, preventDefault: () => prevented++ });
  assert.equal(prevented, 2);
  assert.equal(controller.isOpen, false);
  assert.match(calls.join(','), /trap:true.*focus-trigger/);
});

for (const reason of ['routeChanged', 'wideBreakpointEntered'] as const) {
  test(`${reason} closes the drawer and restores its trigger`, () => {
    const { calls, controller } = fixture();
    controller.open();
    controller[reason]();
    assert.equal(controller.isOpen, false);
    assert.equal(calls.at(-1), 'focus-trigger');
  });
}

test('unmount releases inert and scroll lock without focusing detached UI', () => {
  const { calls, controller } = fixture();
  controller.open();
  controller.dispose();
  assert.deepEqual(calls.slice(-2), ['inert:false', 'scroll:false']);
  assert.equal(calls.includes('focus-trigger'), false);
});
