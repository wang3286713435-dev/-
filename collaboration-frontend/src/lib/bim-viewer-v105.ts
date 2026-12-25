export type EmployeeViewerBootstrap = {
  projectId: string;
  sessionHandle: string;
  modelId: string;
  revisionId: string;
  modelName?: string;
  versionLabel?: string;
  shareUrl?: string;
};

const OPAQUE = /^[A-Za-z0-9][A-Za-z0-9._~-]{0,255}$/;
const PUBLIC_URL_TOKEN = /^[A-Za-z0-9_-][A-Za-z0-9._~-]{0,255}$/;
const PROJECT_ID = /^[1-9]\d{0,18}$/;

export function parseOpaqueRouteId(value: unknown): string {
  const normalized = Array.isArray(value) ? value[0] : value;
  if (typeof normalized !== 'string' || !OPAQUE.test(normalized)) {
    throw new Error('模型查看地址无效');
  }
  return normalized;
}

export function parseEmployeeViewerFragment(
  fragment: string
): EmployeeViewerBootstrap | null {
  const params = new URLSearchParams(fragment.replace(/^#/, ''));
  if ([...params.keys()].some((key) => ![
    'projectId', 'sessionHandle', 'modelId', 'revisionId',
    'modelName', 'versionLabel', 'shareUrl'
  ].includes(key))) return null;
  const projectId = params.get('projectId') ?? '';
  const sessionHandle = params.get('sessionHandle') ?? '';
  const modelId = params.get('modelId') ?? '';
  const revisionId = params.get('revisionId') ?? '';
  if (
    !PROJECT_ID.test(projectId)
    || !OPAQUE.test(sessionHandle)
    || !OPAQUE.test(modelId)
    || !OPAQUE.test(revisionId)
  ) return null;
  const modelName = optionalDisplay(params.get('modelName'));
  const versionLabel = optionalDisplay(params.get('versionLabel'));
  const shareUrl = optionalShareUrl(params.get('shareUrl'));
  return {
    projectId, sessionHandle, modelId, revisionId,
    ...(modelName ? { modelName } : {}),
    ...(versionLabel ? { versionLabel } : {}),
    ...(shareUrl ? { shareUrl } : {})
  };
}

function optionalDisplay(value: string | null): string | undefined {
  const normalized = value?.trim() ?? '';
  return normalized.length > 0 && normalized.length <= 160 ? normalized : undefined;
}

function optionalShareUrl(value: string | null): string | undefined {
  if (!value) return undefined;
  try {
    const url = new URL(value);
    return url.protocol === 'https:' && url.username === '' && url.password === ''
      ? url.toString()
      : undefined;
  } catch {
    return undefined;
  }
}

export type PublicPreviewLaunch = Readonly<{
  shareToken: string;
  handoffToken?: string;
}>;

export function parsePublicPreviewLaunch(fragment: string): PublicPreviewLaunch | null {
  const raw = fragment.replace(/^#/, '');
  if (!raw) return null;
  const ampIndex = raw.indexOf('&');
  if (ampIndex < 0) {
    return PUBLIC_URL_TOKEN.test(raw) ? { shareToken: raw } : null;
  }
  const shareToken = raw.slice(0, ampIndex);
  if (!PUBLIC_URL_TOKEN.test(shareToken)) return null;
  const params = new URLSearchParams(raw.slice(ampIndex + 1));
  const keys = [...params.keys()];
  if (keys.length !== 1 || keys[0] !== 'handoff') return null;
  const handoff = params.get('handoff') ?? '';
  if (!PUBLIC_URL_TOKEN.test(handoff)) return null;
  return { shareToken, handoffToken: handoff };
}

export function parsePublicPreviewToken(fragment: string): string | null {
  const token = fragment.replace(/^#/, '');
  return PUBLIC_URL_TOKEN.test(token) ? token : null;
}

type LocationLike = Pick<Location, 'hash' | 'pathname' | 'search'>;
type HistoryLike = Pick<History, 'replaceState'>;

export function consumePublicPreviewLaunch(
  location: LocationLike,
  history: HistoryLike
): PublicPreviewLaunch | null {
  const launch = parsePublicPreviewLaunch(location.hash);
  if (!launch) return null;
  history.replaceState(null, '', `${location.pathname}${location.search}`);
  return launch;
}

export function consumePublicPreviewToken(
  location: LocationLike,
  history: HistoryLike
): string | null {
  const token = parsePublicPreviewToken(location.hash);
  if (!token) return null;
  history.replaceState(null, '', `${location.pathname}${location.search}`);
  return token;
}
