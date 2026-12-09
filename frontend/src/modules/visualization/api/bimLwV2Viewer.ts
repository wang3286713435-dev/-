import {
  BIM_LW_VIEWER_ACTIONS,
  BIM_LW_VIEWER_SESSION_HEADER,
  dataHubBimLwReadyModelsPath,
  dataHubBimLwViewerCatalogPath,
  dataHubBimLwViewerExchangePath,
  dataHubBimLwViewerLaunchPath,
  type ReadyModelPage,
  type ViewerAction,
  type ViewerArtifact,
  type ViewerArtifactCatalog,
  type ViewerLaunch,
  type ViewerSession
} from '@zhuoyu/platform-contracts';
import type {
  ViewerAllowedAction,
  ViewerBootstrap
} from '@zhuoyu/bim-viewer-runtime/bootstrap-channel';

import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';

const KNOWN_VIEWER_ACTIONS = new Set<string>(BIM_LW_VIEWER_ACTIONS);

function normalizeAllowedActions(values: readonly string[] | undefined): ViewerAllowedAction[] {
  if (!Array.isArray(values)) {
    throw new Error('轻量化模型预览动作未授权');
  }
  const unique: ViewerAllowedAction[] = [];
  const seen = new Set<string>();
  for (const action of values) {
    if (typeof action !== 'string' || !KNOWN_VIEWER_ACTIONS.has(action) || seen.has(action)) {
      throw new Error('轻量化模型预览动作无效');
    }
    seen.add(action);
    unique.push(action as ViewerAllowedAction);
  }
  return unique;
}

export function resolveDataHubViewerAllowedActions(
  launchAllowedActions?: readonly ViewerAction[],
  sessionAllowedActions?: readonly ViewerAction[]
): ViewerAllowedAction[] {
  const sessionActions = normalizeAllowedActions(sessionAllowedActions);
  if (launchAllowedActions === undefined) {
    return sessionActions;
  }
  const launchSet = new Set(normalizeAllowedActions(launchAllowedActions));
  return sessionActions.filter((action) => launchSet.has(action));
}

export async function fetchDataHubBimLwReadyModels(
  projectId: string,
  pageSize = 50,
  cursor?: string | null
): Promise<ReadyModelPage> {
  const { data } = await http.get<ApiResponse<ReadyModelPage>>(
    dataHubBimLwReadyModelsPath(projectId),
    { params: { pageSize, cursor: cursor || undefined } }
  );
  return data.data;
}

export async function createDataHubBimLwViewerLaunch(
  projectId: string,
  modelId: string,
  revisionId: string
): Promise<ViewerLaunch> {
  const { data } = await http.post<ApiResponse<ViewerLaunch>>(
    dataHubBimLwViewerLaunchPath(projectId, modelId, revisionId)
  );
  return data.data;
}

export async function exchangeDataHubBimLwViewerLaunch(
  projectId: string,
  launchCode: string
): Promise<ViewerSession> {
  const { data } = await http.post<ApiResponse<ViewerSession>>(
    dataHubBimLwViewerExchangePath(projectId),
    { launchCode }
  );
  return data.data;
}

export async function fetchDataHubBimLwViewerCatalog(
  projectId: string,
  sessionHandle: string
): Promise<ViewerArtifactCatalog> {
  const { data } = await http.get<ApiResponse<ViewerArtifactCatalog>>(
    dataHubBimLwViewerCatalogPath(projectId),
    { headers: { [BIM_LW_VIEWER_SESSION_HEADER]: sessionHandle } }
  );
  return data.data;
}

