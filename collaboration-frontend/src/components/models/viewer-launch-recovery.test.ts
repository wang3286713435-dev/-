import assert from 'node:assert/strict';
import test from 'node:test';

import { exchangeViewerLaunchWithSingleRecovery } from './viewer-launch-recovery';

test('consumes the initial launch once and automatically exchanges one newly issued code', async () => {
  const exchanged: string[] = [];
  let issued = 0;
  const result = await exchangeViewerLaunchWithSingleRecovery({
    initialLaunch: launch('initial-once'),
    issueLaunch: async () => {
      issued += 1;
      return launch('replacement-once');
    },
    exchange: async (candidate) => {
      exchanged.push(candidate.launchCode);
      if (candidate.launchCode === 'initial-once') {
        throw Object.assign(new Error('启动码已消费'), {
          code: 'BIM_LW_VIEWER_LAUNCH_INVALID',
        });
      }
      return { sessionHandle: 'bimsession_recovered' };
    },
  });

  assert.deepEqual(exchanged, ['initial-once', 'replacement-once']);
  assert.equal(issued, 1);
  assert.equal(result.launch.launchCode, 'replacement-once');
  assert.equal(result.value.sessionHandle, 'bimsession_recovered');
});

test('does not reissue a launch for unrelated authorization or network errors', async () => {
  let issued = 0;
  await assert.rejects(
    exchangeViewerLaunchWithSingleRecovery({
      initialLaunch: launch('initial-auth-error'),
      issueLaunch: async () => {
        issued += 1;
        return launch('must-not-be-issued');
      },
      exchange: async () => {
        throw Object.assign(new Error('项目权限已撤销'), {
          code: 'COLLAB_PROJECT_FORBIDDEN',
        });
      },
    }),
    /项目权限已撤销/,
  );
  assert.equal(issued, 0);
});

test('reissues at most once when the replacement launch also fails', async () => {
  let issued = 0;
  let exchanged = 0;
  await assert.rejects(
    exchangeViewerLaunchWithSingleRecovery({
      initialLaunch: launch('initial-invalid'),
      issueLaunch: async () => {
        issued += 1;
        return launch('replacement-invalid');
      },
      exchange: async () => {
        exchanged += 1;
        throw Object.assign(new Error('启动码无效'), {
          code: 'BIM_LW_VIEWER_LAUNCH_INVALID',
        });
      },
    }),
    /启动码无效/,
  );
  assert.equal(issued, 1);
  assert.equal(exchanged, 2);
});

function launch(launchCode: string) {
  return {
    launchCode,
    projectId: '505',
    modelId: `bmm_${'a'.repeat(64)}`,
    revisionId: `bmr_${'b'.repeat(64)}`,
    artifactSetDigest: 'digest',
    expiresAt: '2026-08-20T12:00:00.000Z',
    allowedActions: ['VIEW_MODEL'] as const,
  };
}
