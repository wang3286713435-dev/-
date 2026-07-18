import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

function componentSource(name: string): string {
  return readFileSync(new URL(`./${name}.vue`, import.meta.url), 'utf8');
}

test('role panel loads current project roles with concise loading error and empty states', () => {
  const source = componentSource('TeamRolesPanel');

  assert.match(source, /listProjectRoles\(props\.workspace\)/);
  assert.match(source, /正在读取项目角色/);
  assert.match(source, /角色信息加载失败/);
  assert.match(source, /暂无项目角色/);
  assert.match(source, /role\.roleName/);
  assert.match(source, /role\.description/);
  assert.match(source, /role\.roleType === 'SYSTEM' \|\| role\.builtIn/);
  assert.match(source, /rolePermissionLabel\(permission\)/);
  assert.doesNotMatch(source, /\{\{\s*role\.roleCode\s*\}\}/);
});

test('role panel keeps system roles read-only and exposes the custom role lifecycle to managers', () => {
  const source = componentSource('TeamRolesPanel');

  assert.match(source, /v-if="canManage"[\s\S]*>\s*新建角色\s*<\/button>/);
  assert.match(source, /v-if="canManage && isEditableCustomRole\(role\)"/);
  assert.match(source, /role\.roleType === 'CUSTOM' && !role\.builtIn && role\.status === 'ACTIVE'/);
  assert.match(source, /createProjectRole\(props\.workspace,/);
  assert.match(source, /updateProjectRole\(props\.workspace,\s*targetRole\.id,/s);
  assert.match(source, /disableProjectRole\(props\.workspace,\s*targetRole\.id,\s*\{ changeReason \}\s*\)/s);
  assert.match(source, /角色已新建/);
  assert.match(source, /角色已更新/);
  assert.match(source, /角色已停用/);
  assert.doesNotMatch(source, />\s*角色编码\s*</);
});

test('role mutations notify the team view after create edit and disable succeed', () => {
  const source = componentSource('TeamRolesPanel');

  assert.match(source, /'catalog-changed': \[\]/);
  assert.equal(source.match(/emit\('catalog-changed'\)/g)?.length, 3);
});

test('role dialogs lock Escape during writes and close if team management access is lost', () => {
  const source = componentSource('TeamRolesPanel');

  assert.match(source, /<dialog[\s\S]*ref="roleFormDialog"[\s\S]*@cancel="handleFormCancel"/s);
  assert.match(source, /function closeRoleFormDialog\(\): void \{\s*if \(isActionLocked\(formState\.value\)\) return;/s);
  assert.match(source, /if \(isActionLocked\(formState\.value\)\) event\.preventDefault\(\)/);
  assert.match(source, /<dialog[\s\S]*ref="disableDialog"[\s\S]*role="alertdialog"/s);
  assert.match(source, /function closeDisableDialog\(\): void \{\s*if \(isActionLocked\(disableState\.value\)\) return;/s);
  assert.match(source, /captureActionTarget\(editingRole\.value\.roleId, editingRole\.value\)/);
  assert.match(source, /captureActionTarget\(disablingRole\.value\.roleId, disablingRole\.value\)/);
  assert.match(source, /watch\(\s*\(\) => props\.canManage,/s);
  assert.match(source, /if \(!canManage\) \{\s*if \(roleFormDialog\.value\?\.open\)/s);
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
});

test('invitation panel is manager-only and loads its project-scoped list and form dependencies', () => {
  const source = componentSource('TeamInvitationsPanel');

  assert.match(source, /<section\s+v-if="canManage"/);
  assert.match(source, /if \(!props\.canManage\) return;/);
  assert.match(source, /listWebInvitations\(props\.workspace\)/);
  assert.match(source, /listProjectRoles\(props\.workspace\)/);
  assert.match(source, /listProjectUnits\(props\.workspace\)/);
  assert.match(source, /正在读取外部邀请/);
  assert.match(source, /邀请信息加载失败/);
  assert.match(source, /暂无外部邀请/);
  assert.match(source, /invitation\.inviteeName/);
  assert.match(source, /invitation\.phoneMasked/);
  assert.match(source, /invitation\.roleName/);
  assert.match(source, /invitation\.unitName/);
  assert.match(source, /invitationStatusLabel\(invitation\)/);
});

test('invitation creation uses only safe roles and shows the plaintext activation link once', () => {
  const source = componentSource('TeamInvitationsPanel');

  assert.match(source, /roles\.value\.filter\(isExternallyAssignableRole\)/);
  assert.match(source, /units\.value\.filter\(\(unit\) => unit\.status === 'ACTIVE'\)/);
  assert.match(source, /<label for="invitation-name">成员姓名<\/label>/);
  assert.match(source, /<label for="invitation-phone">手机号<\/label>/);
  assert.match(source, /<label for="invitation-unit">参建单位（可选）<\/label>/);
  assert.match(source, /<label for="invitation-role">项目角色<\/label>/);
  assert.match(
    source,
    /createWebInvitation\(props\.workspace,\s*\{\s*phoneNumber,\s*inviteeName,\s*roleId,/s
  );
  assert.match(source, /createInvitationActivationUrl\(created\.activationId, window\.location\.origin\)/);
  assert.match(source, /这份明文链接只显示本次/);
  assert.match(source, />关闭并清除<\/button>/);
  assert.match(source, /clearInvitationPlaintext\(\)/);
  assert.match(source, /onBeforeUnmount\(clearInvitationPlaintext\)/);
});

test('only a currently revocable invitation exposes a locked destructive confirmation', () => {
  const source = componentSource('TeamInvitationsPanel');

  assert.match(source, /v-if="isWebInvitationRevocable\(invitation\)"/);
  assert.match(source, /<dialog[\s\S]*ref="revokeDialog"[\s\S]*role="alertdialog"[\s\S]*@cancel="handleRevokeCancel"/s);
  assert.match(
    source,
    /const targetInvitation = captureActionTarget\(\s*revokingInvitation\.value\.invitationId,\s*revokingInvitation\.value\s*\)/s
  );
  assert.match(source, /revokeWebInvitation\(props\.workspace, targetInvitation\.id\)/);
  assert.match(source, /status: 'REVOKED'/);
  assert.match(source, /function closeRevokeDialog\(\): void \{\s*if \(isActionLocked\(revokeState\.value\)\) return;/s);
  assert.match(source, /if \(isActionLocked\(revokeState\.value\)\) event\.preventDefault\(\)/);
  assert.match(source, /selectFocusTarget\(trigger, panelHeading\.value\)\?\.focus\(\)/);
  assert.doesNotMatch(source, /window\.confirm|confirm\(/);
});

test('invitation panel clears sensitive disclosure and closes dialogs when management access is lost', () => {
  const source = componentSource('TeamInvitationsPanel');

  assert.match(source, /watch\(\s*\(\) => props\.canManage,/s);
  assert.match(source, /if \(!canManage\) \{\s*clearInvitationPlaintext\(\);/s);
  assert.match(source, /createDialog\.value\?\.close\(\)/);
  assert.match(source, /revokeDialog\.value\?\.close\(\)/);
  assert.match(source, /const \[nextInvitations, nextRoles, nextUnits\] = await Promise\.all[\s\S]*if \(!props\.canManage\) \{\s*state\.value = 'idle';\s*return;/s);
  assert.match(source, /if \(!props\.canManage \|\| !createDialog\.value\?\.open\) \{\s*clearInvitationPlaintext\(\);/s);
});
