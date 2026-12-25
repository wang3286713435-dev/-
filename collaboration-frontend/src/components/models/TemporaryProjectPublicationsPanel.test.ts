import test from 'node:test';
import assert from 'node:assert/strict';
import {
  appendViewerHandoffToken,
  cosRetentionLabel,
  qrDownloadFileName,
  resolveLightweightEngineStatus,
  resolveSafePublicViewerUrl,
  rewritePreviewUrlForIntranet,
  temporaryPublicationStageLabel
} from './temporary-publications-panel';
import { parsePublicPreviewLaunch } from '@/lib/bim-viewer-v105';

test('resolveSafePublicViewerUrl allows https and local dev urls but blocks javascript/http remotes', () => {
  assert.deepEqual(
    resolveSafePublicViewerUrl('https://viewer.zhuoyusmart.top/public/model-preview#bmshare_123'),
    { ok: true, url: 'https://viewer.zhuoyusmart.top/public/model-preview#bmshare_123' }
  );
  assert.deepEqual(
    resolveSafePublicViewerUrl('http://localhost:5173/public/model-preview#tok'),
    { ok: true, url: 'http://localhost:5173/public/model-preview#tok' }
  );
  assert.deepEqual(
    resolveSafePublicViewerUrl('http://192.168.1.22:15174/public/model-preview#tok'),
    { ok: true, url: 'http://192.168.1.22:15174/public/model-preview#tok' }
  );
  assert.equal(resolveSafePublicViewerUrl('javascript:alert(1)').ok, false);
  assert.equal(resolveSafePublicViewerUrl('http://viewer.zhuoyusmart.top/public/model-preview#tok').ok, false);
  assert.equal(resolveSafePublicViewerUrl(null).ok, false);
});

test('stage, COS retention and QR download file name helpers reflect pipeline states cleanly', () => {
  assert.equal(temporaryPublicationStageLabel('UPLOADING_COS'), '上传 COS 中');
  assert.equal(temporaryPublicationStageLabel('VERIFYING_VIEWER'), '校验 Viewer 中');
  assert.equal(temporaryPublicationStageLabel('PUBLISHED'), '已发布（有效）');

  assert.match(cosRetentionLabel({ cosReady: true, cosCleaned: false }), /宽限期内保留/);
  assert.match(cosRetentionLabel({ cosReady: false, cosCleaned: true }), /已清理/);
  assert.match(cosRetentionLabel({ cosReady: false, cosCleaned: false }), /尚未就绪/);

  assert.equal(qrDownloadFileName('C塔施工图.ifc', 'v2', 'svg'), 'C塔施工图-v2-qr.svg');
  assert.equal(qrDownloadFileName('model / test.ifc', 'v1', 'png'), 'model-test-v1-qr.png');
});

test('rewritePreviewUrlForIntranet rewrites public preview links to active 192.168 origin', () => {
  assert.equal(
    rewritePreviewUrlForIntranet(
      'https://collab.zhuoyusmart.top/public/model-preview#bmshare_123',
      'http://192.168.1.22:15174'
    ),
    'http://192.168.1.22:15174/public/model-preview#bmshare_123'
  );
  assert.equal(
    rewritePreviewUrlForIntranet(
      'https://collab.zhuoyusmart.top/public/model-preview#bmshare_123',
      'https://collab.zhuoyusmart.top'
    ),
    'https://collab.zhuoyusmart.top/public/model-preview#bmshare_123'
  );
  assert.equal(
    rewritePreviewUrlForIntranet(
      'https://other.example.com/custom-path#abc',
      'http://192.168.1.22:15174'
    ),
    'https://other.example.com/custom-path#abc'
  );
});

test('appendViewerHandoffToken and parsePublicPreviewLaunch preserve shareToken and handoffToken in URL fragment', () => {
  const base = 'https://viewer-preview.zhuoyusmart.top/public/model-preview#CTcd-QNzYgPQF5LgJHk5GuGIyfMEAoCrwHyn9Kzx4ao';
  const withHandoff = appendViewerHandoffToken(base, 'handoff_abc123_XYZ');
  assert.equal(
    withHandoff,
    'https://viewer-preview.zhuoyusmart.top/public/model-preview#CTcd-QNzYgPQF5LgJHk5GuGIyfMEAoCrwHyn9Kzx4ao&handoff=handoff_abc123_XYZ'
  );
  const parsed = parsePublicPreviewLaunch(new URL(withHandoff).hash);
  assert.deepEqual(parsed, {
    shareToken: 'CTcd-QNzYgPQF5LgJHk5GuGIyfMEAoCrwHyn9Kzx4ao',
    handoffToken: 'handoff_abc123_XYZ'
  });
  const plain = parsePublicPreviewLaunch(new URL(base).hash);
  assert.deepEqual(plain, {
    shareToken: 'CTcd-QNzYgPQF5LgJHk5GuGIyfMEAoCrwHyn9Kzx4ao'
  });
});

test('resolveLightweightEngineStatus maps worker & queue states into idle/running/error dots', () => {
  const idle = resolveLightweightEngineStatus({
    workerAvailable: true,
    workerStatusMessage: '本机轻量化引擎运行中（内网高速转换 → 自动上传 COS 外网访问）',
    inProgressItems: []
  });
  assert.equal(idle.kind, 'idle');
  assert.equal(idle.label, '休眠');

  const running = resolveLightweightEngineStatus({
    workerAvailable: true,
    workerStatusMessage: '本机轻量化引擎运行中',
    inProgressItems: [{ stage: 'CONVERTING' } as never]
  });
  assert.equal(running.kind, 'running');
  assert.equal(running.label, '轻量化运行中');
  assert.match(running.detail, /1 个模型/);

  const warming = resolveLightweightEngineStatus({
    workerAvailable: true,
    workerStatusMessage: '本机轻量化引擎预热中',
    inProgressItems: []
  });
  assert.equal(warming.kind, 'running');
  assert.equal(warming.label, '轻量化运行中');

  const failedOnlyIdle = resolveLightweightEngineStatus({
    workerAvailable: true,
    workerStatusMessage: '本机轻量化引擎运行中',
    inProgressItems: [{ stage: 'FAILED' } as never]
  });
  assert.equal(failedOnlyIdle.kind, 'idle');
  assert.equal(failedOnlyIdle.label, '休眠');

  const error = resolveLightweightEngineStatus({
    workerAvailable: false,
    workerStatusMessage: '本机轻量化引擎未就绪',
    inProgressItems: []
  });
  assert.equal(error.kind, 'error');
  assert.equal(error.label, '异常');
  assert.match(error.detail, /未就绪/);
});
