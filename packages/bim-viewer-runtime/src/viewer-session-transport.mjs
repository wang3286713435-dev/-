export const VIEWER_SESSION_HEADER = 'X-Zhuoyu-BIM-Viewer-Session';

export function buildViewerArtifactRequest(sessionHandle, rangeStart) {
  if (typeof sessionHandle !== 'string' || !sessionHandle.startsWith('bimsession_')) {
    throw new Error('Viewer 短会话无效，请返回平台重新进入');
  }
  if (rangeStart !== undefined && (!Number.isSafeInteger(rangeStart) || rangeStart <= 0)) {
    throw new RangeError('几何续读偏移无效');
  }
  return {
    cache: 'no-store',
    credentials: 'omit',
    ...(rangeStart === undefined ? {} : {redirect:'error'}),
    headers: {
      Accept: '*/*',
      [VIEWER_SESSION_HEADER]: sessionHandle,
      ...(rangeStart === undefined ? {} : {Range:`bytes=${rangeStart}-`}),
    },
  };
}

export function resolveViewerApiRoot({
  surface,
  projectId,
  dataHubRoot,
  collaborationRoot,
  mobileRoot,
}) {
  const encodedProjectId = encodeURIComponent(projectId);
  if (surface === 'datahub') {
    return endpoint(dataHubRoot, `/api/data-steward/projects/${encodedProjectId}/bim-lw`);
  }
  if (surface === 'collaboration') {
    return endpoint(collaborationRoot, `/api/collaboration/projects/${encodedProjectId}/bim-lw`);
  }
  if (surface === 'mobile') {
    return endpoint(mobileRoot, `/api/mobile/v1/projects/${encodedProjectId}/bim-lw`);
  }
  throw new Error('Viewer 访问端不受支持，请从平台重新进入');
}

function endpoint(root, path) {
  const base = new URL(root);
  const loopback = base.protocol === 'http:'
    && (base.hostname === '127.0.0.1' || base.hostname === 'localhost');
  if (base.protocol !== 'https:' && !loopback) {
    throw new Error('Viewer API 必须使用 HTTPS');
  }
  return new URL(path, base).href.replace(/\/$/, '');
}
