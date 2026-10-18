import {
  dataHubBimLwReadyModelsPath,
  dataHubBimLwViewerCatalogPath,
  dataHubBimLwViewerExchangePath,
  dataHubBimLwViewerLaunchPath,
  BIM_LW_VIEWER_SESSION_HEADER,
  type ReadyModelPage,
  type ViewerArtifact,
  type ViewerArtifactCatalog,
  type ViewerLaunch,
  type ViewerSession
} from '@zhuoyu/platform-contracts';

import { http } from '@/app/http';
import type { ApiResponse } from '@/modules/core/api/types';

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
  artifacts: Pick<ViewerArtifact, 'artifactCode' | 'artifactHandle'>[]
): string {
  const fragment = artifacts.find((item) => item.artifactCode === 'FRAGMENTS_MODEL');
  const componentIndex = artifacts.find((item) => item.artifactCode === 'COMPONENT_INDEX');
  const relations = artifacts.find((item) => item.artifactCode === 'RELATIONS');
  if (!fragment || !componentIndex || !relations) {
    throw new Error('轻量化产物不完整，请稍后重试');
  }
  const viewerOrigin = new URL(
    import.meta.env?.VITE_BIM_VIEWER_ORIGIN || 'https://viewer.zhuoyusmart.top'
  ).origin;
  return `${viewerOrigin}/bim-viewer.html`;
}
