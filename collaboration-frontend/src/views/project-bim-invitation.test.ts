import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('BIM workspace uses the fixed project shell and exposes no deferred mini-program invitation', () => {
  const source = readFileSync(new URL('./ProjectBimView.vue', import.meta.url), 'utf8');
  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /fetchCollaborationProjectContext\(workspace\)/);
  assert.doesNotMatch(source, /项目 503/);
  assert.doesNotMatch(source, /createProjectInvitation|canInviteExternalVisitor|inviteDialogOpen/);
  assert.doesNotMatch(source, /微信小程序|邀请外部访客|invitationToken/);
});