export function buildDataHubBimLwViewerUrl(
  projectId: string,
  modelId: string,
  revisionId: string,
  sessionHandle: string,
  artifacts: Pick<ViewerArtifact, 'artifactCode' | 'artifactHandle'>[],
  allowedActions?: readonly ViewerAction[]
): string {
  const fragment = artifacts.find((item) => item.artifactCode === 'FRAGMENTS_MODEL');
  const componentIndex = artifacts.find((item) => item.artifactCode === 'COMPONENT_INDEX');
  const relations = artifacts.find((item) => item.artifactCode === 'RELATIONS');
  const properties = artifacts.find((item) => item.artifactCode === 'PROPERTIES');

  let requiresComponentList = true;
  let requiresProperties = false;

  if (allowedActions !== undefined) {
    const normalized = normalizeAllowedActions(allowedActions);
    if (!normalized.includes('VIEW_MODEL')) {
      throw new Error('轻量化模型预览未授权');
    }
    requiresComponentList = normalized.includes('VIEW_COMPONENT_LIST');
    requiresProperties = normalized.includes('VIEW_COMPONENT_PROPERTIES');
  }

  if (
    !fragment
    || (requiresComponentList && (!componentIndex || !relations))
    || (requiresProperties && !properties)
  ) {
    throw new Error('轻量化产物不完整，请稍后重试');
  }
  const viewerOrigin = new URL(
    import.meta.env?.VITE_BIM_VIEWER_ORIGIN || 'https://viewer.zhuoyusmart.top'
  ).origin;
  return `${viewerOrigin}/bim-viewer.html`;
}

export function buildDataHubBimLwViewerBootstrap(options: {
  projectId: string;
  modelId: string;
  revisionId: string;
  launch?: Pick<ViewerLaunch, 'allowedActions'>;
  session: Pick<ViewerSession, 'sessionHandle' | 'allowedActions'>;
  catalog: Pick<ViewerArtifactCatalog, 'artifacts'>;
}): ViewerBootstrap {
  const { projectId, modelId, revisionId, launch, session, catalog } = options;
  const allowedActions = resolveDataHubViewerAllowedActions(
    launch?.allowedActions,
    session.allowedActions
  );
  if (!allowedActions.includes('VIEW_MODEL')) {
    throw new Error('轻量化模型预览未授权');
  }

  const byCode = new Map<ViewerArtifact['artifactCode'], ViewerArtifact>();
  for (const artifact of catalog.artifacts) {
    byCode.set(artifact.artifactCode, artifact);
  }

  const fragment = byCode.get('FRAGMENTS_MODEL');
  const componentIndex = byCode.get('COMPONENT_INDEX');
  const relations = byCode.get('RELATIONS');
  const requiresComponentList = allowedActions.includes('VIEW_COMPONENT_LIST');
  const requiresProperties = allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
  const properties = requiresProperties ? byCode.get('PROPERTIES') : undefined;
  const metadata = byCode.get('MODEL_METADATA');

  if (
    !fragment
    || (requiresComponentList && (!componentIndex || !relations))
    || (requiresProperties && !properties)
  ) {
    throw new Error('轻量化产物不完整，请稍后重试');
  }

  const base = {
    surface: 'datahub' as const,
    projectId,
    modelId,
    revisionId,
    session: session.sessionHandle,
    fragment: fragment.artifactHandle,
    ...(Number.isSafeInteger(fragment.sizeBytes) && fragment.sizeBytes > 0
      ? { fragmentSizeBytes: fragment.sizeBytes }
      : {}),
    ...(/^[a-f0-9]{64}$/.test(fragment.checksum)
      ? { fragmentSha256: fragment.checksum }
      : {}),
    ...(properties
      ? {
          properties: properties.artifactHandle,
          ...(Number.isSafeInteger(properties.sizeBytes) && properties.sizeBytes > 0
            ? { propertiesSizeBytes: properties.sizeBytes }
            : {})
        }
      : {}),
    ...(metadata
      ? {
          metadata: metadata.artifactHandle,
          ...(Number.isSafeInteger(metadata.sizeBytes) && metadata.sizeBytes > 0
            ? { metadataSizeBytes: metadata.sizeBytes }
            : {})
        }
      : {})
  };

  if (requiresComponentList) {
    return {
      ...base,
      componentIndex: componentIndex!.artifactHandle,
      relations: relations!.artifactHandle,
      allowedActions
    };
  }

  const modelOnlyActions = allowedActions.filter(
    (action): action is Exclude<ViewerAllowedAction, 'VIEW_COMPONENT_LIST'> =>
      action !== 'VIEW_COMPONENT_LIST'
  );
  return {
    ...base,
    allowedActions: modelOnlyActions
  };
}
