export type ViewerBootstrap = Readonly<{
  surface: 'datahub' | 'collaboration' | 'mobile';
  projectId: string;
  modelId: string;
  revisionId: string;
  session: string;
  fragment: string;
  componentIndex: string;
  relations: string;
}>;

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
}): Promise<void | ViewerFrameProgressConnection>;

export function receiveViewerBootstrap(options: {
  windowObject: Window;
  allowedParentOrigins: string[];
  timeoutMs?: number;
}): Promise<ViewerBootstrap>;

export function receiveViewerConnection(options: {
  windowObject: Window;
  allowedParentOrigins: string[];
  timeoutMs?: number;
}): Promise<ViewerRuntimeConnection>;
