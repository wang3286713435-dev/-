import assert from 'node:assert/strict';
import test from 'node:test';

import {
  WORKSPACE_NAVIGATION_GROUPS,
  visibleWorkspaceNavigation
} from './workspace-navigation';

test('workspace navigation registry exposes flat core collaboration items without overview or legacy pages', () => {
  const items = WORKSPACE_NAVIGATION_GROUPS.flatMap((group) => group.items);
  assert.deepEqual(
    items.map(({ name, permission }) => ({ name, permission })),
    [
      { name: 'project-files', permission: 'FILE:VIEW:PROJECT' },
      { name: 'project-models', permission: 'BIM:VIEW:PROJECT' },
      { name: 'project-team', permission: 'TEAM:VIEW:PROJECT' },
      { name: 'project-messages', permission: 'CHAT:VIEW:PROJECT' }
    ]
  );
  assert.doesNotMatch(JSON.stringify(items), /overview|resource/i);
  assert.deepEqual(
    WORKSPACE_NAVIGATION_GROUPS.map(({ id, label }) => ({ id, label })),
    [{ id: 'workspace', label: '项目工作区' }]
  );
});

test('workspace navigation filters every item by exact permission, hides chat and team by default, and removes empty groups', () => {
  assert.deepEqual(
    visibleWorkspaceNavigation([
      'FILE:VIEW:PROJECT',
      'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT'
    ]).map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [
      {
        label: '项目工作区',
        items: ['project-files']
      }
    ]
  );
  assert.deepEqual(
    visibleWorkspaceNavigation([
      'FILE:VIEW:PROJECT',
      'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT'
    ], false, true).map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [
      {
        label: '项目工作区',
        items: ['project-files', 'project-messages']
      }
    ]
  );
  assert.deepEqual(
    visibleWorkspaceNavigation([
      'FILE:VIEW:PROJECT',
      'TEAM:VIEW:PROJECT',
      'CHAT:VIEW:PROJECT'
    ], false, true, true).map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [
      {
        label: '项目工作区',
        items: ['project-files', 'project-team', 'project-messages']
      }
    ]
  );
  assert.deepEqual(visibleWorkspaceNavigation(['TEAM:VIEW:SELF', 'CHAT:VIEW:UNIT'], false, true, true), []);
});

test('V2 Viewer navigation appears only with its build flag and exact BIM permission', () => {
  const navigation = visibleWorkspaceNavigation(['BIM:VIEW:PROJECT'], true);
  assert.deepEqual(
    navigation.map((group) => ({
      label: group.label,
      items: group.items.map((item) => item.name)
    })),
    [{ label: '项目工作区', items: ['project-models'] }]
  );
  assert.equal(navigation[0]?.items[0]?.label, '轻量化模型');
  assert.deepEqual(visibleWorkspaceNavigation(['BIM:VIEW:PROJECT'], false), []);
  assert.deepEqual(visibleWorkspaceNavigation(['BIM:VIEW:SHARED'], true), []);
});
