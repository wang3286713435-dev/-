import type { connectViewerFrame } from './employee-viewer-channel.mjs';
import { employeeViewerReleaseInput } from './employee-viewer-release-input';

const parentOrigin = 'https://collab.zhuoyusmart.top';
const viewerOrigin = 'https://viewer.zhuoyusmart.top';
const hash = /^[0-9a-f]{64}$/;

export type EmployeeViewerRelease = Readonly<{
  buildId: string;
  frameUrl: string;
  receiverReceiptSha256: string;
  receiverTreeSha256: string;
  channelSha256: string;
  connect: typeof connectViewerFrame;
}>;

/** The release tool verifies the bytes. Runtime binds that pair to one employee project, never to URL input. */
export function bindEmployeeViewerRelease(release: EmployeeViewerRelease | null, origin: string, projectId: number, mode: 'single' | 'overlay' = 'single'):
Readonly<{origin: string; frameUrl: string; connect: typeof connectViewerFrame}> | null {
  if (!release || origin !== parentOrigin || !Number.isSafeInteger(projectId) || projectId <= 0
    || (mode === 'overlay' && projectId !== 844)
    || !/^viewer-[a-zA-Z0-9][a-zA-Z0-9._-]{0,100}$/.test(release.buildId)
    || release.frameUrl !== `${viewerOrigin}/employee-viewer/${release.buildId}/bim-viewer.html`
    || ![release.receiverReceiptSha256, release.receiverTreeSha256, release.channelSha256].every(sha => hash.test(sha))
    || typeof release.connect !== 'function') return null;
  const { frameUrl, connect } = release;
  return Object.freeze({
    origin: viewerOrigin, frameUrl,
    connect(options: Parameters<typeof connect>[0]) {
      const sources = options.payload.modelSources;
      const reference = sources?.[0]?.bootstrap;
      // The picker orders the selected reference first. The shared channel checks all members before transferring a port.
      const validMode = mode === 'single' ? !('modelSources' in options.payload)
        : Array.isArray(sources) && reference?.modelId === options.payload.modelId
          && reference?.revisionId === options.payload.revisionId && reference?.session === options.payload.session
          && new Set(sources.map(source => source.bootstrap.modelId)).size === sources.length;
      if (!options.signal || options.signal.aborted || options.targetOrigin !== viewerOrigin || options.payload.surface !== 'collaboration'
        || options.payload.projectId !== String(projectId) || !validMode) {
        throw new Error('模型预览会话已失效，请重新打开。');
      }
      return connect(options);
    },
  });
}

export function readReleasedEmployeeViewer(projectId: number, mode: 'single' | 'overlay' = 'single') {
  return typeof window !== 'undefined' && window.top === window
    ? bindEmployeeViewerRelease(employeeViewerReleaseInput, window.location.origin, projectId, mode) : null;
}
