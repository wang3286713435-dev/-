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

test('action target capture accepts reactive-style Proxy input', () => {
  const member = new Proxy({
    memberId: 73,
    roleIds: [5],
    unit: new Proxy({ unitId: 8, unitName: '设计单位' }, {})
  }, {});

  const target = captureActionTarget(member.memberId, member);
  member.roleIds.push(9);
  member.unit.unitName = '已修改';

  assert.deepEqual(target.snapshot, {
    memberId: 73,
    roleIds: [5],
    unit: { unitId: 8, unitName: '设计单位' }
  });
  assert.equal(Object.isFrozen(target.snapshot.unit), true);
});

test('action submission lock is active only while a request is submitting', () => {
  assert.equal(isActionLocked('idle'), false);
  assert.equal(isActionLocked('submitting'), true);
});

test('focus returns to a mounted trigger and falls back when that trigger was removed', () => {
  const focused: string[] = [];
  const trigger = {
    isConnected: true,
    focus: () => focused.push('trigger')
  };
  const heading = {
    isConnected: true,
    focus: () => focused.push('heading')
  };

  selectFocusTarget(trigger, heading)?.focus();
  trigger.isConnected = false;
  selectFocusTarget(trigger, heading)?.focus();

  assert.deepEqual(focused, ['trigger', 'heading']);
  assert.equal(selectFocusTarget(null, null), null);
});

test('team tabs expose the four fixed sections with standard keyboard tab semantics', () => {
  const source = componentSource('TeamTabs');

  for (const label of ['成员', '项目单位', '角色', '外部邀请']) {
    assert.match(source, new RegExp(`label: '${label}'`));
  }
  assert.match(source, /role="tablist"/);
  assert.match(source, /role="tab"/);
  assert.match(source, /:aria-selected="tab\.id === modelValue"/);
  assert.match(source, /:tabindex="tab\.id === modelValue \? 0 : -1"/);
  assert.match(source, /ArrowLeft/);
  assert.match(source, /ArrowRight/);
  assert.match(source, /Home/);
  assert.match(source, /End/);
});

test('team tabs hide external invitations for non-managers and repair an invalid active tab', () => {
  const source = componentSource('TeamTabs');

  assert.match(source, /showInvitations\?: boolean/);
  assert.match(source, /showInvitations: true/);
  assert.match(source, /v-for="tab in visibleTabs"/);
  assert.match(source, /props\.showInvitations\s*\?\s*tabs\s*:\s*tabs\.filter/);
  assert.match(
    source,
    /if \(!showInvitations && props\.modelValue === 'invitations'\)\s*\{\s*activate\('members'\)/s
  );
  assert.match(source, /const nextTab = visibleTabs\.value\[nextIndex\]/);
});

test('member panel is a searchable real project directory without invented profile fields', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, /listProjectMembers\(props\.workspace,\s*\{\s*signal:/s);
  assert.match(source, /listProjectRoles\(props\.workspace\)/);
  assert.match(source, /listProjectUnits\(props\.workspace\)/);
  assert.match(source, /v-model="searchQuery"/);
  assert.match(source, /filterProjectMembers\(members\.value,\s*searchQuery\.value\)/);
  assert.match(source, /v-for="member in visibleMembers"/);
  assert.match(source, /正在读取项目成员/);
  assert.match(source, /成员信息加载失败/);
  assert.match(source, /暂无项目成员/);
  assert.match(source, /member\.displayName/);
  assert.match(source, /member\.memberType === 'INTERNAL' \? '内部' : '外部'/);
  assert.match(source, /member\.unitName \|\| '未设置'/);
  assert.match(source, /member\.roleNames\.join\('、'\)/);
  assert.match(source, /member\.status === 'ACTIVE' \? '有效' : '已停用'/);
  assert.doesNotMatch(source, /phoneMasked|在线|离线|avatar|department|position/);
});

test('member directory announces the filtered result count', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(
    source,
    /class="sr-only"[\s\S]*role="status"[\s\S]*aria-live="polite"[\s\S]*aria-atomic="true"[\s\S]*directoryResultAnnouncement/s
  );
  assert.match(
    source,
    /const directoryResultAnnouncement = computed\(\(\) =>[\s\S]*visibleMembers\.value\.length[\s\S]*名员工/s
  );
});

test('member cards reset the legacy global member-list grid before mobile stacking', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(
    source,
    /\.member-list\s*>\s*\.member-card\s*\{[\s\S]*align-items:\s*stretch;[\s\S]*grid-template-columns:\s*minmax\(0,\s*1fr\);[\s\S]*min-height:\s*0;[\s\S]*padding:\s*0;/s
  );
  assert.match(
    source,
    /@media \(max-width:\s*760px\)[\s\S]*\.member-card__primary\s*\{[\s\S]*grid-template-columns:\s*1fr;/s
  );
});

test('member directory renders all fail-closed actions and self profile without self chat', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, /memberDirectoryAction\(member\)/);
  assert.match(source, /项目成员资料/);
  assert.match(source, />\s*发消息\s*<\/button>/);
  assert.equal(
    source.match(/@click="activateMember\(member, \$event\)"/g)?.length,
    2
  );
  assert.match(source, /emit\('start-direct', member\)/);
  assert.match(source, /directConversationTargetId/);
  assert.match(source, /ref="profileDialog"/);
  assert.doesNotMatch(source, /SELF[\s\S]*startDirectConversation/);
});

