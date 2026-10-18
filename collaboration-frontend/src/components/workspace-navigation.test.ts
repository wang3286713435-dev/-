import assert from 'node:assert/strict';
import test from 'node:test';

import {
  WORKSPACE_NAVIGATION_GROUPS,
  visibleWorkspaceNavigation
} from './workspace-navigation';

test('A2 registry includes the real collaboration entries and project files', () => {
  const items = WORKSPACE_NAVIGATION_GROUPS.flatMap((group) => group.items);
  assert.deepEqual(
    items.map(({ name, permission }) => ({ name, permission })),
    [
      { name: 'project-overview', permission: 'COLLAB:ENTER:PROJECT' },
      { name: 'project-team', permission: 'TEAM:VIEW:PROJECT' },
      { name: 'project-messages', permission: 'CHAT:VIEW:PROJECT' },
      { name: 'project-files', permission: 'FILE:VIEW:PROJECT' }
    ]
  );
  assert.doesNotMatch(JSON.stringify(items), /resource|bim/i);
  assert.deepEqual(
    WORKSPACE_NAVIGATION_GROUPS.map(({ id, label }) => ({ id, label })),
    [
      { id: 'workspace', label: '项目工作台' },
      { id: 'delivery', label: '交付资料' }
    ]
  );
});

test('A2 filters every group by exact permission and removes empty group headings', () => {
  assert.deepEqual(
    visibleWorkspaceNavigation([
      'COLLAB:ENTER:PROJECT',
      'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT',
      'FILE:VIEW:PROJECT'
    ]).map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [
      {
        label: '项目工作台',
        items: ['project-overview', 'project-team', 'project-messages']
      },
      { label: '交付资料', items: ['project-files'] }
    ]
  );
  const denied = visibleWorkspaceNavigation(['TEAM:VIEW:SELF', 'CHAT:VIEW:UNIT']);
  assert.equal(denied.some((group) => group.label === '交付资料'), false);
  assert.deepEqual(denied, []);
});

test('V2 Viewer navigation appears only with its build flag and exact BIM permission', () => {
  const navigation = visibleWorkspaceNavigation(['BIM:VIEW:PROJECT'], true);
  assert.deepEqual(
    navigation.map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [{ label: '交付资料', items: ['project-models'] }]
  );
  assert.equal(navigation[0]?.items[0]?.label, '轻量化模型');
  assert.deepEqual(visibleWorkspaceNavigation(['BIM:VIEW:PROJECT'], false), []);
  assert.deepEqual(visibleWorkspaceNavigation(['BIM:VIEW:SHARED'], true), []);
});
