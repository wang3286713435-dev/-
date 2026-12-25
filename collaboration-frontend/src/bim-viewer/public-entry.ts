import '@zhuoyu/bim-viewer-runtime/style.css';
import './public-viewer-host.css';
import {
  mountViewer,
  type ViewerHandle,
  type ViewerReviewAccountHost
} from '@zhuoyu/bim-viewer-runtime/mount';
import type { ReviewStore } from '@zhuoyu/bim-viewer-runtime/review-contract';
import type { ProjectSingleViewerCapability } from '@/api/project-single-viewer-bootstrap';
import { consumePublicPreviewLaunch } from '@/lib/bim-viewer-v105';
import { employeeViewerReleaseInput } from '@/lib/employee-viewer-release-input';
import { createPublicShareReview, type PublicShareReviewHandle } from './public-review-adapter';
import {
  prepareEmployeeIntranetViewer,
  prepareFastPublicUnifiedViewer
} from './public-viewer-bridge';

const CONNECT_TYPE = 'zhuoyu:public-viewer:connect';
const READY_TYPE = 'zhuoyu:public-viewer:ready';
const ERROR_TYPE = 'zhuoyu:public-viewer:error';

const buildId = employeeViewerReleaseInput.buildId;
document.documentElement.dataset.viewerBuild = buildId;

let activeAbort: AbortController | null = null;
let activeHandle: ViewerHandle | null = null;
let activeReview: PublicShareReviewHandle | null = null;
let activeViewResetCleanup: (() => void) | null = null;
let connected = false;

function renderBootstrapMessage(message: string): void {
  const root = document.querySelector('#app');
  if (!root) return;
  const wrapper = document.createElement('main');
  wrapper.setAttribute('role', 'alert');
  wrapper.style.cssText =
    'align-items:center;background:#edf3fa;color:#152033;display:flex;flex-direction:column;gap:8px;height:100dvh;justify-content:center;padding:24px;text-align:center;';
  const title = document.createElement('strong');
  title.textContent = '模型预览暂时无法启动';
  const detail = document.createElement('p');
  detail.style.cssText = 'color:#64748b;margin:0;font-size:14px;';
  detail.textContent = message;
  wrapper.append(title, detail);
  root.replaceChildren(wrapper);
}

function polishPublicReviewPanel(doc: Document): void {
  const panel = doc.querySelector<HTMLElement>('.viewer-review-panel');
  if (!panel) return;
  panel.setAttribute('aria-label', '共享视点');
  const heading = panel.querySelector<HTMLElement>('header strong');
  if (heading) heading.textContent = '共享视点';
  const input = panel.querySelector<HTMLInputElement>('input[maxlength]');
  if (input) {
    input.placeholder = '视点名称';
    input.setAttribute('aria-label', '视点名称');
  }
  const deletedLabel = panel.querySelector<HTMLElement>('label');
  if (deletedLabel) deletedLabel.hidden = true;
  for (const button of panel.querySelectorAll<HTMLButtonElement>('.viewer-review-row button')) {
    if (button.textContent === '截图批注') {
      button.hidden = true;
    }
  }
}