test('member direct conversation actions announce async progress and failures', () => {
  const source = componentSource('TeamMembersPanel');

  assert.equal(
    source.match(/:aria-busy="isDirectActionBusy\(member\)"/g)?.length,
    2
  );
  assert.match(
    source,
    /v-if="isDirectActionBusy\(member\)"[\s\S]*role="status"[\s\S]*aria-live="polite"[\s\S]*正在打开对话/s
  );
  assert.match(
    source,
    /v-else-if="hasDirectActionError\(member\)"[\s\S]*role="alert"[\s\S]*aria-live="assertive"/s
  );
});

test('self profile dialog focuses its close action, closes on Escape and restores its card trigger', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, /@click="activateMember\(member, \$event\)"/);
  assert.match(
    source,
    /ref="profileDialog"[\s\S]*@cancel="handleProfileCancel"[\s\S]*@close="handleProfileDialogClose"/s
  );
  assert.match(source, /ref="profileCloseButton"/);
  assert.match(
    source,
    /profileDialogTrigger\.value = event\.currentTarget as HTMLElement;[\s\S]*profileDialog\.value\?\.showModal\(\);[\s\S]*await nextTick\(\);[\s\S]*profileCloseButton\.value\?\.focus\(\);/s
  );
  assert.match(
    source,
    /function handleProfileCancel\(event: Event\): void \{\s*event\.preventDefault\(\);\s*profileDialog\.value\?\.close\(\);\s*\}/s
  );
  assert.match(
    source,
    /function handleProfileDialogClose\(\): void \{[\s\S]*selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/s
  );
});

test('member management writes refetch the authoritative directory instead of patching local members', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(
    source,
    /await updateProjectMemberUnit\([\s\S]*?\);\s*await reloadDirectory\(\);/s
  );
  assert.match(
    source,
    /await replaceProjectMemberRoles\([\s\S]*?\);\s*await reloadDirectory\(\);/s
  );
  assert.match(
    source,
    /await disableProjectMember\([\s\S]*?\);\s*await reloadDirectory\(\);/s
  );
  assert.doesNotMatch(source, /replaceMember\(/);
});

test('refresh clears stale action feedback before reloading team data', () => {
  const memberSource = componentSource('TeamMembersPanel');
  const unitSource = componentSource('TeamUnitsPanel');

  assert.match(
    memberSource,
    /async function loadMembers\(\): Promise<void> \{[\s\S]*?state\.value = 'loading';\s*errorMessage\.value = '';\s*actionMessage\.value = '';/s
  );
  assert.match(
    unitSource,
    /async function loadUnits\(\): Promise<void> \{\s*state\.value = 'loading';\s*errorMessage\.value = '';\s*actionMessage\.value = '';/s
  );
});

test('member directory loads for viewers without management catalogs and survives catalog failures', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(
    source,
    /const nextMembers = await listProjectMembers\([\s\S]*?members\.value = nextMembers;\s*state\.value = 'ready';[\s\S]*?if \(!props\.canManage\) \{\s*roles\.value = \[\];\s*units\.value = \[\];\s*return;\s*\}/s
  );
  assert.match(
    source,
    /Promise\.allSettled\(\[\s*listProjectRoles\(props\.workspace\),\s*listProjectUnits\(props\.workspace\)\s*\]\)/s
  );
  assert.match(source, /managementCatalogState\.value = 'error'/);
  assert.match(
    source,
    /id="member-management-catalog-error"[\s\S]*role="alert"[\s\S]*aria-live="assertive"/s
  );
  assert.equal(
    source.match(/:disabled="managementCatalogState !== 'ready'"/g)?.length,
    2
  );
});

test('member unit editing is a separate labelled dialog and submits only the selected unit', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, />\s*调整单位\s*<\/button>/);
  assert.match(source, /<dialog[^>]*ref="unitDialog"/);
  assert.match(source, /<label for="member-unit-select">/);
  assert.match(source, /aria-describedby="member-unit-error"/);
  assert.match(source, /:aria-invalid="Boolean\(unitError\)"/);
  assert.match(source, /unitSelect\.value\?\.focus\(\)/);
  assert.match(
    source,
    /updateProjectMemberUnit\(props\.workspace,\s*editingMember\.value\.memberId,\s*\{ unitId \}\s*\)/s
  );
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
});

