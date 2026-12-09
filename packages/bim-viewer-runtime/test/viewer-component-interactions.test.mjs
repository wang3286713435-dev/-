import test from 'node:test';
import assert from 'node:assert/strict';
import { createComponentInteractions } from '../src/viewer-component-interactions.mjs';

test('late click result cannot replace a newer component or open stale details', async () => {
  const pending = [];
  const selected = [];
  const interaction = createComponentInteractions({
    pick: () => new Promise((resolve) => pending.push(resolve)),
    resolveLocalId: (id) => ({ stableId: `g-${id}`, localIds: [id] }),
    getVersion: () => 1,
    onSelect: async (component) => selected.push(component?.stableId ?? null),
    onFocus: async () => {},
  });
  const first = interaction.click({ clientX: 1, clientY: 1 });
  const second = interaction.click({ clientX: 2, clientY: 2 });
  pending[1]({ localId: 2 }); await second;
  pending[0]({ localId: 1 }); await first;
  assert.deepEqual(selected, ['g-2']);
});

test('tree selection and focus use the same cancellation and display generation', async () => {
  let version = 1;
  let release;
  const focused = [];
  const interaction = createComponentInteractions({ pick: async () => null,
    resolveLocalId: () => null, getVersion: () => version,
    onSelect: () => new Promise((resolve) => { release = resolve; }),
    onFocus: async (component) => focused.push(component.stableId) });
  const task = interaction.select({ stableId: 'g-1', localIds: [1] }, { focus: true });
  version += 1; release(); await task;
  assert.deepEqual(focused, []);
  interaction.dispose();
  assert.equal(await interaction.click({}), false);
});

test('double-click resolves its own current hit and never focuses a prior selection', async () => {
  const focused = [];
  const selected = [];
  const interaction = createComponentInteractions({
    pick: async (point) => point.clientX === 3 ? null : { localId: point.clientX },
    resolveLocalId: (id) => ({ stableId: `g-${id}`, localIds: [id] }), getVersion: () => 1,
    onSelect: async (component) => selected.push(component?.stableId ?? null),
    onFocus: async (component) => focused.push(component.stableId),
  });
  await interaction.click({ clientX: 1 });
  await interaction.click({ clientX: 2 }, { focus: true });
  await interaction.click({ clientX: 3 }, { focus: true });
  assert.deepEqual(focused, ['g-2']);
  assert.deepEqual(selected, ['g-1', 'g-2', null]);
});
