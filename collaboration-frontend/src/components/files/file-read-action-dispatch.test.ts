import assert from 'node:assert/strict';
import test from 'node:test';

import { dispatchFileReadAction } from './file-read-action-dispatch';

test('a preview action calls only the preview request and never the download decision', async () => {
  let previewCalls = 0;
  let downloadCalls = 0;

  const result = await dispatchFileReadAction('PREVIEW', {
    preview: async () => {
      previewCalls += 1;
      return 'preview-ticket';
    },
    download: async () => {
      downloadCalls += 1;
      return 'download-decision';
    }
  });

  assert.deepEqual(result, { action: 'PREVIEW', value: 'preview-ticket' });
  assert.equal(previewCalls, 1);
  assert.equal(downloadCalls, 0);
});
