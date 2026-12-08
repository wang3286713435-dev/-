import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

import type { ValidFileModelPreviewResult } from '@/api/file-model-preview';

import { activateFileBrowserIfc } from './project-files-ifc-action';

const selection = { projectId: '6109', fileId: 'ifc-file', revisionId: 'ifc-revision' };
const status = (state: ValidFileModelPreviewResult['state'], extra: Partial<ValidFileModelPreviewResult> = {}) => ({
  projectId: selection.projectId,
  fileId: selection.fileId,
  sourceRevisionId: selection.revisionId,
  state,
  allowedActions: ['VIEW_MODEL', 'SUBMIT_LIGHTWEIGHT'] as ValidFileModelPreviewResult['allowedActions'],
  ...extra
});

test('reads the pinned file before submitting and accepts only the confirmed queue job', async () => {
  const calls: string[] = [];
  const outcome = await activateFileBrowserIfc(selection, {
    isCurrent: () => true,
    readStatus: async () => { calls.push('read'); return status('SOURCE_NOT_READY'); },
    submit: async () => { calls.push('submit'); return status('QUEUED', { jobId: 'job-1' }); }
  });
  assert.deepEqual(calls, ['read', 'submit']);
  assert.deepEqual(outcome, { kind: 'queued', submitted: true });
});

test('file browser preserves its source page and wires the fixed action with a safe manual preview link', () => {
  const view = readFileSync(new URL('./ProjectFilesView.vue', import.meta.url), 'utf8');
  assert.match(view, /@open-model-preview="openModelPreview"/);
  assert.match(view, /activateFileBrowserIfc\(/);
  assert.match(view, /readyOnly: '1'/);
  assert.match(view, /window\.open\([^\n]+, '_blank', 'noopener,noreferrer'\)/);
  assert.match(view, /target="_blank" rel="noopener noreferrer"/);
  assert.match(view, /collab:ifc-queue-changed/);
  assert.doesNotMatch(view, /await router\.push\(/);
});

test('does not submit for a view-only account and identifies the missing submission grant', async () => {
  const outcome = await activateFileBrowserIfc(selection, {
    isCurrent: () => true,
    readStatus: async () => status('SOURCE_NOT_READY', { allowedActions: ['VIEW_MODEL'] }),
    submit: async () => assert.fail('an ungranted submission must not be requested')
  });
  assert.deepEqual(outcome, { kind: 'forbidden' });
});

test('known slot state and invalid source identities never reach the submit port', async () => {
  const cases = [
    [status('READY'), { kind: 'ready' }],
    [status('QUEUED', { jobId: 'queue-existing' }), { kind: 'queued', submitted: false }],
    [status('RUNNING', { jobId: 'run-existing' }), { kind: 'running', submitted: false }],
    [status('FAILED'), { kind: 'failed' }],
    [status('UNSUPPORTED'), { kind: 'unsupported' }],
    [status('QUEUE_PAUSED'), { kind: 'paused' }],
    [status('WORKER_UNAVAILABLE'), { kind: 'unavailable' }],
    [status('SOURCE_NOT_READY', { sourceRevisionId: undefined }), { kind: 'not-ready' }],
    [status('SOURCE_NOT_READY', { sourceRevisionId: 'different-revision' }), { kind: 'changed' }],
    [status('SOURCE_NOT_READY', { fileId: 'different-file' }), { kind: 'changed' }],
    [status('SOURCE_NOT_READY', { projectId: '842' }), { kind: 'changed' }]
  ] as const;
  for (const [result, expected] of cases) {
    const outcome = await activateFileBrowserIfc(selection, {
      isCurrent: () => true,
      readStatus: async () => result,
      submit: async () => assert.fail(`${result.state} must never be submitted`)
    });
    assert.deepEqual(outcome, expected, result.state);
  }
});
