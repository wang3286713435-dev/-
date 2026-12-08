import { BIM_LW_VIEWER_ACTIONS, type ReadyModelSummary, type ViewerAction, type ViewerArtifact, type ViewerArtifactCode } from '@zhuoyu/platform-contracts';
import { ApiError } from '@/lib/api';
import type { ViewerPropertyRecordProof } from '../lib/employee-viewer-channel.mjs';
import type { ActiveCollaborationWorkspace } from '@/types/collaboration';
import { authorizeProjectOverlaySource } from './project-overlay-source';
import { propertyRecordProofFields } from './viewer-property-record-proof';

type Workspace = Pick<ActiveCollaborationWorkspace, 'projectId'>;
type SourceIdentity = Pick<ReadyModelSummary, 'modelId' | 'revisionId' | 'artifactSetDigest'>;
type AuthorizedSource = Awaited<ReturnType<typeof authorizeProjectOverlaySource>>;
type AuthorizeSource = (workspace: Workspace, member: ReadyModelSummary, signal?: AbortSignal) => Promise<AuthorizedSource>;

// Shape of the candidate 0.4 private channel. Do not send through the legacy
// single-model runtime, which does not retain modelSources.
export type ProjectViewerCapability = Readonly<{
  surface: 'collaboration';
  projectId: string;
  modelId: string;
  revisionId: string;
  session: string;
  fragment: string;
  fragmentSizeBytes: number;
  componentIndex: string;
  relations: string;
  allowedActions: readonly ViewerAction[];
  properties?: string;
  propertiesSizeBytes?: number;
  propertyRecordProof?: ViewerPropertyRecordProof;
}>;
type OverlayMember = Readonly<{
  key: string;
  name: string;
  discipline: string;
  fileName: string;
  bootstrap: ProjectViewerCapability;
}>;

export type ProjectOverlayBootstrap = ProjectViewerCapability & Readonly<{ modelSources: readonly OverlayMember[] }>;
export type ProjectOverlaySelection = Readonly<{
  members: readonly ReadyModelSummary[];
  reference: SourceIdentity;
}>;

function sameIdentity(one: SourceIdentity, two: SourceIdentity) {
  return one.modelId === two.modelId && one.revisionId === two.revisionId
    && one.artifactSetDigest === two.artifactSetDigest;
}

function longId(value: string) {
  return typeof value === 'string' && /^[1-9][0-9]{0,18}$/.test(value)
    && (value.length < 19 || value <= '9223372036854775807');
}

function displayLabel(value: string, maximum: number) {
  return typeof value === 'string' && value.trim().length > 0 && value.length <= maximum
    && !/[\u0000-\u001f\u007f-\u009f]/.test(value);
}

function invalidSelection() {
  return new ApiError('OVERLAY_SELECTION_INVALID', '请选择 2–12 个不重复的项目模型及对应参考版本');
}

const viewerActions = new Set<ViewerAction>(BIM_LW_VIEWER_ACTIONS);
const maximumMemberBytes = 128 * 1024 * 1024;
const maximumOverlayBytes = 256 * 1024 * 1024;

function boundArtifact(artifact: ViewerArtifact | undefined, code: ViewerArtifactCode) {
  return !!artifact && artifact.artifactCode === code
    && typeof artifact.artifactHandle === 'string' && /^bimart_[a-f0-9]{64}$/.test(artifact.artifactHandle)
    && typeof artifact.checksum === 'string' && /^[a-f0-9]{64}$/.test(artifact.checksum)
    && Number.isSafeInteger(artifact.sizeBytes) && artifact.sizeBytes > 0;
}

function invalidSource() {
  return new ApiError('OVERLAY_SOURCE_RESPONSE_INVALID', '叠图模型会话响应无效，请重新选择');
}

function assertNotCanceled(signal: AbortSignal | undefined) {
  if (signal?.aborted) throw new DOMException('已取消准备叠图预览', 'AbortError');
}

const authorizeDefault: AuthorizeSource = (workspace, member, signal) =>
  authorizeProjectOverlaySource(workspace, member, undefined, signal);

