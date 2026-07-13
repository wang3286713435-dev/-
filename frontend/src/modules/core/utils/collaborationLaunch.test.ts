import assert from 'node:assert/strict';
import test from 'node:test';

import { validateCollaborationLaunchUrl } from './collaborationLaunch.ts';

test('accepts only the configured collaboration HTTPS origin with a fragment launch id', () => {
  const launchId = 'a'.repeat(43);
  const url = validateCollaborationLaunchUrl(
    `https://collab.zhuoyusmart.top/launch#launchId=${launchId}`,
    'https://collab.zhuoyusmart.top'
  );

  assert.equal(url.toString(), `https://collab.zhuoyusmart.top/launch#launchId=${launchId}`);
});

test('rejects an unexpected origin, protocol or missing fragment ticket', () => {
  assert.throws(() => validateCollaborationLaunchUrl(
    'https://attacker.example/launch#launchId=opaque-ticket',
    'https://collab.zhuoyusmart.top'
  ));
  assert.throws(() => validateCollaborationLaunchUrl(
    'http://collab.zhuoyusmart.top/launch#launchId=opaque-ticket',
    'https://collab.zhuoyusmart.top'
  ));
  assert.throws(() => validateCollaborationLaunchUrl(
    'https://collab.zhuoyusmart.top/launch?launchId=leaks-into-logs',
    'https://collab.zhuoyusmart.top'
  ));
});

test('rejects credentials and every fragment shape except one launchId', () => {
  const launchId = 'a'.repeat(43);
  assert.throws(() => validateCollaborationLaunchUrl(
    `https://user:password@collab.zhuoyusmart.top/launch#launchId=${launchId}`,
    'https://collab.zhuoyusmart.top'
  ));
  assert.throws(() => validateCollaborationLaunchUrl(
    `https://collab.zhuoyusmart.top/launch#launchId=${launchId}&next=elsewhere`,
    'https://collab.zhuoyusmart.top'
  ));
  assert.throws(() => validateCollaborationLaunchUrl(
    `https://collab.zhuoyusmart.top/launch#launchId=${launchId}&launchId=${'b'.repeat(43)}`,
    'https://collab.zhuoyusmart.top'
  ));
});

test('rejects launch ids that are not the backend 256-bit token shape', () => {
  assert.throws(() => validateCollaborationLaunchUrl(
    `https://collab.zhuoyusmart.top/launch#launchId=${'a'.repeat(42)}`,
    'https://collab.zhuoyusmart.top'
  ));
  assert.throws(() => validateCollaborationLaunchUrl(
    `https://collab.zhuoyusmart.top/launch#launchId=${'a'.repeat(44)}`,
    'https://collab.zhuoyusmart.top'
  ));
});
