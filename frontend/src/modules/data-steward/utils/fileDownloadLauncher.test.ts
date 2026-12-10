import assert from 'node:assert/strict';
import test from 'node:test';

import { readFileSync } from 'node:fs';

import { launchControlledDownload, type DownloadLaunchEnvironment } from './fileDownloadLauncher.ts';

test('starts a controlled download through a hidden frame without opening a window', () => {
  const appended: unknown[] = [];
  const frame = {
    src: '',
    hidden: false,
    referrerPolicy: '',
    setAttribute() {},
    remove() {}
  };
  const environment: DownloadLaunchEnvironment = {
    createFrame: () => frame,
    appendFrame: candidate => appended.push(candidate)
  };

  launchControlledDownload('https://download.example.test/file-ticket', environment);

  assert.equal(frame.src, 'https://download.example.test/file-ticket');
  assert.equal(frame.hidden, true);
  assert.equal(frame.referrerPolicy, 'no-referrer');
  assert.deepEqual(appended, [frame]);
});

test('does not expire the hidden frame while a large download may still be active', () => {
  const source = readFileSync(new URL('./fileDownloadLauncher.ts', import.meta.url), 'utf8');

  assert.doesNotMatch(source, /setTimeout|DOWNLOAD_FRAME_LIFETIME/);
});

test('file manager download actions use the hidden channel without DataHub preview popups', () => {
  const browser = readFileSync(new URL('../components/AssetProjectFileBrowser.vue', import.meta.url), 'utf8');
  const detail = readFileSync(new URL('../pages/AssetProjectDetailPage.vue', import.meta.url), 'utf8');

  assert.doesNotMatch(browser, /function openNativePreview|function openGlandarPreviewOrSubmit/);
  assert.match(browser, /function openControlledFileAccess[\s\S]{0,600}launchControlledDownload\(ticket\.accessUrl\)/);
  assert.match(detail, /async function downloadSelectedFile[\s\S]{0,360}launchControlledDownload\(ticket\.accessUrl\)/);
  assert.doesNotMatch(detail, /openFileAccess\('PREVIEW'/);
});

test('batch download links also use the hidden download channel', () => {
  const browser = readFileSync(new URL('../components/AssetProjectFileBrowser.vue', import.meta.url), 'utf8');

  assert.match(browser, /function openBatchDownloadLink[\s\S]{0,260}launchControlledDownload\(item\.accessUrl\)/);
});
