import type {ViewpointSnapshot} from './viewer-viewpoint-state.mjs';
import type {ReviewStore} from './viewer-review-contract.mjs';
export type ViewerAccessValidity = Readonly<{expiresAtUnix:number;serverNowUnix:number}>;
export type WorldPoint = readonly [number, number, number];
export type ComponentToolKind = 'hide' | 'dimensions' | 'isolate';
export type ViewerSectionAxis = 'X' | 'Y' | 'Z';
export type ViewerSectionRangeControls = Readonly<{
  min: number;
  max: number;
  value: number;
  step: number;
  showBox: boolean;
}>;
export type ViewerSectionBoxControls = Readonly<{
  showBox: boolean;
  noRange: true;
}>;
interface ViewerSectionBase {
  readonly id: string;
  readonly label: string;
  readonly position: WorldPoint;
  readonly worldAnchor: WorldPoint;
  readonly helpersVisible: boolean;
}
export interface ViewerPlaneSectionState extends ViewerSectionBase {
  readonly kind: 'plane';
  readonly axis: ViewerSectionAxis;
  readonly normal: WorldPoint;
  readonly controls: ViewerSectionRangeControls;
  readonly flipped: boolean;
}
export interface ViewerBoxSectionState extends ViewerSectionBase {
  readonly kind: 'box';
  readonly axis: undefined;
  readonly bounds: Readonly<{ min: WorldPoint; max: WorldPoint }>;
  readonly controls: ViewerSectionBoxControls;
}
export interface ViewerLineSectionState extends ViewerSectionBase {
  readonly kind: 'line';
  readonly axis: undefined;
  readonly start: WorldPoint;
  readonly end: WorldPoint;
  readonly normal: WorldPoint;
  readonly controls: ViewerSectionRangeControls;
  readonly flipped: boolean;
}
/** Immutable public snapshots; narrow by kind before reading branch fields. */
export type ViewerSectionState = ViewerPlaneSectionState | ViewerBoxSectionState | ViewerLineSectionState;
export type GeometryFrameUnit = Readonly<{
  /** SHA256 of the converted fragment, not the source IFC. */
  fragmentSha256:string;
  /** Unit of one world coordinate, e.g. m with 1 or mm with .001. */
  symbol:string;
  metersPerUnit:number;
  evidence:'CONVERTER_GEOMETRY_FRAME';
}>;
export type ViewerModelState = Readonly<{
  key:string; name:string; discipline:string; fileName:string; revisionId:string;
  status:'loading'|'ready'|'failed'; visible:boolean; geometryCount:number; byteLength:number;
  error?:string; progress?:string; errorCode?:string; errorReason?:string; errorStatus?:number;
  canRetry?:boolean;
  systemMembershipError?:Readonly<{kind:string; title:string; message:string; action:'retry'|'reload'|null}>;
}>;
export type ViewerSourceSelection = Readonly<{
  modelKey:string; sourceStableId:string|null; sourceLocalIds:readonly number[];
  scope?:'similar';componentCount?:number;anchorSourceStableId?:string;sourceStableIds?:readonly string[];
}>;
export type ViewerRoamState = Readonly<{
  active:boolean; input:'mouse'|'touch'; cursorVisible:boolean; moving:boolean;
  lockedHeight:number|null; metersPerUnit:number|null; speedMetersPerSecond:number; actualSpeedMetersPerSecond:number;
  streaming?:Readonly<{active:boolean;status:'IDLE'|'PREPARING'|'READY'|'UPDATING'|'ERROR';viewUpdates:number;coverageRadiusMeters:number;coverageStrategy?:'MODEL_BOUNDS_NATIVE_LOD';lodFieldOfView?:number|null;error?:string}>;
}>;
type ViewerAngleResult = Readonly<{degrees:number;points:readonly [WorldPoint,WorldPoint,WorldPoint]}>;
type ViewerAreaResult = Readonly<{squareMeters:number;points:readonly WorldPoint[]}>;
export interface ViewerState {
  readonly revisionKey: string | null;
  readonly ready: boolean;
  readonly graphics:Readonly<{status:'READY'|'LOST'|'RECOVERING'|'ERROR';lossCount:number;restorationCount:number}>;
  /** Native invisible-tile eviction budget, not a hard limit on visible geometry. */
  readonly resourceBudget:Readonly<{status:'BOUNDED_NATIVE_CACHE'|'DISPOSED';models:number;connections:number;
    bytesPerWorker:number;estimatedPoolBytes:number;limitedRequests:number;lastNativeBytes:number|null;lastAppliedBytes:number|null}>|null;
  /** Complete SHA-verified geometry only; each reuse still requires current authorization. */
  readonly geometryCache:Readonly<{status:'AVAILABLE'|'UNAVAILABLE'|'DISPOSED';hits:number;misses:number;
    writes:number;errors:number;corrupt:number;maxBytes:number;maxEntries:number}>|null;
  readonly measurements:Readonly<{mode:'browse'|'point-measure'|'clearance-measure'|'angle-measure'|'area-measure';busy:boolean;hasMeasurements:boolean;
    retainedPointCount:number;
    retainedPointResults:readonly Readonly<{status:'READY';meters:number;componentsMeters:WorldPoint;points:readonly [WorldPoint,WorldPoint]}>[];
    point:Readonly<{points:readonly Readonly<{point:WorldPoint;snap:'POINT'|'LINE'|'FACE'}>[];candidate:Readonly<{point:WorldPoint;snap:'POINT'|'LINE'|'FACE'}>|null;
      result:Readonly<{status:'READY'|'UNIT_UNAVAILABLE'|'NUMERIC_UNAVAILABLE';meters:number|null;componentsMeters:WorldPoint|null}>|null;disposed:boolean}>;
    angle:Readonly<{points:readonly WorldPoint[];result:ViewerAngleResult|null}>;
    retainedAngleResults:readonly ViewerAngleResult[];
    area:Readonly<{points:readonly WorldPoint[];result:ViewerAreaResult|null}>;
    retainedAreaResults:readonly ViewerAreaResult[];
    clearance:Readonly<{status:string;label:string;distanceWorld?:number|null;points?:readonly WorldPoint[]}>|null;
    components:readonly Readonly<{key:string;name:string}>[]}>|null;
  readonly disposed: boolean;
  readonly busy: boolean;
  readonly explosion: number;
  readonly hiddenCount: number;
  readonly floorFilter: Readonly<{active:boolean;floorId:string;label:string|null;hiddenCount:number;visibleCount:number;
    sourceFloorCount:number;matchEvidence:string|null;version:number;sourceKey?:string;systemId?:string;componentCount?:number}>;
  readonly geometryUnit:Readonly<{status:'MISSING'|'INVALID'|'UNVERIFIED'|'BINDING_MISMATCH'|'BOUND';unit:Readonly<{symbol:string;metersPerUnit:number}>|null;fragmentSha256:string|null}>;
  /** Renderer-local IDs. For federation, use selection.sourceLocalIds with its modelKey. */
  readonly selectedLocalIds: readonly number[];
  readonly selection:ViewerSourceSelection|null;
  readonly models:readonly ViewerModelState[];
  readonly federationAlignment:Readonly<{status:string;baseCoordinates:readonly number[];members:readonly unknown[]}>|null;
  readonly view: Readonly<{ position: WorldPoint; target: WorldPoint; up: WorldPoint }>;
  readonly tools: readonly { readonly id: string; readonly kind: ComponentToolKind; readonly targetKey: string }[];
  readonly sections: readonly ViewerSectionState[];
  readonly roaming: ViewerRoamState;
  readonly sectionRendering: Readonly<{caps:Readonly<Record<string,unknown>>;contours:Readonly<Record<string,unknown>>;fillPausedForIsolation:boolean}>;
}
export type ViewerCommand = (
  | { type: 'model.visibility'; modelKey:string; visible:boolean }
  | { type: 'alignment.set'; modelKey:string; transform:Readonly<{dx:number;dy:number;dz:number;yawDeg:number;pivot?:readonly [number,number,number];method?:string}> }
  | { type: 'alignment.reset'; modelKey:string }
  | { type: 'alignment.mode'; active:boolean; modelKey?:string }
  | { type: 'tool.activate'; kind: ComponentToolKind }
  | { type: 'tool.close'; id: string }
  | { type: 'section.add'; kind: 'x' | 'y' | 'z' | 'box' | 'line' }
  | { type: 'section.move'; id: string; value: number | WorldPoint }
  | { type: 'section.resize'; id: string; axis: 'x' | 'y' | 'z' | ViewerSectionAxis; min: number; max: number }
  | { type: 'section.flip'; id: string }
  | { type: 'section.helpers'; id: string; visible: boolean }
  | { type: 'view.fit' | 'view.reset' }
  /** Enter must originate in a user gesture for native fullscreen/pointer lock. */
  | { type: 'roam.enter' | 'roam.exit' }
  | { type: 'roam.speed'; metersPerSecond:number }
  | { type: 'measurement.enter'; kind:'point'|'clearance'|'angle'|'area' }
  | { type: 'measurement.clear' }
  | { type: 'selection.similar' | 'selection.single' }
  | { type: 'session.invalidate' }
) & { revisionKey?: string };
export interface ViewerHandle {
  readonly ready: Promise<void>;
  dispose(): Promise<void>;
  execute(command: ViewerCommand): Promise<unknown>;
  captureViewpoint(): ViewpointSnapshot;
  restoreViewpoint(snapshot:ViewpointSnapshot,options?:Readonly<{signal?:AbortSignal}>): Promise<boolean>;
  captureReviewImage(): Promise<Blob>;
  getState(): ViewerState;
  getCapabilities(): Readonly<{
    apiVersion: number; runtimeVersion: string; sharedWebRuntime: true; federation:true;teamReviewConnected:boolean; tools: readonly string[];
    dimensions: 'COMPONENT_FRAME_EXACT_BOUNDS_WITH_SOURCE_FIELDS';
    units: 'EXPLICIT_GEOMETRY_UNIT_REQUIRED'; maxDimensionRenderIds: number;
  }>;
  subscribe(listener: (event: { readonly type: 'statechange'; readonly state: ViewerState }) => void): () => void;
}
/** A host-reported real account status never substitutes fixed-source authorization. */
export type ViewerReviewAccountState=Readonly<{
  status:'unknown'|'checking'|'guest'|'authenticated'|'unavailable';projectId:string;
  projectAccess:'unknown'|'allowed'|'denied';
  /** Actual server profile for display only; never substitutes project/source authorization. */
  profile?:Readonly<{displayName:string|null;username:string|null}>;
}>;
export interface ViewerReviewAccountHost {
  getState():ViewerReviewAccountState;
  subscribe(listener:(state:ViewerReviewAccountState)=>void):()=>void;
  check(options?:Readonly<{signal?:AbortSignal}>):Promise<void>;
  open(options?:Readonly<{signal?:AbortSignal}>):Promise<void>;
}
/** Session is the production default. Sample mode never grants a session permission. */
export function mountViewer(options?: {
  mode?: 'session' | 'sample'; title?: string; workerPath?: string;
  sampleSidecars?: Record<string, unknown>;
  /** Local, explicit sample catalog only. Formal sources use private bootstrap modelSources. */
  sampleFederation?: boolean;
  /** Opt in to the fixed, authorized system-membership overlay for sample federations. */
  sampleFederationSystemOverlay?: boolean;
  /** Two-finger horizontal orbit is enabled by default for all modes. Set false to turn it off without disabling pinch or pan. */
  enableLevelOrbit?: boolean;
  /** Host opt-in to the fixed large-file property download budget for authorized single-model Collab sessions. */
  employeeSingleModelPropertiesDeadline?: boolean;
  /** Host opt-in to a fixed property budget for the authorized selected member of a paired employee Collab overlay. */
  employeeFederatedPropertiesDeadline?: boolean;
  /** Candidate host-owned transport; never serialized or passed to geometry workers. */
  sampleFetch?: typeof fetch;
  /** Server-origin grants for each fixed sample source; omission retains legacy sample behavior. */
  sampleAllowedActions?: (source:Readonly<{modelId:string;revisionId:string;fragmentSha256?:string}>)=>readonly ('VIEW_MODEL'|'VIEW_COMPONENT_LIST'|'VIEW_COMPONENT_PROPERTIES')[]|Promise<readonly ('VIEW_MODEL'|'VIEW_COMPONENT_LIST'|'VIEW_COMPONENT_PROPERTIES')[]>;
  /** Trusted converter-frame fact; core binds it to the bytes actually loaded. */
  geometryUnit?: GeometryFrameUnit;
  /** Optional server-calibrated validity display; contains no authentication secret. */
  accessValidity?: ViewerAccessValidity;
  /** Host owns the real project session; external shares do not grant team writes. */
  review?: Readonly<{projectId:string;store:ReviewStore;account?:ViewerReviewAccountHost}>;
  /** Optional persistence hook for Manual Alignment Studio changes. */
  onSaveAlignment?: (input: Readonly<{ modelKey: string; transform: Readonly<{ dx: number; dy: number; dz: number; yawDeg: number; pivot: readonly [number, number, number]; method: string }> }>) => Promise<void>;
  /** Optional login trigger when saving alignment requires authentication. */
  onAlignmentLoginRequired?: () => void;
  /** Host aborts on revision replacement, route exit or permission revocation. */
  signal?: AbortSignal;
}): ViewerHandle;
