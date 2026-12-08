/** Catalog evidence for one employee revision's manifest, geometry and authorized property bytes. */
export type ViewerPropertyRecordProof = Readonly<{
  manifest: string;
  manifestSizeBytes: number;
  manifestSha256: string;
  fragmentSha256: string;
  propertiesSha256: string;
  artifactSetDigest: string;
}>;

type ViewerBootstrapFields = Readonly<{
  surface: 'datahub' | 'collaboration' | 'mobile';
  projectId: string;
  modelId: string;
  revisionId: string;
  session: string;
  fragment: string;
  /** Exact fixed-revision catalog length; optional for legacy geometry callers. */
  fragmentSizeBytes?: number;
  /** SHA of this session's FRAGMENTS_MODEL; older hosts may omit it. */
  fragmentSha256?: string;
  properties?: string;
  propertiesSizeBytes?: number;
  propertyRecordProof?: ViewerPropertyRecordProof;
  metadata?: string;
  metadataSizeBytes?: number;
}> & (
  // Legacy payloads and sessions with list access carry both handles.
  | Readonly<{ componentIndex: string; relations: string; allowedActions?: readonly ViewerAllowedAction[] }>
  // Omission requires an explicit model grant, validated by the private channel.
  | Readonly<{ componentIndex?: never; relations?: never;
      allowedActions: readonly Exclude<ViewerAllowedAction, 'VIEW_COMPONENT_LIST'>[] }>
);

/** Single-source capabilities deliberately cannot contain another member set. */
export type ViewerBootstrapBase = ViewerBootstrapFields & Readonly<{ modelSources?: never }>;

/** Converted-coordinate fact, bound by the runtime to the actual fragment bytes. */
export type ViewerSourceGeometryUnit = Readonly<{
  evidence: 'CONVERTER_GEOMETRY_FRAME';
  fragmentSha256: string;
  symbol: string;
  metersPerUnit: number;
}>;

/** A member has its own capability, resource handles, and inspection grants.
 * Nested member sets are deliberately excluded from the base payload. */
export type ViewerModelSource = Readonly<{
  key: string;
  name: string;
  discipline: string;
  fileName: string;
  geometryUnit?: ViewerSourceGeometryUnit;
  /** Required positive byte count, at most 128 MiB per member; at most 256 MiB per set. */
  bootstrap: ViewerBootstrapBase & Readonly<{ fragmentSizeBytes: number }>;
}>;

/** Single-model callers stay unchanged. A 2–12 member set must contain one
 * source identical to this primary capability and use separate member sessions. */
export type ViewerBootstrap = ViewerBootstrapFields & Readonly<{
  modelSources?: readonly ViewerModelSource[];
}>;

export type ViewerAllowedAction = 'VIEW_MODEL' | 'VIEW_COMPONENT_LIST'
  | 'VIEW_COMPONENT_PROPERTIES' | 'VIEW_MODEL_DRAWINGS';

export type ViewerLoadPhase =
  | 'CREATING_SESSION'
  | 'DOWNLOADING_GEOMETRY'
  | 'PARSING_COMPONENTS'
  | 'BUILDING_INDEXES'
  | 'RENDERING'
  | 'READY'
  | 'FAILED';

export type ViewerProgressEvent = Readonly<{
  phase: ViewerLoadPhase;
  progressBasisPoints: number | null;
  loadedBytes: number | null;
  totalBytes: number | null;
  completedUnits: number | null;
  totalUnits: number | null;
  progressUpdatedAt: string;
}>;

export type ViewerFrameProgressConnection = Readonly<{
  close(): void;
}>;

export type ViewerRuntimeConnection = Readonly<{
  payload: ViewerBootstrap;
  reportProgress(progress: Partial<ViewerProgressEvent> & Pick<ViewerProgressEvent, 'phase' | 'progressUpdatedAt'>): void;
  close(): void;
}>;

export function connectViewerFrame(options: {
  targetWindow: Window;
  targetOrigin: string;
  payload: ViewerBootstrap;
  createChannel?: () => MessageChannel;
  timeoutMs?: number;
  onProgress?: (progress: ViewerProgressEvent) => void;
  /** Cancels a pending handoff or closes an accepted progress connection. */
  signal?: AbortSignal;
}): Promise<void | ViewerFrameProgressConnection>;

export function receiveViewerBootstrap(options: {
  windowObject: Window;
  allowedParentOrigins: string[];
  timeoutMs?: number;
  signal?: AbortSignal;
}): Promise<ViewerBootstrap>;

export function receiveViewerConnection(options: {
  windowObject: Window;
  allowedParentOrigins: string[];
  timeoutMs?: number;
  /** Cancels a waiting handshake or closes its accepted private connection. */
  signal?: AbortSignal;
}): Promise<ViewerRuntimeConnection>;