test('member role editing excludes the protected owner role and submits its own reason', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, />\s*调整角色\s*<\/button>/);
  assert.match(source, /<dialog[^>]*ref="roleDialog"/);
  assert.match(source, /<fieldset[^>]*aria-describedby="member-role-error"/);
  assert.match(source, /<label :for="`member-role-\$\{role\.roleId\}`">/);
  assert.match(source, /<label for="member-role-reason">/);
  assert.match(source, /role\.roleCode\.toUpperCase\(\) !== 'PROJECT_OWNER'/);
  assert.match(source, /isExternallyAssignableRole\(role\)/);
  assert.match(
    source,
    /replaceProjectMemberRoles\(props\.workspace,\s*editingMember\.value\.memberId,\s*\{\s*roleIds:\s*\[\.\.\.selectedRoleIds\.value\],\s*changeReason\s*\}\s*\)/s
  );
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
});

test('member role selection starts from only the roles currently assignable to that member', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(
    source,
    /const configurableRoleIds = new Set\(\s*assignableRoles\.value\.map\(\(role\) => role\.roleId\)\s*\)/s
  );
  assert.match(
    source,
    /selectedRoleIds\.value = member\.roleIds\.filter\(\(roleId\) => configurableRoleIds\.has\(roleId\)\)/
  );
});

test('member edit dialogs cannot close or swap targets while a write is pending', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, /<dialog[^>]*ref="unitDialog"[^>]*@cancel="handleUnitCancel"/s);
  assert.match(source, /<dialog[^>]*ref="roleDialog"[^>]*@cancel="handleRoleCancel"/s);
  assert.match(source, /function closeUnitDialog\(\): void \{\s*if \(isActionLocked\(unitState\.value\)\) return;/s);
  assert.match(source, /function closeRoleDialog\(\): void \{\s*if \(isActionLocked\(roleState\.value\)\) return;/s);
  assert.match(source, /function handleUnitCancel\(event: Event\)[\s\S]*event\.preventDefault\(\)/);
  assert.match(source, /function handleRoleCancel\(event: Event\)[\s\S]*event\.preventDefault\(\)/);
});