export async function createProjectOverlayBootstrap(
  workspace: Workspace,
  selection: ProjectOverlaySelection,
  { authorize = authorizeDefault, signal }: { authorize?: AuthorizeSource; signal?: AbortSignal } = {},
): Promise<ProjectOverlayBootstrap> {
  assertNotCanceled(signal);
  if (!Number.isSafeInteger(workspace.projectId) || workspace.projectId < 1 || !selection?.reference
    || !Array.isArray(selection.members) || selection.members.length < 2 || selection.members.length > 12) {
    throw invalidSelection();
  }
  const identities = new Set<string>();
  const selected: ReadyModelSummary[] = [];
  for (const member of selection.members) {
    if (!member || !longId(member.modelId) || !longId(member.revisionId)
      || typeof member.artifactSetDigest !== 'string' || !/^[a-f0-9]{64}$/.test(member.artifactSetDigest)
      || !displayLabel(member.modelName, 128) || !displayLabel(member.originalName, 256)) {
      throw invalidSelection();
    }
    const identity = `${member.modelId}:${member.revisionId}`;
    if (identities.has(identity)) throw invalidSelection();
    identities.add(identity);
    selected.push(Object.freeze({ ...member }));
  }
  const referenceIndex = selected.findIndex(member => sameIdentity(member, selection.reference));
  if (referenceIndex < 0) throw invalidSelection();

  const scope = Object.freeze({ projectId: workspace.projectId });
  const modelSources: OverlayMember[] = [];
  const sessions = new Set<string>();
  const artifactHandles = new Set<string>();
  let totalFragmentBytes = 0;
  let earliestExpiration = Number.POSITIVE_INFINITY;
  for (const member of selected) {
    assertNotCanceled(signal);
    let source: AuthorizedSource;
    try {
      source = await authorize(scope, member, signal);
    } catch (error) {
      assertNotCanceled(signal);
      throw error;
    }
    assertNotCanceled(signal);
    if (!source || source.projectId !== String(scope.projectId) || !sameIdentity(source, member)) {
      throw new ApiError('OVERLAY_SOURCE_CHANGED', '选中的模型版本或产物已变化，请刷新列表');
    }
    const expiration = typeof source.expiresAt === 'string' ? Date.parse(source.expiresAt) : NaN;
    if (!(expiration > Date.now())
      || typeof source.sessionHandle !== 'string' || !/^bimsession_[A-Za-z0-9_-]{1,128}$/.test(source.sessionHandle)
      || !Array.isArray(source.allowedActions) || !source.allowedActions.includes('VIEW_MODEL')
      || source.allowedActions.length > viewerActions.size || !source.allowedActions.every(action => viewerActions.has(action))
      || new Set(source.allowedActions).size !== source.allowedActions.length
      || !boundArtifact(source.fragment, 'FRAGMENTS_MODEL') || !boundArtifact(source.componentIndex, 'COMPONENT_INDEX')
      || !boundArtifact(source.relations, 'RELATIONS')) throw invalidSource();
    const hasPropertyAccess = source.allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
    const properties = hasPropertyAccess ? source.properties : undefined;
    if (hasPropertyAccess && !boundArtifact(properties, 'PROPERTIES')) throw invalidSource();
    const manifest = properties ? source.manifest : undefined;
    if (manifest !== undefined && !boundArtifact(manifest, 'MANIFEST')) throw invalidSource();
    const handles = [source.fragment, source.componentIndex, source.relations, ...(properties ? [properties] : []), ...(manifest ? [manifest] : [])];
    // Handles are issued for one session. Identical artifact bytes may be
    // shared by storage, but a handle cannot authorize either of two sources.
    for (const { artifactHandle } of handles) {
      if (artifactHandles.has(artifactHandle)) throw invalidSource();
      artifactHandles.add(artifactHandle);
    }
    if (sessions.has(source.sessionHandle)) {
      throw new ApiError('OVERLAY_SOURCE_SESSION_DUPLICATE', '叠图成员会话重复，请重新选择');
    }
    if (source.fragment.sizeBytes > maximumMemberBytes || totalFragmentBytes + source.fragment.sizeBytes > maximumOverlayBytes) {
      throw new ApiError('OVERLAY_FRAGMENT_BUDGET_EXCEEDED', '叠图几何超过单模型 128 MiB 或整组 256 MiB，请减少选择');
    }
    totalFragmentBytes += source.fragment.sizeBytes;
    earliestExpiration = Math.min(earliestExpiration, expiration);
    sessions.add(source.sessionHandle);
    const bootstrap: ProjectViewerCapability = Object.freeze({
      surface: 'collaboration',
      projectId: source.projectId,
      modelId: source.modelId,
      revisionId: source.revisionId,
      session: source.sessionHandle,
      fragment: source.fragment.artifactHandle,
      fragmentSizeBytes: source.fragment.sizeBytes,
      componentIndex: source.componentIndex.artifactHandle,
      relations: source.relations.artifactHandle,
      allowedActions: Object.freeze([...source.allowedActions]),
      ...propertyRecordProofFields(source.artifactSetDigest, source.fragment, properties, manifest),
      ...(properties ? { properties: properties.artifactHandle, propertiesSizeBytes: properties.sizeBytes } : {}),
    });
    modelSources.push(Object.freeze({
      key: `model-${member.modelId}-${member.revisionId}`,
      name: member.modelName,
      discipline: '项目模型',
      fileName: member.originalName,
      bootstrap,
    }));
  }
  if (earliestExpiration <= Date.now()) {
    throw new ApiError('OVERLAY_SOURCE_NOT_AUTHORIZED', '叠图成员会话已过期，请重新打开');
  }
  // Keep ACL exchanges in the frozen selection order; on the paired Viewer
  // wire, the primary capability is also the first federation member.
  const reference = modelSources[referenceIndex]!;
  const membersOnWire = [reference, ...modelSources.slice(0, referenceIndex), ...modelSources.slice(referenceIndex + 1)];
  return Object.freeze({ ...reference.bootstrap, modelSources: Object.freeze(membersOnWire) });
}
