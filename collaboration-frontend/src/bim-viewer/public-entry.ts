import '@zhuoyu/bim-viewer-runtime/style.css';
import { mountViewer, type ViewerHandle } from '@zhuoyu/bim-viewer-runtime/mount';
import type { ProjectSingleViewerCapability } from '@/api/project-single-viewer-bootstrap';
import { employeeViewerReleaseInput } from '@/lib/employee-viewer-release-input';
import { prepareEmployeeIntranetViewer, preparePublicUnifiedViewer } from './public-viewer-bridge';

const CONNECT_TYPE = 'zhuoyu:public-viewer:connect';
const READY_TYPE = 'zhuoyu:public-viewer:ready';
const ERROR_TYPE = 'zhuoyu:public-viewer:error';

const buildId = employeeViewerReleaseInput.buildId;
document.documentElement.dataset.viewerBuild = buildId;

let activeAbort: AbortController | null = null;
let activeHandle: ViewerHandle | null = null;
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

async function disposeActive(): Promise<void> {
  activeAbort?.abort();
  activeAbort = null;
  const handle = activeHandle;
  activeHandle = null;
  await handle?.dispose();
}

type ConnectPayload = {
  publicToken?: unknown;
  employeePayload?: unknown;
  title?: unknown;
};

async function handleConnect(port: MessagePort, payload: ConnectPayload): Promise<void> {
  await disposeActive();
  const abort = new AbortController();
  activeAbort = abort;
  try {
    const publicToken = typeof payload.publicToken === 'string' ? payload.publicToken : '';
    const employeePayload = payload.employeePayload && typeof payload.employeePayload === 'object'
      ? payload.employeePayload as ProjectSingleViewerCapability
      : null;
    const title = typeof payload.title === 'string' ? payload.title : undefined;
    const prepared = employeePayload
      ? await prepareEmployeeIntranetViewer(employeePayload, { signal: abort.signal, title })
      : await preparePublicUnifiedViewer(publicToken, { signal: abort.signal });
    document.title = prepared.title;
    const handle = mountViewer({
      mode: 'sample',
      title: prepared.title,
      workerPath: '/bim-viewer/fragments-worker.mjs',
      sampleFetch: prepared.sampleFetch,
      ...(prepared.accessValidity ? { accessValidity: prepared.accessValidity } : {}),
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

window.addEventListener('pagehide', () => {
  void disposeActive();
});

window.addEventListener('beforeunload', () => {
  void disposeActive();
});
