import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import { captureActionTarget, isActionLocked, selectFocusTarget } from './team-action-state';

function componentSource(name: string): string {
  return readFileSync(new URL(`./${name}.vue`, import.meta.url), 'utf8');
}

test('action target capture keeps an immutable request id and value snapshot', () => {
  const member = { memberId: 61, roleIds: [3], status: 'ACTIVE' };
  const target = captureActionTarget(member.memberId, member);

  member.memberId = 99;
  member.roleIds.push(8);
  member.status = 'DISABLED';

  assert.equal(target.id, 61);
  assert.deepEqual(target.snapshot, { memberId: 61, roleIds: [3], status: 'ACTIVE' });
  assert.equal(Object.isFrozen(target), true);
  assert.equal(Object.isFrozen(target.snapshot), true);
  assert.equal(Object.isFrozen(target.snapshot.roleIds), true);
});

test('action submission lock is active only while a request is submitting', () => {
  assert.equal(isActionLocked('idle'), false);
  assert.equal(isActionLocked('submitting'), true);
});

test('focus returns to a mounted trigger and falls back when that trigger was removed', () => {
  const focused: string[] = [];
  const trigger = { isConnected: true, focus: () => focused.push('trigger') };
  const heading = { isConnected: true, focus: () => focused.push('heading') };

  selectFocusTarget(trigger, heading)?.focus();
  trigger.isConnected = false;
  selectFocusTarget(trigger, heading)?.focus();

  assert.deepEqual(focused, ['trigger', 'heading']);
  assert.equal(selectFocusTarget(null, null), null);
});

test('team tabs expose the three read-only sections with standard keyboard tab semantics', () => {
  const source = componentSource('TeamTabs');

  for (const label of ['成员', '项目单位', '角色']) {
    assert.match(source, new RegExp(`label: '${label}'`));
  }
  assert.doesNotMatch(source, /外部邀请|invitations/);
  assert.match(source, /role="tablist"/);
  assert.match(source, /role="tab"/);
  assert.match(source, /:aria-selected="tab\.id === modelValue"/);
  assert.match(source, /:tabindex="tab\.id === modelValue \? 0 : -1"/);
  assert.match(source, /ArrowLeft/);
  assert.match(source, /ArrowRight/);
  assert.match(source, /Home/);
  assert.match(source, /End/);
});

test('member panel is a searchable, filterable read-only project directory with direct message action', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, /listProjectMembers\(props\.workspace,\s*\{\s*signal:/s);
  assert.match(source, /v-model="searchQuery"/);
  assert.match(source, /filterProjectMembers\(members\.value,\s*searchQuery\.value\)/);
  assert.match(source, /aria-label="按单位筛选"/);
  assert.match(source, /aria-label="按角色筛选"/);
  assert.match(source, /正在读取项目成员/);
  assert.match(source, /成员信息加载失败/);
  assert.match(source, /暂无项目成员/);
  assert.match(source, /member\.displayName/);
  assert.match(source, /member\.memberType === 'INTERNAL' \? '内部' : '外部'/);
  assert.match(source, /member\.unitName \|\| '未设置'/);
  assert.match(source, /member\.roleNames\.join\('、'\)/);
  assert.match(source, /member\.status === 'ACTIVE' \? '有效' : '已停用'/);
  assert.match(source, /ref="profileDialog"/);
  assert.doesNotMatch(source, /updateProjectMemberUnit|replaceProjectMemberRoles|disableProjectMember|phoneMasked/);
});

test('units and roles panels are clean read-only directories without write mutations', () => {
  const units = componentSource('TeamUnitsPanel');
  const roles = componentSource('TeamRolesPanel');

  assert.match(units, /listProjectUnits\(props\.workspace\)/);
  assert.doesNotMatch(units, /createProjectUnit|updateProjectUnit|disableProjectUnit|<dialog/);
  assert.match(roles, /listProjectRoles\(props\.workspace\)/);
  assert.match(roles, /rolePermissionLabel\(permission\)/);
  assert.doesNotMatch(roles, /createProjectRole|updateProjectRole|disableProjectRole|<dialog/);
});
