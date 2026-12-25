import type {
  TemporaryPublicationItem,
  TemporaryPublicationListResponse,
  TemporaryPublicationStage
} from '@/api/temporary-publications';
import { isLocalIntranetOrigin } from '@/api/office-upload';

export type LightweightEngineStatusKind = 'idle' | 'running' | 'error';

export type LightweightEngineStatus = {
  kind: LightweightEngineStatusKind;
  label: '休眠' | '轻量化运行中' | '异常';
  detail: string;
};

export function resolveLightweightEngineStatus(
  data: Pick<TemporaryPublicationListResponse, 'workerAvailable' | 'workerStatusMessage' | 'inProgressItems'> | null,
  loadError?: string | null
): LightweightEngineStatus {
  if (loadError) {
    return {
      kind: 'error',
      label: '异常',
      detail: loadError
    };
  }
  if (!data) {
    return {
      kind: 'idle',
      label: '休眠',
      detail: '正在检测本机轻量化引擎状态…'
    };
  }
  const activeCount = data.inProgressItems.filter((item) => item.stage !== 'FAILED').length;
  if (data.workerAvailable === false) {
    return {
      kind: 'error',
      label: '异常',
      detail: data.workerStatusMessage?.trim() || '本机轻量化引擎未就绪，请检查本机 Worker 或 Docker 服务状态。'
    };
  }
  const warmingUp = Boolean(data.workerStatusMessage?.includes('预热'));
  if (activeCount > 0 || warmingUp) {
    return {
      kind: 'running',
      label: '轻量化运行中',
      detail: activeCount > 0
        ? `当前有 ${activeCount} 个模型正在轻量化转换或上传 COS。`
        : (data.workerStatusMessage?.trim() || '本机轻量化引擎预热中，任务可正常排队。')
    };
  }
  return {
    kind: 'idle',
    label: '休眠',
    detail: '本机轻量化引擎运行正常，当前处于待机休眠状态，随时可响应转换任务。'
  };
}

export type SafeViewerOpenResult =
  | { ok: true; url: string }
  | { ok: false; message: string };

const STAGE_LABELS: Record<TemporaryPublicationStage, string> = {
  QUEUED: '排队中',
  CONVERTING: '本机轻量化中',
  UPLOADING_COS: '上传 COS 中',
  VERIFYING_VIEWER: '校验 Viewer 中',
  PUBLISHED: '已发布（有效）',
  FAILED: '发布失败',
  EXPIRED: '已过期'
};

export function temporaryPublicationStageLabel(stage: TemporaryPublicationStage): string {
  return STAGE_LABELS[stage];
}

export function cosRetentionLabel(item: Pick<TemporaryPublicationItem, 'cosReady' | 'cosCleaned'>): string {
  if (item.cosCleaned) {
    return 'COS 产物已清理，重新发布将重新生成轻量化包';
  }
  if (item.cosReady) {
    return 'COS 产物宽限期内保留，续期可快速恢复预览';
  }
  return 'COS 产物尚未就绪，重新发布将重新生成';
}

export function rewritePreviewUrlForIntranet(
  rawUrl: string | null | undefined,
  currentOrigin?: string
): string | null | undefined {
  if (!rawUrl || !currentOrigin || !isLocalIntranetOrigin(currentOrigin)) {
    return rawUrl;
  }
  try {
    const parsed = new URL(rawUrl.trim());
    if (parsed.pathname !== '/public/model-preview') {
      return rawUrl;
    }
    const target = new URL(currentOrigin);
    parsed.protocol = target.protocol;
    parsed.host = target.host;
    return parsed.toString();
  } catch {
    return rawUrl;
  }
}

export function resolveSafePublicViewerUrl(rawUrl: string | null | undefined): SafeViewerOpenResult {
  const trimmed = rawUrl?.trim();
  if (!trimmed) {
    return { ok: false, message: '公开预览链接尚未生成。' };
  }
  try {
    const parsed = new URL(trimmed);
    const isHttps = parsed.protocol === 'https:';
    const isLocalHttp = parsed.protocol === 'http:' && isLocalIntranetOrigin(parsed.origin);
    if (!isHttps && !isLocalHttp) {
      return { ok: false, message: '预览链接协议不受信任，已阻止打开。' };
    }
    return { ok: true, url: parsed.toString() };
  } catch {
    return { ok: false, message: '预览链接格式无效，无法打开。' };
  }
}

export function appendViewerHandoffToken(viewerUrl: string, handoffToken: string): string {
  const token = handoffToken.trim();
  if (!token) return viewerUrl;
  try {
    const parsed = new URL(viewerUrl);
    const rawHash = parsed.hash.replace(/^#/, '');
    if (!rawHash) return viewerUrl;
    const shareToken = rawHash.split('&')[0];
    if (!shareToken) return viewerUrl;
    parsed.hash = `${shareToken}&handoff=${encodeURIComponent(token)}`;
    return parsed.toString();
  } catch {
    return viewerUrl;
  }
}

export function qrDownloadFileName(modelName: string, versionLabel: string, ext: 'svg' | 'png'): string {
  const cleanName = modelName.replace(/\.ifc$/i, '');
  const base = `${cleanName}-${versionLabel}`
    .replace(/[^\p{L}\p{N}_-]+/gu, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 64) || 'temp-model';
  return `${base}-qr.${ext}`;
}
