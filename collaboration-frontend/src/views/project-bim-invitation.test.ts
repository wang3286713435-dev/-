import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

test('gate A BIM route restores cookie context but never starts viewer or invitation flows', () => {
  const source = readFileSync(new URL('./ProjectBimView.vue', import.meta.url), 'utf8');
  assert.match(source, /<WorkspaceShell/);
  assert.match(source, /useProjectWorkspace\(\)/);
  assert.match(source, /模型预览尚未开放/);
  assert.doesNotMatch(source, /项目 503/);
  assert.doesNotMatch(source, /createViewerSession|GlandarCollaborationViewer|viewerTicket/);
  assert.doesNotMatch(source, /createProjectInvitation|canInviteExternalVisitor|inviteDialogOpen/);
  assert.doesNotMatch(source, /微信小程序|邀请外部访客|invitationToken/);
});