function attachViewResetButton(doc: Document, viewer: ViewerHandle): () => void {
  const fullscreenBtn = doc.getElementById('fullscreen');
  if (!fullscreenBtn) return () => {};
  const previousHidden = fullscreenBtn.hidden;
  const button = doc.createElement('button');
  button.id = 'view-reset';
  button.type = 'button';
  button.className = 'viewer-toolbar__button';
  button.title = '重置视图';
  button.setAttribute('aria-label', '重置视图');
  button.disabled = true;

  const svg = doc.createElementNS('http://www.w3.org/2000/svg', 'svg');
  for (const [k, v] of Object.entries({
    width: '20',
    height: '20',
    viewBox: '0 0 24 24',
    fill: 'none',
    stroke: 'currentColor',
    'stroke-width': '2',
    'stroke-linecap': 'round',
    'stroke-linejoin': 'round',
    'aria-hidden': 'true'
  })) {
    svg.setAttribute(k, v);
  }
  const arrow = doc.createElementNS(svg.namespaceURI, 'path');
  arrow.setAttribute('d', 'M3 10a9 9 0 1 1 2.8 8.6 M3 4v6h6');
  svg.append(arrow);
  const label = doc.createElement('span');
  label.className = 'viewer-toolbar__label';
  label.textContent = '重置';
  button.append(svg, label);
  fullscreenBtn.before(button);
  fullscreenBtn.hidden = true;

  const life = new AbortController();
  let launchSnapshot: ReturnType<ViewerHandle['captureViewpoint']> | null = null;
  let resetting = false;

  const tryCaptureInitial = () => {
    if (life.signal.aborted || launchSnapshot || !viewer.getState().ready) return;
    try {
      launchSnapshot = viewer.captureViewpoint();
      button.disabled = false;
    } catch {
      // Wait for semantic index to settle.
    }
  };

  let unsubscribe: (() => void) | null = null;
  void viewer.ready.then(
    () => {
      if (life.signal.aborted) return;
      unsubscribe = viewer.subscribe(tryCaptureInitial);
      tryCaptureInitial();
    },
    () => {}
  );

  button.addEventListener(
    'click',
    async () => {
      if (resetting || !launchSnapshot || !viewer.getState().ready) return;
      resetting = true;
      button.disabled = true;
      try {
        if (viewer.getState().roaming?.active) {
          await viewer.execute({ type: 'roam.exit' });
        }
        await viewer.execute({ type: 'measurement.clear' });
        for (const tool of viewer.getState().tools) {
          if (tool.kind === 'dimensions') {
            await viewer.execute({ type: 'tool.close', id: tool.id });
          }
        }
        await viewer.restoreViewpoint(launchSnapshot, { signal: life.signal });
        const statusEl = doc.getElementById('status');
        if (statusEl) statusEl.textContent = '已重置视图';
      } catch {
        // Keep viewer interactive on cancel/error.
      } finally {
        resetting = false;
        if (!life.signal.aborted) button.disabled = false;
      }
    },
    { signal: life.signal }
  );

  return () => {
    life.abort();
    unsubscribe?.();
    button.remove();
    fullscreenBtn.hidden = previousHidden;
  };
}

async function disposeActive(): Promise<void> {
  activeAbort?.abort();
  activeAbort = null;
  activeViewResetCleanup?.();
  activeViewResetCleanup = null;
  activeReview?.dispose();
  activeReview = null;
  const handle = activeHandle;
  activeHandle = null;
  await handle?.dispose();
}

type ConnectPayload = {
  publicToken?: unknown;
  employeePayload?: unknown;
  title?: unknown;
};

async function mountPublicToken(
  publicToken: string,
  port: MessagePort | null,
  autoPromptGuest: boolean,
  handoffToken?: string
): Promise<void> {
  await disposeActive();
  const abort = new AbortController();
  activeAbort = abort;
  try {
    const prepared = await prepareFastPublicUnifiedViewer(publicToken, {
      signal: abort.signal
    });
    document.title = prepared.title;

    let reviewMountOption:
      | Readonly<{ projectId: string; store: ReviewStore; account?: ViewerReviewAccountHost }>
      | undefined;
    let reviewHandle: PublicShareReviewHandle | null = null;
    const isFederation = prepared.isFederation === true;
    if (prepared.projectId && /^\d+$/.test(prepared.projectId)) {
      reviewHandle = createPublicShareReview(document, {
        projectId: prepared.projectId,
        autoPromptGuest: isFederation ? false : autoPromptGuest,
        allowVisitorViewpoints: isFederation,
        ...(handoffToken ? { handoffToken } : {}),
        ...(prepared.previewSessionToken ? { previewSessionToken: prepared.previewSessionToken } : {})
      });
      activeReview = reviewHandle;
      reviewMountOption = {
        projectId: reviewHandle.projectId,
        store: reviewHandle.store as unknown as ReviewStore,
        account: {
          getState: () => reviewHandle!.account.getState() as ReturnType<ViewerReviewAccountHost['getState']>,
          subscribe: (listener) =>
            reviewHandle!.account.subscribe((next) =>
              listener(next as ReturnType<ViewerReviewAccountHost['getState']>)
            ),
          check: async (opts) => {
            await reviewHandle!.account.check(opts);
          },
          open: (opts) => reviewHandle!.account.open(opts)
        }
      };
    }

    const handle = mountViewer({
      mode: 'sample',
      title: prepared.title,
      workerPath: '/bim-viewer/fragments-worker.mjs',
      sampleFetch: prepared.sampleFetch,
      ...(isFederation ? { sampleFederation: true } : {}),
      ...(prepared.geometryUnit ? { geometryUnit: prepared.geometryUnit } : {}),
      ...(prepared.accessValidity ? { accessValidity: prepared.accessValidity } : {}),
      ...(reviewMountOption ? { review: reviewMountOption } : {}),
      ...(isFederation && reviewHandle
        ? {
            onSaveAlignment: async ({
              modelKey,
              transform
            }: {
              modelKey: string;
              transform: {
                dx: number;
                dy: number;
                dz: number;
                yawDeg: number;
                pivot: readonly [number, number, number];
                method?: string;
              };
            }) => {
              await reviewHandle!.saveOverlayAlignment(modelKey, {
                dx: transform.dx,
                dy: transform.dy,
                dz: transform.dz,
                yawDeg: transform.yawDeg,
                pivot: [...transform.pivot],
                method: transform.method
              });
            },
            onAlignmentLoginRequired: () => {
              void reviewHandle!.account.open();
            }
          }
        : {}),
      enableLevelOrbit: true,
      signal: abort.signal
    });
    activeHandle = handle;
    polishPublicReviewPanel(document);
    activeViewResetCleanup = attachViewResetButton(document, handle);
    await handle.ready;
    port?.postMessage({ type: READY_TYPE, buildId: prepared.buildId });
  } catch (error) {
    if (abort.signal.aborted) return;
    const message = error instanceof Error && error.message.trim()
      ? error.message
      : '模型预览暂时无法打开，请稍后重试。';
    renderBootstrapMessage(message);
    port?.postMessage({ type: ERROR_TYPE, message });
  }
}

