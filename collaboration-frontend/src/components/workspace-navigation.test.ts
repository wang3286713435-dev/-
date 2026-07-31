import assert from 'node:assert/strict';
import test from 'node:test';

import {
  WORKSPACE_NAVIGATION_GROUPS,
  visibleWorkspaceNavigation
} from './workspace-navigation';

test('A2 has one registry containing only the three real collaboration entries', () => {
  const items = WORKSPACE_NAVIGATION_GROUPS.flatMap((group) => group.items);
  assert.deepEqual(
    items.map(({ name, permission }) => ({ name, permission })),
    [
      { name: 'project-overview', permission: 'COLLAB:ENTER:PROJECT' },
      { name: 'project-team', permission: 'TEAM:VIEW:PROJECT' },
      { name: 'project-messages', permission: 'CHAT:VIEW:PROJECT' }
    ]
  );
  assert.doesNotMatch(JSON.stringify(items), /resource|file|bim/i);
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
      'CHAT:VIEW:PROJECT'
    ]).map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [{
      label: '项目工作台',
      items: ['project-overview', 'project-team', 'project-messages']
    }]
  );
  const denied = visibleWorkspaceNavigation(['TEAM:VIEW:SELF', 'CHAT:VIEW:UNIT']);
  assert.equal(denied.some((group) => group.label === '交付资料'), false);
  assert.deepEqual(denied, []);
});