test('only active external members expose a reasoned destructive disable confirmation', () => {
  const source = componentSource('TeamMembersPanel');

  assert.match(source, /v-if="member\.memberType === 'EXTERNAL'"/);
  assert.match(source, />\s*停用\s*<\/button>/);
  assert.match(source, /<header[^>]*ref="panelHeading"[^>]*tabindex="-1"/s);
  assert.match(source, /<dialog[^>]*ref="disableDialog"[^>]*role="alertdialog"[^>]*@cancel="handleDisableCancel"/s);
  assert.match(source, /aria-describedby="member-disable-description member-disable-error"/);
  assert.match(source, /<label for="member-disable-reason">/);
  assert.match(
    source,
    /const targetMember = captureActionTarget\(editingMember\.value\.memberId, editingMember\.value\)/
  );
  assert.match(source, /disableProjectMember\(props\.workspace,\s*targetMember\.id,\s*\{ changeReason \}\s*\)/s);
  assert.match(source, /await reloadDirectory\(\)/);
  assert.match(source, /function closeDisableDialog\(\): void \{\s*if \(isActionLocked\(disableState\.value\)\) return;/s);
  assert.match(source, /function handleDisableCancel\(event: Event\)[\s\S]*event\.preventDefault\(\)/);
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
  assert.doesNotMatch(source, /window\.confirm|confirm\(/);
});

test('unit panel loads the real project list with concise loading, error and empty states', () => {
  const source = componentSource('TeamUnitsPanel');

  assert.match(source, /listProjectUnits\(props\.workspace\)/);
  assert.match(source, /正在读取项目单位/);
  assert.match(source, /单位信息加载失败/);
  assert.match(source, /暂无项目单位/);
  assert.match(source, /unit\.unitName/);
  assert.match(source, /unitTypeLabel\(unit\.unitType\)/);
  assert.match(source, /unit\.status === 'ACTIVE' \? '有效' : '已停用'/);
  assert.doesNotMatch(source, /\{\{\s*unit\.unitId\s*\}\}/);
});

test('unit creation exposes only the frozen Chinese type catalog and submits name plus type', () => {
  const source = componentSource('TeamUnitsPanel');

  for (const [code, label] of [
    ['OWNER', '建设'],
    ['CONSULTING', '咨询'],
    ['DESIGN', '设计'],
    ['SUPERVISION', '监理'],
    ['CONSTRUCTION', '施工'],
    ['OTHER', '其他']
  ]) {
    assert.match(source, new RegExp(`value: '${code}', label: '${label}'`));
  }
  assert.match(source, />\s*新建单位\s*<\/button>/);
  assert.match(source, /<dialog[^>]*ref="unitFormDialog"/);
  assert.match(source, /<label for="unit-name">/);
  assert.match(source, /<label for="unit-type">/);
  assert.match(source, /aria-describedby="unit-form-error"/);
  assert.match(
    source,
    /createProjectUnit\(props\.workspace,\s*\{ unitName, unitType \}\s*\)/s
  );
  assert.match(source, /unitNameInput\.value\?\.focus\(\)/);
  assert.match(source, /const trigger = unitFormTrigger\.value;/);
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
  assert.doesNotMatch(source, />\s*单位编码\s*</);
});

test('active units can reuse the labelled form for project-scoped editing', () => {
  const source = componentSource('TeamUnitsPanel');

  assert.match(source, /v-if="canManage && unit\.status === 'ACTIVE'"/);
  assert.match(source, />\s*编辑\s*<\/button>/);
  assert.match(source, /openEditDialog\(unit, \$event\)/);
  assert.match(source, /formUnitName\.value = unit\.unitName/);
  assert.match(source, /formUnitType\.value = unit\.unitType \?\? 'OTHER'/);
  assert.match(
    source,
    /updateProjectUnit\(props\.workspace,\s*editingUnit\.value\.unitId,\s*\{ unitName, unitType \}\s*\)/s
  );
  assert.match(source, /unit\.unitId === savedUnit\.unitId \? savedUnit : unit/);
});

test('unit mutations notify the team view after create edit and disable succeed', () => {
  const source = componentSource('TeamUnitsPanel');

  assert.match(source, /'catalog-changed': \[\]/);
  assert.equal(source.match(/emit\('catalog-changed'\)/g)?.length, 3);
});

test('unit create and edit dialog stays locked until its write completes', () => {
  const source = componentSource('TeamUnitsPanel');

  assert.match(source, /<dialog[^>]*ref="unitFormDialog"[^>]*@cancel="handleUnitFormCancel"/s);
  assert.match(source, /function closeUnitFormDialog\(\): void \{\s*if \(isActionLocked\(formState\.value\)\) return;/s);
  assert.match(source, /function handleUnitFormCancel\(event: Event\)[\s\S]*event\.preventDefault\(\)/);
});

test('unit disable uses an accessible confirmation and keeps in-use errors next to the action', () => {
  const source = componentSource('TeamUnitsPanel');

  assert.match(source, />\s*停用\s*<\/button>/);
  assert.match(source, /<header[^>]*ref="panelHeading"[^>]*tabindex="-1"/s);
  assert.match(source, /<dialog[^>]*ref="unitDisableDialog"[^>]*role="alertdialog"[^>]*@cancel="handleDisableCancel"/s);
  assert.match(source, /aria-describedby="unit-disable-description unit-disable-error"/);
  assert.match(source, /disableCancelButton\.value\?\.focus\(\)/);
  assert.match(
    source,
    /const targetUnit = captureActionTarget\(disablingUnit\.value\.unitId, disablingUnit\.value\)/
  );
  assert.match(
    source,
    /disableProjectUnit\(props\.workspace,\s*targetUnit\.id\s*\)/s
  );
  assert.match(source, /unit\.unitId === targetUnit\.id \? \{ \.\.\.targetUnit\.snapshot, status: 'DISABLED' \} : unit/);
  assert.match(source, /function closeDisableDialog\(\): void \{\s*if \(isActionLocked\(disableState\.value\)\) return;/s);
  assert.match(source, /function handleDisableCancel\(event: Event\)[\s\S]*event\.preventDefault\(\)/);
  assert.match(source, /该单位仍有关联成员/);
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
  assert.doesNotMatch(source, /window\.confirm|confirm\(/);
});