async function handleConnect(port: MessagePort, payload: ConnectPayload): Promise<void> {
  const publicToken = typeof payload.publicToken === 'string' ? payload.publicToken : '';
  const employeePayload = payload.employeePayload && typeof payload.employeePayload === 'object'
    ? payload.employeePayload as ProjectSingleViewerCapability
    : null;
  if (!employeePayload && publicToken) {
    await mountPublicToken(publicToken, port, true);
    return;
  }
  await disposeActive();
  const abort = new AbortController();
  activeAbort = abort;
  try {
    const title = typeof payload.title === 'string' ? payload.title : undefined;
    if (!employeePayload) {
      throw new Error('模型预览参数缺失，请重新打开。');
    }
    const prepared = await prepareEmployeeIntranetViewer(employeePayload, {
      signal: abort.signal,
      title
    });
    document.title = prepared.title;
    const handle = mountViewer({
      mode: 'sample',
      title: prepared.title,
      workerPath: '/bim-viewer/fragments-worker.mjs',
      sampleFetch: prepared.sampleFetch,
      enableLevelOrbit: true,
      signal: abort.signal
    });
    activeHandle = handle;
    await handle.ready;
    port.postMessage({ type: READY_TYPE, buildId: prepared.buildId });
  } catch (error) {
    if (abort.signal.aborted) return;
    const message = error instanceof Error && error.message.trim()
      ? error.message
      : '模型预览暂时无法打开，请稍后重试。';
    renderBootstrapMessage(message);
    port.postMessage({ type: ERROR_TYPE, message });
  }
}

if (window.parent === window) {
  // Direct top-level public share link (/public/model-preview#<token>[&handoff=<ticket>])
  const launch = consumePublicPreviewLaunch(window.location, window.history);
  if (launch) {
    void mountPublicToken(launch.shareToken, null, true, launch.handoffToken);
  } else {
    renderBootstrapMessage('公开预览链接无效或已被浏览器清除，请重新复制完整分享链接打开。');
  }
} else {
  window.addEventListener('message', (event: MessageEvent) => {
    if (connected) return;
    if (event.origin !== window.location.origin) return;
    if (event.source !== window.parent || window.parent === window) return;
    const data = event.data as { type?: unknown } | null;
    if (!data || data.type !== CONNECT_TYPE) return;
    const port = event.ports?.[0];
    if (!port) return;
    connected = true;
    port.onmessage = (portEvent: MessageEvent) => {
      const payload = portEvent.data && typeof portEvent.data === 'object'
        ? portEvent.data as ConnectPayload
        : {};
      void handleConnect(port, payload);
    };
    port.start();
  });
}

window.addEventListener('pagehide', () => {
  void disposeActive();
});

window.addEventListener('beforeunload', () => {
  void disposeActive();
});
