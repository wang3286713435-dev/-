import { BIM_LW_VIEWER_ACTIONS, BIM_LW_VIEWER_ARTIFACT_CODES, type ViewerAction } from '@zhuoyu/platform-contracts';
import type { ProjectViewerCapability } from './project-overlay-bootstrap';
import type { BimLwV2ViewerArtifact, BimLwV2ViewerArtifactCatalog, BimLwV2ViewerSession } from '@/types/assets';
import { matchesResolvedBimId, NUMERIC_BIM_ID } from './bim-lw-viewer-reference';
import { propertyRecordProofFields } from './viewer-property-record-proof';

type Scope = Pick<BimLwV2ViewerSession, 'projectId' | 'modelId' | 'revisionId' | 'artifactSetDigest'>;
export type ProjectSingleViewerCapability = ReturnType<typeof propertyRecordProofFields>
  & Readonly<{ fragmentSha256?: string }> & (ProjectViewerCapability | (
  Omit<ProjectViewerCapability, 'componentIndex' | 'relations' | 'allowedActions'>
  & Readonly<{ componentIndex?: never; relations?: never; allowedActions: readonly Exclude<ViewerAction, 'VIEW_COMPONENT_LIST'>[] }>));
type Launch = Scope & { allowedActions: readonly string[] };
type ValidSession = Readonly<Scope & { sessionHandle: string; expiresAt: number; allowedActions: readonly ViewerAction[] }>;
const actions = new Set<string>(BIM_LW_VIEWER_ACTIONS);
const artifactCodes = new Set<string>(BIM_LW_VIEWER_ARTIFACT_CODES);
const invalid = () => new Error('模型预览会话或轻量化产物无效，请重新打开。');

function sameScope(expected: Scope, received: Scope) {
  return expected.projectId === received.projectId && expected.modelId === received.modelId
    && expected.revisionId === received.revisionId && expected.artifactSetDigest === received.artifactSetDigest;
}

function validActions(values: unknown): values is readonly ViewerAction[] {
  return Array.isArray(values) && values.length <= actions.size
    && new Set(values).size === values.length
    && values.every(value => typeof value === 'string' && actions.has(value));
}

type SessionOptions = { pin?: Launch; signal?: AbortSignal };

function assertNotCanceled(signal?: AbortSignal) {
  if (signal?.aborted) throw new DOMException('已取消模型预览', 'AbortError');
}

export async function validateProjectSingleViewerSession(projectId: string, launch: Launch,
  session: BimLwV2ViewerSession, options: SessionOptions = {}): Promise<ValidSession> {
  assertNotCanceled(options.signal);
  const pin = options.pin === undefined ? launch : options.pin;
  if (!launch || !pin || !session) throw invalid();
  const { projectId: exchangedProjectId, modelId, revisionId, artifactSetDigest, sessionHandle } = session;
  const expiresAt = typeof session.expiresAt === 'string' ? Date.parse(session.expiresAt) : NaN;
  if (launch.projectId !== projectId || pin.projectId !== projectId || exchangedProjectId !== projectId
    || typeof projectId !== 'string' || !NUMERIC_BIM_ID.test(projectId)
    || typeof artifactSetDigest !== 'string' || !/^[a-f0-9]{64}$/.test(artifactSetDigest)
    || launch.artifactSetDigest !== artifactSetDigest || pin.artifactSetDigest !== artifactSetDigest
    || typeof sessionHandle !== 'string' || !/^bimsession_[A-Za-z0-9_-]{1,128}$/.test(sessionHandle)
    || !(expiresAt > Date.now())) throw invalid();

  const pinned: unknown = pin.allowedActions;
  const offered: unknown = launch.allowedActions;
  const granted: unknown = session.allowedActions;
  if (!validActions(pinned) || !validActions(offered) || !validActions(granted)) throw invalid();
  const allowedActions = granted.filter(action => pinned.includes(action) && offered.includes(action));
  if (!allowedActions.includes('VIEW_MODEL')) throw invalid();
  const resolved = await Promise.all((launch === pin ? [launch] : [pin, launch]).flatMap(reference => [
    matchesResolvedBimId(reference.modelId, modelId, 'model'),
    matchesResolvedBimId(reference.revisionId, revisionId, 'revision'),
  ])).catch(() => {
    assertNotCanceled(options.signal);
    throw invalid();
  });
  assertNotCanceled(options.signal);
  if (!resolved.every(Boolean) || expiresAt <= Date.now()) throw invalid();
  return Object.freeze({ projectId, modelId, revisionId, artifactSetDigest, sessionHandle, expiresAt,
    allowedActions: Object.freeze(allowedActions) });
}

export function projectSingleViewerBootstrap(session: ValidSession, catalog: BimLwV2ViewerArtifactCatalog,
  signal?: AbortSignal): ProjectSingleViewerCapability & Readonly<{ fragmentSha256: string }> {
  assertNotCanceled(signal);
  const { allowedActions } = session;
  if (session.expiresAt <= Date.now() || !catalog || !sameScope(session, catalog)
    || !Array.isArray(catalog.artifacts) || catalog.artifacts.length > artifactCodes.size) throw invalid();

  const byCode = new Map<BimLwV2ViewerArtifact['artifactCode'], BimLwV2ViewerArtifact>();
  const handles = new Set<string>();
  for (const artifact of catalog.artifacts) {
    if (!artifact || !artifactCodes.has(artifact.artifactCode) || byCode.has(artifact.artifactCode)
      || typeof artifact.artifactHandle !== 'string' || !/^bimart_[a-f0-9]{64}$/.test(artifact.artifactHandle)
      || handles.has(artifact.artifactHandle) || typeof artifact.checksum !== 'string' || !/^[a-f0-9]{64}$/.test(artifact.checksum)
      || !Number.isSafeInteger(artifact.sizeBytes) || artifact.sizeBytes <= 0) throw invalid();
    byCode.set(artifact.artifactCode, artifact);
    handles.add(artifact.artifactHandle);
  }
  const fragment = byCode.get('FRAGMENTS_MODEL');
  const componentIndex = byCode.get('COMPONENT_INDEX');
  const relations = byCode.get('RELATIONS');
  const inspection = allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
  const properties = inspection ? byCode.get('PROPERTIES') : undefined;
  if (!fragment || (inspection && !properties)) throw invalid();

  const base = { surface: 'collaboration' as const, projectId: session.projectId, modelId: session.modelId,
    revisionId: session.revisionId, session: session.sessionHandle,
    fragment: fragment.artifactHandle, fragmentSizeBytes: fragment.sizeBytes, fragmentSha256: fragment.checksum,
    ...propertyRecordProofFields(session.artifactSetDigest, fragment, properties, byCode.get('MANIFEST')),
    ...(properties ? { properties: properties.artifactHandle, propertiesSizeBytes: properties.sizeBytes } : {}),
  };
  if (!allowedActions.includes('VIEW_COMPONENT_LIST')) return Object.freeze({ ...base,
    allowedActions: Object.freeze(allowedActions.filter((action): action is Exclude<ViewerAction, 'VIEW_COMPONENT_LIST'> => action !== 'VIEW_COMPONENT_LIST')) });
  if (!componentIndex || !relations) throw invalid();
  return Object.freeze({ ...base, allowedActions, componentIndex: componentIndex.artifactHandle, relations: relations.artifactHandle });
}
