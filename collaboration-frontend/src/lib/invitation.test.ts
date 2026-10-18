import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import { ApiError } from './api';
import {
  canInviteExternalVisitor,
  EphemeralInvitationDisclosure,
  friendlyInvitationError,
  normalizeInviteePhone
} from './invitation';

test('external invitation is visible to any positive project PROJECT_ADMIN with a ready job', () => {
  assert.equal(canInviteExternalVisitor(503, 'PROJECT_ADMIN', 4102), true);
  assert.equal(canInviteExternalVisitor(504, 'PROJECT_ADMIN', 4102), true);
  assert.equal(canInviteExternalVisitor(503, 'PROJECT_MEMBER', 4102), false);
  assert.equal(canInviteExternalVisitor(0, 'PROJECT_ADMIN', 4102), false);
  assert.equal(canInviteExternalVisitor(503, 'PROJECT_ADMIN', null), false);
});

test('invitee phone accepts one normalized mainland mobile number only', () => {
  assert.equal(normalizeInviteePhone(' 138 0013 8000 '), '13800138000');
  assert.equal(normalizeInviteePhone('138-0013-8000'), '13800138000');
  assert.equal(normalizeInviteePhone('01012345678'), null);
  assert.equal(normalizeInviteePhone('13800138000,13900139000'), null);
});

test('invitation plaintext exists only in the ephemeral disclosure and is cleared on close', () => {
  const disclosure = new EphemeralInvitationDisclosure();
  disclosure.reveal({
    invitationToken: 'invite_Abc123456789',
    expiresAt: '2099-07-13T13:00:00Z',
    entryPath: 'pages/viewer/index?invitationToken=invite_Abc123456789'
  });

  assert.deepEqual(disclosure.display(), {
    expiresAt: '2099-07-13T13:00:00Z',
    entryPath: 'pages/viewer/index?invitationToken=invite_Abc123456789'
  });
  assert.equal(
    disclosure.copyText(),
    'pages/viewer/index?invitationToken=invite_Abc123456789'
  );
  assert.equal(disclosure.hasPlaintext(), true);

  disclosure.clear();
  assert.equal(disclosure.display(), null);
  assert.equal(disclosure.copyText(), null);
  assert.equal(disclosure.hasPlaintext(), false);
});

test('ephemeral disclosure rejects an entry path that does not carry its invitation token', () => {
  const disclosure = new EphemeralInvitationDisclosure();
  assert.throws(
    () =>
      disclosure.reveal({
        invitationToken: 'invite_Abc123456789',
        expiresAt: '2099-07-13T13:00:00Z',
        entryPath: 'pages/viewer/index?invitationToken=another_Abc123456789'
      }),
    /邀请入口/
  );
  assert.equal(disclosure.hasPlaintext(), false);
});

test('ephemeral disclosure rejects an already expired invitation', () => {
  const disclosure = new EphemeralInvitationDisclosure();
  assert.throws(
    () =>
      disclosure.reveal({
        invitationToken: 'invite_Abc123456789',
        expiresAt: '2000-01-01T00:00:00Z',
        entryPath: 'pages/viewer/index?invitationToken=invite_Abc123456789'
      }),
    /邀请入口/
  );
  assert.equal(disclosure.hasPlaintext(), false);
});

test('invitation errors distinguish permission, missing membership, and identity setup', () => {
  assert.equal(
    friendlyInvitationError(
      new ApiError('COLLABORATION_PROJECT_ADMIN_REQUIRED', 'forbidden')
    ),
    '只有当前项目负责人可以邀请外部访客。'
  );
  assert.equal(
    friendlyInvitationError(
      new ApiError('COLLABORATION_INVITEE_NOT_PROJECT_MEMBER', 'not member')
    ),
    '该手机号对应的用户尚未加入当前项目，请先在项目团队中添加。'
  );
  assert.equal(
    friendlyInvitationError(
      new ApiError('COLLABORATION_IDENTITY_NOT_CONFIGURED', 'not configured')
    ),
    '微信身份服务待配置，当前未生成邀请。'
  );
  assert.equal(
    friendlyInvitationError(new ApiError('CORE_AUTH_UNAUTHORIZED', 'not wired')),
    '微信身份服务待配置，当前未生成邀请。'
  );
});

test('invitation plaintext module has no storage or logging persistence sink', () => {
  const source = readFileSync(new URL('./invitation.ts', import.meta.url), 'utf8');
  assert.doesNotMatch(source, /localStorage|sessionStorage|console\.(?:log|debug|info)/);
});
