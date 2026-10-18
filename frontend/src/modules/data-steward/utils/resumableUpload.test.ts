import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { ApiRequestError } from '@/app/http';
import {
  isTransientUploadFailure,
  missingPartNumbers,
  selectedFilesFromInput,
  uploadedBytesForTask,
  type UploadTask
} from './resumableUpload';

test('keeps a selected folder relative hierarchy and finds only missing parts', () => {
  const file = Object.assign(new File(['x'], '平面图.pdf'), {
    webkitRelativePath: '图纸/施工图/平面图.pdf'
  });
  assert.deepEqual(selectedFilesFromInput([file]).map((entry) => entry.relativePath), ['图纸/施工图/平面图.pdf']);
  assert.deepEqual(missingPartNumbers(5, [1, 3, 3, 5]), [2, 4]);
});

test('counts the last uploaded part by its actual byte length', () => {
  const task: UploadTask = {
    key: 'session:1',
    sessionId: 'session',
    entryOrdinal: 1,
    targetDirectoryId: 'ldh_opaque',
    relativePath: '资料/模型.ifc',
    originalName: '模型.ifc',
    sizeBytes: 33,
    lastModified: 1,
    startedAtEpochMs: 1,
    updatedAtEpochMs: 1,
    chunkSizeBytes: 16,
    partCount: 3,
    receivedPartNumbers: [1, 3],
    state: 'UPLOADING'
  };

  assert.equal(uploadedBytesForTask(task), 17);
});

test('retries only safely transient upload failures', () => {
  assert.equal(isTransientUploadFailure(new ApiRequestError('网关忙', 'UPSTREAM', 503, undefined)), true);
  assert.equal(isTransientUploadFailure(new ApiRequestError('权限已撤销', 'FILE_UPLOAD_PERMISSION_REVOKED', 403, undefined)), false);
  assert.equal(isTransientUploadFailure(new Error('Network Error')), true);
  assert.equal(isTransientUploadFailure(new Error('上传会话已过期')), false);
});

test('sends model and ordinary files through the same resumable upload session', () => {
  const browser = readFileSync(
    new URL('../components/AssetProjectFileBrowser.vue', import.meta.url),
    'utf8'
  );

  assert.doesNotMatch(browser, /requiresModelUploadIntent|genericEntries/);
  assert.match(browser, /coordinator\.start\(activeDir\.value, entries\)/);
  assert.match(browser, /coordinator\.resumeWithFiles\(entries\)/);
});
