import {sha256} from '@noble/hashes/sha2.js';
import {bytesToHex} from '@noble/hashes/utils.js';
import {createAccessValidityController} from './viewer-access-validity.mjs';
import * as THREE from 'three';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';
import { FragmentsModels, RenderedFaces, LodMode } from '@thatopen/fragments';
import {
  DEFAULT_PALETTE,
  DEFAULT_SELECTION_COLOR,
  buildCategoryIndex,
  createLatestSelectionGuard,
  resolveStoredViewerStyle,
  resolveViewerStyle,
} from './viewer-colors.mjs';
import {
  buildSemanticComponentIndex,
  resolveSemanticSelection,
} from './viewer-selection.mjs';
import { buildViewerRelationIndex } from './viewer-relations.mjs';
import { NativeSelectionController } from './native-selection-controller.mjs';
import {createViewerSimilarSelection,getViewerSelectionToolTarget} from './viewer-similar-selection.mjs';
import { CoveringDepthPriorityController } from './covering-depth-priority.mjs';
import { ViewerRenderLoop } from './viewer-render-loop.mjs';
import {createViewerGraphicsRecovery} from './viewer-graphics-recovery.mjs';
import {waitForViewerFirstFrame,waitForViewerSourcesIdle} from './viewer-first-frame.mjs';
import {rebuildViewerGpuModels} from './viewer-gpu-rebuild.mjs';
import { createViewerFps } from './viewer-fps.mjs';
import { resolveViewerRenderBudget } from './viewer-render-budget.mjs';
import { createViewerInteractiveDpr } from './viewer-interactive-dpr.mjs';
import { createViewerAmbientOcclusion } from './viewer-ambient-occlusion.mjs';
import { createViewerIdleWarmup } from './viewer-idle-warmup.mjs';
import { captureCameraPose, hasCameraPoseChanged } from './viewer-camera-pose.mjs';
import { computeDefaultHomeView } from './viewer-home-view.mjs';
import { computeViewerOrientationView } from './viewer-view-orientation.mjs';
import { createViewerViewCube } from './viewer-view-cube.mjs';
import {
  computeDynamicCameraClipping,
  shouldUpdateCameraClipping,
} from './viewer-camera-clipping';
import {
  buildViewerArtifactRequest,
  resolveViewerApiRoot,
} from './viewer-session-transport.mjs';
import { receiveViewerConnection } from './viewer-bootstrap-channel.mjs';
import {
  applyViewerLoadProgress,
  createViewerLoadProgressState,
  presentViewerLoadProgress,
} from './viewer-load-progress.mjs';
import { createViewerWorkerUrl } from './viewer-worker-url.mjs';
import { createViewerComponentData } from './viewer-component-data.mjs';
import { createComponentPanels } from './viewer-component-panels.mjs';
import { createComponentPropertiesClient, detailFor } from './viewer-component-properties-worker.mjs';
import { canReadSelectedPropertyRecords } from './viewer-property-record-authority.mjs';
import { readSelectedFragmentPropertyRecords } from './selected-fragment-properties.mjs';
import { isEmployeeSingleModelPropertiesDeadlineEnabled, readEmployeeSingleModelProperties, readInspectionArtifact } from './viewer-inspection-artifact.mjs';
import { createViewerTreeSourceLoader } from './viewer-tree-source-loader.mjs';
import { createEmployeeTreeDiagnostics } from './viewer-employee-tree-diagnostics.mjs';
import { createEmployeePropertyDiagnostics, employeePropertyFailure } from './viewer-employee-property-diagnostics.mjs';
import { createViewerDisplayTransforms } from './viewer-display-transforms.mjs';
import { createGpuPicker } from './viewer-gpu-picking.mjs';
import { createDisplayedBoundsReader } from './viewer-displayed-bounds.mjs';
import { computeComponentFocus, createComponentFocusController } from './viewer-component-focus.mjs';
import { createComponentInteractions } from './viewer-component-interactions.mjs';
import { createViewerFragmentsRefresh } from './viewer-fragments-refresh.mjs';
import { evaluatePrecisionAdmission } from './viewer-precision-admission.mjs';
import { evaluateExplosionBudget } from './viewer-explosion-budget.mjs';
import { createPointerTapGuard } from './viewer-touch-guard.mjs';
import { createViewerLevelOrbit } from './viewer-level-orbit.mjs';
import { readSampleRequest, sampleArtifactPath, sampleShardPath } from './viewer-sample-source.mjs';
import { readSampleComponentRecords, readSamplePropertySummary, applySampleSummary } from './viewer-sample-properties.mjs';
import { readGeometryArtifact } from './viewer-download.mjs';
import {createVerifiedGeometryCache} from './viewer-geometry-cache.mjs';
import { renderViewerShell, revealFocusedMobileCanvas } from './viewer-shell.mjs';
import { partitionIsolation } from './viewer-visibility.mjs';
import { readUnexplodedComponentBounds, readNativeComponentBounds } from './viewer-selected-bounds.mjs';
import { createViewerFragments } from './viewer-fragments-factory.mjs';
import { validateEngineeringClassificationEvidence } from './viewer-engineering-classification.mjs';
import {createOpacityControl} from './viewer-opacity-control.mjs';
import {resolveItemDisplayOpacity} from './viewer-colors.mjs';
import { validateMaterialOpacityEvidence, createModelMaterialStyleController, readModelMaterialOpacitySource } from './viewer-material-style.mjs';
import { readDisplayedMaterialSnapshot } from './viewer-display-diagnostics.mjs';
import { createNativeExplosionController } from './viewer-native-explosion.mjs';
import { createSemanticExplosionAnimation } from './viewer-semantic-explosion-animation.mjs';
import { createViewerPreparationFrame } from './viewer-preparation-frame.mjs';
import { createViewerToolState } from './viewer-tool-state.mjs';
import { createViewerFloorFilter } from './viewer-floor-filter.mjs';
import { createGhostIsolationController } from './viewer-ghost-isolation.mjs';
import { createAxisDimensions } from './viewer-axis-dimensions.mjs';
import { createViewerToolOverlay } from './viewer-tool-overlay.mjs';
import { createViewerToolbar } from './viewer-toolbar.mjs';
import { readSampleFederation } from './viewer-federation-source.mjs';
import { loadFederationMember, prepareFederationMember, retryFederationSystemMembership, runOrderedFederationPipeline, validateFederationCoordinates } from './viewer-federation-loading.mjs';
import { describeViewerLoadError } from './viewer-load-recovery.mjs';
import { createFederatedModel } from './viewer-federation-model.mjs';
import { createFederatedExplosionController } from './viewer-federation-explosion.mjs';
import { createInteractiveExplosionController } from './viewer-interactive-explosion.mjs';
import { createFederatedComponentData, projectFederatedDetail } from './viewer-federation-data.mjs';
import { createViewerFederationPanel } from './viewer-federation-panel.mjs';
import { createViewerAlignmentStudio } from './viewer-alignment-studio.mjs';
import { applyMemberAlignmentToObject, createIdentityAlignmentTransform, normalizeAlignmentTransform } from './viewer-federation-alignment.mjs';
import './viewer-alignment-studio.css';
import { createFederatedPropertiesRouter } from './viewer-federation-properties.mjs';
import { createViewerSectionTools } from './viewer-section-tools.mjs';
import { clearViewerOrbitInertia } from './viewer-orbit-inertia.mjs';
import {createViewerNavigationPreference} from './viewer-navigation-preference.mjs';
import './viewer-navigation-preference.css';
import { createViewerSectionCaps } from './viewer-section-caps.mjs';
import { createViewerSectionContours } from './viewer-section-contours.mjs';
import { bindGeometryUnit, bindGeometryUnitToBytesAsync } from './viewer-geometry-units.mjs';
import { readComponentDimensionBounds, buildComponentDimensionLabels } from './viewer-component-dimensions.mjs';
import './style.css';
import './viewer-tool-overlay.css';
import './viewer-component-colors.css';
import './viewer-toolbar.css';
import './viewer-federation.css';
import './viewer-fps.css';
import './viewer-view-cube.css';
import './viewer-roam.css';
import {createViewerMeasurements} from './viewer-measurements.mjs';
import {createViewpointSnapshot,assertViewpointBinding,validateViewpointBinding,captureFloorBinding,resolveFloorId} from './viewer-viewpoint-state.mjs';
import {captureViewerVisibility,compileViewerVisibility,createViewerReviewIdentity} from './viewer-live-viewpoint.mjs';
import {applyViewerViewpointDelta} from './viewer-viewpoint-delta.mjs';
import {createViewerReviewAccount} from './viewer-review-account.mjs';
import {captureViewerReviewImage} from './viewer-review-capture.mjs';
import {createViewerReviewPanel} from './viewer-review-panel.mjs';
import {createViewerToolbarOverflow} from './viewer-toolbar-overflow.mjs';
import './viewer-review-tools.css';
import './viewer-review-account.css';
import './viewer-review-loading.css';
import './viewer-annotation-editor.css';
import {createViewerRoam} from './viewer-roam.mjs';
import {createViewerRoamStreaming} from './viewer-roam-streaming.mjs';
import {createViewerRoamWarmup} from './viewer-roam-warmup.mjs';
import {createViewerRoamMinimap} from './viewer-roam-minimap.mjs';
import './viewer-roam-minimap.css';

export function mountViewer({ mode = 'session', title = '模型预览', workerPath = '/bim-viewer/fragments-worker.mjs', sampleSidecars, sampleFederation = false, sampleFederationSystemOverlay = false, sampleFetch, sampleAllowedActions, geometryUnit, accessValidity, review, onSaveAlignment, onAlignmentLoginRequired, enableLevelOrbit = true, employeeTreeDiagnostics = false, employeeSingleModelPropertiesDeadline = false, employeeFederatedPropertiesDeadline = false, signal } = {}) {
signal?.throwIfAborted();
if (mode !== 'session' && mode !== 'sample') throw new Error('Viewer 模式不受支持');
const isSample = mode === 'sample';
const useLevelOrbit = enableLevelOrbit === true;
if(sampleFetch!==undefined&&(!isSample||typeof sampleFetch!=='function'))throw new TypeError('样例资源读取器只允许在明确样例入口注入');
if(sampleAllowedActions!==undefined&&(!isSample||typeof sampleAllowedActions!=='function'))throw new TypeError('样例权限来源无效');
const sampleTransport=sampleFetch??fetch;
if (!isSample && sampleFederation) throw new Error('专业样例清单仅限显式样例入口');
if (sampleFederation && sampleSidecars !== undefined) throw new Error('叠图侧车应按各模型分别配置');
if (!isSample && sampleSidecars !== undefined) throw new Error('临时模型侧车仅限显式样例入口');
const geometryUnitConfiguration=geometryUnit==null?undefined:Object.freeze({...geometryUnit});
const root = document.querySelector('#app');
renderViewerShell(root, { sample: isSample, title, showLevelOrbitHint:useLevelOrbit });
const lifetime = new AbortController();
const cacheClockStart=Date.now();
const geometryCacheClient=isSample&&!sampleFetch&&Number.isSafeInteger(accessValidity?.expiresAtUnix)&&Number.isSafeInteger(accessValidity?.serverNowUnix)&&accessValidity.expiresAtUnix>accessValidity.serverNowUnix
  ?createVerifiedGeometryCache({expiresAt:accessValidity.expiresAtUnix*1000,now:()=>accessValidity.serverNowUnix*1000+Math.max(0,Date.now()-cacheClockStart)}):null;
lifetime.signal.addEventListener('abort',()=>geometryCacheClient?.dispose(),{once:true});
const accessValidityController=createAccessValidityController({element:document.querySelector('#viewer-access-validity'),metadata:accessValidity,document});
lifetime.signal.addEventListener('abort',()=>accessValidityController.dispose(),{once:true});


let initializing = false;
let initialScenePrepared = Promise.resolve(false), finishInitialScene = null, graphicsNeedsModelRebuild = false;
const on = (target, type, listener, options = {}) => target.addEventListener(type, listener, { ...options, signal: lifetime.signal });
const tapGuard = createPointerTapGuard();



const canvas = document.querySelector('#stage');
const wrap = document.querySelector('.stage-wrap');
const loading = document.querySelector('#loading');
const progress = document.querySelector('#progress');
const progressPhase = document.querySelector('#progress-phase');
const progressBar = document.querySelector('#progress-bar');
const status = document.querySelector('#status');
let viewerToolbar = null;
let viewCube = null;
let roamControls = null;
let levelOrbit = null;
let roamStreaming = null;
let roamWarmup = null;
let idleWarmup = null;
let roamMinimap = null;
let graphicsRecovery = null;
let graphicsTileRecovery = Promise.resolve();
let graphicsPhaseAbort = new AbortController();
const appliedBaseColors = new Map();
const explodeSlider = document.querySelector('#explode');
const explodeValue = document.querySelector('#explode-value');
const explosionHint = document.querySelector('#explode-hint');
const explosionUsageHint = '拖动调整构件展开；播放期间暂停点选';
const colorsToggle = document.querySelector('#colors-toggle');
const colorPanel = document.querySelector('#color-panel');
const colorList = document.querySelector('#color-list');
const closeColors = document.querySelector('#close-colors');
const resetColors = document.querySelector('#reset-colors');
const selectionColorInput = document.querySelector('#selection-color');
const selectionColorValue = document.querySelector('#selection-color-value');
const resetSelectionColorButton = document.querySelector('#reset-selection-color');
const modelOpacityInput = document.querySelector('#model-opacity');
const modelOpacityValue = document.querySelector('#model-opacity-value');
const resetModelOpacity = document.querySelector('#reset-model-opacity');
const selectionOpacityInput = document.querySelector('#selection-opacity');
const selectionOpacityValue = document.querySelector('#selection-opacity-value');
const resetSelectionOpacity = document.querySelector('#reset-selection-opacity');
const componentCount = document.querySelector('#component-count');
const geometrySize = document.querySelector('#geometry-size');
const revisionLabel = document.querySelector('#revision-label');
const viewerFps = createViewerFps({container:document.querySelector('.viewer-footer')});
let viewerRenderBudget = null;
let lastDirectDraw = null;
let lastSubmittedCameraPose = null;
let loadRecoveryAction = null;

const STYLE_STORAGE_KEY = 'zhuoyu.viewer.ifc-style.v2';
const LEGACY_PALETTE_STORAGE_KEY = 'zhuoyu.viewer.ifc-palette.v1';
const GROUP_LABELS = Object.freeze({
  DUCT: '风管与风口',
  PIPE: '管道与管件',
  ELECTRICAL: '桥架与电气',
  EQUIPMENT: '机电设备',
  ARCHITECTURE: '建筑构件',
  STRUCTURE: '结构构件',
  COVERING: '保温与覆层',
  PROXY: '通用构件',
  OTHER: '其他构件',
});

const mobileViewport = () => matchMedia('(pointer: coarse)').matches || window.innerWidth <= 900;
const renderer = new THREE.WebGLRenderer({
  canvas,
  antialias: !mobileViewport(),
  alpha: false,
  stencil: true,
  powerPreference: 'high-performance',
});
renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, mobileViewport() ? 1.25 : 2));
const drawingBudget = createViewerInteractiveDpr({
  setRatio(ratio) {
    if (renderer.getPixelRatio() !== ratio) renderer.setPixelRatio(ratio);
    document.documentElement.dataset.viewerPixelRatio = String(ratio);
    renderLoop.request();
  },
  onMotionChange(moving) {
    document.documentElement.dataset.viewerCameraMoving = String(moving);
    if (moving) idleWarmup?.cancel();
    else idleWarmup?.request();
    renderLoop.request();
  },
});
function suspendInteractiveDrawing() {
  drawingBudget.suspend();
  document.documentElement.dataset.viewerCameraMoving = 'false';
  idleWarmup?.cancel();
}
renderer.setClearColor(0xe8eef5, 1);
renderer.outputColorSpace = THREE.SRGBColorSpace;
renderer.localClippingEnabled = true;
if (isSample) {
  const gl = renderer.getContext(), info = gl.getExtension('WEBGL_debug_renderer_info');
  document.documentElement.dataset.graphicsRenderer = String(gl.getParameter(info?.UNMASKED_RENDERER_WEBGL ?? gl.RENDERER));
}

const scene = new THREE.Scene();
scene.background = new THREE.Color(0xe8eef5);

const camera = new THREE.PerspectiveCamera(42, 1, 0.01, 10000);
camera.position.set(90, -100, 75);

const ambientOcclusion = createViewerAmbientOcclusion({renderer, scene, camera});
const qualityInput = document.querySelector('#viewer-quality');
const qualityStatus = document.querySelector('#viewer-quality-status');
const qualityStorageKey = 'zhuoyu.viewer.render-quality.v1';
let qualityMode = 'smooth';
try { if (localStorage.getItem(qualityStorageKey) === 'ambient') qualityMode = 'ambient'; } catch { /* Storage can be unavailable in embedded browsers. */ }
qualityInput.value = qualityMode;
on(qualityInput, 'change', () => {
  qualityMode = qualityInput.value === 'ambient' ? 'ambient' : 'smooth';
  ambientOcclusion.reset();
  try { localStorage.setItem(qualityStorageKey, qualityMode); } catch { /* Keep the current-page choice. */ }
  renderLoop.request();
});

const controls = new OrbitControls(camera, canvas);
controls.enableDamping = false;
controls.dampingFactor = 0.075;
controls.screenSpacePanning = true;
controls.zoomToCursor = true;
controls.mouseButtons.LEFT = THREE.MOUSE.ROTATE;
controls.mouseButtons.MIDDLE = THREE.MOUSE.DOLLY;
controls.mouseButtons.RIGHT = THREE.MOUSE.PAN;
controls.touches.ONE = THREE.TOUCH.ROTATE;
controls.touches.TWO = THREE.TOUCH.DOLLY_PAN;
document.documentElement.dataset.cursorZoomEnabled = 'true';

scene.add(new THREE.HemisphereLight(0xffffff, 0xcbd5e1, 2.4));
const keyLight = new THREE.DirectionalLight(0xffffff, 2.5);
keyLight.position.set(40, -30, 80);
scene.add(keyLight);
const fillLight = new THREE.DirectionalLight(0xc7dfff, 1.2);
fillLight.position.set(-40, 30, 25);
scene.add(fillLight);

const grid = new THREE.GridHelper(180, 30, 0xb7c7d9, 0xdbe4ee);
grid.material.opacity = 0.48;
grid.material.transparent = true;
scene.add(grid);

let fragments = null;
let model = null;
let selectedComponent = null;
let similarSelectionTask = null;
let selectedIdsOwner = null, selectedIdsCache = new Set();
function selectionContains(localId) {
  if(selectedIdsOwner!==selectedComponent){selectedIdsOwner=selectedComponent;selectedIdsCache=new Set(selectedComponent?.localIds??[]);}
  return selectedIdsCache.has(localId);
}
let selectionController = null;
let coveringDepthController = null;
let engineeringClassification = null;
let verifiedMaterialOpacity = null;
let modelMaterialStyle = null;
let modelDiagonal = null;
let cameraClippingUpdateCount = 0;
let explosion = 0;
let nativeExplosion = null;
let explosionBusy = false;
let semanticTransition = null;
let semanticTransitionAbort = null;
const preparationFrame = createViewerPreparationFrame({ canvas, container: wrap,
  render: () => renderViewerFrame() });
let appearanceGeneration = 0;
let categoryIndex = buildCategoryIndex({});
let semanticComponentIndex = buildSemanticComponentIndex(null);
let viewerRelationIndex = buildViewerRelationIndex(null, null);
let viewerStyle = loadStoredViewerStyle();
let groupPaintQueue = Promise.resolve();
let groupVisibilityQueue = Promise.resolve();
let panelCloseTimer = null;
const selectionGuard = createLatestSelectionGuard();
const groupColorTimers = new Map();
let selectionColorTimer = null;
let modelOpacityTimer = null, modelOpacityVersion = 0, modelOpacityDirty = false;
let modelViewRenderListener = null;
const pickDurations = [];
let activeViewerRequest = null;
let federatedModel = null, federationPanel = null, federationAlignment = null, federatedProperties = null;
let federationMembers = [], federationRetrying = false, federationWarningDismissed = false, federationWarningBanner = null;
let alignmentStudio = null, alignmentBanner = null, alignmentBannerDismissed = false, alignmentContrastActive = false;
const federationStates = new Map();
const federationSystemRetries = new Set();
let fragmentsWorkerUrl = null;
let viewerConnection = null;
let viewerProgressState = createViewerLoadProgressState(1);
let componentData = null;
const floorSceneFilter = createViewerFloorFilter();
let floorFilterPending = false;
let treeRetryInFlight = false;
let propertiesClient = null;
let propertiesReady = null;
let inspectionGeneration = 0;
let selectedPropertyAbort = null;
let inspectionPending = false;
let dimensionPropertyRead = null;
let actionGeneration = 0;
let viewerDisposed = false;
let viewerAbort = new AbortController();
const hiddenLocalIds = new Set();
let geometryLocalIds = new Set();
let modelMetadataPayload = null;
let modelMetadataReady = Promise.resolve(null);
let actualFragmentBytes = 0;
let retainedSourceBuffer = null;
let fragmentsRefresh = null;
let displayTransforms = null;
let gpuPicker = null;
let displayedBounds = null;
let componentInteractions = null;
let displayVersion = 0;
let focusGeneration = 0;
let focusDiagonal = null;
let focusDestination = null;
let applyingFocus = false;
let explosionRequest = 0;
let explosionTarget = 0;
let geometryModeQueue = Promise.resolve();
let geometryModeVersion = 0;
let precisionMode = false;
let precisionDesired = false;
let focusPreparationCount = 0;
let viewportSize = '';
let suppressDoubleClickUntil = 0;
let componentTools = null;
let ghostIsolation = null;
let toolQueue = Promise.resolve();
let selectionAnchorGeneration = 0;
let reviewMeasurements = null;
let reviewPanel = null;
let reviewAccount = null;
let navigationPreference = null;
let toolbarOverflowHint = null;
let reviewRestoring = false;
let reviewRestoreDone = null;
let dimensionBounds = null;
let geometryUnitBinding = bindGeometryUnit(null);
let toolWorldOffsets = new Map();
let cancelLineSection = null;
let clipRefreshVersion = 0, clipRefreshRunning = false, clipRefreshOwner = null, clipRefreshPromise = Promise.resolve();
let sectionAppearanceTimer = null, sectionDragging = false;
let sectionPresentationPaused = false;
let sectionGeometryVersion = 0, sectionContourJob = null, sectionCameraResetting = false;
const toolAnchors = new Map();
const sectionCardAnchors = new Map();
const viewerListeners = new Set();
const axisDimensions = createAxisDimensions({scene, camera, container:wrap, document,
  requestRender:()=>renderLoop.request(),getObstacles:readDimensionObstacles});
function readDimensionObstacles() {
  const frame=wrap.getBoundingClientRect(),left=frame.left+wrap.clientLeft,top=frame.top+wrap.clientTop;
  return [...root.querySelectorAll('.viewer-tool-overlay__selection,.viewer-tool-overlay__tool,.viewer-tool-overlay__dock,#extra-tools,#section-menu,#explode-panel,#federation-panel,#color-panel,#component-details-panel')]
    .filter(element=>!element.hidden).map(element=>element.getBoundingClientRect())
    .map(rect=>({left:Math.max(0,rect.left-left),top:Math.max(0,rect.top-top),right:Math.min(wrap.clientWidth,rect.right-left),bottom:Math.min(wrap.clientHeight,rect.bottom-top)}))
    .filter(rect=>rect.right>rect.left&&rect.bottom>rect.top);
}
const toolOverlay = createViewerToolOverlay({container:wrap, document,
  mobileSelectionContainer: document.querySelector('#component-mobile-actions'),
  isMobileDetailOpen: () => !document.querySelector('#component-details-panel').hidden,
  onCommand:command=>void dispatchToolCommand(command)});
const sectionCaps = createViewerSectionCaps({scene,getModel:()=>model,getPlanes:()=>sectionTools.getPlanes(),
  getBounds:renderModel=>renderModel?.box,requestRender:()=>renderLoop.request()});
const sectionContours = createViewerSectionContours({scene,getModel:()=>model,getPlanes:()=>sectionTools.getPlanes(),
  getGeometryIds:()=>[...geometryLocalIds],getHiddenIds:()=>hiddenLocalIds,getVersion:()=>sectionGeometryVersion,
  requestRender:()=>renderLoop.request(),onState:()=>emitViewerState()});
const sectionTools = createViewerSectionTools({scene,camera,canvas,controls,
  requestRender:()=>renderLoop.request(), onChange:change=>{
    const wasDragging=sectionDragging,planes=sectionTools.getPlanes(),previous=renderer.clippingPlanes??[];
    const planesChanged=planes.length!==previous.length||planes.some((plane,index)=>!plane.equals(previous[index]));
    sectionDragging=change.dragging===true;
    if(sectionDragging&&!wasDragging){levelOrbit?.cancel();cancelComponentFocus();tapGuard.cancelAll();}
    else if(!sectionDragging&&planesChanged)stopSectionOrbitMotion();
    renderer.clippingPlanes = planes;
    displayVersion++; componentInteractions?.cancel();reviewMeasurements?.invalidatePick();
    if(planesChanged)sectionCaps.clear();
    if(planesChanged||wasDragging!==sectionDragging)clearSectionContours();
    scheduleSectionAppearance();
    syncToolOverlay(); if(planesChanged)scheduleClipRefresh(); emitViewerState();
  }});
function stopSectionOrbitMotion() {
  const previous=sectionCameraResetting;sectionCameraResetting=true;
  try {cancelComponentFocus();clearViewerOrbitInertia(controls,camera);}
  finally {sectionCameraResetting=previous;}
}
function clearSectionContours() {
  sectionGeometryVersion++;
  if(sectionContourJob)window.clearTimeout(sectionContourJob.timer);
  sectionContourJob=null;sectionContours.clear();
}
function sectionContourContext() {
  model.object?.updateWorldMatrix?.(true,false);
  return {model,version:sectionGeometryVersion,matrix:[...(model.object?.matrixWorld?.elements??[])]};
}
function sameSectionContourContext(first,second) {
  return first.model===second.model&&first.version===second.version&&first.matrix.length===second.matrix.length
    &&first.matrix.every((value,index)=>Object.is(value,second.matrix[index]));
}
function canUpdateSections() {
  return !viewerDisposed&&!sectionPresentationPaused&&!reviewRestoring&&!roamExitPending()&&!!model&&sectionTools.getPlanes().length>0&&!sectionDragging&&!explosionBusy;
}
function scheduleSectionContours() {
  if(!canUpdateSections())return;
  let context=sectionContourContext();
  if(sectionContourJob&&sameSectionContourContext(sectionContourJob,context)) {
    const status=sectionContours.getState().status;
    if(sectionContourJob.phase==='QUEUED'||sectionContourJob.phase==='RUNNING'&&['UPDATING','READY'].includes(status)
      ||sectionContourJob.phase==='READY'&&status==='READY')return;
  }
  if(sectionContourJob){clearSectionContours();context=sectionContourContext();}
  const job={...context,phase:'QUEUED',timer:null};sectionContourJob=job;
  job.timer=window.setTimeout(async()=>{
    job.timer=null;
    if(sectionContourJob!==job)return;
    if(!canUpdateSections()){sectionContourJob=null;return;}
    if(!sameSectionContourContext(job,sectionContourContext())){clearSectionContours();scheduleSectionContours();return;}
    job.phase='RUNNING';
    try {
      const result=await sectionContours.update();
      if(sectionContourJob!==job)return;
      if(canUpdateSections()&&!sameSectionContourContext(job,sectionContourContext())){clearSectionContours();scheduleSectionContours();return;}
      if(canUpdateSections()&&result?.status==='READY'&&sectionContours.getState().status==='READY')job.phase='READY';
      else sectionContourJob=null;
    } catch {
      if(sectionContourJob===job)clearSectionContours();
    } finally {
      if(sectionContourJob===job&&job.phase!=='READY')sectionContourJob=null;
      if(!viewerDisposed)renderLoop.request();
    }
  },200);
}
function scheduleSectionAppearance() {
  window.clearTimeout(sectionAppearanceTimer);sectionAppearanceTimer=null;
  if(!canUpdateSections())return;
  // Caps follow loaded Shell/LOD changes. Official contours have a separate
  // geometry epoch and retain their first timer, active RPC, or READY result.
  sectionAppearanceTimer=window.setTimeout(()=>{
    sectionAppearanceTimer=null;if(!canUpdateSections())return;
    try {if(componentTools?.find('isolate'))sectionCaps.clear();else sectionCaps.update();}
    catch {sectionCaps.clear();}
    if(!viewerDisposed)renderLoop.request();
  },200);
  scheduleSectionContours();
}
function scheduleClipRefresh() {
  clipRefreshVersion++;
  if(!fragmentsRefresh || (clipRefreshRunning && clipRefreshOwner===fragmentsRefresh))return;
  clipRefreshRunning=true;
  const refresh=fragmentsRefresh;
  clipRefreshOwner=refresh;
  clipRefreshPromise=Promise.resolve().then(async()=>{
    let version;
    do {version=clipRefreshVersion;await refresh.force();await refresh.force();}
    while(!viewerDisposed && refresh===fragmentsRefresh && version!==clipRefreshVersion);
  }).catch(error=>{if(!viewerDisposed && refresh===fragmentsRefresh)status.textContent=`截面更新失败：${error.message}`;})
    .finally(()=>{if(clipRefreshOwner===refresh){clipRefreshOwner=null;clipRefreshRunning=false;}});
}

function toolRevisionKey() {
  return activeViewerRequest?.federation?.key ?? (activeViewerRequest ? `${activeViewerRequest.projectId}/${activeViewerRequest.modelId}/${activeViewerRequest.revisionId}` : null);
}
function currentToolTarget() {
  if (!selectedComponent) throw new Error('请先短按选择一个构件');
  return getViewerSelectionToolTarget(selectedComponent,{singleLabel:componentLabel(selectedComponent.pickedLocalId)});
}
function componentLabel(id) {
  const component=componentData?.resolveLocalId(id),source=component?.source;
  const owner=!source&&federatedModel?federatedModel.memberForId(id):null,identity=owner?federatedModel.resolveId(id):null;
  return `${source?`${source.modelName} · `:owner?`${owner.name} · `:''}${component?.name??`构件 #${source?.localIds?.[0]??identity?.sourceLocalId??id}`}`;
}
function selectedSourceIdentity() {
  if(!selectedComponent)return null;
  const source=componentData?.getSourceComponent?.(selectedComponent.stableId);
  const fallback=!source&&federatedModel?federatedModel.resolveId(selectedComponent.pickedLocalId):null;
  if(selectedComponent.scope==='similar')return Object.freeze({
    modelKey:source?.modelKey??fallback?.modelKey??'primary',scope:'similar',componentCount:selectedComponent.componentCount,
    sourceStableId:null,anchorSourceStableId:source?.component.stableId??selectedComponent.stableId,
    sourceStableIds:Object.freeze(selectedComponent.stableIds.map(id=>componentData?.getSourceComponent?.(id)?.component.stableId??id)),
    sourceLocalIds:Object.freeze(federatedModel?selectedComponent.localIds.map(id=>federatedModel.resolveId(id).sourceLocalId):[...selectedComponent.localIds]),
  });
  return Object.freeze({modelKey:source?.modelKey??fallback?.modelKey??'primary',sourceStableId:source?.component.stableId??selectedComponent.stableId,
    sourceLocalIds:Object.freeze([...(source?.component.localIds??(federatedModel?selectedComponent.localIds.map(id=>federatedModel.resolveId(id).sourceLocalId):selectedComponent.localIds))])});
}
function federationModelStates() {
  if(!activeViewerRequest?.federation)return Object.freeze([]);
  const loaded=new Map(federatedModel?.getMembers().map(member=>[member.key,member])??[]);
  const partials=new Map(federationMembers.map(member=>[member.key,member.systemMembershipError]));
  const loadedEntries=new Map(federationMembers.map(member=>[member.key,member]));
  return Object.freeze(activeViewerRequest.federation.members.map(member=>{
    const state=federationStates.get(member.key)??{status:'loading'},raw=loaded.get(member.key),entry=loadedEntries.get(member.key);
    return Object.freeze({key:member.key,name:member.name,discipline:member.discipline,fileName:member.fileName,
      revisionId:member.request.revisionId,status:state.status,visible:raw?.visible??true,geometryCount:raw?.geometryCount??0,
      isReference:member.isReference===true,
      alignmentMode:entry?.alignmentMode??member.alignmentMode??'AUTO_SHARED_COORDS',
      alignmentTransform:entry?.alignmentTransform??member.alignmentTransform??createIdentityAlignmentTransform(),
      byteLength:member.request.fragmentSizeBytes??0,...(state.error?{error:state.error}:{}),...(state.progress?{progress:state.progress}:{}),
      ...(state.errorCode?{errorCode:state.errorCode}:{}),...(state.errorReason?{errorReason:state.errorReason}:{}),
      ...(state.status==='failed'?{canRetry:state.canRetry!==false}:{}),
      ...(partials.get(member.key)?{systemMembershipError:partials.get(member.key)}:{}),
      ...(Number.isInteger(state.errorStatus)?{errorStatus:state.errorStatus}:{})});
  }));
}
function syncFederationPanel(){federationPanel?.setMembers(federationModelStates(),{revealPaused:explosion>0});}
function emitViewerState() {
  reviewAccount?.syncContext();
  const event = Object.freeze({type:'statechange',state:getViewerState()});
  for(const listener of viewerListeners) { try { listener(event); } catch { /* Host listeners do not own rendering. */ } }
}
async function waitReviewDisplay(){
  let barrier;do{barrier=clipRefreshPromise;await barrier;}while(barrier!==clipRefreshPromise);await groupVisibilityQueue;
}
function measurementRevisionKey(){
  const sources=federationMembers.length?federationMembers.map(row=>({instance:row.model.object.uuid,unit:row.unitBinding,placement:row.model.object.matrixWorld.toArray()}))
    :model?[{instance:(nativeExplosion?.getBaseModel()??model).object.uuid,placement:(nativeExplosion?.getBaseModel()??model).object.matrixWorld.toArray()}]:[];
  return toolRevisionKey()?`${toolRevisionKey()}:${bytesToHex(sha256(new TextEncoder().encode(JSON.stringify({sources,unit:geometryUnitBinding,instance:model?.object.uuid}))))}`:null;
}
function measurementUnit(){
  if(geometryUnitBinding.status!=='BOUND')return geometryUnitBinding;
  const roots=federationMembers.length?federationMembers.map(value=>value.model.object):[model?.object];
  for(const object of roots){if(!object)return {status:'MISSING'};object.updateWorldMatrix(true,false);const m=object.matrixWorld.elements;
    const axes=[0,4,8].map(i=>new THREE.Vector3(m[i],m[i+1],m[i+2]));
    if(axes.some(v=>Math.abs(v.length()-1)>1e-6)||Math.abs(axes[0].dot(axes[1]))>1e-6||Math.abs(axes[0].dot(axes[2]))>1e-6||Math.abs(axes[1].dot(axes[2]))>1e-6)return {status:'WORLD_SCALE_UNVERIFIED'};}
  return geometryUnitBinding;
}
function reviewLiveContext(withComponents=true){
  if(!review?.store||!/^\d+$/.test(String(review.projectId))||!model||!componentData||!loading.hidden)throw new Error('团队共享尚未连接到已授权项目');
  if(explosion!==0||explosionTarget!==0||explosionBusy)throw new Error('请先还原构件展开再保存或打开视点');
  const rows=federationMembers.length?federationMembers.map(member=>({key:member.key,request:member.request,object:member.model.object,unit:member.unitBinding}))
    :[{key:null,request:activeViewerRequest,object:(nativeExplosion?.getBaseModel()??model).object,unit:geometryUnitBinding}];
  const sources=rows.map(row=>{row.object.updateWorldMatrix(true,false);return {...row,binding:{modelId:row.request.modelId,revisionId:row.request.revisionId,
    fragmentSha256:row.unit.fragmentSha256??row.request.fragmentSha256,placement:row.object.matrixWorld.toArray(),geometryScale:row.unit.status==='BOUND'?row.unit.unit.metersPerUnit:null}};});
  const binding=validateViewpointBinding({projectId:String(review.projectId),sources:sources.map(row=>row.binding)});
  const identities=withComponents?createViewerReviewIdentity({sources,semanticIndex:semanticComponentIndex,componentData,federated:!!federatedModel}):{};
  return {binding,sources,...identities,resolveSource:key=>(key==null&&sources.length===1?sources[0]:sources.find(row=>row.key===key))?.binding};
}
function captureReviewViewpoint(){
  const filters=floorSceneFilter.getState();
  if(filters.sourceKey||filters.systemId)throw new Error('请先清除专业或系统筛选，再保存视点或截图批注');
  return captureReviewViewpointFrom(reviewLiveContext());
}
function captureReviewViewpointFrom(live){
  const sections=sectionTools.getState().map(value=>value.kind==='box'?{kind:'box',bounds:value.bounds,helpersVisible:value.helpersVisible}
    :value.kind==='plane'?{kind:'plane',axis:value.axis,position:value.position,normal:value.normal,flipped:value.flipped,helpersVisible:value.helpersVisible}
    :{kind:'line',start:value.start,end:value.end,normal:value.normal,flipped:value.flipped,helpersVisible:value.helpersVisible});
  const models=live.sources.map(row=>({modelId:row.binding.modelId,revisionId:row.binding.revisionId,visible:federatedModel?federatedModel.getMembers().find(member=>member.key===row.key).visible:row.object.visible}));
  return createViewpointSnapshot({schemaVersion:'bim-viewer-viewpoint/1',binding:live.binding,
    camera:{position:camera.position.toArray(),target:controls.target.toArray(),up:camera.up.toArray(),fov:camera.fov,zoom:camera.zoom},appearance:viewerStyle,
    visibility:captureViewerVisibility({manualHiddenIds:componentTools.manualHiddenIds(),tools:componentTools.list(),models,...live}),
    floor:captureFloorBinding(componentPanels.getBrowseFilters().floorId,componentData,live.resolveSource),sections});
}
function measureReviewSync(name,action){
  const started=performance.now();try{return action();}finally{try{performance.clearMeasures(`viewer.review.${name}`);performance.measure(`viewer.review.${name}`,{start:started,end:performance.now()});}catch{/* Diagnostics never own restoration. */}}
}
async function measureReviewStage(name,action){
  const started=performance.now();try{return await action();}finally{try{performance.clearMeasures(`viewer.review.${name}`);performance.measure(`viewer.review.${name}`,{start:started,end:performance.now()});}catch{/* Diagnostics never own restoration. */}}
}
function roamExitPending(){return roamStreaming?.getState().status==='EXITING';}
function pauseToolWarmup(){
  idleWarmup?.cancel();roamWarmup?.cancel();ambientOcclusion.suspend();
}
async function waitForToolHandoff(signal,{settleSources=false}={}){
  signal?.throwIfAborted();
  pauseToolWarmup();
  if(roamStreaming?.getState().status==='RESTORE_FAILED')await roamStreaming.stop();
  await roamStreaming?.settled();
  if(settleSources&&!await fragmentsRefresh.forceSettled({signal}))throw new Error('模型画面仍在更新，请稍后重试');
  signal?.throwIfAborted();
  if(graphicsRecovery?.isUnavailable()||document.hidden)throw new Error('画面暂不可用，请返回 Viewer 后重试');
  if(!await renderLoop.afterNextRender() || !await roamWarmup?.drain({includeSubmittedFrame:true}))
    throw new Error('画面仍在恢复，请稍后重试');
  signal?.throwIfAborted();
}
async function restoreReviewViewpoint(value,{signal}={}){
  if(reviewRestoring)throw new Error('正在打开视点');
  const sceneSignal=AbortSignal.any([lifetime.signal,viewerAbort.signal,graphicsPhaseAbort.signal]);
  const restoreSignal=signal?AbortSignal.any([sceneSignal,signal]):sceneSignal;restoreSignal.throwIfAborted();
  const snapshot=measureReviewSync('validate',()=>createViewpointSnapshot(value)),live=measureReviewSync('identities',()=>reviewLiveContext());assertViewpointBinding(snapshot,live.binding);
  const plan=measureReviewSync('references',()=>compileViewerVisibility(snapshot.visibility,live)),floorId=resolveFloorId(snapshot.floor,componentData,live.resolveSource);
  if((reviewMeasurements?.getState().hasMeasurements||componentTools.find('dimensions'))&&!window.confirm('打开此视点将清除当前临时测量，是否继续？'))return false;
  const previous=measureReviewSync('snapshot',()=>captureReviewViewpointFrom(live)),rollbackTools=componentTools.checkpoint(),previousBounds=dimensionBounds,capturedModel=model,capturedRevision=toolRevisionKey();
  const previousFilters=componentPanels.getBrowseFilters();
  const forceFloor=Boolean(previousFilters.sourceKey||previousFilters.systemId);
  const apply=async(next,compiled,nextFloor,{restoreTools,force=false,operationSignal=restoreSignal}={})=>{
    const phase=restoreTools?'rollback.':'restore.';
    const actions={
      camera(){camera.position.fromArray(next.camera.position);controls.target.fromArray(next.camera.target);camera.up.fromArray(next.camera.up);camera.fov=next.camera.fov;camera.zoom=next.camera.zoom;
        clearViewerOrbitInertia(controls,camera);camera.lookAt(controls.target);camera.updateProjectionMatrix();camera.updateMatrixWorld(true);syncDynamicCameraClipping(true);renderLoop.request();},
      async selection(){await selectionController?.clear();selectedComponent=null;void inspectSelection(null);toolOverlay.closeMenu();
        if(!restoreTools)for(const tool of componentTools.list())if(tool.kind==='dimensions')componentTools.close(tool.id);},
      tools(){if(restoreTools)restoreTools();else{for(const tool of componentTools.list())componentTools.close(tool.id);componentTools.setManualHidden(compiled.manualHiddenIds);
        for(const [index,tool]of compiled.tools.entries())componentTools.activate(tool.kind,{key:`restored:${index}`,label:tool.scope==='similar'?'相似构件':'构件',localIds:tool.localIds,pickedLocalId:tool.localIds[0],scope:tool.scope});}},
      models(){for(const row of next.visibility.models){const source=live.sources.find(item=>item.binding.modelId===row.modelId&&item.binding.revisionId===row.revisionId);
        if(federatedModel)federatedModel.setMemberVisible(source.key,row.visible);else source.object.visible=row.visible;}},
      floor(){
        const filters=restoreTools?{...previousFilters,floorId:nextFloor}:{floorId:nextFloor};
        componentPanels.setBrowseFilters(filters);
        const sceneFilters=componentData.getBrowseFilterLocalIds?filters:{floorId:nextFloor};
        floorSceneFilter.setFilter({...sceneFilters,data:componentData,geometryIds:geometryLocalIds});
      },
      sections(){sectionTools.replace(next.sections,{bounds:model.box.isEmpty()?model.allBounds:model.box});},
      palette:()=>applyPaletteToModel(),covering:()=>coveringDepthController?.apply(viewerStyle.palette.COVERING),materials:()=>applyModelMaterialStyle(),
      async visibility(){if(await applyEffectiveVisibility({force})===false)throw new Error('显示状态已变化，请重试');},
      async display(){await measureReviewStage(phase+'clip-wait',()=>waitReviewDisplay());operationSignal?.throwIfAborted();await measureReviewStage(phase+'fragments',async()=>{
        if(!await fragmentsRefresh.forceSettled({signal:operationSignal??viewerAbort.signal}))throw new Error('模型画面已关闭，请重试');
      });
        modelOpacityInput.value=String(Math.round(viewerStyle.opacity*100));modelOpacityValue.value=`${Math.round(viewerStyle.opacity*100)}%`;renderColorPanel();syncFederationPanel();syncToolOverlay();scheduleSectionAppearance();emitViewerState();renderLoop.request();},
    };
    viewerStyle=resolveViewerStyle(next.appearance);appearanceGeneration++;
    await applyViewerViewpointDelta(previous,next,Object.fromEntries(Object.entries(actions).map(([name,action])=>[name,()=>measureReviewStage(phase+name,action)])),{force,forceFloor,signal:operationSignal});
  };
  levelOrbit?.cancel();reviewRestoring=true;roamControls?.exit({restoreFocus:false});const oldInert=root.inert,oldControlsEnabled=controls.enabled;root.inert=true;controls.enabled=false;
  const completion=Promise.withResolvers();reviewRestoreDone=completion.promise;
  let applying=false;
  try{
    await waitForToolHandoff(restoreSignal);
    reviewMeasurements?.setMode('browse');cancelLineSection?.();cancelComponentFocus();beginComponentAction();
    for(const timer of groupColorTimers.values())window.clearTimeout(timer);groupColorTimers.clear();window.clearTimeout(selectionColorTimer);window.clearTimeout(modelOpacityTimer);modelOpacityDirty=false;modelOpacityVersion++;
    await measureReviewStage('queue-wait',()=>Promise.all([groupPaintQueue.catch(()=>{}),groupVisibilityQueue.catch(()=>{}),toolQueue.catch(()=>{})]));restoreSignal.throwIfAborted();
    applying=true;await apply(snapshot,plan,floorId);reviewMeasurements?.clear();axisDimensions.clear();dimensionBounds=null;status.textContent='已打开共享视点';return true;
  }catch(error){if(!applying)throw error;try{if(viewerDisposed||sceneSignal.aborted||model!==capturedModel||toolRevisionKey()!==capturedRevision)throw error;
      await apply(previous,compileViewerVisibility(previous.visibility,live),resolveFloorId(previous.floor,componentData,live.resolveSource),{restoreTools:rollbackTools,force:true,operationSignal:sceneSignal});dimensionBounds=previousBounds;
      const dimensions=componentTools.find('dimensions');if(dimensions&&previousBounds)axisDimensions.show({bounds:previousBounds,worldOffset:offsetFor(dimensions.target),unit:geometryUnitBinding.unit});
    }catch{status.textContent='视点恢复失败，请全览后重试';}throw error;
  }finally{
    root.inert=oldInert;controls.enabled=oldControlsEnabled&&!sceneSignal.aborted;reviewRestoring=false;
    reviewRestoreDone=null;completion.resolve();
    syncRoamButton();scheduleSectionAppearance();renderLoop.request();
  }
}
function captureReviewImage(){return captureViewerReviewImage({canvas,container:wrap,scene,render:()=>{axisDimensions.update();reviewMeasurements?.update();renderViewerFrame();}});}

function getViewerState() {
  return Object.freeze({revisionKey:toolRevisionKey(),ready:!viewerDisposed && loading.hidden && !!nativeExplosion&&!graphicsRecovery?.isUnavailable(),
    graphics:graphicsRecovery?.getState()??Object.freeze({status:'READY',lossCount:0,restorationCount:0}),
    resourceBudget:fragments?.viewerMemoryBudget?.getState()??null,
    geometryCache:geometryCacheClient?.getState()??null,
    selectedLocalIds:Object.freeze([...(selectedComponent?.localIds ?? [])]),selection:selectedSourceIdentity(),models:federationModelStates(),
    federationAlignment,measurements:reviewMeasurements?.getState()??null,
    hiddenCount:hiddenLocalIds.size,floorFilter:floorSceneFilter.getState(),explosion,busy:explosionBusy||Boolean(similarSelectionTask),geometryUnit:geometryUnitBinding,
    view:Object.freeze({position:Object.freeze(camera.position.toArray()),target:Object.freeze(controls.target.toArray()),up:Object.freeze(camera.up.toArray())}),
    tools:Object.freeze((componentTools?.list() ?? []).map(t=>Object.freeze({id:t.id,kind:t.kind,targetKey:t.target.key}))),
    roaming:Object.freeze({...roamControls?.getState()??{active:false,input:'mouse',cursorVisible:false,moving:false,lockedHeight:null,metersPerUnit:null,speedMetersPerSecond:2,actualSpeedMetersPerSecond:0},streaming:roamStreaming?.getState()??Object.freeze({active:false,status:'IDLE',viewUpdates:0,coverageRadiusMeters:0})}),
    sections:sectionTools.getState(),sectionRendering:Object.freeze({caps:sectionCaps.getState(),contours:sectionContours.getState(),
      fillPausedForIsolation:!!componentTools?.find('isolate')}),disposed:viewerDisposed});
}
function offsetFor(target,progress=explosion) {
  const offset = toolWorldOffsets.get(target?.pickedLocalId??target?.localIds?.[0]) ?? [0,0,0];
  return offset.map(x=>x*progress);
}
function anchorFor(target) {
  const center=toolAnchors.get(target.key); if(!center)return undefined;
  const offset=offsetFor(target); return center.map((v,i)=>v+offset[i]);
}
async function readToolBounds(target,{dimensions=false}={}) {
  const source=nativeExplosion?.getBaseModel() ?? model;
  if(dimensions){
    const currentModel=model,propertyRead=dimensionPropertyRead;
    const current=()=>!viewerDisposed&&currentModel===model;
    const bounds=await readComponentDimensionBounds({model:source,localIds:target.localIds,geometryLocalIds,
      signal:viewerAbort.signal,isCurrent:current});
    const detail=propertyRead?.key===target.key&&propertyRead.ids.length===target.localIds.length
      &&propertyRead.ids.every((id,index)=>id===target.localIds[index])?await propertyRead.promise:null;
    const sourceInfo=componentData?.getSourceComponent?.(target.key);
    const metadata=sourceInfo?.metadata??await modelMetadataReady;if(!current())throw new Error('构件已变化，请重新选择');
    bounds.measurements=buildComponentDimensionLabels({bounds,detail,metadata,unit:geometryUnitBinding.unit});
    return bounds;
  }
  const result=await readNativeComponentBounds({model:source,localIds:target.localIds,
    geometryLocalIds,hiddenLocalIds:new Set(),maxLocalIds:10000});
  if(!result)throw new Error('所选构件没有可用几何边界');
  return result.bounds;
}
async function syncSelectionMenu() {
  const generation=++selectionAnchorGeneration;
  if(!selectedComponent) {toolOverlay.setSelection(null);emitViewerState();return;}
  const target=currentToolTarget(), captured=model;
  try {
    const anchorTarget=selectedComponent.scope==='similar'?getViewerSelectionToolTarget(selectedComponent.anchorSelection,{singleLabel:target.label}):target;
    const bounds=await readToolBounds(anchorTarget);
    if(viewerDisposed || generation!==selectionAnchorGeneration || model!==captured)return;
    toolAnchors.set(target.key,bounds.min.map((v,i)=>(v+bounds.max[i])/2));
    toolOverlay.setSelection({key:target.key,label:target.label,multi:selectedComponent.scope==='similar',anchor:anchorFor(target)});
    componentPanels.refreshLayout?.();
    renderLoop.request();emitViewerState();
  } catch { if(generation===selectionAnchorGeneration)toolOverlay.setSelection(null); }
}
function syncToolOverlay() {
  const tools=(componentTools?.list() ?? []).map(t=>({id:t.id,kind:t.kind,
    label:`${t.kind==='hide'?'隐藏':t.kind==='dimensions'?'三轴尺寸':'淡化隔离'} · ${t.target.label}`,
    ...(t.kind==='hide'?{}:{anchor:anchorFor(t.target)})}));
  const sections=sectionTools.getState(),sectionIds=new Set(sections.map(t=>t.id));
  for(const id of sectionCardAnchors.keys())if(!sectionIds.has(id))sectionCardAnchors.delete(id);
  for(const section of sections) {
    // A section card is a control panel, not its moving 3D manipulator. Retain
    // its creation anchor during parameter edits; camera changes still project it.
    if(!sectionCardAnchors.has(section.id))sectionCardAnchors.set(section.id,[...(section.worldAnchor ?? section.position)]);
    const position=section.position??section.worldAnchor;
    const avoidAnchors=section.helpersVisible===false?[]:section.kind==='box'
      ?[0,1,2].flatMap(axis=>['min','max'].map(side=>position.map((value,index)=>index===axis?section.bounds[side][axis]:value)))
      :[position];
    tools.push({...section,anchor:sectionCardAnchors.get(section.id),avoidAnchors,label:section.label ?? '截面'});
  }
  toolOverlay.setTools(tools,{interactionActive:sectionDragging});renderLoop.request();
}
async function applyEffectiveVisibility({force=false}={}) {
  if(!componentTools || !model)return;
  const state=componentTools,renderModel=model,floorVersion=floorSceneFilter.getState().version;
  const current=()=>state===componentTools && renderModel===model && !viewerDisposed && floorVersion===floorSceneFilter.getState().version;
  const next=new Set(floorSceneFilter.composeHidden(state.hiddenIds())), show=[...(force?geometryLocalIds:hiddenLocalIds)].filter(id=>!next.has(id));
  const hide=[...next].filter(id=>force || !hiddenLocalIds.has(id));
  if(hide.length)await renderModel.setVisible(hide,false);
  if(!current())return false;
  if(show.length)await renderModel.setVisible(show,true);
  if(!current())return false;
  hiddenLocalIds.clear();for(const id of next)hiddenLocalIds.add(id);
  if(show.length||hide.length)clearSectionContours();
  displayVersion++;componentInteractions?.cancel();
  componentPanels.setHiddenLocalIds?.(hiddenLocalIds);
  scheduleSectionAppearance();
  return true;
}
function applyFloorFilterChange({floorId='',data,sourceKey,systemId,mode}={}) {
  if(viewerDisposed || !model || !componentTools || data!==componentData
    || !activeViewerRequest?.allowedActions.includes('VIEW_MODEL'))return Promise.resolve(false);
  try {
    const previous=floorSceneFilter.getState();
    const next=floorSceneFilter.setFilter({floorId,data,geometryIds:geometryLocalIds,sourceKey,systemId,mode});
    if(!(previous.active||previous.sourceKey||previous.systemId||next.active||next.sourceKey||next.systemId))return Promise.resolve(true);
    beginComponentAction();floorFilterPending=true;
    // A native rebind owns the render model until its busy barrier is released.
    if(nativeExplosion?.isBusy())return Promise.resolve(true);
    return commitFloorSceneFilter();
  } catch(error) {status.textContent=error.message;return Promise.resolve(false);}
}
function commitFloorSceneFilter() {
  const renderModel=model,owner=componentTools,data=componentData,version=floorSceneFilter.getState().version;
  const current=()=>!viewerDisposed&&renderModel===model&&owner===componentTools&&data===componentData
    &&version===floorSceneFilter.getState().version;
  const operation=groupVisibilityQueue.catch(()=>{}).then(async()=>{
    if(!current())return false;
    if(nativeExplosion?.isBusy()){floorFilterPending=true;return false;}
    floorFilterPending=false;
    const filtered=new Set(floorSceneFilter.hiddenIds());
    if(selectedComponent?.localIds.some(id=>filtered.has(id))) {
      const previousSelection=selectedComponent,cleared=await selectionController?.clear();if(!current())return false;
      // A new component selection can supersede this old highlight clear. It
      // does not own the independent floor mask and must not cancel its commit.
      if(cleared!==false&&selectedComponent===previousSelection){selectedComponent=null;void inspectSelection(null);void syncSelectionMenu();}
    }
    // Reconcile all IDs after a superseded async SDK write. A stale request may
    // already have written part of its mask before the latest floor was chosen.
    if(!await applyEffectiveVisibility({force:true})||!current())return false;
    await fragmentsRefresh?.force();if(!current())return false;
    await refreshInteractiveAppearance();if(!current())return false;
    const state=floorSceneFilter.getState();
    document.documentElement.dataset.floorFilter=JSON.stringify(state);
    status.textContent=state.sourceKey||state.systemId?`符合筛选 ${state.componentCount} 个构件`
      :state.active?`仅显示 ${state.label}`:mobileViewport()?'':'已清除构件筛选';
    syncToolOverlay();emitViewerState();renderLoop.request();return true;
  }).catch(error=>{if(current())status.textContent=error.message||'构件筛选更新失败，请重试';return false;});
  groupVisibilityQueue=operation;return operation;
}
function displayOpacityForLocalId(localId, {selected = selectionContains(localId), isolation = true} = {}) {
  const isolated = isolation ? componentTools?.find('isolate')?.target.localIds : null;
  return resolveItemDisplayOpacity(viewerStyle, categoryIndex.itemToGroup.get(localId) ?? 'OTHER',
    {selected, isolatedBackground:Boolean(isolated && !isolated.includes(localId))});
}
function currentDisplayOpacityGroups() {
  const selected = new Set(selectionController ? selectionController.current?.localIds ?? [] : selectedComponent?.localIds ?? []), groups = new Map();
  for (const id of geometryLocalIds) {
    const opacity = displayOpacityForLocalId(id, {selected:selected.has(id),isolation:false});
    if (!groups.has(opacity)) groups.set(opacity, []);
    groups.get(opacity).push(id);
  }
  return [...groups].sort(([a],[b])=>a-b).map(([opacity,localIds])=>({opacity,localIds}));
}
async function applyGhostIsolation() {
  const captured=ghostIsolation;
  const write=()=>captured?.setTarget(componentTools?.find('isolate')?.target.localIds ?? null,
    {baseCeiling:viewerStyle.opacity??1,overrideSourceOpacity:true,displayOpacityGroups:currentDisplayOpacityGroups()});
  const applied=selectionController?.runAppearance ? await selectionController.runAppearance(write) : await write();
  if(applied===false)return false;
  await refreshInteractiveAppearance();
  if(componentTools?.find('isolate'))sectionCaps.clear();
  scheduleSectionAppearance();return true;
}
function commitQueuedSelection(nextSelection,{data=componentData,filters=null}={}) {
  const previous=selectedComponent,generation=beginComponentAction({cancelInspection:true}),capturedModel=model;
  const task={generation};similarSelectionTask=task;toolOverlay.setBusy(true);
  const current=()=>!viewerDisposed&&model===capturedModel&&generation===actionGeneration&&data===componentData
    &&(filters===null||filters===JSON.stringify(componentPanels.getBrowseFilters()));
  const operation=Promise.all([toolQueue.catch(()=>{}),groupVisibilityQueue.catch(()=>{})]).then(async()=>{
    if(!current()||!selectionController||nativeExplosion?.isBusy()||graphicsRecovery?.isUnavailable())return false;
    const painted=await selectionController.select({...nextSelection,color:viewerStyle.selectionColor});
    if(!painted.accepted)return false;
    if(!current()){
      if(!viewerDisposed&&model===capturedModel&&data===componentData&&generation===actionGeneration&&selectedComponent===previous){
        if(previous)await selectionController.select({...previous,color:viewerStyle.selectionColor});
        else await selectionController.clear();
        if(generation===actionGeneration)status.textContent='楼层或目录已变化，请重新选择相似构件';
      }
      return false;
    }
    selectedComponent=nextSelection;
    void inspectSelection(nextSelection);
    await refreshInteractiveAppearance();if(!current())return false;
    document.documentElement.dataset.selectionMode=painted.mode;
    coveringDepthController?.scanCurrentMaterials();
    status.textContent=nextSelection.scope==='similar'?nextSelection.label:'已取消多选';
    void syncSelectionMenu();renderLoop.request();emitViewerState();return true;
  });
  const settled=operation.catch(error=>{if(current())status.textContent=error.message||'多选更新失败，请重试';return false;})
    .finally(()=>{
      if(similarSelectionTask!==task)return;
      similarSelectionTask=null;toolOverlay.setBusy(explosionBusy||Boolean(graphicsRecovery?.isUnavailable()));
      if(!viewerDisposed)emitViewerState();
    });
  toolQueue=settled;groupVisibilityQueue=settled;return settled;
}
function selectSimilarComponents() {
  try {
    if(!model||!selectedComponent||nativeExplosion?.isBusy())throw new Error('请先选择一个可用构件');
    if(selectedComponent.scope==='similar')return cancelSimilarSelection();
    if(!activeViewerRequest?.allowedActions.includes('VIEW_COMPONENT_LIST'))throw new Error('当前会话没有构件分类查看权限');
    const filters=componentPanels.getBrowseFilters(),group=componentData?.getSimilarGroup?.(selectedComponent.stableId,filters);
    if(!group?.localIds.length)throw new Error('该构件没有可用的同类目录，请选择有明确类别的构件');
    const component=componentData?.getComponent?.(selectedComponent.stableId);
    const modelName=componentData?.resolveLocalId(selectedComponent.pickedLocalId)?.source?.modelName??component?.source?.modelName??federatedModel?.memberForId(selectedComponent.pickedLocalId)?.name??'模型';
    const next=createViewerSimilarSelection({component:selectedComponent,group,modelName});
    return commitQueuedSelection(next,{data:componentData,filters:JSON.stringify(filters)});
  }catch(error){status.textContent=error.message;return Promise.resolve(false);}
}
function cancelSimilarSelection() {
  const anchor=selectedComponent?.scope==='similar'?selectedComponent.anchorSelection:null;
  if(!anchor)return Promise.resolve(false);
  return commitQueuedSelection(anchor);
}
function dispatchToolCommand(command) {
  if(command.type==='select-similar')return selectSimilarComponents();
  if(command.type==='cancel-multi')return cancelSimilarSelection();
  const revision=toolRevisionKey(), capturedState=componentTools;
  let similarData=null,similarFilters=null;
  const current=()=>!viewerDisposed && !!capturedState && capturedState===componentTools && revision===toolRevisionKey();
  const scopeCurrent=()=>!similarData || (similarData===componentData && similarFilters===JSON.stringify(componentPanels.getBrowseFilters()));
  // Plane transforms are synchronous. Do not queue every slider input behind
  // two worker refreshes; onChange owns one coalesced clipping drain for picking.
  const sectionCommand=['move','flip','resize','helpers','toggle-box'].includes(command.type)
    || (command.type==='close' && sectionTools.getState?.()?.some(t=>t.id===command.id));
  if(sectionCommand) {
    try {
      if(!current() || !model)return Promise.resolve(false);
      if(nativeExplosion?.isBusy())throw new Error('请等待构件展开完成');
      if(!activeViewerRequest.allowedActions.includes('VIEW_MODEL'))throw new Error('当前会话没有模型查看权限');
      if(command.type==='close')sectionTools.remove(command.id);
      else if(command.type==='move')sectionTools.move(command.id,command.value);
      else if(command.type==='flip')sectionTools.flip(command.id);
      else if(command.type==='resize')sectionTools.resizeBox(command.id,command.axis,command.min,command.max);
      else sectionTools.setHelpersVisible(command.id,command.value);
      syncToolOverlay();emitViewerState();return Promise.resolve(true);
    }catch(error){if(current())status.textContent=error.message;return Promise.resolve(false);}
  }
  // Capture the selected identity at activation, before another tap can change it.
  let target;
  let restoreState=null,mutated=false,previousDimensionBounds=null;
  try { if(['hide','dimensions','isolate'].includes(command.type)) {
    target=currentToolTarget();
    if(command.type==='dimensions'&&selectedComponent.scope==='similar')throw new Error('请先取消多选，再查看单个构件尺寸');
    if(target.scope==='similar'){similarData=componentData;similarFilters=JSON.stringify(componentPanels.getBrowseFilters());}
    if(current() && !nativeExplosion?.isBusy() && activeViewerRequest?.allowedActions.includes('VIEW_MODEL')) {
      closeTools();revealFocusedMobileCanvas({mobile:mobileViewport(),componentPanels,canvas});
    }
  } }
  catch(error) {status.textContent=error.message;return Promise.resolve(false);}
  const operation=Promise.all([toolQueue.catch(()=>{}),groupVisibilityQueue.catch(()=>{})]).then(async()=>{
    if(!current() || !model)return false;
    if(!scopeCurrent()){status.textContent='构件目录或楼层筛选已变化，请重新选择';return false;}
    if(nativeExplosion?.isBusy())throw new Error('请等待构件展开完成');
    if(!activeViewerRequest.allowedActions.includes('VIEW_MODEL'))throw new Error('当前会话没有模型查看权限');
    previousDimensionBounds=dimensionBounds;
    restoreState=capturedState.checkpoint();
    if(['hide','dimensions','isolate'].includes(command.type)) {
      let bounds;
      if(command.type==='dimensions')bounds=await readToolBounds(target,{dimensions:true});
      if(!current())return false;
      const entry=componentTools.activate(command.type,target);
      mutated=true;
      if(command.type==='hide') {
        await applyEffectiveVisibility();
        if(!current())return false;
        const hiddenTarget=new Set(target.localIds);
        if(selectedComponent?.localIds.some(id=>hiddenTarget.has(id))) {
          const selected=selectedComponent,cleared=await selectionController?.clear();
          if(!current())return false;
          if(cleared!==false && selected===selectedComponent){selectedComponent=null;void inspectSelection(null);}
          void syncSelectionMenu();
        }
      } else if(command.type==='dimensions') {
        dimensionBounds=bounds;
        axisDimensions.show({bounds,worldOffset:offsetFor(target),unit:geometryUnitBinding.unit});
      } else await applyGhostIsolation();
      if(!current())return false;
      status.textContent=command.type==='hide'&&target.scope==='similar'?`已隐藏${target.label}`:`已启用${entry.kind==='hide'?'隐藏':entry.kind==='dimensions'?'三轴包围尺寸':'淡化隔离'}`;
    } else if(command.type==='close') {
      const entry=componentTools.close(command.id);
      mutated=Boolean(entry);
      if(entry?.kind==='hide')await applyEffectiveVisibility();
      else if(entry?.kind==='dimensions'){dimensionBounds=null;axisDimensions.clear();}
      else if(entry?.kind==='isolate'){
        // Selection cancellation can reject a queued alpha write without an RPC
        // error. Keep the checkpoint owner retryable until restoration commits.
        if(await applyGhostIsolation()===false)throw new Error('淡化隔离恢复被新的操作打断，请再次关闭重试');
      }
      else sectionTools.remove(command.id);
    } else if(command.type==='move')sectionTools.move(command.id,command.value);
    else if(command.type==='flip')sectionTools.flip(command.id);
    else if(command.type==='resize')sectionTools.resizeBox(command.id,command.axis,command.min,command.max);
    else if(command.type==='helpers' || command.type==='toggle-box')sectionTools.setHelpersVisible(command.id,command.value);
    else throw new Error('不支持的工具命令');
    if(!current())return false;
    const refresh=fragmentsRefresh;
    await refresh?.force();if(!current())return false;
    await refresh?.force();if(!current())return false;
    await refreshInteractiveAppearance();
    if(!current())return false;
    if(command.type==='hide'&&target?.scope==='similar'&&scopeCurrent())componentPanels.collapseHiddenGroups(target.stableIds);
    syncToolOverlay();emitViewerState();return true;
  });
  const settled=operation.catch(async error=>{
    if(!current())return false;
    if(mutated && restoreState?.()) {
      dimensionBounds=previousDimensionBounds;
      try {
        await applyEffectiveVisibility({force:true});if(!current())return false;
        await applyGhostIsolation();if(!current())return false;
        const previous=componentTools.find('dimensions');
        if(previous && dimensionBounds)axisDimensions.show({bounds:dimensionBounds,worldOffset:offsetFor(previous.target),unit:geometryUnitBinding.unit});
        else axisDimensions.clear();
        await fragmentsRefresh?.force();
      }catch { /* Keep the same tool ID so the user can retry restoration. */ }
      if(!current())return false;
      syncToolOverlay();emitViewerState();
    }
    if(current())status.textContent=error.message;return false;
  });
  toolQueue=settled;
  groupVisibilityQueue=settled;
  return settled;
}
function modelToolBounds() {
  if(!model || nativeExplosion?.isBusy())throw new Error('模型尚未就绪或正在展开');
  const box=model.box;
  return {min:box.min.toArray(),max:box.max.toArray()};
}
function addSection(kind) {
  if(!activeViewerRequest?.allowedActions.includes('VIEW_MODEL'))throw new Error('没有模型查看权限');
  const bounds=modelToolBounds();
  if(kind==='box')sectionTools.addBox({bounds});
  else sectionTools.addPlane(kind,{bounds});
  closeTools();syncToolOverlay();emitViewerState();
}
function startLineSection() {
  levelOrbit?.cancel();
  cancelLineSection?.();
  const bounds=modelToolBounds(), owner=new AbortController(), previousControls=controls.enabled;
  const layer=document.createElement('div');layer.className='viewer-line-section-input';
  layer.setAttribute('role','group');layer.setAttribute('aria-label','划线剖面：依次点选两个点，沿当前视线生成固定剖切面，Escape取消');
  const hint=document.createElement('p');hint.textContent='依次点选两个点划线 · 沿当前视线剖切';
  const cancel=document.createElement('button');cancel.type='button';cancel.textContent='取消划线';
  const svg=document.createElementNS('http://www.w3.org/2000/svg','svg');
  const line=document.createElementNS('http://www.w3.org/2000/svg','line');svg.append(line);
  layer.append(svg,hint,cancel);wrap.append(layer);controls.enabled=false;closeTools();
  const viewDirection=camera.getWorldDirection(new THREE.Vector3());
  const plane=new THREE.Plane().setFromNormalAndCoplanarPoint(viewDirection,controls.target);
  let first=null;
  const point=event=>{
    const rect=canvas.getBoundingClientRect();
    const ray=new THREE.Raycaster();ray.setFromCamera(new THREE.Vector2((event.clientX-rect.left)/rect.width*2-1,-(event.clientY-rect.top)/rect.height*2+1),camera);
    const world=ray.ray.intersectPlane(plane,new THREE.Vector3());
    if(!world)throw new Error('此视角无法划线，请调整视角');
    return {world,x:event.clientX-rect.left,y:event.clientY-rect.top};
  };
  const finish=()=>{owner.abort();layer.remove();controls.enabled=previousControls && !explosionBusy;cancelLineSection=null;
    document.querySelector('#section-line').setAttribute('aria-pressed','false');canvas.focus({preventScroll:true});};
  cancelLineSection=finish;document.querySelector('#section-line').setAttribute('aria-pressed','true');
  stopSectionOrbitMotion();tapGuard.cancelAll();
  layer.addEventListener('pointerdown',event=>{
    if(event.target===cancel || event.button!==0)return;
    event.preventDefault();event.stopPropagation();
    try {
      const next=point(event);
      if(!first) {first=next;line.setAttribute('x1',first.x);line.setAttribute('y1',first.y);line.setAttribute('x2',first.x);line.setAttribute('y2',first.y);hint.textContent='选择第二点 · 剖切面沿当前视线延伸';}
      else {
        if(Math.hypot(next.x-first.x,next.y-first.y)<12)throw new Error('两个点太近，请重新选择第二点');
        sectionTools.addLine({start:first.world.toArray(),end:next.world.toArray(),up:viewDirection.toArray(),bounds});
        finish();syncToolOverlay();emitViewerState();
      }
    }catch(error){status.textContent=error.message;}
  },{signal:owner.signal});
  layer.addEventListener('pointermove',event=>{if(first){const next=point(event);line.setAttribute('x2',next.x);line.setAttribute('y2',next.y);}},{signal:owner.signal});
  cancel.addEventListener('click',finish,{signal:owner.signal});
  document.addEventListener('keydown',event=>{if(event.key==='Escape'){event.preventDefault();finish();}},{signal:owner.signal});
}
const focusController = createComponentFocusController({
  requestFrame: (callback) => requestAnimationFrame(callback),
  cancelFrame: (id) => cancelAnimationFrame(id),
  onUpdate: (view) => {
    applyingFocus = true;
    try {
      camera.position.fromArray(view.position); controls.target.fromArray(view.target);
      camera.near = view.near; camera.far = view.far;
      controls.minDistance = view.minDistance;
      camera.updateProjectionMatrix(); controls.update(); renderLoop.request();
    } finally { applyingFocus = false; }
    if (focusDestination && view.position.every((value, axis) => value === focusDestination.position[axis])) {
      focusDestination = null;
      if (explosion === 0 && explosionTarget === 0) void setPrecisionGeometry(false);
    }
  },
});
const treeSourceLoader = createViewerTreeSourceLoader({ fetchArtifact: viewerFetch, cache: geometryCacheClient });
const employeeTreeReadState = employeeTreeDiagnostics === true && !isSample ? createEmployeeTreeDiagnostics(root.dataset) : null;
const employeePropertyReadState = employeeTreeReadState ? createEmployeePropertyDiagnostics(root.dataset) : null;
const componentPanels = createComponentPanels({
  document,
  getBaseColor: localId => appliedBaseColors.get(localId) ?? null,
  onDetailsChange({open,mobile}) {
    root.dataset.viewerRoamDetails=String(Boolean(open&&roamControls?.isActive()));
    if (!open && (mobile||roamControls?.isActive())) { selectionAnchorGeneration++;toolOverlay.closeMenu(); }renderLoop.request();
  },
  onOpenPanel() { closeTools(); closeColorPanel({restoreFocus:false,immediate:true}); toolOverlay.closeMenu(); },
  onSelect: (stableId) => void selectTreeComponent(componentData?.getComponent(stableId)),
  onFocus: (stableId) => void focusTreeComponent(componentData?.getComponent(stableId)),
  onReveal: (stableId) => void revealTreeComponent(componentData?.getComponent(stableId)),
  onGroupAction: action => void applyComponentGroupAction(action),
  onFloorFilterChange: event => void applyFloorFilterChange(event),
  onRetry: (kind) => {
    if (kind === 'detail' && selectedComponent) void inspectSelection(selectedComponent);
    if (kind === 'tree') void retryComponentTree();
  },
});

async function loadComponentSources(request, { retry = false } = {}) {
  const publishDiagnostic = employeeTreeReadState?.begin(request, viewerAbort.signal);
  const sources = await treeSourceLoader.load({ ...request, ...(isSample ? {
    expectedSha256s: { componentIndex: request.componentIndexSha256 ?? null, relations: request.relationsSha256 ?? null },
    expectedSizes: { componentIndex: request.componentIndexSizeBytes, relations: request.relationsSizeBytes },
  } : {}), diagnoseBodyStream: Boolean(publishDiagnostic) },
  employeeTreeReadState && request.surface === 'collaboration' && !request.federation && !request.modelSources
    ? { request, signal: viewerAbort.signal, retry } : undefined);
  if (sources) publishDiagnostic?.(sources.errors);
  if (!sources || !request.localPreviewProperties) return sources;
  try {
    const summary = await readSamplePropertySummary(request, { fetchArtifact: viewerFetch, signal: viewerAbort.signal, cache: geometryCacheClient });
    if (viewerDisposed) return null;
    return applySampleSummary(sources, summary);
  } catch (error) {
    if (viewerDisposed || error?.name === 'AbortError') return null;
    return { ...sources, errors: [...sources.errors, 'LOCAL_PROPERTY_SUMMARY_UNAVAILABLE'] };
  }
}

function setComponentData(sources, {preserveBrowse = false} = {}) {
  if(sources.federationMembers){
    componentData=createFederatedComponentData({members:sources.federationMembers,model:federatedModel});
    semanticComponentIndex=componentData.semanticIndex;viewerRelationIndex=componentData.relationIndex;
  } else {
  semanticComponentIndex = buildSemanticComponentIndex(sources.componentIndex, geometryLocalIds);
  componentData = createViewerComponentData({ componentIndex: sources.componentIndex,
    relations: sources.relations, modelMetadata: modelMetadataPayload, geometryLocalIds, engineeringClassification });
  }
  if (!preserveBrowse || !componentPanels.refreshBrowseData(componentData)) componentPanels.setData(componentData, {
    canViewTree: activeViewerRequest.allowedActions.includes('VIEW_COMPONENT_LIST'),
    canViewProperties: activeViewerRequest.allowedActions.includes('VIEW_COMPONENT_PROPERTIES'),
    canViewModel: activeViewerRequest.allowedActions.includes('VIEW_MODEL'),
  });
  componentPanels.setHiddenLocalIds?.(hiddenLocalIds);
  componentPanels.setLoading('tree', false);
  if (sources.errors?.length || componentData.diagnostics.includes('COMPONENT_INDEX_UNSUPPORTED')
    || (!sources.federationMembers && sources.relations?.schemaVersion !== 'bim-lw-relations/1')) {
    componentPanels.setError('tree', '构件目录读取失败，几何仍可查看；请重试');
  }
}

function refreshTreeIndexDiagnostics(sources) {
  if (!sources.federationMembers) viewerRelationIndex = buildViewerRelationIndex(
    sources.relations, sources.componentIndex, geometryLocalIds);
  const data = document.documentElement.dataset;
  data.semanticSelection = semanticComponentIndex.state.toLowerCase();
  data.semanticComponentCount = String(semanticComponentIndex.localIdToStableId.size);
  data.semanticDiagnosticCount = String(semanticComponentIndex.diagnostics.length);
  data.relationPriority = viewerRelationIndex.state.toLowerCase();
  data.prioritizedCoveringCount = String(viewerRelationIndex.prioritizedCoveringIds.size);
  data.relationDiagnosticCount = String(viewerRelationIndex.diagnostics.length);
}

function createTreeCoveringController() {
  return new CoveringDepthPriorityController({ model, localIds: coveringPriorityLocalIds(),
    createColor: value => new THREE.Color(value), renderedFaces: RenderedFaces.ONE,
    onFallback: () => { document.documentElement.dataset.relationPriority = 'fallback'; },
  });
}

async function applyComponentGroupAction({ action, localIds, name } = {}) {
  if (viewerDisposed || !model || nativeExplosion?.isBusy()
    || !activeViewerRequest?.allowedActions.includes('VIEW_MODEL') || !['show', 'hide', 'isolate'].includes(action)) return;
  if (!Array.isArray(localIds) || !localIds.length || localIds.length > geometryLocalIds.size
    || new Set(localIds).size !== localIds.length || localIds.some(id => !Number.isSafeInteger(id) || !geometryLocalIds.has(id))) {
    status.textContent = '该组构件标识无效，请重新打开目录'; return;
  }
  const generation = beginComponentAction();
  const operation = groupVisibilityQueue.catch(() => {}).then(async () => {
  if (viewerDisposed || generation !== actionGeneration) return;
  const previousSelection = selectedComponent;
  const group = new Set(localIds);
  const selectionHidden = previousSelection && (action === 'hide' ? previousSelection.localIds.some(id => group.has(id))
    : action === 'isolate' && previousSelection.localIds.some(id => !group.has(id)));
  try {
    if (selectionHidden) {
      const cleared = await selectionController?.clear();
      if (generation !== actionGeneration || viewerDisposed || cleared === false) return;
      selectedComponent = null;
    }
    if (action === 'isolate') {
      const partition = partitionIsolation(geometryLocalIds, localIds);
      componentTools.setManualHidden(partition.hidden);
    } else if(action==='show')componentTools.revealIds(localIds,{groupsOnly:true});
    else {
      const manual=new Set(componentTools.manualHiddenIds());
      for(const id of localIds)manual.add(id);
      componentTools.setManualHidden([...manual]);
    }
    await applyEffectiveVisibility();
    await fragmentsRefresh.force();
    if (generation !== actionGeneration || viewerDisposed) return;
    componentPanels.setHiddenLocalIds?.(hiddenLocalIds);
    if (selectionHidden) {void inspectSelection(null);void syncSelectionMenu();}
    syncToolOverlay();emitViewerState();
    renderLoop.request();
    status.textContent = `${action === 'show' ? '已显示' : action === 'hide' ? '已隐藏' : '仅显示'} ${name ?? '所选分组'} · ${localIds.length} 个几何`;
  } catch { if (!viewerDisposed && generation === actionGeneration) status.textContent = '分组显示更新失败，请重试或恢复全部'; }
  });
  groupVisibilityQueue = operation;
  return operation;
}

async function retryComponentTree() {
  if(federatedModel){status.textContent='叠图目录按各专业固定产物加载；可在叠图面板重试失败专业';return;}
  if (!activeViewerRequest || viewerDisposed || treeRetryInFlight) return;
  if (!nativeExplosion) { status.textContent = '模型尚在初始化，请稍后重试目录'; return; }
  if (nativeExplosion?.isBusy()) { status.textContent = '请等待构件展开完成后重试目录'; return; }
  treeRetryInFlight = true;
  const request = activeViewerRequest, controller = nativeExplosion;
  componentPanels.setLoading('tree', true);
  try {
    const sources = await loadComponentSources(request, { retry: true });
    if (!sources || viewerDisposed || request !== activeViewerRequest || controller !== nativeExplosion) return;
    const nextSemanticIndex = buildSemanticComponentIndex(sources.componentIndex, geometryLocalIds);
    // A successful retry may replace an initial local-id fallback with a complete
    // stable group. Return through the old zero basis before publishing that map.
    await controller?.setSemanticGroups(nextSemanticIndex.stableIdToLocalIds, { resetToZero: true });
    if (viewerDisposed || request !== activeViewerRequest || controller !== nativeExplosion) return;
    setComponentData(sources);
    if (request.surface === 'collaboration' && employeeTreeReadState && !request.modelSources) {
      refreshTreeIndexDiagnostics(sources);
      coveringDepthController?.dispose();
      const covering = coveringDepthController = createTreeCoveringController();
      await covering.apply(viewerStyle.palette.COVERING);
      if (viewerDisposed || request !== activeViewerRequest || controller !== nativeExplosion || covering !== coveringDepthController) return;
      document.documentElement.dataset.coveringDepthState = covering.state.toLowerCase();
    }
    toolWorldOffsets.clear();
    if (selectedComponent && !nativeExplosion?.isBusy()) {
      await applySelectionResult({ localId: selectedComponent.pickedLocalId }, beginComponentAction());
    }
  } catch {
    if (!viewerDisposed && request === activeViewerRequest && controller === nativeExplosion) {
      componentPanels.setLoading('tree', false);
      componentPanels.setError('tree', '构件目录或选择更新失败，请重试');
    }
  } finally {
    treeRetryInFlight = false;
  }
}

function createPropertiesWorkerClient() {
  const worker = new Worker(new URL('./viewer-component-properties-worker.mjs', import.meta.url), { type: 'module' });
  return createComponentPropertiesClient({ worker });
}

function useEmployeePropertiesDeadline(request) {
  return isEmployeeSingleModelPropertiesDeadlineEnabled(!isSample && employeeSingleModelPropertiesDeadline === true, request);
}

async function ensureProperties(diagnosePropertyRead) {
  if (propertiesReady) return propertiesReady;
  const request = activeViewerRequest;
  if (!request?.allowedActions.includes('VIEW_COMPONENT_PROPERTIES') || !request.properties) return null;
  const extended = useEmployeePropertiesDeadline(request);
  const modelSignal = extended ? viewerAbort.signal : null;
  let stage = 'DOWNLOAD';
  const ownsPropertiesRead = () => request === activeViewerRequest && propertiesReady === pending;
  const pending = (async () => {
    const buffer = extended
      ? await readEmployeeSingleModelProperties({ enabled: true, request, signal: modelSignal,
        fetchArtifact: viewerFetch, diagnoseBodyStream: diagnosePropertyRead })
      : await readInspectionArtifact({ allowed: true, url: request.properties,
        expectedBytes: request.propertiesSizeBytes, fetchArtifact: viewerFetch, diagnoseBodyStream: diagnosePropertyRead });
    if (!buffer || viewerDisposed || (extended && (modelSignal.aborted || !ownsPropertiesRead()))) return null;
    stage = 'WORKER_INITIALIZE';
    propertiesClient = createPropertiesWorkerClient();
    return propertiesClient.initialize(buffer, { expectedBytes: request.propertiesSizeBytes, generation: 1 });
  })().catch((error) => {
    if (!extended || ownsPropertiesRead()) {
      propertiesClient?.dispose(); propertiesClient = null; propertiesReady = null;
    }
    throw diagnosePropertyRead ? employeePropertyFailure(stage, error) : error;
  });
  propertiesReady = pending;
  return pending;
}

async function inspectSelection(selection) {
  const generation = ++inspectionGeneration;
  if (activeViewerRequest?.propertyRecordProof) {
    selectedPropertyAbort?.abort();
    selectedPropertyAbort = null;
  }
  employeePropertyReadState?.reset();
  dimensionPropertyRead=null;
  propertiesClient?.cancel();federatedProperties?.cancel();
  inspectionPending = false;
  const component = selection ? componentData?.resolveLocalId(selection.pickedLocalId) : null;
  componentPanels.select(component, { hidden: component?.localIds.every((id) => hiddenLocalIds.has(id)) });
  if(selection?.scope==='similar'&&selection===selectedComponent){
    componentPanels.setMultiSelection?.(selection.stableIds,{label:selection.label});componentPanels.setDetail(null);return;
  }
  const sourceInfo=component&&componentData?.getSourceComponent?.(component.stableId);
  if(sourceInfo)return inspectFederatedComponent(component,sourceInfo,generation);
  federatedProperties?.retireSource();
  if (!component || !activeViewerRequest?.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')) return;
  if (!activeViewerRequest.properties) { componentPanels.setDetail(null); return; }
  const propertyRequest = activeViewerRequest;
  const propertyModelSignal = useEmployeePropertiesDeadline(propertyRequest) ? viewerAbort.signal : null;
  const isCurrentPropertySelection = () => !viewerDisposed && generation === inspectionGeneration
    && (!propertyModelSignal || (!propertyModelSignal.aborted && propertyRequest === activeViewerRequest));
  const publishPropertyDiagnostic = employeePropertyReadState?.begin(activeViewerRequest, viewerAbort.signal);
  inspectionPending = true;
  let resolveDimensionDetail,dimensionDetail=null;
  const dimensionPromise=new Promise(resolve=>{resolveDimensionDetail=resolve;});
  dimensionPropertyRead={key:component.stableId,ids:[...component.localIds],promise:dimensionPromise};
  componentPanels.setLoading('detail', true);
  try {
    if (propertyRequest.propertyRecordProof && !isSample && !propertyRequest.federation) {
      selectedPropertyAbort = new AbortController();
      const signal = AbortSignal.any([selectedPropertyAbort.signal,viewerAbort.signal]);
      let eligible;
      try {
        eligible = await canReadSelectedPropertyRecords({request:propertyRequest, geometry:retainedSourceBuffer, fetchArtifact:viewerFetch,signal});
      } catch (error) { throw employeePropertyFailure('DOWNLOAD',error); }
      if (!isCurrentPropertySelection()) return;
      if (eligible) {
        const result = await readSelectedFragmentPropertyRecords(nativeExplosion?.getBaseModel() ?? model,
          {stableId:component.stableId,localIds:component.localIds,signal})
          .catch(() => { signal.throwIfAborted(); return null; });
        if (!isCurrentPropertySelection()) return;
        if (result) {
          dimensionDetail = detailFor(component.stableId,result.records);
          componentPanels.setDetail(dimensionDetail);
          employeePropertyReadState?.reset();
          return;
        }
      }
    }
    if (activeViewerRequest.localPreviewProperties) {
      propertiesClient?.dispose();
      const controller = new AbortController();
      // The same cancellation seam covers the fetch before a worker exists.
      propertiesClient = { cancel: () => controller.abort(), dispose: () => controller.abort() };
      const records = await readSampleComponentRecords(activeViewerRequest, component, {
        fetchArtifact: viewerFetch, signal: AbortSignal.any([controller.signal, viewerAbort.signal]),
      });
      if (viewerDisposed || generation !== inspectionGeneration) return;
      propertiesClient = createPropertiesWorkerClient();
      await propertiesClient.initialize(records.buffer, { expectedBytes: records.expectedBytes, generation });
    } else await ensureProperties(Boolean(publishPropertyDiagnostic));
    if (!isCurrentPropertySelection()) return;
    const result = await propertiesClient?.query(component.stableId, { generation, localIds: component.localIds });
    if (!isCurrentPropertySelection()) return;
    employeePropertyReadState?.reset();
    dimensionDetail=result?.detail??null;
    componentPanels.setDetail(result?.detail ?? null);
  } catch (error) {
    if (isCurrentPropertySelection()) {
      publishPropertyDiagnostic?.(error);
      propertiesClient?.dispose(); propertiesClient = null; propertiesReady = null;
      componentPanels.setError('detail', '构件属性读取失败，请重试');
    }
  } finally {
    resolveDimensionDetail(dimensionDetail);
    if (isCurrentPropertySelection()) {
      inspectionPending = false;
      componentPanels.setLoading('detail', false);
    }
  }
}

async function selectTreeComponent(component) {
  if(component?.source&&federatedModel&&!federatedModel.getMembers().find(member=>member.key===component.source.modelKey)?.visible){const shown=await setFederationVisibility(component.source.modelKey,true);if(!shown)return;}
  if (!component || !model || !selectionController || nativeExplosion?.isBusy()) return;
  const generation = beginComponentAction();
  await applySelectionResult({ localId: component.localIds[0] }, generation);
  if (generation === actionGeneration && !viewerDisposed && selectedComponent?.stableId === component.stableId) await focusComponent(component);
}

async function revealTreeComponent(component) {
  if(component?.source&&federatedModel&&!federatedModel.getMembers().find(member=>member.key===component.source.modelKey)?.visible)await setFederationVisibility(component.source.modelKey,true);
  if (!component || !model || nativeExplosion?.isBusy()) return;
  const generation = beginComponentAction();
  const operation = groupVisibilityQueue.catch(() => {}).then(async () => {
    if (viewerDisposed || generation !== actionGeneration) return;
    componentTools.revealIds([...component.localIds]);
    await applyEffectiveVisibility();syncToolOverlay();
    await fragmentsRefresh.force();
    if (generation === actionGeneration && !viewerDisposed) await applySelectionResult({ localId: component.localIds[0] }, generation);
  });
  groupVisibilityQueue = operation;
  await operation;
  if (generation === actionGeneration && !viewerDisposed) await focusComponent(component);
}

function beginComponentAction({ cancelInspection = false } = {}) {
  const generation = invalidatePendingComponentWork({ cancelInspection });
  cancelComponentFocus();
  return generation;
}

function invalidatePendingComponentWork({ cancelInspection = true } = {}) {
  selectionGuard.invalidate();
  componentInteractions?.cancel();
  selectionController?.cancelPending?.();
  if (cancelInspection) cancelPendingInspection();
  return ++actionGeneration;
}

function cancelPendingInspection() {
  inspectionGeneration += 1;
  employeePropertyReadState?.reset();
  propertiesClient?.cancel();federatedProperties?.cancel();
  if (inspectionPending) {
    inspectionPending = false;
    componentPanels.setLoading('detail', false);
    componentPanels.setError('detail', '视图已变化，构件属性读取已取消，请重试');
  }
}

function invalidatePendingScreenPick({ cancelInspection = false } = {}) {
  // A camera gesture invalidates an unresolved screen hit, not a component
  // identity already resolved by a previous tap. Cancelling that native paint
  // here would roll B back to A while OrbitControls damping is still running.
  selectionGuard.invalidate();
  componentInteractions?.cancel();
  cancelComponentFocus();
  displayVersion += 1;
  if (cancelInspection) cancelPendingInspection();
}

async function focusTreeComponent(component) {
  if(component?.source&&federatedModel&&!federatedModel.getMembers().find(member=>member.key===component.source.modelKey)?.visible)await setFederationVisibility(component.source.modelKey,true);
  if (!component || nativeExplosion?.isBusy()) return;
  const generation = beginComponentAction();
  await applySelectionResult({ localId: component.localIds[0] }, generation);
  if (generation === actionGeneration) await focusComponent(component);
}

async function setPrecisionGeometry(enabled) {
  precisionDesired = enabled;
  const version = ++geometryModeVersion;
  const run = geometryModeQueue.catch(() => {}).then(async () => {
    if (!model || viewerDisposed || version !== geometryModeVersion) return false;
    if (enabled) {
      const metadata = await modelMetadataReady;
      if (viewerDisposed || version !== geometryModeVersion) return false;
      const admission = evaluatePrecisionAdmission({ metadata,
        expectedFragmentBytes: activeViewerRequest?.fragmentSizeBytes,
        actualFragmentBytes, geometricComponentCount: geometryLocalIds.size });
      document.documentElement.dataset.precisionAdmission = admission.code;
      if (!admission.allowed) {
        precisionDesired = false;
        status.textContent = '当前模型不在本次精确爆炸/定位的已核对规模内，普通预览仍可使用';
        return false;
      }
    }
    await model.setLodMode(enabled ? LodMode.ALL_VISIBLE : LodMode.DEFAULT);
    await fragmentsRefresh.force();
    if (viewerDisposed || version !== geometryModeVersion) return false;
    precisionMode = enabled;
    document.documentElement.dataset.geometryPrecisionMode = enabled ? 'ALL_VISIBLE' : 'DEFAULT';
    displayTransforms?.refresh();
    return true;
  });
  geometryModeQueue = run;
  return run;
}

function cancelComponentFocus() {
  focusGeneration += 1;
  focusController.cancel(); focusDestination = null;
  if (precisionDesired && explosion === 0 && explosionTarget === 0) void setPrecisionGeometry(false);
}

async function focusComponent(component) {
  if (!model || (!nativeExplosion && !displayedBounds) || !component?.localIds?.length || nativeExplosion?.isBusy()) return;
  if (component.localIds.every((id) => hiddenLocalIds.has(id))) {
    status.textContent = '该构件已隐藏，请先显示后再定位'; return;
  }
  cancelComponentFocus();
  const generation = focusGeneration;
  status.textContent = '正在定位构件…';
  try {
    // Even a currently precise view may have an older DEFAULT transition in
    // flight. Enqueue and await our own latest mode request before reading it.
    focusPreparationCount += 1;
    let admitted;
    try { admitted = nativeExplosion ? false : await setPrecisionGeometry(true); }
    finally { focusPreparationCount -= 1; }
    if (!nativeExplosion && !admitted && (explosion !== 0 || explosionTarget !== 0)) return;
    // Settle the final status layout before computing a camera destination.
    // Mobile details collapse to their summary while the user tree stays open.
    status.textContent = '已定位构件；可继续缩放，全览返回模型全貌';
    revealFocusedMobileCanvas({ mobile: mobileViewport(), componentPanels, canvas });
    await new Promise((resolve) => requestAnimationFrame(()=>requestAnimationFrame(resolve)));
    const result = nativeExplosion ? await readNativeComponentBounds({ model, localIds: component.localIds,
      hiddenLocalIds, geometryLocalIds }) : admitted ? await displayedBounds.read(component.localIds)
      : await readUnexplodedComponentBounds({ model, localIds: component.localIds,
        hiddenLocalIds, geometryLocalIds, explosion, explosionTarget });
    if (generation !== focusGeneration || viewerDisposed) return;
    if (!result) { status.textContent = '当前构件没有可定位的可见几何'; return; }
    document.documentElement.dataset.focusBoundsMode = result.source ?? 'GPU_DISPLAYED_BOUNDS';
    const input = { bounds: result.bounds, position: camera.position.toArray(),
      target: controls.target.toArray(), up: camera.up.toArray(), verticalFovDegrees: camera.fov,
      width: wrap.clientWidth, height: wrap.clientHeight,
      sceneBounds: { min: model.box.min.toArray(), max: model.box.max.toArray() } };
    const destination = computeComponentFocus(input);
    if (!destination) { status.textContent = '构件取景暂不可用，请调整窗口重试'; return; }
    focusDiagonal = Math.hypot(...result.bounds.max.map((value, axis) => value - result.bounds.min[axis]));
    focusDestination = destination;
    focusController.focus(input, { reducedMotion: window.matchMedia('(prefers-reduced-motion: reduce)').matches });
    document.documentElement.dataset.focusedComponent = component.stableId ?? component.localIds.join(',');
  } catch {
    if (generation === focusGeneration && !viewerDisposed) status.textContent = '此设备暂时无法精确定位该构件，请重试';
  } finally {
    if (generation === focusGeneration && !focusDestination && explosion === 0 && explosionTarget === 0) {
      void setPrecisionGeometry(false);
    }
  }
}

async function viewerRequest() {
  if (isSample) {
    if(!sampleFederation)return readSampleRequest(sampleTransport, viewerAbort.signal, sampleSidecars,{getAllowedActions:sampleAllowedActions});
    const federation=await readSampleFederation(sampleTransport, viewerAbort.signal, {
      getAllowedActions: sampleAllowedActions, enableSystemMembershipOverlay: sampleFederationSystemOverlay, artifactCache: geometryCacheClient,
    });
    return {...federation.members[0].request,federation,
      allowedActions:[...new Set(federation.members.flatMap(member=>member.request.allowedActions))]};
  }
  const signal = viewerAbort.signal;
  const connection = await receiveViewerConnection({
    windowObject: window,
    allowedParentOrigins: viewerParentOrigins(),
    signal,
  });
  if (viewerDisposed || signal.aborted || viewerAbort.signal !== signal) {
    connection.close();
    throw new DOMException('Viewer 会话交接已取消', 'AbortError');
  }
  viewerConnection = connection;
  const request = viewerConnection.payload;
  reportViewerProgress('CREATING_SESSION');
  const convertSource=(bootstrap)=>{
    const {projectId,surface,session}=bootstrap;
    const apiRoot=resolveViewerApiRoot({surface,projectId,
      dataHubRoot:import.meta.env.VITE_DATAHUB_BASE_URL||'https://datahub.zhuoyusmart.top',
      collaborationRoot:import.meta.env.VITE_COLLABORATION_BASE_URL||'https://collab.zhuoyusmart.top',
      mobileRoot:import.meta.env.VITE_MOBILE_API_BASE_URL||'https://datahub.zhuoyusmart.top'});
    const contentPath=handle=>`${apiRoot}/viewer-session/artifacts/${encodeURIComponent(handle)}/content`;
    const allowedActions=bootstrap.allowedActions??[];
    const canViewTree=allowedActions.includes('VIEW_COMPONENT_LIST');
    return {surface,session,projectId,modelId:bootstrap.modelId,revisionId:bootstrap.revisionId,
      fragment:contentPath(bootstrap.fragment),fragmentSizeBytes:bootstrap.fragmentSizeBytes,
      fragmentSha256:bootstrap.fragmentSha256,
      componentIndex:canViewTree?contentPath(bootstrap.componentIndex):null,
      relations:canViewTree?contentPath(bootstrap.relations):null,allowedActions,
      properties:bootstrap.properties?contentPath(bootstrap.properties):null,propertiesSizeBytes:bootstrap.propertiesSizeBytes,
      ...(bootstrap.propertyRecordProof ? {propertyRecordProof:{...bootstrap.propertyRecordProof,manifest:contentPath(bootstrap.propertyRecordProof.manifest)}} : {}),
      metadata:bootstrap.metadata?contentPath(bootstrap.metadata):null,metadataSizeBytes:bootstrap.metadataSizeBytes};
  };
  const primary=convertSource(request);
  if(!request.modelSources)return primary;
  const members=request.modelSources.map(source=>{
    const bound=convertSource(source.bootstrap),paths=new Set([bound.fragment,bound.componentIndex,bound.relations,bound.properties,bound.metadata].filter(Boolean));
    const fetchArtifact=(path,options={})=>{
      if(!paths.has(path))throw new Error('该专业产物路径不在固定修订清单中');
      const combined=options.signal?AbortSignal.any([options.signal,viewerAbort.signal]):viewerAbort.signal;
      return fetch(path,{...buildViewerArtifactRequest(bound.session),signal:combined});
    };
    return {...source,request:bound,fetchArtifact};
  });
  const federation={key:`federation:${JSON.stringify(members.map(member=>[member.key,member.request.modelId,member.request.revisionId]))}`,members};
  return {...primary,federation,allowedActions:[...new Set(members.flatMap(member=>member.request.allowedActions))]};
}

function reportViewerProgress(phase, metrics = {}) {
  const next = applyViewerLoadProgress(viewerProgressState, {
    generation: viewerProgressState.generation,
    phase,
    ...metrics,
    progressUpdatedAt: new Date().toISOString(),
  });
  if (next === viewerProgressState && phase !== viewerProgressState.phase) return;
  viewerProgressState = next;
  const presented = presentViewerLoadProgress(next);
  progressPhase.textContent = presented.label;
  progress.textContent = presented.detail;
  if (presented.progressBasisPoints === null) {
    progressBar.removeAttribute('value');
  } else {
    progressBar.value = presented.progressBasisPoints;
  }
  progressBar.setAttribute(
    'aria-valuetext',
    presented.progressBasisPoints === null
      ? `${presented.label}，进度总量暂不可得`
      : `${presented.label}，${Math.round(presented.progressBasisPoints / 100)}%`,
  );
  document.documentElement.dataset.viewerLoadPhase = next.phase.toLowerCase();
  try {
    viewerConnection?.reportProgress({
      phase: next.phase,
      progressBasisPoints: next.progressBasisPoints,
      loadedBytes: next.loadedBytes,
      totalBytes: next.totalBytes,
      completedUnits: next.completedUnits,
      totalUnits: next.totalUnits,
      progressUpdatedAt: next.progressUpdatedAt,
    });
  } catch {
    // The parent can close its private progress channel after a terminal state.
  }
}

function viewerParentOrigins() {
  const configured = import.meta.env.VITE_BIM_VIEWER_PARENT_ORIGINS;
  return String(configured || 'https://datahub.zhuoyusmart.top,https://collab.zhuoyusmart.top')
    .split(',')
    .map((value) => value.trim())
    .filter(Boolean);
}

function viewerFetch(path, { signal, propertyWitness } = {}) {
  const request = activeViewerRequest;
  const combined = signal ? AbortSignal.any([signal, viewerAbort.signal]) : viewerAbort.signal;
  if (propertyWitness) {
    if (isSample || request.surface!=='collaboration' || path!==request.properties || !request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')) throw new Error('INSPECTION_FETCH_FAILED');
    const options=buildViewerArtifactRequest(request.session);
    return fetch(path,{...options,headers:{...options.headers,Range:'bytes=0-0'},redirect:'error',signal:combined});
  }
  if (isSample) {
    const staticPath = ['model.frag', 'component-index.json', 'relations.json', 'properties.json', 'model-metadata.json'].map(sampleArtifactPath).includes(path);
    const shardPath = request.localPreviewProperties?.shards.some((item) => sampleShardPath(item.localId) === path);
    if (!staticPath && !shardPath) throw new Error('样例产物路径不受支持');
    const required=path===sampleArtifactPath('model.frag')?'VIEW_MODEL':path===sampleArtifactPath('properties.json')||shardPath?'VIEW_COMPONENT_PROPERTIES':'VIEW_COMPONENT_LIST';
    const permitted=path===sampleArtifactPath('model-metadata.json')?request.allowedActions.includes('VIEW_COMPONENT_LIST')||request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES'):request.allowedActions.includes(required);
    if(!permitted)throw new Error('当前项目权限不允许读取此样例资源');
    return sampleTransport(path, { cache: 'no-store', credentials: 'omit', signal: combined });
  }
  return fetch(path, { ...buildViewerArtifactRequest(request.session), signal: combined,
    ...(path===request.propertyRecordProof?.manifest?{redirect:'error'}:{}) });
}

function readSingleModelGeometry(request) {
  const canResume = !isSample && request.surface === 'collaboration'
    && Boolean(request.fragmentSha256) && request.allowedActions.includes('VIEW_MODEL');
  const fetchGeometry = canResume
    ? (_path, {signal, rangeStart}) => fetch(request.fragment, {
        ...buildViewerArtifactRequest(request.session, rangeStart), redirect:'error', signal,
      })
    : viewerFetch;
  return readGeometryArtifact({
    fetchArtifact:fetchGeometry, path:request.fragment, expectedBytes:request.fragmentSizeBytes,
    authorized:request.allowedActions.includes('VIEW_MODEL'), cache:geometryCacheClient,
    ...(isSample ? {expectedSha256:request.fragmentSha256 ?? null} : {}),
    ...(canResume ? {
      allowRangeResume:true, expectedSha256:request.fragmentSha256,
      onResume:()=>{ progressPhase.textContent='正在续读几何包'; },
    } : {}),
    signal:viewerAbort.signal,
    onProgress:({loaded,total})=>reportViewerProgress('DOWNLOADING_GEOMETRY', {
      loadedBytes:loaded, totalBytes:total ?? null, progressBasisPoints:total ? Math.round(loaded/total*10_000) : null,
    }),
  });
}

function parseStoredPreference(key) {
  try {
    const stored = localStorage.getItem(key);
    return stored ? JSON.parse(stored) : null;
  } catch {
    return null;
  }
}

function loadStoredViewerStyle() {
  const currentStyle = parseStoredPreference(STYLE_STORAGE_KEY);
  const legacyPalette = parseStoredPreference(LEGACY_PALETTE_STORAGE_KEY);
  const style = resolveStoredViewerStyle(currentStyle, legacyPalette);
  if (currentStyle?.paletteVersion !== style.paletteVersion) {
    try {
      localStorage.setItem(STYLE_STORAGE_KEY, JSON.stringify(style));
    } catch {
      // A disabled browser store must not block the Viewer.
    }
  }
  return style;
}

function persistViewerStyle() {
  try {
    localStorage.setItem(STYLE_STORAGE_KEY, JSON.stringify(viewerStyle));
  } catch {
    // Storage can be disabled by the browser. Colors still work for this session.
  }
}

function groupLabel(group) {
  return GROUP_LABELS[group] ?? GROUP_LABELS.OTHER;
}

function baseColorForLocalId(localId) {
  const group = categoryIndex.itemToGroup.get(localId) ?? 'OTHER';
  return viewerStyle.palette[group] ?? DEFAULT_PALETTE.OTHER;
}

function percentile(values, ratio) {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((left, right) => left - right);
  const index = Math.max(0, Math.ceil(sorted.length * ratio) - 1);
  return sorted[index];
}

function recordPickDuration(durationMs) {
  pickDurations.push(Math.round(durationMs));
  if (pickDurations.length > 100) pickDurations.shift();
  document.documentElement.dataset.lastPickMs = String(pickDurations.at(-1));
  document.documentElement.dataset.selectionSampleCount = String(
    pickDurations.length,
  );
  document.documentElement.dataset.selectionP50Ms = String(
    percentile(pickDurations, 0.5),
  );
  document.documentElement.dataset.selectionP95Ms = String(
    percentile(pickDurations, 0.95),
  );
}

function resize() {
  const width = Math.max(1, wrap.clientWidth);
  const height = Math.max(1, wrap.clientHeight);
  if (viewportSize !== `${width}x${height}`) {
    viewportSize = `${width}x${height}`; displayVersion += 1;
    componentInteractions?.cancel();
    if (focusDestination) cancelComponentFocus();
  }
  const previousProfile=viewerRenderBudget?.profile;
  viewerRenderBudget=resolveViewerRenderBudget({width,height,devicePixelRatio:window.devicePixelRatio||1,
    triangleCount:modelMetadataPayload?.triangleCount??0,geometryCount:geometryLocalIds?.size??0,mobile:mobileViewport(),roaming:roamControls?.isActive()??false,
    loading:initializing&&!modelMetadataPayload});
  if(fragments)fragments.settings.graphicsQuality=viewerRenderBudget.graphicsQuality;
  if(federatedModel)for(const member of federatedModel.getMembers()){
    federatedModel.getMemberModel(member.key,{base:true}).graphicsQuality=viewerRenderBudget.graphicsQuality;
    federatedModel.getMemberModel(member.key).graphicsQuality=viewerRenderBudget.graphicsQuality;
  }else if(model)model.graphicsQuality=viewerRenderBudget.graphicsQuality;
  document.documentElement.dataset.viewerRenderBudget=viewerRenderBudget.profile;
  document.documentElement.dataset.viewerBasePixelRatio=String(viewerRenderBudget.pixelRatio);
  const roaming=roamStreaming?.getState();
  if(previousProfile&&previousProfile!==viewerRenderBudget.profile&&!initializing&&!graphicsRecovery?.isUnavailable()
    && !roaming?.active&&!roamExitPending()&&!reviewRestoring&&!explosionBusy)void fragmentsRefresh?.force();
  renderer.setSize(width, height, false);
  drawingBudget.setBaseRatio(viewerRenderBudget.pixelRatio);
  camera.aspect = width / height;
  camera.updateProjectionMatrix();
  if(roamControls?.isActive())roamStreaming?.sync();
  renderLoop.request();
}

function syncDynamicCameraClipping(force = false) {
  document.documentElement.dataset.currentCameraPosition = camera.position.toArray().join(',');
  document.documentElement.dataset.currentCameraTarget = controls.target.toArray().join(',');
  document.documentElement.dataset.cameraPosition = document.documentElement.dataset.currentCameraPosition;
  document.documentElement.dataset.cameraTarget = document.documentElement.dataset.currentCameraTarget;
  if (!Number.isFinite(modelDiagonal) || modelDiagonal <= 0) return false;
  const cameraDistance = camera.position.distanceTo(controls.target);
  const clipping = computeDynamicCameraClipping({ cameraDistance,
    modelDiagonal: Number.isFinite(focusDiagonal) && focusDiagonal > 0 ? focusDiagonal : modelDiagonal });
  if (!clipping) return false;
  if(roamControls?.isActive())clipping.near=Math.min(clipping.near,.02/geometryUnitBinding.unit.metersPerUnit);
  controls.minDistance = clipping.minDistance;
  const changed = force || shouldUpdateCameraClipping({
    currentNear: camera.near,
    currentFar: camera.far,
    nextNear: clipping.near,
    nextFar: clipping.far,
  });
  if (changed) {
    camera.near = clipping.near;
    camera.far = Math.max(clipping.far, modelDiagonal * 4 + cameraDistance);
    camera.updateProjectionMatrix();
    cameraClippingUpdateCount += 1;
  }
  document.documentElement.dataset.cameraDistance = String(cameraDistance);
  document.documentElement.dataset.cameraNear = String(camera.near);
  document.documentElement.dataset.cameraFar = String(camera.far);
  document.documentElement.dataset.cameraClippingUpdateCount = String(
    cameraClippingUpdateCount,
  );
  return true;
}

function fitModel() {
  if (!model) return false;
  levelOrbit?.cancel();
  stopSectionOrbitMotion(); focusDiagonal = null;
  if (explosion === 0 && precisionMode) void setPrecisionGeometry(false);
  const box = model.box.clone();
  const width = wrap.clientWidth;
  const height = wrap.clientHeight;
  const view = box.isEmpty() ? null : computeDefaultHomeView({
    bounds: {
      min: box.min.toArray(),
      max: box.max.toArray(),
    },
    verticalFovDegrees: camera.fov,
    viewportWidth: width,
    viewportHeight: height,
  });
  if (!view) {
    document.documentElement.dataset.homeViewState = 'fallback';
    status.textContent = '模型已加载，但主视图暂不可用；请调整窗口后重试';
    return false;
  }
  camera.position.fromArray(view.position);
  camera.near = view.near;
  camera.far = view.far;
  camera.updateProjectionMatrix();
  controls.target.fromArray(view.target);
  syncDynamicCameraClipping(true);
  controls.update();
  document.documentElement.dataset.homeViewState = 'ready';
  document.documentElement.dataset.homeViewPitchDegrees = String(view.pitchDegrees);
  document.documentElement.dataset.homeViewPaddingPercent = String(view.padding * 100);
  document.documentElement.dataset.homeViewDistance = String(view.distance);
  document.documentElement.dataset.homeViewPosition = view.position.join(',');
  document.documentElement.dataset.homeViewTarget = view.target.join(',');
  document.documentElement.dataset.homeViewViewport = `${width}x${height}`;
  void fragmentsRefresh?.force();
  renderLoop.restart();
  return true;
}

function setCameraOrientation({key,direction}) {
  if (!model || explosionBusy || sectionDragging || cancelLineSection) return false;
  const view = computeViewerOrientationView({position:camera.position.toArray(),
    target:controls.target.toArray(),direction});
  if (!view) return false;
  levelOrbit?.cancel();
  invalidatePendingScreenPick({cancelInspection:true});
  stopSectionOrbitMotion();
  camera.position.fromArray(view.position);
  camera.lookAt(controls.target);
  controls.update();
  syncDynamicCameraClipping(true);
  document.documentElement.dataset.viewerOrientation=key;
  void fragmentsRefresh?.force();
  renderLoop.restart();
  return true;
}

// Keep host commands compatible while both routes use the current viewport.
function resetView() {
  invalidatePendingScreenPick({cancelInspection:true});
  const fitted = fitModel();
  if (fitted) status.textContent = mobileViewport() ? '' : '已显示模型全览';
  return fitted;
}

function captureTileTransforms() {
  const snapshot = displayTransforms?.capture();
  document.documentElement.dataset.explosionMeshCount = String(snapshot?.meshes.length ?? 0);
}

async function setNativeExplosionBusy(busy) {
  if (viewerDisposed) return;
  explosionBusy = busy;
  if(busy){levelOrbit?.cancel();roamControls?.exit({restoreFocus:false});}
  const graphicsAvailable=!graphicsRecovery?.isUnavailable();
  sectionTools.setEnabled?.(!busy&&graphicsAvailable);
  viewCube?.setEnabled(!busy&&graphicsAvailable);
  controls.enabled = graphicsAvailable && !busy && !roamControls?.isActive();
  for (const id of ['fit', 'fullscreen', 'explode', 'model-opacity', 'reset-model-opacity']) {
    document.querySelector(`#${id}`).disabled = busy && (id!=='explode'||nativeExplosion?.stats?.mode!=='LIVE_GPU');
  }
  for (const input of colorPanel.querySelectorAll('.viewer-opacity-control input, .viewer-opacity-control button')) input.disabled=busy;
  document.documentElement.dataset.explosionState = busy ? 'updating' : 'idle';
  syncRoamButton();
  document.querySelector('#viewer-workspace').setAttribute('aria-busy', String(busy));
  if (busy) {
    const owner=AbortSignal.any([viewerAbort.signal,graphicsPhaseAbort.signal]);
    const ownerModel=model;
    status.textContent = '正在准备构件展开…';
    pauseToolWarmup();
    cancelLineSection?.();
    stopSectionOrbitMotion();
    window.clearTimeout(sectionAppearanceTimer);sectionAppearanceTimer=null;
    sectionCaps.clear();clearSectionContours();
    toolOverlay.setBusy(true);
    invalidatePendingScreenPick();
    // Keep the latest resolved B intent; let its native paint/UI commit before
    // rebinding the render model. Camera/pointer cancellation must not restore A.
    await selectionController?.queue.catch(() => {});
    await groupPaintQueue.catch(() => {});
    await groupVisibilityQueue.catch(() => {});
    await toolQueue.catch(() => {});
    await ghostIsolation?.settled();
    await geometryModeQueue.catch(() => {});
    await waitReviewDisplay();
    owner.throwIfAborted();
    await waitForToolHandoff(owner,{settleSources:true});
    if(model!==ownerModel)throw new DOMException('模型已变化','AbortError');
    reviewMeasurements?.setMode('browse');reviewMeasurements?.clear();
    cancelComponentFocus(); tapGuard.cancelAll();
    if(nativeExplosion?.stats?.mode!=='LIVE_GPU')preparationFrame.capture();
    if (model && modelViewRenderListener) model.onViewUpdated.remove(modelViewRenderListener);
    modelViewRenderListener = null;
    displayTransforms?.dispose(); displayTransforms = null;
    gpuPicker?.dispose(); gpuPicker = null;
    displayedBounds?.dispose(); displayedBounds = null;
    status.textContent = '正在更新构件展开…';
  } else if (!viewerDisposed && graphicsAvailable) {
    toolOverlay.setBusy(Boolean(similarSelectionTask));
    syncToolOverlay();void syncSelectionMenu();
    scheduleSectionAppearance();
    if(modelOpacityDirty)void applyPendingModelOpacity();
    if(floorFilterPending)void commitFloorSceneFilter();
    preparationFrame.clear();
    status.textContent = mobileViewport() ? '' : `构件展开 ${Math.round(explosion * 100)}% · 可继续选择和定位`;
    renderLoop.request();
  }
  for (const id of ['restore']) document.querySelector(`#${id}`).disabled = busy;
  federationPanel?.setBusy(busy||federationRetrying);
}

async function playNativeExplosionTransition(targetProgress) {
  if (viewerDisposed) return;
  const dataset = document.documentElement.dataset;
  dataset.explosionAnimationState = 'preparing';
  if (viewerDisposed || document.hidden || matchMedia('(prefers-reduced-motion: reduce)').matches || targetProgress === explosion) {
    preparationFrame.clear();
    dataset.explosionAnimationState = 'skipped';
    return;
  }
  semanticTransitionAbort?.abort();
  semanticTransition?.cancel(); semanticTransition = null;
  const controller = new AbortController(), renderModel = model, activeFragments = fragments;
  semanticTransitionAbort = controller;
  const isCurrent = () => !viewerDisposed && model === renderModel && semanticTransitionAbort === controller;
  let transition;const animations=[];
  try {
    const selected = new Set(selectedComponent?.localIds ?? []);
    const sources=federatedModel?(await nativeExplosion.getAnimationMembers()).filter(source=>source.visible):
      [{key:null,renderModel,worldOffsets:await nativeExplosion.getWorldOffsets()}];
    if(!sources.length){preparationFrame.clear();dataset.explosionAnimationState='skipped';return;}
    for(const [index,source]of sources.entries()){
      const runtimeIdFor=id=>source.key===null?id:federatedModel.toRuntimeId(source.key,id);
      const animation=await createSemanticExplosionAnimation({model:source.renderModel,worldOffsets:source.worldOffsets,
      signal: controller.signal,
      settle: async () => {
        if (controller.signal.aborted) throw new DOMException('Transition cancelled', 'AbortError');
        await activeFragments.update(true);
        if (controller.signal.aborted) throw new DOMException('Transition cancelled', 'AbortError');
        await activeFragments.models.forceUpdateFinish();
      },
      requestRender: () => { if(isCurrent()){if(federatedModel)return renderLoop.afterNextRender();renderViewerFrame();return true;}return false; },
      onFrame: ({coefficient}) => {
        if(!isCurrent()||index!==0)return;
        const dimensions=componentTools?.find('dimensions');
        if(dimensions)axisDimensions.setOffset(offsetFor(dimensions.target,targetProgress+coefficient),{render:false});
      },
      styleFor: (id, template) => {const runtimeId=runtimeIdFor(id);return { color:selected.has(runtimeId)?viewerStyle.selectionColor:baseColorForLocalId(runtimeId),
        opacity:displayOpacityForLocalId(runtimeId, {selected:selected.has(runtimeId)})};},
      isVisible:id=>!hiddenLocalIds.has(runtimeIdFor(id)),durationMs:420,
    });
      animations.push(animation);
    }
    transition={cancel:()=>animations.forEach(animation=>animation.cancel()),dispose:()=>animations.forEach(animation=>animation.dispose()),
      async play(options){const receipts=await Promise.all(animations.map(animation=>animation.play(options)));
        dataset.explosionAnimationMembers=String(receipts.length);
        dataset.explosionAnimationMemberFrames=JSON.stringify(receipts.map((receipt,index)=>({modelKey:sources[index].key,status:receipt.status,frameCount:receipt.frameCount})));
        return {...receipts[0],status:receipts.every(receipt=>receipt.status==='COMPLETED')?'COMPLETED':receipts.find(receipt=>receipt.status!=='COMPLETED').status,
          frameCount:Math.min(...receipts.map(receipt=>receipt.frameCount)),actualDurationMs:Math.max(...receipts.map(receipt=>receipt.actualDurationMs)),
          timelineElapsedMs:Math.max(...receipts.map(receipt=>receipt.timelineElapsedMs)),restored:receipts.every(receipt=>receipt.restored)};
      }};
    if (!isCurrent()) return;
    semanticTransition = transition;
    if (document.hidden) { transition.cancel(); dataset.explosionAnimationState = 'cancelled'; return; }
    dataset.explosionAnimationState = 'playing';
    const receipt = await transition.play({ fromProgress: explosion, targetProgress,
      onStart: () => { if (isCurrent()) preparationFrame.clear(); } });
    if (!isCurrent()) return;
    dataset.explosionAnimationState = receipt.status.toLowerCase();
    dataset.explosionAnimationFrames = String(receipt.frameCount);
    dataset.explosionAnimationDurationMs = String(Math.round(receipt.actualDurationMs));
    dataset.explosionAnimationTimelineMs = String(Math.round(receipt.timelineElapsedMs));
    dataset.explosionAnimationRestored = String(receipt.restored);
    dataset.explosionAnimationPresentation = receipt.wirePresentation ?? 'SEMANTIC_SHELL';
  } catch (error) {
    // The official target remains usable if this bounded display transition is
    // unavailable. Do not restart Editor or report a successful smooth animation.
    if (isCurrent()) {
      dataset.explosionAnimationState = error?.name === 'AbortError' ? 'cancelled' : 'unavailable';
      if (error?.name !== 'AbortError') console.warn('Semantic explosion transition unavailable', error);
    }
  } finally {
    if(transition)transition.dispose();else animations.forEach(animation=>animation.dispose());
    if (semanticTransition === transition) semanticTransition = null;
    if (semanticTransitionAbort === controller) { semanticTransitionAbort = null; preparationFrame.clear(); }
  }
}

async function rebindNativeRenderModel(next, { progress, capturePreview=true }) {
  if (viewerDisposed) return;
  const ids = await next.getItemsIdsWithGeometry();
  if (viewerDisposed) return;
  if (ids.length !== geometryLocalIds.size || ids.some(id => !geometryLocalIds.has(id))) {
    throw new Error('展开后的构件身份覆盖不完整');
  }
  if (model && modelViewRenderListener) model.onViewUpdated.remove(modelViewRenderListener);
  coveringDepthController?.dispose();
  modelMaterialStyle?.dispose();
  selectionController?.cancelPending();
  // Editor owns delta.object as a child of base.object. Do not reparent it.
  model = next;
  clearSectionContours();
  model.getClippingPlanesEvent = () => sectionTools.getPlanes();
  model.useCamera(camera);
  model.object.updateMatrixWorld(true);
  modelDiagonal = model.box.getSize(new THREE.Vector3()).length();
  precisionMode = false; precisionDesired = false;
  document.documentElement.dataset.geometryPrecisionMode = 'DEFAULT';
  await model.resetVisible();
  if (hiddenLocalIds.size) await model.setVisible([...hiddenLocalIds], false);
  modelMaterialStyle = createModelMaterialStyleController({ model, geometryIds: geometryLocalIds,
    sourceOpacityGroups: verifiedMaterialOpacity.sourceOpacityGroups, skippedMixedIds: verifiedMaterialOpacity.skippedMixedIds });
  coveringDepthController = new CoveringDepthPriorityController({ model, localIds: coveringPriorityLocalIds(),
    createColor: value => new THREE.Color(value), renderedFaces: RenderedFaces.ONE });
  selectionController = new NativeSelectionController({ model, fragments: { update: () => fragmentsRefresh.force() },
    resolveBaseColor: baseColorForLocalId,
    resolveOpacity: displayOpacityForLocalId, createColor: value => new THREE.Color(value) });
  let appearanceVersion, motionPlayed = false;
  do {
    appearanceVersion = appearanceGeneration;
    await applyPaletteToModel();
    await coveringDepthController.apply(viewerStyle.palette.COVERING);
    await applyModelMaterialStyle();
    // Read current selection now, after the prior paint settled, never an edit-start snapshot.
    if (selectedComponent) await selectionController.select({ ...selectedComponent, color: viewerStyle.selectionColor });
    // Edits can arrive while these asynchronous view rounds are settling.
    // Keep them within the generation fence before the explosion becomes idle.
    await fragmentsRefresh.force();
    await fragmentsRefresh.force();
    if (!motionPlayed && !viewerDisposed) {
      motionPlayed = true;
      await playNativeExplosionTransition(progress);
    }
  } while (!viewerDisposed && appearanceVersion !== appearanceGeneration);
  if (viewerDisposed) return;
  coveringDepthController.scanCurrentMaterials();
  explosion = progress;
  if(componentTools?.find('dimensions'))axisDimensions.setOffset(offsetFor(componentTools.find('dimensions').target));
  syncToolOverlay();void syncSelectionMenu();
  displayVersion += 1;
  document.documentElement.dataset.explosionPercent = String(Math.round(progress * 100));
  document.documentElement.dataset.explosionMode = 'NATIVE_EDITOR';
  document.documentElement.dataset.activeRenderModelId = model.modelId;
  document.documentElement.dataset.activeRenderParentModelId = model.parentModelId ?? '';
  document.documentElement.dataset.selectionMode = selectedComponent ? 'NATIVE_COLOR' : 'none';
  syncDynamicCameraClipping(true);
  modelViewRenderListener = () => {scheduleSectionAppearance();renderLoop.request();};
  model.onViewUpdated.add(modelViewRenderListener);
  renderLoop.request();
  if(capturePreview)preparationFrame.capture();
}

const explosionBudgetMessage = '当前设备处理此规模的展开负载较高。请在电脑查看，或打开构件更少的模型。';
function currentExplosionBudget(){
  const trianglesComplete=!federatedModel||federationMembers.every(member=>Number.isSafeInteger(member.metadata?.triangleCount)&&member.metadata.triangleCount>0);
  return evaluateExplosionBudget({geometryCount:geometryLocalIds.size,fragmentBytes:actualFragmentBytes,
    triangleCount:trianglesComplete?modelMetadataPayload?.triangleCount:undefined,mobile:mobileViewport(),
    memoryGiB:navigator.deviceMemory,cores:navigator.hardwareConcurrency});
}
function updateExplosionSlider(progress){
  explodeSlider.value = String(Math.round(progress * 100));
  explodeValue.value = `${Math.round(progress * 100)}%`;
}
async function animateExplosion(target, { immediate = false } = {}) {
  if (nativeExplosion) {
    if(reviewRestoring||(target>0&&federationRetrying)||graphicsRecovery?.isUnavailable()||!loading.hidden){
      updateExplosionSlider(explosionTarget);explosionHint.textContent='画面正在恢复，请稍后再试';return;
    }
    if(target>0&&federatedModel&&!federatedModel.getMembers().some(member=>member.visible)){
      updateExplosionSlider(explosionTarget);explosionHint.textContent='请先显示至少一个专业，再展开构件';return;
    }
    const budget=target>0?currentExplosionBudget():{allowed:true};
    document.documentElement.dataset.explosionAdmission=budget.allowed?'admitted':budget.reason;
    if(!budget.allowed){
      updateExplosionSlider(explosionTarget);explosionHint.textContent=explosionBudgetMessage;return;
    }
    explosionHint.textContent=explosionUsageHint;
    const controller=nativeExplosion;
    explosionTarget = target;
    try {
      const result = await controller.request(target, { immediate });
      if(controller!==nativeExplosion||viewerDisposed)return;
      if (result.status === 'APPLIED') {
        updateExplosionSlider(result.progress);
      }
    } catch (error) {
      if(controller!==nativeExplosion||graphicsRecovery?.isUnavailable()||viewerDisposed)return;
      explosionTarget = controller.getProgress();
      updateExplosionSlider(explosionTarget);
      explosionHint.textContent = '构件展开暂未完成，请稍后重试或拖回 0%';
      document.documentElement.dataset.explosionState = 'error';
    }
    return;
  }
  if (!model || !displayTransforms) return;
  const request = ++explosionRequest;
  explosionTarget = target;
  beginComponentAction({ cancelInspection: true });
  try {
    if (target > 0 && !precisionMode && !await setPrecisionGeometry(true)) {
      if (request === explosionRequest) {
        explosionTarget = explosion;
        explodeSlider.value = String(Math.round(explosion * 100));
        explodeValue.value = `${Math.round(explosion * 100)}%`;
      }
      return;
    }
    if (request !== explosionRequest || viewerDisposed) return;
    displayTransforms.animate(target);
  } catch {
    if (request === explosionRequest) status.textContent = '爆炸显示暂不可用，请重试';
  }
}

async function refreshInteractiveAppearance(){
  if(!viewerDisposed&&!nativeExplosion?.isBusy())await nativeExplosion?.refresh?.();
}

async function wrapInteractiveExplosion(basis,sourceModel=model){
  let animationFrames=0,animationElapsed=0;
  return createInteractiveExplosionController({basis,model:sourceModel,signal:viewerAbort.signal,
    reducedMotion:()=>document.hidden||matchMedia('(prefers-reduced-motion: reduce)').matches,
    beforePrepare({signal}){
      signal.throwIfAborted();
      if(!currentExplosionBudget().allowed)throw new Error(explosionBudgetMessage);
    },
    sources:async()=>{
      const sources=federatedModel?(await basis.getAnimationMembers()).map(source=>({...source,model:source.baseModel,
        runtimeIdFor:id=>federatedModel.toRuntimeId(source.key,id)})):
        [{key:null,model:sourceModel,worldOffsets:await basis.getWorldOffsets(),runtimeIdFor:id=>id}];
      toolWorldOffsets=new Map();for(const source of sources)for(const [id,offset]of source.worldOffsets)toolWorldOffsets.set(source.runtimeIdFor(id),offset);
      return sources;
    },
    styleFor:(id,template)=>{
      return {color:selectionContains(id)?viewerStyle.selectionColor:baseColorForLocalId(id),
        opacity:displayOpacityForLocalId(id)};
    },
    isVisible:id=>!hiddenLocalIds.has(id),
    settle:async()=>{
      assertActive();await waitForViewerSourcesIdle({getModels:()=>fragments.models.list.values(),signal:viewerAbort.signal});assertActive();
    },
    requestRender:()=>renderLoop.afterNextRender(),onBusy:setNativeExplosionBusy,
    onProgress:({completed,total})=>{if(!viewerDisposed)status.textContent=`首次准备构件展开 · ${completed}/${total} 个模型`;},
    onStart:()=>{animationFrames=0;animationElapsed=0;preparationFrame.clear();document.documentElement.dataset.explosionAnimationState='playing';},
    onFrame:({progress,frameCount,elapsedMs})=>{
      explosion=progress;animationFrames=frameCount;animationElapsed=elapsedMs;
      const dimension=componentTools?.find('dimensions');if(dimension)axisDimensions.setOffset(offsetFor(dimension.target),{render:false});
      document.documentElement.dataset.explosionPercent=String(Math.round(progress*100));
    },
    onRenderModel:async(next,{progress,recovery})=>{
      assertActive();
      if(graphicsRecovery?.isUnavailable())throw new Error('图形正在恢复');
      if(modelViewRenderListener)model.onViewUpdated.remove(modelViewRenderListener);
      if(progress===0)toolWorldOffsets.clear();
      model=next;explosion=progress;displayVersion++;componentInteractions?.cancel();
      model.getClippingPlanesEvent=()=>sectionTools.getPlanes();
      modelDiagonal=model.box.getSize(new THREE.Vector3()).length();clearSectionContours();
      modelViewRenderListener=()=>{scheduleSectionAppearance();renderLoop.request();};model.onViewUpdated.add(modelViewRenderListener);
      const dataset=document.documentElement.dataset;
      dataset.explosionMode='SEMANTIC_GPU_DISPLAY';dataset.explosionAnimationState=recovery?'recovered':'completed';
      dataset.explosionAnimationFrames=String(animationFrames);dataset.explosionAnimationDurationMs=String(Math.round(animationElapsed));
      dataset.explosionAnimationTimelineMs=String(Math.round(animationElapsed));dataset.explosionAnimationRestored='true';
      dataset.explosionAnimationPresentation='SEMANTIC_SHELL_WITH_COMPLETE_PUBLIC_WIRE_LOD';
      dataset.explosionNativeEditRequests='0';dataset.activeRenderModelId=model.modelId;
      syncFederationPanel();syncDynamicCameraClipping(true);renderLoop.request();
    },
    onError:error=>{if(!viewerDisposed&&error?.name!=='AbortError')console.warn('Interactive explosion update unavailable',error);},
  });
}

function exactCategoryPattern(category) {
  const escaped = category.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`^${escaped}$`, 'i');
}

async function prepareModelAppearance(request, componentIndex, geometryIds) {
  const expected = { sourceSha256: request.snapshotChecksum, sourceSizeBytes: request.sourceSizeBytes,
    sourceIfcSchema: request.sourceIfcSchema, baseArtifactManifestSha256: request.baseArtifactManifestSha256,
    fragmentSha256: request.fragmentSha256, componentIndexSha256: request.componentIndexSha256,
    componentIndex, geometryIds };
  if (isSample && request.sampleSidecars?.classification) {
    engineeringClassification = validateEngineeringClassificationEvidence(request.sampleSidecars.classification, expected);
    document.documentElement.dataset.engineeringClassification = request.sampleSidecars.classification.deriveEvidence.method;
    document.documentElement.dataset.engineeringTypedCount = String(engineeringClassification.counts.typed);
    document.documentElement.dataset.engineeringUnresolvedCount = String(engineeringClassification.counts.unresolved);
  }
  const measured = await readModelMaterialOpacitySource({ model, geometryIds, signal: viewerAbort.signal });
  if (isSample && request.sampleSidecars?.material) {
    const bound = validateMaterialOpacityEvidence(request.sampleSidecars.material, expected);
    const canonical = source => JSON.stringify({ groups: source.sourceOpacityGroups.map(group => ({ opacity: group.opacity,
      localIds: [...group.localIds].sort((a,b)=>a-b) })).sort((a,b)=>a.opacity-b.opacity), skipped: [...source.skippedMixedIds].sort((a,b)=>a-b) });
    if (canonical(measured) !== canonical(bound)) throw new Error('模型原始透明度与已核对侧车不一致');
    document.documentElement.dataset.materialSourceCrosscheck = 'exact-match';
  }
  verifiedMaterialOpacity = measured;
  ghostIsolation?.dispose();
  ghostIsolation = createGhostIsolationController({getModel:()=>model,geometryIds,
    sourceOpacityGroups:measured.sourceOpacityGroups,sourceMinimumOpacityGroups:measured.sourceMinimumOpacityGroups,
    skippedMixedIds:measured.skippedMixedIds});
  modelMaterialStyle = createModelMaterialStyleController({ model, geometryIds,
    sourceOpacityGroups: measured.sourceOpacityGroups, skippedMixedIds: measured.skippedMixedIds });
  document.documentElement.dataset.materialSource = 'PUBLIC_SAMPLES_TRANSFORMS_MATERIALS';
}

function coveringPriorityLocalIds() {
  const skipped = new Set(verifiedMaterialOpacity?.skippedMixedIds ?? []);
  return [...viewerRelationIndex.prioritizedCoveringIds].filter(id => !skipped.has(id));
}

async function applyModelMaterialStyle() {
  if (!modelMaterialStyle) return;
  const controller=modelMaterialStyle,capturedModel=model;
  const current=()=>controller===modelMaterialStyle&&capturedModel===model&&!viewerDisposed;
  const style = {opacityCeiling:viewerStyle.opacity??1,overrideSourceOpacity:true,displayOpacityGroups:currentDisplayOpacityGroups()};
  let applied;
  if (typeof ghostIsolation !== 'undefined' && ghostIsolation) {
    // One composed SDK pass keeps background fading intact while a slider moves.
    controller.configure(style);
    if (!await applyGhostIsolation() || !current()) return;
    applied = {applied:true,...controller.snapshot()};
  } else {
    applied = await controller.apply(style);
    if (!applied.applied || !current()) return;
    await applyGhostIsolation();
  }
  if(!current())return;
  document.documentElement.dataset.modelMaterialPreset = 'USER_OPACITY';
  document.documentElement.dataset.modelOpacityCeiling = String(applied.opacityCeiling);
  document.documentElement.dataset.modelOpacityGroups = JSON.stringify(applied.groups);
  document.documentElement.dataset.modelMaterialMixedSkippedCount = '0';
}

async function buildModelCategoryIndex(geometryIds) {
  const categories = await model.getCategories();
  const itemsByCategory = await model.getItemsOfCategories(
    categories.map(exactCategoryPattern),
  );
  categoryIndex = buildCategoryIndex(
    itemsByCategory,
    new Set(geometryIds),
    engineeringClassification?.byLocalId,
  );
  document.documentElement.dataset.categoryGroupCounts = JSON.stringify(Object.fromEntries(
    [...categoryIndex.groups].map(([group, ids]) => [group, ids.length])));
  document.documentElement.dataset.categoryGroupCount = String(
    categoryIndex.groups.size,
  );
  document.documentElement.dataset.classifiedComponentCount = String(
    categoryIndex.itemToGroup.size,
  );
}

async function applyPaletteToModel() {
  const renderModel = model;
  const paints = [...categoryIndex.groups].map(([group, ids]) => ({ ids, color: viewerStyle.palette[group] ?? DEFAULT_PALETTE.OTHER }));
  await Promise.all(paints.map(({ids,color}) => renderModel.setColor(ids, new THREE.Color(color))));
  if (renderModel !== model || viewerDisposed) return;
  appliedBaseColors.clear();
  for (const {ids,color} of paints) for (const id of ids) appliedBaseColors.set(id,color);
  componentPanels.refreshColors();
  await refreshInteractiveAppearance();
}

function updateModelOpacityPreference(opacity) {
  appearanceGeneration++;
  viewerStyle = resolveViewerStyle({...viewerStyle,opacity});
  persistViewerStyle();modelOpacityVersion++;modelOpacityDirty=true;
  const percent=Math.round(viewerStyle.opacity*100);
  modelOpacityInput.value=String(percent);modelOpacityInput.setAttribute?.('aria-valuetext',`${percent}% 不透明度`);
  modelOpacityValue.value=`${percent}%`;
}
function applyPendingModelOpacity() {
  window.clearTimeout(modelOpacityTimer);modelOpacityTimer=null;
  if (!model || viewerDisposed || nativeExplosion?.isBusy() || !modelOpacityDirty) return Promise.resolve(false);
  const captured=model,version=modelOpacityVersion;
  const current=()=>!viewerDisposed&&captured===model&&version===modelOpacityVersion;
  const operation=groupPaintQueue.catch(()=>{}).then(async()=>{
    if(!current()||nativeExplosion?.isBusy())return false;
    await applyModelMaterialStyle();if(!current())return false;
    await fragmentsRefresh?.force();if(!current())return false;
    modelOpacityDirty=false;renderLoop.request();
    status.textContent='不透明度已更新';return true;
  });
  groupPaintQueue=operation.catch(()=>{if(current())status.textContent='不透明度更新失败，请重试';return false;});
  return groupPaintQueue;
}
function scheduleModelOpacity(opacity,{immediate=false}={}) {
  updateModelOpacityPreference(opacity);
  window.clearTimeout(modelOpacityTimer);modelOpacityTimer=null;
  if(immediate)return applyPendingModelOpacity();
  modelOpacityTimer=window.setTimeout(()=>{modelOpacityTimer=null;void applyPendingModelOpacity();},120);
}

function scheduleItemOpacity(key, opacity, {immediate = false} = {}) {
  appearanceGeneration++;
  viewerStyle = resolveViewerStyle(key === 'selection' ? {...viewerStyle,selectionOpacity:opacity}
    : {...viewerStyle,categoryOpacity:{...viewerStyle.categoryOpacity,[key]:opacity}});
  if (key === 'selection') {
    const percent=Math.round(viewerStyle.selectionOpacity*100);
    selectionOpacityInput.value=String(percent);selectionOpacityInput.setAttribute('aria-valuetext',`${percent}% 不透明度`);
    selectionOpacityValue.value=`${percent}%`;
  }
  persistViewerStyle();modelOpacityVersion++;modelOpacityDirty=true;
  window.clearTimeout(modelOpacityTimer);modelOpacityTimer=null;
  if (immediate) return applyPendingModelOpacity();
  modelOpacityTimer=window.setTimeout(()=>{modelOpacityTimer=null;void applyPendingModelOpacity();},120);
}

function updatePalettePreference(group, color) {
  appearanceGeneration += 1;
  viewerStyle = resolveViewerStyle({
    ...viewerStyle,
    palette: { ...viewerStyle.palette, [group]: color },
  });
  persistViewerStyle();
}

function applyGroupColor(group) {
  const itemIds = categoryIndex.groups.get(group) ?? [];
  if (!model || itemIds.length === 0 || nativeExplosion?.isBusy()) return Promise.resolve();
  groupPaintQueue = groupPaintQueue.catch(() => {}).then(async () => {
    if (nativeExplosion?.isBusy()) return;
    status.textContent = `正在更新${groupLabel(group)}颜色…`;
    const renderModel = model, appliedColor = viewerStyle.palette[group];
    for (const id of itemIds) appliedBaseColors.delete(id);
    componentPanels.refreshColors();
    await renderModel.setColor(itemIds, new THREE.Color(appliedColor));
    if (group === 'COVERING') {
      await coveringDepthController?.apply(viewerStyle.palette.COVERING);
    }
    await applyModelMaterialStyle();
    await reapplyCurrentSelection();
    await fragmentsRefresh?.force();
    coveringDepthController?.scanCurrentMaterials();
    renderLoop.request();
    if (renderModel === model && !viewerDisposed) {
      for (const id of itemIds) appliedBaseColors.set(id,appliedColor);
      componentPanels.refreshColors();
    }
    status.textContent = `${groupLabel(group)}颜色已更新`;
  }).catch(() => {
    status.textContent = `${groupLabel(group)}颜色更新失败，请重试`;
  });
  return groupPaintQueue;
}

function scheduleGroupColor(group, color) {
  updatePalettePreference(group, color);
  window.clearTimeout(groupColorTimers.get(group));
  groupColorTimers.set(group, window.setTimeout(() => {
    groupColorTimers.delete(group);
    void applyGroupColor(group);
  }, 80));
}

async function resetGroupColor(group) {
  updatePalettePreference(group, DEFAULT_PALETTE[group]);
  renderColorPanel();
  await applyGroupColor(group);
}

async function resetAllColors() {
  appearanceGeneration += 1;
  viewerStyle = resolveViewerStyle({opacity:viewerStyle.opacity});
  persistViewerStyle();
  renderColorPanel();
  if (nativeExplosion?.isBusy()) return;
  groupPaintQueue = groupPaintQueue.catch(() => {}).then(async () => {
    if (nativeExplosion?.isBusy()) return;
    await applyPaletteToModel();
    await coveringDepthController?.apply(viewerStyle.palette.COVERING);
    await applyModelMaterialStyle();
    await reapplyCurrentSelection();
    await fragmentsRefresh?.force();
    coveringDepthController?.scanCurrentMaterials();
    renderLoop.request();
    status.textContent = '已恢复平台默认分类色和高亮色';
  });
  return groupPaintQueue;
}

function renderColorPanel() {
  const percent=Math.round((viewerStyle.opacity??1)*100);
  modelOpacityInput.value=String(percent);modelOpacityInput.setAttribute('aria-valuetext',`${percent}% 不透明度`);
  modelOpacityValue.value=`${percent}%`;
  selectionColorInput.value = viewerStyle.selectionColor;
  selectionColorValue.textContent = viewerStyle.selectionColor;
  const selectionPercent=Math.round(viewerStyle.selectionOpacity*100);
  selectionOpacityInput.value=String(selectionPercent);selectionOpacityInput.setAttribute('aria-valuetext',`${selectionPercent}% 不透明度`);
  selectionOpacityValue.value=`${selectionPercent}%`;
  colorList.replaceChildren();
  const visibleGroups = Object.keys(DEFAULT_PALETTE).filter(
    (group) => (categoryIndex.groups.get(group)?.length ?? 0) > 0,
  );
  for (const group of visibleGroups) {
    const itemIds = categoryIndex.groups.get(group);
    const row = document.createElement('div');
    row.className = 'color-row';

    const input = document.createElement('input');
    input.className = 'color-input';
    input.type = 'color';
    input.value = viewerStyle.palette[group];
    input.setAttribute('aria-label', `修改${groupLabel(group)}颜色`);

    const copy = document.createElement('span');
    const name = document.createElement('span');
    name.className = 'color-row__name';
    name.textContent = groupLabel(group);
    const meta = document.createElement('span');
    meta.className = 'color-row__meta';
    meta.textContent = `${itemIds.length.toLocaleString('zh-CN')} 个构件 · ${viewerStyle.palette[group]}`;
    copy.append(name, meta);

    const reset = document.createElement('button');
    reset.type = 'button';
    reset.className = 'color-row__reset';
    reset.textContent = '恢复';
    reset.setAttribute('aria-label', `恢复${groupLabel(group)}默认颜色`);
    reset.addEventListener('click', () => void resetGroupColor(group));

    input.addEventListener('input', () => {
      const color = input.value.toUpperCase();
      meta.textContent = `${itemIds.length.toLocaleString('zh-CN')} 个构件 · ${color}`;
      scheduleGroupColor(group, color);
    });
    row.append(input, copy, reset);
    const wrapper=document.createElement('div');wrapper.className='color-category';wrapper.dataset.colorGroup=group;
    const opacityControl=createOpacityControl({document,id:`opacity-${group}`,label:`${groupLabel(group)}不透明度`,value:viewerStyle.categoryOpacity[group],
      onInput:value=>scheduleItemOpacity(group,value),onChange:value=>void scheduleItemOpacity(group,value,{immediate:true}),
      onReset:()=>void scheduleItemOpacity(group,1,{immediate:true})});
    wrapper.append(row,opacityControl.element);colorList.append(wrapper);
  }
}

function updateSelectionColorPreference(color) {
  appearanceGeneration += 1;
  viewerStyle = resolveViewerStyle({ ...viewerStyle, selectionColor: color });
  persistViewerStyle();
  selectionColorInput.value = viewerStyle.selectionColor;
  selectionColorValue.textContent = viewerStyle.selectionColor;
}

async function reapplyCurrentSelection() {
  const controller = selectionController, renderModel = model;
  if (!controller || !renderModel || viewerDisposed || nativeExplosion?.isBusy()) return false;
  const result = await controller.reapplyCurrentColor(viewerStyle.selectionColor, {
    isCurrent: () => !viewerDisposed && controller === selectionController && renderModel === model && !nativeExplosion?.isBusy(),
  });
  if (!result.accepted || viewerDisposed || controller !== selectionController || renderModel !== model) return false;
  coveringDepthController?.scanCurrentMaterials();
  renderLoop.request();
  return true;
}

async function applyCurrentSelectionColor() {
  try {
    await reapplyCurrentSelection();
    status.textContent = '选中高亮颜色已更新';
  } catch {
    status.textContent = '选中高亮颜色更新失败，请重试';
  }
}

function scheduleSelectionColor(color) {
  updateSelectionColorPreference(color);
  window.clearTimeout(selectionColorTimer);
  selectionColorTimer = window.setTimeout(() => {
    selectionColorTimer = null;
    void applyCurrentSelectionColor();
  }, 80);
}

async function resetSelectionColor() {
  updateSelectionColorPreference(DEFAULT_SELECTION_COLOR);
  await applyCurrentSelectionColor();
}

function openColorPanel() {
  closeTools();
  window.clearTimeout(panelCloseTimer);
  if (mobileViewport()) { componentPanels.toggleTree(false); componentPanels.closeDetails({restoreFocus:false}); }
  toolOverlay.closeMenu();
  colorPanel.hidden = false;
  colorsToggle.setAttribute('aria-expanded', 'true');
  requestAnimationFrame(() => colorPanel.classList.add('is-open'));
}

function closeColorPanel({restoreFocus = true, immediate = false} = {}) {
  window.clearTimeout(panelCloseTimer);
  for (const disclosure of colorPanel.querySelectorAll('.viewer-opacity-control[open]')) disclosure.open=false;
  colorPanel.classList.remove('is-open');
  colorsToggle.setAttribute('aria-expanded', 'false');
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  panelCloseTimer = window.setTimeout(() => {
    colorPanel.hidden = true;
    panelCloseTimer = null;
  }, immediate || reducedMotion ? 0 : 200);
  if (immediate) colorPanel.hidden = true;
  if (restoreFocus) document.querySelector('#tools-toggle').focus();
}

async function applySelectionResult(result, generation = actionGeneration) {
  if (generation !== actionGeneration || viewerDisposed) return;
  const nextId = result?.localId ?? null;
  if (nextId === null) {
    const cleared = await selectionController?.clear();
    document.documentElement.dataset.nativeClearResult = String(cleared);
    if (generation !== actionGeneration || viewerDisposed) return;
    if (cleared === false && selectionController?.current) {
      status.textContent = '取消选择已被新的交互打断，请重试'; return;
    }
    selectedComponent = null;
    await refreshInteractiveAppearance();
    void syncSelectionMenu();

    document.documentElement.dataset.selectionMode = 'none';
    coveringDepthController?.scanCurrentMaterials();
    renderLoop.request();
    status.textContent = '未选择构件';
    void inspectSelection(null);
    return;
  }

  const nextSelection = resolveSemanticSelection(
    semanticComponentIndex,
    nextId,
  );
  if (!nextSelection || !selectionController) {
    status.textContent = '构件身份无效，请重新选择';
    return;
  }
  if (selectedComponent && selectedComponent.scope!=='similar' && selectedComponent.stableId === nextSelection.stableId
    && selectedComponent.localIds.length === nextSelection.localIds.length
    && selectedComponent.localIds.every((id, index) => id === nextSelection.localIds[index])) {
    if (!componentPanels.reopenDetails()) void inspectSelection(nextSelection);
    void syncSelectionMenu();
    return;
  }
  const painted = await selectionController.select({
    ...nextSelection,
    color: viewerStyle.selectionColor,
  });
  if (!painted.accepted || generation !== actionGeneration || viewerDisposed) return;
  selectedComponent = nextSelection;
  await refreshInteractiveAppearance();
  void syncSelectionMenu();

  document.documentElement.dataset.selectionMode = painted.mode;
  coveringDepthController?.scanCurrentMaterials();
  renderLoop.request();
  const group = categoryIndex.itemToGroup.get(nextId) ?? 'OTHER';
  const identityNotice = nextSelection.mode === 'LOCAL_ID_FALLBACK'
    ? ' · 构件身份信息不完整'
    : '';
  status.textContent = `已选择构件 #${nextId} · ${groupLabel(group)}${identityNotice}`;
  void inspectSelection(nextSelection);
}

async function selectAt(event, focus = false, validatedRoamTap = false) {
  if (reviewRestoring || !model || loading.hidden === false || nativeExplosion?.isBusy() || federationRetrying) return;
  if(validatedRoamTap&&(!roamControls?.isActive()||roamStreaming?.getState().status!=='READY'))return;
  if (!focus && event.detail > 1 && (!reviewMeasurements||reviewMeasurements.getState().mode==='browse')) return;
  if (focus && (performance.now() < suppressDoubleClickUntil||reviewMeasurements&&reviewMeasurements.getState().mode!=='browse')) return;
  if (!focus && !validatedRoamTap && !tapGuard.consumeTap()) {
    selectionGuard.invalidate();
    return;
  }
  if (alignmentStudio?.isPicking() && await alignmentStudio.handleCanvasClick(event)) return;
  if (reviewMeasurements && await reviewMeasurements.handleTap(event)) return;
  beginComponentAction();
  const startedAt = performance.now();
  const waitingMessage = window.setTimeout(() => {
    status.textContent = '正在识别构件…';
  }, 90);
  try {
    const accepted = await componentInteractions?.click(
      { clientX: event.clientX, clientY: event.clientY }, { focus });
    if (accepted) recordPickDuration(performance.now() - startedAt);
  } catch {
    status.textContent = '构件识别失败，请重试';
  } finally {
    window.clearTimeout(waitingMessage);
  }
}

async function inspectFederatedComponent(component,source,generation) {
  const member=federationMembers.find(item=>item.key===source.modelKey);
  if(!member||!Array.isArray(member.request.allowedActions)||!member.request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')){
    federatedProperties?.retireSource();componentPanels.setDetail(null);return;
  }
  if(!federatedProperties)federatedProperties=createFederatedPropertiesRouter({createClient:createPropertiesWorkerClient,
    employeeFederatedPropertiesDeadline,isBoundEmployeeMember:isBoundEmployeeFederatedMember});
  const request=activeViewerRequest,modelSignal=viewerAbort.signal,extended=isBoundEmployeeFederatedMember(member);
  const isCurrent=()=>!viewerDisposed&&generation===inspectionGeneration&&(!extended
    ||(!modelSignal.aborted&&viewerAbort.signal===modelSignal&&activeViewerRequest===request
      &&federationMembers.some(entry=>entry.key===member.key&&entry.request===member.request&&entry.fetchArtifact===member.fetchArtifact)
      &&isBoundEmployeeFederatedMember(member)));
  inspectionPending=true;let finish,detail=null;
  const promise=new Promise(resolve=>{finish=resolve;});
  dimensionPropertyRead={key:component.stableId,ids:[...component.localIds],promise};componentPanels.setLoading('detail',true);
  try {
    const result=await federatedProperties.query({member,component:source.component,generation,signal:modelSignal});
    if(!isCurrent())return;
    detail=result?.detail??null;componentPanels.setDetail(projectFederatedDetail(detail,component));
  } catch(error) {
    if(isCurrent()&&error?.name!=='AbortError')componentPanels.setError('detail','该专业构件属性读取失败，请重试');
  } finally {
    finish(detail);if(isCurrent()){inspectionPending=false;componentPanels.setLoading('detail',false);}
  }
}

function isBoundEmployeeFederatedMember(member) {
  if(isSample||review||employeeFederatedPropertiesDeadline!==true||!member?.request||member.request.localPreviewProperties)return false;
  const payload=viewerConnection?.payload,request=activeViewerRequest;
  if(payload?.surface!=='collaboration'||!Array.isArray(payload.modelSources)||payload.modelSources.length<2
    ||request?.surface!=='collaboration'||request.projectId!==payload.projectId||request.session!==payload.session)return false;
  const bootstrap=payload.modelSources.find(entry=>entry.key===member.key)?.bootstrap;
  return bootstrap?.surface==='collaboration'&&bootstrap.projectId===member.request.projectId
    &&bootstrap.modelId===member.request.modelId&&bootstrap.revisionId===member.request.revisionId
    &&bootstrap.session===member.request.session&&Array.isArray(bootstrap.allowedActions)&&bootstrap.allowedActions.includes('VIEW_COMPONENT_PROPERTIES')
    &&request.federation?.members?.some(entry=>entry.key===member.key&&entry.request===member.request
      &&entry.fetchArtifact===member.fetchArtifact)===true;
}

function updateFederationMetadata() {
  const box=federatedModel.allBounds;
  modelMetadataPayload={schemaVersion:'bim-lw-model-metadata/1',source:'VIEWER_FEDERATION_DERIVED',
    componentCount:federationMembers.reduce((sum,item)=>sum+(item.metadata?.componentCount??item.geometryIds.length),0),
    geometricComponentCount:federationMembers.reduce((sum,item)=>sum+item.geometryIds.length,0),
    triangleCount:federationMembers.reduce((sum,item)=>sum+(item.metadata?.triangleCount??0),0),
    lengthUnit:'UNKNOWN',bounds:{minimum:box.min.toArray(),maximum:box.max.toArray()}};
  modelMetadataReady=Promise.resolve(modelMetadataPayload);
  actualFragmentBytes=federationMembers.reduce((sum,item)=>sum+item.sourceBytes.byteLength,0);
  const bindings=federationMembers.map(item=>item.unitBinding),known=bindings.every(binding=>binding.status==='BOUND');
  geometryUnitBinding=Object.freeze({status:known?'BOUND':'MISSING',unit:known?bindings[0].unit:null,fragmentSha256:null,
    members:Object.freeze(federationMembers.map(item=>Object.freeze({modelKey:item.key,...item.unitBinding})))});
  geometrySize.textContent=`${(actualFragmentBytes/1048576).toFixed(2)} MB`;
  const totalCount=activeViewerRequest?.federation?.members?.length??federationMembers.length;
  const failedCount=activeViewerRequest?.federation?.members?.filter(item=>federationStates.get(item.key)?.status==='failed').length??0;
  revisionLabel.hidden=false;
  revisionLabel.textContent=failedCount>0?`叠图 · ${federationMembers.length}/${totalCount} 个专业（${failedCount} 个失败）`:`叠图 · ${federationMembers.length} 个专业`;
  document.documentElement.dataset.federationModelCount=String(federationMembers.length);
  document.documentElement.dataset.federationAlignment=federationAlignment?.status??'pending';
  syncFederationPartialWarning();
}
function ensureFederationPartialWarning() {
  if(federationWarningBanner)return federationWarningBanner;
  const banner=document.createElement('div');
  banner.id='federation-partial-warning';
  banner.className='viewer-federation-warning';
  banner.setAttribute('role','alert');
  banner.hidden=true;
  const message=document.createElement('span');
  message.className='viewer-federation-warning__message';
  const actions=document.createElement('div');
  actions.className='viewer-federation-warning__actions';
  const retry=document.createElement('button');
  retry.type='button';
  retry.className='viewer-federation-warning__retry';
  retry.textContent='重试失败专业';
  const dismiss=document.createElement('button');
  dismiss.type='button';
  dismiss.className='viewer-federation-warning__dismiss';
  dismiss.textContent='关闭';
  retry.addEventListener('click',()=>{void retryFailedFederationMembers();});
  dismiss.addEventListener('click',()=>{federationWarningDismissed=true;banner.hidden=true;});
  actions.append(retry,dismiss);
  banner.append(message,actions);
  wrap.append(banner);
  federationWarningBanner={banner,message,retry};
  return federationWarningBanner;
}
function syncFederationPartialWarning() {
  const members=activeViewerRequest?.federation?.members;
  if(!members||!federatedModel){if(federationWarningBanner)federationWarningBanner.banner.hidden=true;return;}
  const failed=members.map(item=>({member:item,state:federationStates.get(item.key)})).filter(entry=>entry.state?.status==='failed');
  if(!failed.length){
    federationWarningDismissed=false;
    if(federationWarningBanner)federationWarningBanner.banner.hidden=true;
    return;
  }
  if(federationWarningDismissed)return;
  const ui=ensureFederationPartialWarning();
  const names=failed.map(entry=>entry.member.name).join('、');
  const firstReason=failed[0].state?.error||'加载失败';
  ui.message.textContent=failed.length===1?`「${names}」未载入（${firstReason}），当前仅显示部分专业。`:`${failed.length} 个专业未载入（${names}），当前仅显示部分专业。`;
  const retryable=failed.some(entry=>entry.state?.canRetry!==false);
  ui.retry.hidden=!retryable;
  ui.retry.disabled=federationRetrying;
  ui.banner.hidden=false;
}
async function retryFailedFederationMembers() {
  const members=activeViewerRequest?.federation?.members??[];
  const targets=members.filter(item=>{const st=federationStates.get(item.key);return st?.status==='failed'&&st.canRetry!==false;});
  if(!targets.length)return false;
  federationWarningDismissed=false;
  let allSucceeded=true;
  for(const item of targets){
    const ok=await retryFederationMember(item.key);
    if(!ok)allSucceeded=false;
  }
  syncFederationPartialWarning();
  return allSucceeded;
}
function ensureAlignmentStudio() {
  if (alignmentStudio) return alignmentStudio;
  alignmentStudio = createViewerAlignmentStudio({
    container: wrap,
    document,
    getMembers: () => federationMembers.map(item => ({
      key: item.key,
      name: item.name,
      discipline: item.discipline,
      isReference: item.isReference === true || federationMembers[0] === item,
    })),
    getReferenceBounds: () => {
      const ref = federationMembers.find(m => m.isReference === true) ?? federationMembers[0];
      return ref?.model?.box ? ref.model.box.clone() : null;
    },
    getMemberBounds: (key) => {
      const target = federationMembers.find(m => m.key === key);
      return target?.model?.box ? target.model.box.clone() : null;
    },
    getMemberTransform: (key) => {
      const target = federationMembers.find(m => m.key === key);
      return target?.alignmentTransform ?? createIdentityAlignmentTransform();
    },
    getMemberBasePlacement: (key) => {
      const target = federationMembers.find(m => m.key === key);
      return target?.basePlacement ?? { position: [0, 0, 0], quaternion: [0, 0, 0, 1] };
    },
    applyTransform: (key, transform) => applyFederationMemberAlignment(key, transform),
    setContrastMode: (active, targetKey) => applyAlignmentContrast(active, targetKey),
    fitView: () => resetView(),
    pickMemberPoint: (event, memberKey) => pickFederationMemberPoint(event, memberKey),
    saveAlignment: typeof onSaveAlignment === 'function'
      ? async ({ modelKey, transform }) => {
          await onSaveAlignment({ modelKey, transform });
          const member = federationMembers.find(m => m.key === modelKey);
          if (member) {
            member.alignmentMode = 'MANUAL_ALIGNED';
            member.alignmentTransform = normalizeAlignmentTransform(transform, 'MANUAL');
          }
          federationAlignment = validateFederationCoordinates({
            members: federationMembers,
            baseCoordinates: fragments.baseCoordinates,
            allowManualAlignmentFallback: true,
          });
          syncAlignmentBanner();
          syncFederationPanel();
          emitViewerState();
        }
      : null,
    onLoginRequired: typeof onAlignmentLoginRequired === 'function' ? onAlignmentLoginRequired : null,
  });
  return alignmentStudio;
}
function openAlignmentStudio(memberKey = null) {
  if (!federatedModel || federationMembers.length < 2) return false;
  if (explosion > 0) {
    status.textContent = '请先将构件展开归零后再进行手动对齐';
    return false;
  }
  const studio = ensureAlignmentStudio();
  studio.open(memberKey);
  if (alignmentBanner) alignmentBanner.hidden = true;
  return true;
}
async function applyFederationMemberAlignment(key, transform) {
  if (!federatedModel || federationRetrying) return false;
  if (explosion > 0) {
    status.textContent = '请先将构件展开归零后再调整对齐';
    return false;
  }
  const member = federationMembers.find(item => item.key === key);
  if (!member) return false;
  const normalized = normalizeAlignmentTransform(transform, transform?.method ?? 'MANUAL');
  const basePlacement = member.basePlacement ?? { position: member.model.object.position.toArray(), quaternion: member.model.object.quaternion.toArray() };
  applyMemberAlignmentToObject(member.model.object, basePlacement, normalized);
  member.alignmentTransform = normalized;
  member.placement = member.model.object.position.toArray();
  member.alignmentMode = normalized.method === 'AUTO_SHARED_COORDS' ? 'AUTO_SHARED_COORDS' : 'MANUAL_ALIGNED';
  federatedModel.refreshBounds?.();
  clearSectionContours();
  displayVersion++;
  await fragmentsRefresh.force();
  modelDiagonal = model.box.getSize(new THREE.Vector3()).length();
  scheduleSectionAppearance();
  syncDynamicCameraClipping(true);
  renderLoop.request();
  syncFederationPanel();
  emitViewerState();
  return true;
}
async function applyAlignmentContrast(active, targetKey) {
  if (!federatedModel || (!active && !alignmentContrastActive)) return;
  alignmentContrastActive = Boolean(active);
  try {
    if (!active) {
      for (const m of federationMembers) {
        if (m.geometryIds?.length) {
          await m.model.resetOpacity?.(m.geometryIds);
          await m.model.resetColor?.(m.geometryIds);
        }
      }
      await applyPaletteToModel();
      await fragmentsRefresh.force();
      renderLoop.request();
      return;
    }
    const highlightColor = new THREE.Color('#2563EB');
    for (const m of federationMembers) {
      if (!m.geometryIds?.length) continue;
      if (m.key === targetKey) {
        await m.model.resetOpacity?.(m.geometryIds);
        await m.model.setColor?.(m.geometryIds, highlightColor);
      } else {
        await m.model.resetColor?.(m.geometryIds);
        await m.model.setOpacity?.(m.geometryIds, 0.38);
      }
    }
    await fragmentsRefresh.force();
    renderLoop.request();
  } catch {
    // Non-fatal visual enhancement.
  }
}
async function pickFederationMemberPoint(event, memberKey) {
  const member = federationMembers.find(m => m.key === memberKey);
  if (!member?.model) return null;
  const rect = renderer.domElement.getBoundingClientRect();
  const mouse = new THREE.Vector2(event.clientX - rect.left, event.clientY - rect.top);
  try {
    if (typeof member.model.raycastWithSnapping === 'function') {
      const snaps = await member.model.raycastWithSnapping({
        camera, mouse, dom: renderer.domElement, snappingClasses: [0, 1, 2],
      });
      const firstSnap = Array.isArray(snaps) ? snaps[0] : null;
      if (firstSnap?.point && [firstSnap.point.x, firstSnap.point.y, firstSnap.point.z].every(Number.isFinite)) {
        return [firstSnap.point.x, firstSnap.point.y, firstSnap.point.z];
      }
    }
  } catch {
    // Fall back to standard raycast.
  }
  try {
    const hit = await member.model.raycast({ camera, mouse, dom: renderer.domElement });
    if (hit?.point && [hit.point.x, hit.point.y, hit.point.z].every(Number.isFinite)) {
      return [hit.point.x, hit.point.y, hit.point.z];
    }
  } catch {
    // Return null if miss.
  }
  return null;
}
function syncAlignmentBanner() {
  const needs = federationAlignment?.status === 'NEEDS_MANUAL_ALIGNMENT';
  if (!needs || alignmentBannerDismissed || alignmentStudio?.isOpen()) {
    if (alignmentBanner) alignmentBanner.hidden = true;
    return;
  }
  if (!alignmentBanner) {
    const bar = document.createElement('div');
    bar.id = 'alignment-needs-banner';
    bar.className = 'viewer-alignment-banner';
    bar.setAttribute('role', 'status');
    const text = document.createElement('span');
    text.textContent = '检测到专业模型坐标未自动重合，已为你加载全部模型';
    const go = document.createElement('button');
    go.type = 'button';
    go.textContent = '手动对齐';
    go.addEventListener('click', () => {
      const firstNeeds = federationMembers.find(m => m.alignmentMode === 'NEEDS_MANUAL_ALIGNMENT' && !m.isReference);
      openAlignmentStudio(firstNeeds?.key ?? null);
    });
    const dismiss = document.createElement('button');
    dismiss.type = 'button';
    dismiss.textContent = '稍后';
    dismiss.style.background = 'rgba(146,64,14,0.16)';
    dismiss.style.color = '#92400e';
    dismiss.addEventListener('click', () => {
      alignmentBannerDismissed = true;
      bar.hidden = true;
    });
    bar.append(text, go, dismiss);
    wrap.append(bar);
    alignmentBanner = bar;
  }
  alignmentBanner.hidden = false;
}
function ensureFederationPanel() {
  if(federationPanel)return;
  federationPanel=createViewerFederationPanel({root,toolbar:viewerToolbar,document,
    onVisibility:setFederationVisibility,onRetry:retryFederationMember,onRetrySystem:retryFederationSystems,
    onOpenAlignment:(key)=>openAlignmentStudio(key),
    onShowAll:async()=>{for(const item of federatedModel?.getMembers()??[])if(!item.visible)await setFederationVisibility(item.key,true);}});
}
async function initFederationModels(definition) {
  ensureFederationPanel();federationMembers=[];federationStates.clear();
  for(const member of definition.members)federationStates.set(member.key,{status:'loading',progress:'等待加载'});
  syncFederationPanel();
  const total=definition.members.reduce((sum,item)=>sum+item.request.fragmentSizeBytes,0);
  if(!Number.isSafeInteger(total)||total>268435456)throw new Error('叠图几何总量超过当前查看器支持的范围');
  const signal=viewerAbort.signal,manager=fragments,downloads=new Map(),percentages=new Map(),failures=[];let activeName='';
  const current=()=>!viewerDisposed&&!signal.aborted&&viewerAbort.signal===signal&&fragments===manager;
  const report=()=>{
    if(!current())return;
    const downloaded=[...downloads.values()].reduce((sum,value)=>sum+value,0);
    reportViewerProgress(downloaded>=total?'PARSING_COMPONENTS':'DOWNLOADING_GEOMETRY',{
      loadedBytes:downloaded,totalBytes:total,totalUnits:definition.members.length,completedUnits:federationMembers.length,
      memberProgress:{activeName,activity:activeName?'parsing':'preparing'},
    });
  };
  report();
  document.querySelector('#loading-title').textContent=`正在叠合 ${definition.members.length} 个专业`;
  federationWarningDismissed=false;
  await runOrderedFederationPipeline({members:definition.members,signal,
    prepare:async(member,{signal:taskSignal})=>{
      const runPrepare=()=>prepareFederationMember({member,signal:taskSignal,geometryCache:geometryCacheClient,
        onProgress:({loaded,total:memberTotal,cached})=>{
          if(!current())return;downloads.set(member.key,loaded);
          const percent=memberTotal?Math.round(loaded/memberTotal*100):null;
          if(percentages.get(member.key)===percent)return;percentages.set(member.key,percent);
          federationStates.set(member.key,{status:'loading',progress:`${cached?'本机缓存':'几何下载'} ${percent??'—'}%`});syncFederationPanel();report();
        },onStage:({phase})=>{
          if(!current())return;
          const labels={preparing:'正在读取构件数据',validating:'正在校验',prepared:'已就绪，等待解析',cache:'正在读取本机模型缓存'};
          federationStates.set(member.key,{status:'loading',progress:labels[phase]??'正在准备'});syncFederationPanel();report();
        }});
      try{
        return await runPrepare();
      }catch(error){
        if(taskSignal?.aborted||error?.name==='AbortError')throw error;
        const recovery=describeViewerLoadError(error,{scope:'member'});
        if(recovery.action!=='retry')throw error;
        downloads.set(member.key,0);percentages.delete(member.key);
        federationStates.set(member.key,{status:'loading',progress:'网络波动，正在自动重试'});syncFederationPanel();report();
        await new Promise((resolve,reject)=>{
          const timer=setTimeout(()=>{taskSignal?.removeEventListener('abort',onAbort);resolve();},1500);
          const onAbort=()=>{clearTimeout(timer);reject(taskSignal?.reason??new DOMException('专业加载已取消','AbortError'));};
          taskSignal?.addEventListener('abort',onAbort,{once:true});
        });
        taskSignal?.throwIfAborted();
        return await runPrepare();
      }
    },
    load:async(member,prepared,{signal:taskSignal})=>{
      activeName=member.name??member.key;
      federationStates.set(member.key,{status:'loading',progress:'正在解析'});syncFederationPanel();report();
      try{return await loadFederationMember({member,prepared,fragments:manager,camera,signal:taskSignal,
        modelId:`bim-fed-${member.key}-${member.request.revisionId}`,onStage:()=>report()});}
      finally{activeName='';}
    },
    onLoaded:(member,loaded)=>{
      if(!current())return;federationMembers.push(loaded);federationStates.set(member.key,{status:'ready'});syncFederationPanel();report();
    },onFailed:(member,error)=>{
      if(!current())return;
      failures.push(error);
      setFederationMemberFailure(member.key,error);
      syncFederationPanel();report();
    },
  });
  assertActive();
  if(!federationMembers.length)throw new AggregateError(failures,'所有专业均未加载成功');
  federationAlignment=validateFederationCoordinates({members:federationMembers,baseCoordinates:fragments.baseCoordinates,allowManualAlignmentFallback:true});
  federatedModel=await createFederatedModel({fragments,members:federationMembers,modelId:'viewer-federation-root'});
  updateFederationMetadata();syncFederationPanel();syncAlignmentBanner();
  return federatedModel;
}
function setFederationMemberFailure(key,error) {
  const recovery=describeViewerLoadError(error,{scope:'member'});
  federationStates.set(key,{status:'failed',error:recovery.message,canRetry:recovery.action==='retry',
    errorCode:error?.code??'FEDERATION_MEMBER_FAILED',errorReason:error?.reasonCode,errorStatus:error?.status??error?.cause?.status});
  return recovery;
}
async function retryFederationSystems(key) {
  const member=federationMembers.find(entry=>entry.key===key);
  if(!federatedModel || federationRetrying || !member || member.systemMembershipError?.action!=='retry'
    || [...federationSystemRetries].some(entry=>entry.key===key))return false;
  const signal=viewerAbort.signal, aggregate=federatedModel;
  const current=()=>!viewerDisposed&&!signal.aborted&&aggregate===federatedModel&&federationMembers.includes(member);
  federationSystemRetries.add(member);
  try {
    const next=await retryFederationSystemMembership({member,signal});
    if(!current())return false;
    if(next.engineeringClassification!==member.engineeringClassification){
      const prior=member.engineeringClassification;
      member.engineeringClassification=next.engineeringClassification;
      try { setComponentData({federationMembers,errors:[]},{preserveBrowse:true}); }
      catch(error) { member.engineeringClassification=prior;throw error; }
    }
    member.systemMembershipError=next.systemMembershipError;
    status.textContent=next.systemMembershipError?.message??`已更新${member.name}系统数据`;
    return !next.systemMembershipError;
  } catch(error) {
    if(!current()||error?.name==='AbortError')return false;
    member.systemMembershipError=describeViewerLoadError(error,{scope:'system'});
    status.textContent=member.systemMembershipError.message;
    return false;
  } finally {
    federationSystemRetries.delete(member);
    if(current()){syncFederationPanel();emitViewerState();}
  }
}
async function setFederationVisibility(key,visible) {
  if(!federatedModel||typeof visible!=='boolean'||nativeExplosion?.isBusy()||federationRetrying)return false;
  const aggregate=federatedModel,renderModel=model;
  const ownsAggregate=()=>!viewerDisposed&&aggregate===federatedModel;
  const currentModel=()=>ownsAggregate()&&renderModel===model;
  const syncActual=()=>{if(ownsAggregate()){syncFederationPanel();emitViewerState();}};
  const member=aggregate.getMembers().find(item=>item.key===key);if(!member)throw new Error('专业模型未加载');
  if(member.visible===visible){syncActual();return true;}
  if(visible&&explosion>0){status.textContent='请将构件展开归零后再显示该专业';return false;}
  let mutated=false;
  try {
    if(!visible){
      for(const tool of componentTools?.list()??[])if(tool.kind!=='hide'&&tool.target.localIds.some(id=>aggregate.resolveId(id).modelKey===key)){
        await dispatchToolCommand({type:'close',id:tool.id});if(!currentModel())return false;
      }
    }
    if(!currentModel())return false;
    const generation=beginComponentAction({cancelInspection:true});
    if(!visible&&selectedSourceIdentity()?.modelKey===key){await selectionController?.clear();if(!currentModel()||generation!==actionGeneration)return false;selectedComponent=null;void inspectSelection(null);toolOverlay.setSelection(null);}
    aggregate.setMemberVisible(key,visible);mutated=true;
    // The root visibility already changed. Publish that committed fact even if
    // a newer selection later supersedes this action's remaining view work.
    syncActual();if(!currentModel())return false;
    clearSectionContours();displayVersion++;componentInteractions?.cancel();
    await fragmentsRefresh.force();if(!currentModel()||generation!==actionGeneration)return false;
    modelDiagonal=renderModel.box.getSize(new THREE.Vector3()).length();scheduleSectionAppearance();syncDynamicCameraClipping(true);
    renderLoop.request();status.textContent=`已${visible?'显示':'关闭'}${member.name}`;return true;
  } finally {
    // Refresh may reject or be superseded after mutation; reconcile from the
    // live aggregate only, never a captured old row or a replacement model.
    if(mutated)syncActual();
  }
}
async function retryFederationMember(key) {
  const previousState=federationStates.get(key);
  if(!federatedModel||federationRetrying||federationSystemRetries.size||nativeExplosion?.isBusy()
    ||previousState?.status!=='failed'||previousState.canRetry===false)return false;
  const member=activeViewerRequest.federation.members.find(item=>item.key===key);if(!member)return false;
  const request=activeViewerRequest,aggregate=federatedModel,manager=fragments,signal=viewerAbort.signal;
  const current=()=>!viewerDisposed&&!signal.aborted&&request===activeViewerRequest&&aggregate===federatedModel&&manager===fragments;
  const check=()=>{if(!current())throw new DOMException('专业重试已取消','AbortError');};
  federationRetrying=true;federationPanel.setBusy(true);federationStates.set(key,{status:'loading',progress:'正在重试'});syncFederationPanel();
  let loaded=federationMembers.find(item=>item.key===key),added=Boolean(loaded);
  try {
    if(explosion!==0){
      await animateExplosion(0,{immediate:true});check();
      if(explosion!==0)throw new Error('请先将构件展开归零再重试该专业');
    }
    await setNativeExplosionBusy(true);check();
    if(!loaded)loaded=await loadFederationMember({member,fragments:manager,camera,signal,geometryCache:geometryCacheClient,
      modelId:`bim-fed-${member.key}-${member.request.revisionId}`});check();
    const next=added?federationMembers:[...federationMembers,loaded];
    const alignment=validateFederationCoordinates({members:next,baseCoordinates:manager.baseCoordinates});
    const previousExplosion=nativeExplosion;nativeExplosion=null;
    await previousExplosion?.dispose();check();model=aggregate;
    if(!added){await aggregate.addMember(loaded);added=true;check();federationMembers=next;}federationAlignment=alignment;
    const ids=await aggregate.getItemsIdsWithGeometry();check();
    geometryLocalIds=new Set(ids);componentTools.extendGeometry(ids);
    componentCount.textContent=ids.length.toLocaleString('zh-CN');
    document.documentElement.dataset.componentCount=String(ids.length);
    updateFederationMetadata();setComponentData({federationMembers,errors:[]},{preserveBrowse:true});
    modelMaterialStyle?.dispose();ghostIsolation?.dispose();coveringDepthController?.dispose();
    await prepareModelAppearance({},null,ids);check();await buildModelCategoryIndex(ids);check();
    await applyPaletteToModel();check();renderColorPanel();
    await rebindNativeRenderModel(model,{progress:0});check();
    nativeExplosion=createFederatedExplosionController({fragments,model,camera,semanticGroups:semanticComponentIndex.stableIdToLocalIds,
      onBusy:setNativeExplosionBusy,onRenderModel:rebindNativeRenderModel});
    nativeExplosion=await wrapInteractiveExplosion(nativeExplosion,aggregate);check();
    toolWorldOffsets.clear();check();
    federationStates.set(key,{status:'ready'});updateFederationMetadata();status.textContent=`已加入${member.name}`;
    if(selectedComponent)void inspectSelection(selectedComponent);
    return true;
  } catch(error) {
    if(!added&&loaded)await manager.disposeModel(loaded.model.modelId).catch(()=>{});
    if(!current())return false;
    const failure=setFederationMemberFailure(key,error);updateFederationMetadata();
    if(!nativeExplosion){
      let recovery;
      try {
        recovery=createFederatedExplosionController({fragments:manager,model:aggregate,camera,semanticGroups:semanticComponentIndex.stableIdToLocalIds,onBusy:setNativeExplosionBusy,onRenderModel:rebindNativeRenderModel});
        recovery=await wrapInteractiveExplosion(recovery,aggregate);nativeExplosion=recovery;
        toolWorldOffsets.clear();check();
      } catch {
        if(nativeExplosion===recovery)nativeExplosion=null;
        await recovery?.dispose().catch(()=>{});
      }
    }
    if(current())status.textContent=failure.message;return false;
  } finally {
    if(current()){federationRetrying=false;await setNativeExplosionBusy(false);if(current()){syncFederationPanel();emitViewerState();}}
  }
}

async function init() {
  resize();
  document.documentElement.dataset.viewerBootstrapReady = 'true';
  const workerAbort = new AbortController();
  const workerSignal = AbortSignal.any([viewerAbort.signal, workerAbort.signal]);
  let createdWorkerUrl = null;
  const workerPromise = createViewerWorkerUrl({
    workerPath,
    signal: workerSignal,
    onCompatibility: result => { document.documentElement.dataset.viewerWorkerCompatibility = result.status; },
  }).then(url => {
    if (viewerDisposed || workerSignal.aborted) {
      URL.revokeObjectURL(url);
      return null;
    }
    createdWorkerUrl = url;
    return url;
  });
  workerPromise.catch(() => {});
  let request, nextWorkerUrl, canViewTree = false, canViewProperties = false;
  try {
    request = activeViewerRequest?.federation && isSample ? await viewerRequest() : activeViewerRequest ?? await viewerRequest();
    assertActive();
    activeViewerRequest = request;
    canViewTree = request.allowedActions.includes('VIEW_COMPONENT_LIST');
    canViewProperties = request.allowedActions.includes('VIEW_COMPONENT_PROPERTIES');
    componentPanels.setData(null, { canViewTree, canViewProperties });
    componentPanels.setLoading('tree', canViewTree);
    nextWorkerUrl = await workerPromise;
  } catch (error) {
    workerAbort.abort(error);
    if (createdWorkerUrl) {
      URL.revokeObjectURL(createdWorkerUrl);
      createdWorkerUrl = null;
    }
    throw error;
  }
  if (!nextWorkerUrl || viewerDisposed || viewerAbort.signal.aborted) {
    if (nextWorkerUrl) URL.revokeObjectURL(nextWorkerUrl);
    assertActive();
  }
  fragmentsWorkerUrl = nextWorkerUrl;
  fragments = createViewerFragments(FragmentsModels,fragmentsWorkerUrl,{
    getGpuCacheBytesPerWorker:()=>mobileViewport()?32*1024*1024:128*1024*1024,
    onGpuCacheBudget:state=>{document.documentElement.dataset.viewerGpuCacheBudgetBytes=String(state.estimatedPoolBytes);},
    onLocalUpdate:()=>{
      if(viewerDisposed)return;
      if(nativeExplosion?.stats?.mode==='LIVE_GPU'&&!nativeExplosion.isBusy()&&nativeExplosion.getProgress()>0){
        void nativeExplosion.refresh({appearance:false}).catch(error=>{if(error?.name!=='AbortError')console.warn('Displayed tiles refresh unavailable',error);});
      }
      renderLoop.request();
    },
  });
  document.documentElement.dataset.viewerSdkUpdatePolicy=fragments.viewerUpdatePolicy??'SDK_DEFAULT';
  fragmentsRefresh = createViewerFragmentsRefresh({ fragments });
  fragments.settings.graphicsQuality = viewerRenderBudget.graphicsQuality;
  let treeSourcesResponse,buffer,sourceModelId;
  if(request.federation){
    model=await initFederationModels(request.federation);
    treeSourcesResponse=Promise.resolve({federationMembers,errors:[]});
    sourceModelId=model.modelId;
  } else {
  treeSourcesResponse = canViewTree?loadComponentSources(request):Promise.resolve({componentIndex:null,relations:null,errors:[]});
  if (request.localPreviewProperties) {
    document.querySelector('.model-kicker').textContent = 'Mac 临时预览 · 完整属性按构件加载';
    document.documentElement.dataset.previewProfile = request.profile;
    document.documentElement.dataset.standardCandidateCompliant = 'false';
  }
  modelMetadataReady = readInspectionArtifact({ allowed: canViewTree || canViewProperties,
    url: request.metadata, expectedBytes: request.metadataSizeBytes, maxBytes: 2_097_152,
    fetchArtifact: viewerFetch })
    .then((buffer) => {
      if (!viewerDisposed && buffer) modelMetadataPayload = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(buffer));
      return modelMetadataPayload;
    }).catch(() => null);
  reportViewerProgress('DOWNLOADING_GEOMETRY');
  buffer = await readSingleModelGeometry(request);
  assertActive();
  if (isSample&&canViewTree) {
    const validatedSources = await treeSourcesResponse;
    assertActive();
    if (!validatedSources || validatedSources.errors.length) throw new Error('样例构件产物校验失败，请重新生成');
  }
  actualFragmentBytes = buffer.byteLength;
  retainedSourceBuffer = buffer;
  geometryUnitBinding=await bindGeometryUnitToBytesAsync(geometryUnitConfiguration,buffer);
  assertActive();
  geometrySize.textContent = `${(buffer.byteLength / 1024 / 1024).toFixed(2)} MB`;
  if (isSample) {
    revisionLabel.textContent = '';
    revisionLabel.hidden = true;
  } else {
    revisionLabel.hidden = false;
    revisionLabel.textContent = `版本 ${request.revisionId}`;
  }
  reportViewerProgress('PARSING_COMPONENTS');
  sourceModelId = `bim-lw-v2-${request.projectId}-${request.modelId}-${request.revisionId}`;
  model = await fragments.load(buffer.slice(0), {
    modelId: sourceModelId,
    camera,
    onProgress: (event) => {
      const value = typeof event?.progress === 'number'
        ? Math.round(event.progress * 10_000)
        : null;
      reportViewerProgress('PARSING_COMPONENTS', {
        progressBasisPoints: value,
      });
    },
  });
  assertActive();
  }
  model.getClippingPlanesEvent = () => sectionTools.getPlanes();
  modelDiagonal = model.box.getSize(new THREE.Vector3()).length();
  scene.add(model.object);
  model.useCamera(camera);
  resize();
  document.documentElement.dataset.geometryPrecisionMode = 'DEFAULT';
  displayTransforms = createViewerDisplayTransforms({ three: THREE,
    getModel: () => model,
    getMeshes: () => { const meshes = []; model.object.traverse((object) => { if (object.isMesh) meshes.push(object); }); return meshes; },
    onChange: ({ progress }) => {
      const explosionMoved = progress !== explosion;
      explosion = progress; displayVersion += 1;
      if (explosionMoved) {clearSectionContours();invalidatePendingComponentWork();scheduleSectionAppearance();}
      else componentInteractions?.cancel();
      if (explosionMoved && !focusPreparationCount) cancelComponentFocus();
      document.documentElement.dataset.explosionPercent = String(Math.round(progress * 100));
      renderLoop.request();
      if (progress === 0 && explosionTarget === 0 && precisionMode && precisionDesired && !focusPreparationCount && !focusDestination) {
        void setPrecisionGeometry(false);
      }
    } });
  gpuPicker = createGpuPicker({ three: THREE, renderer, scene, camera, model, canvas,
    getTransformVersion: () => displayVersion });
  displayedBounds = createDisplayedBoundsReader({ three: THREE, renderer, model,
    getTransformVersion: () => displayVersion });
  componentInteractions = createComponentInteractions({
    getVersion: () => displayVersion,
    pick: async (point) => {
      let pending;
      do {pending=clipRefreshPromise;await pending;}while(pending!==clipRefreshPromise);
      return !nativeExplosion && explosion > 0 ? gpuPicker.pick(point)
        : model.raycast({ camera, mouse: new THREE.Vector2(point.clientX, point.clientY), dom: canvas });
    },
    resolveLocalId: (id) => resolveSemanticSelection(semanticComponentIndex,id),
    onSelect: (component) => applySelectionResult(component ? { localId: component.pickedLocalId } : null, actionGeneration),
    onFocus: focusComponent,
  });
  const geometryIds = await model.getItemsIdsWithGeometry();
  geometryLocalIds = new Set(geometryIds);
  resize();
  componentTools=createViewerToolState({revisionKey:toolRevisionKey(),geometryIds});
  reportViewerProgress('BUILDING_INDEXES');
  const treeSources = await treeSourcesResponse;
  if (!treeSources || viewerDisposed) return;
  const componentIndexPayload = treeSources.componentIndex;
  await prepareModelAppearance(request.federation?{}:request, componentIndexPayload, geometryIds);
  setComponentData(treeSources);
  refreshTreeIndexDiagnostics(treeSources);
  try {
    await buildModelCategoryIndex(geometryIds);
    await applyPaletteToModel();
    renderColorPanel();
    document.documentElement.dataset.categoryColoring = 'ready';
  } catch {
    categoryIndex = buildCategoryIndex({});
    appliedBaseColors.clear();
    await model.setColor(undefined, new THREE.Color(DEFAULT_PALETTE.OTHER)).then(() => {
      for (const id of geometryIds) appliedBaseColors.set(id,DEFAULT_PALETTE.OTHER);
    }).catch(() => {});
    componentPanels.refreshColors();
    renderColorPanel();
    document.documentElement.dataset.categoryColoring = 'fallback';
  }
  coveringDepthController = createTreeCoveringController();
  await coveringDepthController.apply(viewerStyle.palette.COVERING);
  await applyModelMaterialStyle();
  document.documentElement.dataset.coveringDepthState =
    coveringDepthController.state.toLowerCase();
  selectionController = new NativeSelectionController({
    model,
    fragments: { update: () => fragmentsRefresh.force() },
    resolveBaseColor: baseColorForLocalId,
    resolveOpacity: displayOpacityForLocalId,
    createColor: (value) => new THREE.Color(value),
  });
  reportViewerProgress('RENDERING');
  await fragmentsRefresh.force();
  coveringDepthController.scanCurrentMaterials();
  const homeViewReady = fitModel();
  viewCube?.setEnabled(true);
  captureTileTransforms();
  const explosionAdmission = evaluatePrecisionAdmission({ metadata: await modelMetadataReady,
    expectedFragmentBytes: request.fragmentSizeBytes, actualFragmentBytes,
    geometricComponentCount: geometryLocalIds.size });
  nativeExplosion = request.federation ? createFederatedExplosionController({fragments,model,camera,semanticGroups:semanticComponentIndex.stableIdToLocalIds,
    onBusy:setNativeExplosionBusy,onRenderModel:rebindNativeRenderModel}) : createNativeExplosionController({ fragments, getModel: () => model,
    sourceBytes: buffer, modelId: sourceModelId, camera, semanticGroups: semanticComponentIndex.stableIdToLocalIds,
    onBusy: setNativeExplosionBusy, onRenderModel: rebindNativeRenderModel });
  nativeExplosion=await wrapInteractiveExplosion(nativeExplosion,model);
  // Bounds/transforms for explosion are expensive on phones. Its first explicit
  // preparation publishes offsets through sources(); ordinary preview needs none.
  toolWorldOffsets.clear();
  document.documentElement.dataset.explosionMode = 'SEMANTIC_GPU_DISPLAY';
  document.documentElement.dataset.explosionState = 'idle';
  explodeSlider.disabled = false;
  document.documentElement.dataset.precisionAdmission = explosionAdmission.code;
  explosionHint.hidden = false;
  explosionHint.textContent = explosionUsageHint;
  explodeValue.value = `${Math.round(explosion * 100)}%`;
  document.documentElement.dataset.explosionPercent = String(
    Math.round(explosion * 100),
  );
  assertActive();
  finishInitialScene?.(true);finishInitialScene=null;
  await waitForViewerFirstFrame({getModels:()=>[...(fragments?.models?.list?.values()??[])],
    refresh:()=>fragmentsRefresh.force(),render:()=>{if(renderLoop.failed)throw new Error('首帧图形资源暂不可用');return renderLoop.afterNextRender();},
    waitForGraphics:options=>graphicsRecovery.waitUntilReady(options),signal:viewerAbort.signal});
  assertActive();
  reportViewerProgress('READY');
  loading.hidden = true;
  document.querySelector('#roam-toggle').disabled=false;
  const failedFederationCount=request.federation?.members?.filter(item=>federationStates.get(item.key)?.status==='failed').length??0;
  status.textContent = homeViewReady
    ? request.federation?(failedFederationCount?`部分专业加载失败（${failedFederationCount} 个），请点击上方提示重试`:''):'模型已加载 · 可旋转、缩放和选择构件'
    : '模型已加载，但主视图暂不可用；请调整窗口后重试';
  document.documentElement.dataset.viewerReady = 'true';
  idleWarmup?.firstFrame();
  syncFederationPanel();syncFederationPartialWarning();emitViewerState();
  document.documentElement.dataset.modelId = request.modelId;
  document.documentElement.dataset.revisionId = request.revisionId;
  document.documentElement.dataset.componentCount = String(geometryIds.length);
  componentCount.textContent = geometryIds.length.toLocaleString('zh-CN');
  modelViewRenderListener = () => { displayTransforms?.refresh();scheduleSectionAppearance();renderLoop.request(); };
  model.onViewUpdated.add(modelViewRenderListener);
  renderLoop.request();
}

on(document.querySelector('#fit'), 'click', resetView);
// Loading/recovery owns the scene until its first real frame. A toolbar or an
// already-open section card must not start another heavy operation in that gap.
for(const type of ['pointerdown','click','input','change'])on(root,type,event=>{
  if(!initializing&&!graphicsRecovery?.isUnavailable())return;
  if(document.querySelector('#retry').contains(event.target))return;
  event.preventDefault();event.stopImmediatePropagation();
},{capture:true,passive:false});
document.querySelector('#restore').addEventListener('click', async () => {
  if (!model || nativeExplosion?.isBusy()) return;
  const generation = beginComponentAction();
  const operation = groupVisibilityQueue.catch(() => {}).then(async () => {
    if (viewerDisposed || generation !== actionGeneration) return false;
    const cleared = await selectionController?.clear();
    if (generation !== actionGeneration || viewerDisposed) return false;
    if (cleared === false && selectionController?.current) return false;
    selectedComponent = null;

    componentTools?.clearHidden();syncToolOverlay();void syncSelectionMenu();
    await applyEffectiveVisibility({force:true});
    if (generation !== actionGeneration || viewerDisposed) return false;
    clearSectionContours();
    displayVersion++;componentInteractions?.cancel();
    componentPanels.setHiddenLocalIds?.(hiddenLocalIds);
    void inspectSelection(null);
    await coveringDepthController?.apply(viewerStyle.palette.COVERING);
    await applyModelMaterialStyle();
    await fragmentsRefresh?.force();
    if (generation !== actionGeneration || viewerDisposed) return false;
    coveringDepthController?.scanCurrentMaterials();
    scheduleSectionAppearance();
    return true;
  });
  groupVisibilityQueue = operation;
  if (!await operation || generation !== actionGeneration || viewerDisposed) return;
  // Native zero waits on this same queue via onBusy, so dispatch it only after
  // the visibility/style operation has completed.
  explodeSlider.value = '0';
  explodeValue.value = '0%';
  await animateExplosion(0, { immediate: true });
  document.documentElement.dataset.selectionMode = 'none';
  renderLoop.restart();
  status.textContent = '已恢复全部构件';
});
for(const axis of ['x','y','z','box'])on(document.querySelector(`#section-${axis}`),'click',()=>{
  try{addSection(axis);}catch(error){status.textContent=error.message;}
});
on(document.querySelector('#section-line'),'click',()=>{try{startLineSection();}catch(error){status.textContent=error.message;}});
colorsToggle.addEventListener('click', () => {
  if (colorPanel.hidden) openColorPanel();
  else closeColorPanel();
});
closeColors.addEventListener('click', () => closeColorPanel());
resetColors.addEventListener('click', () => void resetAllColors());
on(modelOpacityInput,'input',()=>scheduleModelOpacity(Number(modelOpacityInput.value)/100));
on(modelOpacityInput,'change',()=>void scheduleModelOpacity(Number(modelOpacityInput.value)/100,{immediate:true}));
on(resetModelOpacity,'click',()=>void scheduleModelOpacity(1,{immediate:true}));
on(selectionOpacityInput,'input',()=>scheduleItemOpacity('selection',Number(selectionOpacityInput.value)/100));
on(selectionOpacityInput,'change',()=>void scheduleItemOpacity('selection',Number(selectionOpacityInput.value)/100,{immediate:true}));
on(resetSelectionOpacity,'click',()=>void scheduleItemOpacity('selection',1,{immediate:true}));
selectionColorInput.addEventListener('input', () => {
  scheduleSelectionColor(selectionColorInput.value.toUpperCase());
});
resetSelectionColorButton.addEventListener('click', () => {
  void resetSelectionColor();
});
explodeSlider.addEventListener('input', () => {
  const value = Number(explodeSlider.value);
  explodeValue.value = `${value}%`;
  void animateExplosion(value / 100);
});
explodeSlider.addEventListener('change', () => void animateExplosion(Number(explodeSlider.value) / 100, { immediate: true }));
on(canvas, 'pointerdown', (event) => {
  reviewMeasurements?.invalidatePick();
  invalidatePendingScreenPick();
  tapGuard.down(event);
});
on(canvas, 'pointermove', (event) => tapGuard.move(event));
on(canvas, 'pointerup', (event) => { if (!tapGuard.up(event)) suppressDoubleClickUntil = performance.now() + 400; });
on(canvas, 'pointercancel', (event) => { tapGuard.cancel(event); suppressDoubleClickUntil = performance.now() + 400; });
on(canvas, 'lostpointercapture', (event) => {
  // Normal pointerup releases OrbitControls' capture before the click. Wait
  // until that dispatch finishes; only an unfinished pointer is cancelled.
  queueMicrotask(() => { if (tapGuard.hasPointer(event.pointerId)) tapGuard.cancelAll(); });
});
on(canvas, 'click', (event) => void selectAt(event));
on(canvas, 'dblclick', (event) => { event.preventDefault(); void selectAt(event, true); });
on(canvas, 'wheel', () => invalidatePendingScreenPick({ cancelInspection: true }), { passive: true });
levelOrbit = createViewerLevelOrbit({canvas, document, camera, controls, enableYaw:useLevelOrbit,
  canRotate:()=>!!model && loading.hidden && !viewerDisposed && !graphicsRecovery?.isUnavailable()
    && !reviewRestoring && !sectionDragging && !sectionCameraResetting && !cancelLineSection
    && !explosionBusy && !roamControls?.isActive(),
  getNearPinchDistance() {
    const diagonal = focusDiagonal > 0 ? focusDiagonal : modelDiagonal;
    if (!(diagonal > 0) || !Number.isFinite(diagonal)) return 0;
    const metersPerUnit = geometryUnitBinding.unit?.metersPerUnit;
    const workingDistance = metersPerUnit > 0
      ? Math.min(.75/metersPerUnit, diagonal*.05) : diagonal*.003;
    return Math.max(workingDistance, controls.minDistance*2);
  },
  onBegin:stopSectionOrbitMotion,
  onMultiTouchEnd(){tapGuard.cancelAll();suppressDoubleClickUntil=performance.now()+400;},
});
lifetime.signal.addEventListener('abort',()=>levelOrbit?.dispose(),{once:true});
const controlsChanged = () => {
  // Passive damping and programmatic focus emit the same change event as a
  // drag. Pointer/wheel handlers own gesture cancellation; a change event
  // must not supersede the user's latest short-tap selection or its details.
  if(reviewRestoring||explosionBusy||sectionDragging||cancelLineSection||sectionCameraResetting)return;
  syncDynamicCameraClipping();
  const nextPose=captureCameraPose(camera,controls.target);
  if(!hasCameraPoseChanged(lastSubmittedCameraPose,nextPose))return;
  lastSubmittedCameraPose=nextPose;
  if(model && loading.hidden && !graphicsRecovery?.isUnavailable())drawingBudget.markMotion();
  emitViewerState();
  void fragmentsRefresh?.update();
  renderLoop.request();
};
controls.addEventListener('change', controlsChanged);
on(window, 'resize', resize);
on(window, 'orientationchange', resize);
on(window.visualViewport ?? window, 'resize', resize);
const viewportObserver = new ResizeObserver(resize);
viewportObserver.observe(wrap);
on(window, 'pagehide', (event) => {
  tapGuard.cancelAll();
  if (event.persisted) { suspendInteractiveDrawing(); renderLoop.suspend(); }
  else void dispose();
});
on(window, 'pageshow', (event) => {
  if (event.persisted && !viewerDisposed && !graphicsRecovery?.isUnavailable()) {
    drawingBudget.resume(); resize(); void fragmentsRefresh?.force(); renderLoop.resume(); idleWarmup?.request();
  }
});
on(document, 'visibilitychange', () => {
  if (document.hidden) {
    cancelLineSection?.();sectionTools.cancelDrag?.();
    tapGuard.cancelAll();
    const pending = semanticTransitionAbort; semanticTransitionAbort = null; pending?.abort();
    semanticTransition?.cancel(); semanticTransition = null;
    suspendInteractiveDrawing();
    preparationFrame.clear(); renderLoop.suspend();
  }
  else if(!graphicsRecovery?.isUnavailable()){drawingBudget.resume();renderLoop.resume();idleWarmup?.request();}
});
on(window, 'blur', () => {tapGuard.cancelAll();sectionTools.cancelDrag?.();});
function closeTools() { viewerToolbar?.closeAll({restoreFocus:false}); }
viewerToolbar = createViewerToolbar({ root, document,
  onOpen() {
    reviewMeasurements?.setMode('browse');reviewPanel?.close();
    closeColorPanel({restoreFocus:false, immediate:true});
    toolOverlay.closeMenu();
    if (mobileViewport()) { componentPanels.toggleTree(false); componentPanels.closeDetails({restoreFocus:false}); }
  },
  onClose() { renderLoop.request(); },
});
on(document, 'keydown', (event) => { if (event.key === 'Escape' && !colorPanel.hidden) closeColorPanel(); });
const fullscreenButton = document.querySelector('#fullscreen');
function setFullscreenLabel(label) {
  fullscreenButton.setAttribute('aria-label', label); fullscreenButton.title = label;
  const text = fullscreenButton.querySelector('.viewer-toolbar__label');
  if (text) text.textContent = label;
}
on(fullscreenButton, 'click', async () => {
  try {
    if (document.fullscreenElement) await document.exitFullscreen();
    else if (root.requestFullscreen) await root.requestFullscreen();
    else throw new Error('Fullscreen unavailable');
  } catch {
    const expanded = document.documentElement.classList.toggle('viewer-expanded');
    setFullscreenLabel(expanded ? '退出占满' : '全屏查看');
    fullscreenButton.setAttribute('aria-pressed', String(expanded));
    status.textContent = expanded ? '已占满当前查看窗口；可旋转手机横屏查看' : '已恢复窗口查看';
    resize();
  }
});
on(document, 'fullscreenchange', () => {
  setFullscreenLabel(document.fullscreenElement ? '退出全屏' : '全屏查看');
  fullscreenButton.setAttribute('aria-pressed', String(Boolean(document.fullscreenElement)));
  resize();
});
graphicsRecovery=createViewerGraphicsRecovery({canvas,
  timeoutMs:60000,
  onLost(){
    graphicsPhaseAbort.abort();
    levelOrbit?.cancel();
    suspendInteractiveDrawing();ambientOcclusion.reset();
    reviewMeasurements?.setMode('browse');reviewMeasurements?.cancelPending();
    graphicsNeedsModelRebuild=false;
    for(const source of fragments?.models?.list?.values()??[])source.object.traverse(object=>{
      const geometry=object.geometry;if(!geometry)return;
      const attributes=[...Object.values(geometry.attributes??{}),geometry.index].filter(Boolean);
      if(attributes.some(attribute=>!attribute.isGLBufferAttribute&&attribute.count>0&&!(attribute.isInterleavedBufferAttribute?attribute.data?.array:attribute.array)))graphicsNeedsModelRebuild=true;
    });
    renderLoop.suspend();pauseToolWarmup();void roamStreaming?.stop({refreshView:false});
    roamControls?.exit({restoreFocus:false});
    if(!initializing)void nativeExplosion?.dispose().catch(error=>console.warn('Viewer explosion cleanup error',error));
    sectionPresentationPaused=true;window.clearTimeout(sectionAppearanceTimer);sectionAppearanceTimer=null;
    toolOverlay.setBusy(true);sectionTools.setEnabled(false);
    sectionCaps.clear();clearSectionContours();
    cancelLineSection?.();sectionTools.cancelDrag?.();tapGuard.cancelAll();
    document.documentElement.dataset.viewerReady='false';document.querySelector('#roam-toggle').disabled=true;
    if(!initializing){loading.hidden=false;loading.classList.remove('is-error');progressPhase.hidden=false;
      document.querySelector('#loading-title').textContent='正在恢复图形画面';progress.textContent='保留当前模型与截面，正在恢复显示';document.querySelector('#retry').hidden=true;}
  },
  async onRestore({isCurrent}){
    const operation=graphicsTileRecovery.catch(()=>false).then(async()=>{
      if(!isCurrent()||viewerDisposed)return false;
      renderer.clippingPlanes=sectionTools.getPlanes();drawingBudget.resume();resize();
      if(initializing&&!graphicsNeedsModelRebuild){renderLoop.resume();return true;}
      if(initializing&&!await initialScenePrepared)return false;
      if(!isCurrent())return false;
      const manager=fragments,originalModel=nativeExplosion?.getBaseModel()??model;
      await reviewRestoreDone;
      await groupVisibilityQueue.catch(()=>{});if(!isCurrent())return false;
      await nativeExplosion?.dispose();nativeExplosion=null;
      const sources=federatedModel?federatedModel.getMembers().map(member=>({key:member.key,model:federatedModel.getMemberModel(member.key,{base:true}),bytes:federatedModel.getMemberSource(member.key).sourceBytes})):
        originalModel?[{key:null,model:originalModel,bytes:retainedSourceBuffer}]:[];
      await rebuildViewerGpuModels({manager,sources,isCurrent,signal:viewerAbort.signal,adopt:async(source,next)=>{
        next.getClippingPlanesEvent=()=>sectionTools.getPlanes();
        if(source.key===null){model=next;scene.add(next.object);}
        else {await federatedModel.replaceRenderModel(source.key,next,next);federationMembers=federationMembers.map(member=>member.key===source.key?{...member,model:next}:member);}
      }});
      if(!isCurrent())return false;
      const base=federatedModel??model;model=base;explosion=0;explosionTarget=0;toolWorldOffsets.clear();appliedBaseColors.clear();
      const basis=federatedModel?createFederatedExplosionController({fragments:manager,model:base,camera,semanticGroups:semanticComponentIndex.stableIdToLocalIds,onBusy:setNativeExplosionBusy,onRenderModel:rebindNativeRenderModel}):
        createNativeExplosionController({fragments:manager,getModel:()=>base,sourceBytes:retainedSourceBuffer,modelId:base.modelId,camera,semanticGroups:semanticComponentIndex.stableIdToLocalIds,onBusy:setNativeExplosionBusy,onRenderModel:rebindNativeRenderModel});
      nativeExplosion=await wrapInteractiveExplosion(basis,base);
      await rebindNativeRenderModel(base,{progress:0,capturePreview:false});
      gpuPicker?.dispose();gpuPicker=createGpuPicker({three:THREE,renderer,scene,camera,model,canvas,getTransformVersion:()=>displayVersion});
      displayedBounds?.dispose();displayedBounds=createDisplayedBoundsReader({three:THREE,renderer,model,getTransformVersion:()=>displayVersion});
      await waitForViewerFirstFrame({getModels:()=>[...manager.models.list.values()],refresh:()=>fragmentsRefresh.force(),
        render:async()=>{if(!isCurrent()||document.hidden)return false;renderLoop.resume();const drawn=await renderLoop.afterNextRender();if(renderLoop.failed)throw new Error('显示图块未能恢复，请手动重试');return drawn&&isCurrent();},
        waitForGraphics:async()=>isCurrent(),signal:viewerAbort.signal});
      updateExplosionSlider(0);explosionHint.textContent=explosionUsageHint;
      return isCurrent();
    });graphicsTileRecovery=operation.catch(()=>false);return operation;
  },
  onChange(state){
    if(state.status==='READY'&&!viewerDisposed){
      if(graphicsPhaseAbort.signal.aborted)graphicsPhaseAbort=new AbortController();
      controls.enabled=!reviewRestoring&&!explosionBusy&&!roamControls?.isActive();
      sectionPresentationPaused=roamControls?.isActive()??false;
      toolOverlay.setBusy(explosionBusy||Boolean(similarSelectionTask));sectionTools.setEnabled(!explosionBusy);
      if(!initializing&&model){loading.hidden=true;loading.classList.remove('is-error');document.documentElement.dataset.viewerReady='true';
        syncRoamButton();viewCube?.setEnabled(!explosionBusy);status.textContent=mobileViewport()?'':'图形画面已恢复';reviewMeasurements?.syncContext();scheduleSectionAppearance();}
      idleWarmup?.request();
    }
    emitViewerState();
  },onError:error=>showError(error,{graphicsLost:renderer.getContext().isContextLost()}),
});
function retryViewerLoad() {
  if (!loadRecoveryAction || viewerDisposed) return false;
  if (loadRecoveryAction==='reload') {
    window.location.reload();
    return true;
  }
  if (initializing) return false;
  if (!graphicsRecovery.reset()) window.location.reload();
  else void start();
  return true;
}
on(document.querySelector('#retry'), 'click', retryViewerLoad);

const renderLoop = new ViewerRenderLoop({
  requestFrame: (callback) => requestAnimationFrame(callback),
  cancelFrame: (frameId) => cancelAnimationFrame(frameId),
  update: () => {
    if(roamControls?.isActive())return roamControls.update(performance.now());
    if(explosionBusy||sectionDragging||cancelLineSection||!controls.enabled)return false;
    const before=captureCameraPose(camera,controls.target);controls.update();
    return hasCameraPoseChanged(before,captureCameraPose(camera,controls.target));
  },
  render: () => {sectionTools.update();toolOverlay.update(camera);axisDimensions.update();reviewMeasurements?.update();return renderViewerFrame();},
  onError: (error) => {
    console.error('Viewer render stopped after an unrecoverable frame error', error);
    document.documentElement.dataset.viewerRenderState = 'failed';
    status.textContent = '三维画面渲染异常，已安全暂停；请点击全览重试';
  },
});
viewCube=createViewerViewCube({container:wrap,onSelect:setCameraOrientation});
viewCube.setEnabled(false);
const roamToolbarStates=new Map();
let roamStatePublishedAt=-Infinity,roamRenderBudgetActive=false;
function syncRoamButton(){
  document.querySelector('#roam-toggle').disabled=explosionBusy||!model||!loading.hidden
    ||reviewRestoring||roamExitPending()||!!graphicsRecovery?.isUnavailable();
}
roamWarmup=createViewerRoamWarmup({renderer,scene,requestRender:()=>renderLoop.request()});
idleWarmup = createViewerIdleWarmup({
  canRun() {
    if (!model || !loading.hidden || document.hidden || drawingBudget.isMoving() || !lastDirectDraw
      || roamControls?.isActive() || roamExitPending() || reviewRestoring || graphicsRecovery?.isUnavailable()
      || nativeExplosion?.isBusy() || explosion!==0 || sectionDragging
      || qualityMode!=='smooth' || (navigator.deviceMemory ?? 4)<4
      || typeof renderer.getContext().fenceSync!=='function') return false;
    const mobile=mobileViewport();
    // Budget the resident draw seen from the current camera, not the total source model size.
    return (!mobile||(navigator.deviceMemory>=4&&currentExplosionBudget().allowed)) && (navigator.hardwareConcurrency ?? 4)>=(mobile?6:4) && lastDirectDraw.calls<=(mobile?300:850)
      && lastDirectDraw.triangles<=(mobile?300_000:1_100_000);
  },
  prepare: isCurrent => roamWarmup.prepare(camera, isCurrent),
  cancelPrepare: () => roamWarmup.cancel(),
});
roamMinimap = createViewerRoamMinimap({container:wrap, document, camera,
  getBounds: () => model?.allBounds ?? model?.box,
  getMemberBounds: () => federatedModel?.getMembers().map(({key}) => federatedModel.getMemberModel(key,{base:true}).box) ?? [],
});
roamStreaming=createViewerRoamStreaming({camera,getModels:()=>[...(fragments?.models?.list?.values()??[])],
  getBounds:()=>model?.box,getMetersPerUnit:()=>geometryUnitBinding?.unit?.metersPerUnit,
  getLodFieldOfView:()=>viewerRenderBudget?.roamLodFieldOfView??(mobileViewport()?100:85),
  async refresh(){
    const refresh=fragmentsRefresh,signal=viewerAbort.signal;
    if(!await roamWarmup.drain())throw new Error('先前的图形绘制仍在处理中');
    if(signal.aborted||refresh!==fragmentsRefresh||graphicsRecovery?.isUnavailable())return false;
    return refresh?.forceSettled({signal})??false;
  },
  prepare:(coverageCamera,isCurrent)=>mobileViewport()&&(!(navigator.deviceMemory>=4)||!currentExplosionBudget().allowed)
    ?true:roamWarmup.prepare(coverageCamera,isCurrent),
  cancelPrepare:()=>roamWarmup.cancel(),
  onChange(state){
    roamControls?.setPreparing(state.status==='PREPARING');
    if(state.status==='ERROR'){roamControls?.exit({restoreFocus:false});status.textContent='周边构件准备失败，已退出漫游，请重试';}
    if(state.status==='RESTORE_FAILED')status.textContent='普通视图仍在恢复，请稍后重试';
    syncRoamButton();emitViewerState();renderLoop.request();
  },
});
roamControls=createViewerRoam({root,container:wrap,canvas,button:document.querySelector('#roam-toggle'),camera,controls,document,
  getMetersPerUnit:()=>geometryUnitBinding?.status==='BOUND'?geometryUnitBinding.unit.metersPerUnit:null,
  canEnter(){
    if(!model||!loading.hidden||nativeExplosion?.isBusy()||reviewRestoring||roamExitPending()||viewerDisposed||graphicsRecovery?.isUnavailable())return false;
    if(roamStreaming.getState().status!=='RESTORE_FAILED')return true;
    void roamStreaming.stop();return false;
  },
  onPick:point=>void selectAt(point,false,true),
  onInteractionStart:()=>invalidatePendingScreenPick(),
  onBeforeEnter(){
    levelOrbit?.cancel();
    pauseToolWarmup();
    void roamStreaming.start();
    reviewMeasurements?.setMode('browse');reviewPanel?.close();
    cancelLineSection?.();sectionTools.cancelDrag?.();stopSectionOrbitMotion();invalidatePendingScreenPick({cancelInspection:true});tapGuard.cancelAll();
    closeTools();closeColorPanel({restoreFocus:false,immediate:true});selectionAnchorGeneration++;toolOverlay.closeMenu();componentPanels.setRoaming(true);
    sectionPresentationPaused=true;window.clearTimeout(sectionAppearanceTimer);sectionAppearanceTimer=null;
    sectionCaps.clear();clearSectionContours();
    roamStatePublishedAt=-Infinity;
    sectionTools.setEnabled(false);viewCube?.setEnabled(false);
    for(const button of root.querySelectorAll('#viewer-toolbar button'))if(button.id!=='roam-toggle'){roamToolbarStates.set(button,button.disabled);button.disabled=true;}
  },
  onExit(){
    const restored=roamStreaming.stop({refreshView:!graphicsRecovery?.isUnavailable()});
    componentPanels.setRoaming(false);root.dataset.viewerRoamDetails='false';
    for(const [button,disabled]of roamToolbarStates)button.disabled=disabled;roamToolbarStates.clear();
    sectionPresentationPaused=graphicsRecovery?.isUnavailable()??false;
    sectionTools.setEnabled(!explosionBusy&&!sectionPresentationPaused);viewCube?.setEnabled(!!model&&!explosionBusy&&!sectionPresentationPaused);
    syncDynamicCameraClipping(true);resize();
    void restored.then(ready=>{
      if(!ready||viewerDisposed||explosionBusy||reviewRestoring||roamControls.isActive()||sectionPresentationPaused)return;
      scheduleSectionAppearance();idleWarmup?.request();
    });
  },
  onChange(state){
    if(state.error)status.textContent=state.error;
    roamMinimap?.setActive(state.active);
    viewerFps.setMovementSpeed(state.active?state.actualSpeedMetersPerSecond:null);
    if(roamRenderBudgetActive!==state.active){roamRenderBudgetActive=state.active;resize();}
    emitViewerState();renderLoop.request();
  },onSpeedChange:speed=>viewerFps.setMovementSpeed(roamControls?.isActive()?speed:null),
  onCameraChange(){
    drawingBudget.markMotion();roamMinimap?.update();
    roamStreaming.sync();
    const now=performance.now();if(now-roamStatePublishedAt>=100){
      roamStatePublishedAt=now;syncDynamicCameraClipping();lastSubmittedCameraPose=captureCameraPose(camera,controls.target);emitViewerState();
    }
  },requestRender:()=>renderLoop.request(),
});
function renderViewerFrame() {
  if (renderer.getContext().isContextLost()) return false;
  const enabled = qualityMode === 'ambient' && !!model && loading.hidden;
  const capable = (navigator.deviceMemory ?? 4) >= 4 && (navigator.hardwareConcurrency ?? 4) >= 4;
  const compatible = enabled && capable && !drawingBudget.isMoving() && !explosionBusy && !sectionDragging
    && !reviewRestoring && !roamExitPending() && explosionTarget===0 && explosion===0
    && !sectionPresentationPaused && !sectionTools.getPlanes().length
    && !componentTools?.find('isolate') && !componentTools?.find('dimensions')
    && (viewerStyle.opacity ?? 1) === 1 && (!selectedComponent || viewerStyle.selectionOpacity === 1)
    && Object.values(viewerStyle.categoryOpacity).every(value => value === 1);
  if (!ambientOcclusion.render({enabled, compatible, width:canvas.width, height:canvas.height})) {
    renderer.render(scene,camera);
    const {calls,triangles}=renderer.info.render;
    lastDirectDraw = {calls,triangles};
    if (!drawingBudget.isMoving()) idleWarmup?.request();
  }
  if (renderer.getContext().isContextLost()) return false;
  const effect = enabled && !capable ? 'unsupported' : ambientOcclusion.getStatus();
  if (document.documentElement.dataset.viewerAmbientOcclusion !== effect) {
    document.documentElement.dataset.viewerAmbientOcclusion = effect;
    qualityStatus.textContent = enabled && effect === 'failed' ? '接触阴影暂不可用，已切回流畅画质'
      : enabled && effect === 'unsupported' ? '当前设备或分辨率不支持接触阴影，已使用流畅画质' : '';
    qualityStatus.hidden = !qualityStatus.textContent;
  }
  viewCube?.update(camera);
  viewerFps.recordFrame();
  return true;
}
renderLoop.request();

function assertActive() {
  if (viewerDisposed || viewerAbort.signal.aborted) throw new DOMException('Viewer disposed', 'AbortError');
}
function showError(error, options = {}) {
  if (viewerDisposed) return;
  const presentation=describeViewerLoadError(error,options);
  loadRecoveryAction=presentation.action;
  reportViewerProgress('FAILED');
  loading.hidden = false;
  loading.classList.add('is-error');
  document.querySelector('#loading-title').textContent = presentation.title;
  progressPhase.hidden = true;
  status.textContent = presentation.message;
  progress.textContent = presentation.message;
  const retry=document.querySelector('#retry');
  retry.textContent = presentation.action==='reload'?'重新打开':'重试加载';
  retry.hidden = !presentation.action;
  document.documentElement.dataset.viewerReady = 'false';
}
async function releaseModel() {
  employeeTreeReadState?.reset();
  employeePropertyReadState?.reset();
  levelOrbit?.cancel();
  pauseToolWarmup();
  lastDirectDraw=null;
  federationSystemRetries.clear();
  reviewMeasurements?.setMode('browse');reviewMeasurements?.clear();
  void roamStreaming?.stop({refreshView:false});roamControls?.exit({restoreFocus:false});
  document.querySelector('#roam-toggle').disabled=true;
  floorSceneFilter.clear();floorFilterPending=false;
  delete document.documentElement.dataset.floorFilter;
  window.clearTimeout(sectionAppearanceTimer);sectionAppearanceTimer=null;
  sectionCaps.clear();clearSectionContours();
  cancelLineSection?.();selectionAnchorGeneration++;
  componentTools?.dispose();componentTools=null;
  ghostIsolation?.dispose();ghostIsolation=null;
  axisDimensions.clear();dimensionBounds=null;toolAnchors.clear();toolWorldOffsets.clear();
  dimensionPropertyRead=null;
  geometryUnitBinding=bindGeometryUnit(null);
  sectionCardAnchors.clear();
  toolOverlay.setSelection(null);toolOverlay.setTools([]);
  for(const section of sectionTools.getState())sectionTools.remove(section.id);
  const pending = semanticTransitionAbort; semanticTransitionAbort = null; pending?.abort();
  semanticTransition?.cancel(); semanticTransition = null; preparationFrame.clear();
  await nativeExplosion?.dispose().catch(error=>console.warn('Viewer explosion cleanup error',error));
  const baseObject = nativeExplosion?.getBaseModel()?.object;
  nativeExplosion = null; explosionBusy = false;
  explosion = 0; explosionTarget = 0; selectedComponent = null;
  if (baseObject) scene.remove(baseObject);
  cancelComponentFocus(); componentInteractions?.dispose(); componentInteractions = null;
  gpuPicker?.dispose(); gpuPicker = null; displayedBounds?.dispose(); displayedBounds = null;
  displayTransforms?.dispose(); displayTransforms = null;
  fragmentsRefresh?.dispose(); fragmentsRefresh = null;
  propertiesClient?.dispose(); propertiesClient = null; propertiesReady = null;
  federatedProperties?.dispose();federatedProperties=null;
  treeSourceLoader.cancel(); inspectionGeneration += 1;
  if (model && modelViewRenderListener) model.onViewUpdated.remove(modelViewRenderListener);
  modelViewRenderListener = null;
  coveringDepthController?.dispose(); coveringDepthController = null; selectionController = null;
  modelMaterialStyle?.dispose(); modelMaterialStyle = null;
  verifiedMaterialOpacity = null; engineeringClassification = null;
  selectionGuard.invalidate();
  if (model) scene.remove(model.object);
  federatedModel?.dispose();federatedModel=null;federationMembers=[];federationStates.clear();federationAlignment=null;federationRetrying=false;federationWarningDismissed=false;alignmentStudio?.dispose();alignmentStudio=null;alignmentBanner?.remove();alignmentBanner=null;alignmentBannerDismissed=false;alignmentContrastActive=false;syncFederationPanel();syncFederationPartialWarning();
  model = null;
  const previous = fragments; fragments = null;
  await previous?.dispose().catch(() => {});
  if (fragmentsWorkerUrl) URL.revokeObjectURL(fragmentsWorkerUrl);
  fragmentsWorkerUrl = null; hiddenLocalIds.clear();appliedBaseColors.clear();
  retainedSourceBuffer=null;
  viewCube?.setEnabled(false);
  modelDiagonal = null; modelMetadataPayload = null;
  emitViewerState();
}
async function start() {
  if (viewerDisposed || initializing) return;
  loadRecoveryAction=null;
  initializing = true;reviewMeasurements?.setMode('browse');reviewMeasurements?.cancelPending();
  initialScenePrepared=new Promise(resolve=>{finishInitialScene=resolve;});
  viewerAbort.abort(); viewerAbort = new AbortController();
  viewerProgressState = createViewerLoadProgressState(viewerProgressState.generation + 1);
  loading.hidden = false; loading.classList.remove('is-error');reviewMeasurements?.syncContext();
  document.querySelector('#retry').hidden = true;
  document.querySelector('#loading-title').textContent = '正在打开模型';
  progressPhase.hidden = false;
  status.textContent = '正在载入模型';
  try { await releaseModel(); assertActive(); renderLoop.resume(); await init(); }
  catch (error) {
    finishInitialScene?.(false);finishInitialScene=null;
    if (error?.name!=='AbortError' && loadRecoveryAction!=='reload') showError(error);
    await releaseModel();
  }
  finally { finishInitialScene?.(false);finishInitialScene=null;initializing = false;reviewMeasurements?.syncContext(); }
}
async function dispose() {
  if (viewerDisposed) return;
  viewerDisposed = true; viewerAbort.abort(); lifetime.abort();
  drawingBudget.dispose();idleWarmup?.dispose();ambientOcclusion.dispose();roamMinimap?.dispose();
  toolbarOverflowHint?.dispose();toolbarOverflowHint=null;
  navigationPreference?.dispose();
  reviewAccount?.dispose();reviewAccount=null;
  reviewPanel?.dispose();reviewPanel=null;
  reviewMeasurements?.dispose();reviewMeasurements=null;
  graphicsRecovery?.dispose();
  roamControls?.dispose();
  roamStreaming?.dispose();
  roamWarmup?.dispose();
  focusController.dispose(); treeSourceLoader.dispose(); componentPanels.dispose();
  viewportObserver.disconnect(); controls.removeEventListener('change', controlsChanged); controls.dispose(); renderLoop.dispose();
  window.clearTimeout(panelCloseTimer); window.clearTimeout(selectionColorTimer); window.clearTimeout(modelOpacityTimer);modelOpacityVersion++;
  for (const timer of groupColorTimers.values()) window.clearTimeout(timer); groupColorTimers.clear();
  await releaseModel();
  federationPanel?.dispose();federationPanel=null;viewerToolbar?.dispose();
  axisDimensions.dispose();sectionTools.dispose();toolOverlay.dispose();viewerListeners.clear();
  sectionCaps.dispose();sectionContours.dispose();
  preparationFrame.dispose();
  viewCube?.dispose();viewCube=null;
  viewerFps.dispose();
  grid.geometry.dispose(); grid.material.dispose(); renderer.dispose(); renderer.forceContextLoss();
  viewerConnection?.close(); viewerConnection = null;
  if (root.querySelector('#stage') === canvas) root.replaceChildren();
  document.documentElement.classList.remove('viewer-expanded');
  if (isSample && window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__ === sampleDiagnostics) delete window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__;
}
const sampleDiagnostics = Object.freeze({
  readState() {
    if(!isSample||viewerDisposed)throw new Error('样例Viewer不可读取');
    return getViewerState();
  },
  readComponentIdentities(stableIds) {
    if(!isSample||viewerDisposed||!componentData||!Array.isArray(stableIds)||!stableIds.length||stableIds.length>8
      ||new Set(stableIds).size!==stableIds.length||stableIds.some(id=>typeof id!=='string'||id.length>512))throw new Error('仅支持最多8个已知构件身份的只读诊断');
    let total=0;
    return Object.freeze(stableIds.map(stableId=>{
      const component=componentData.getComponent(stableId);
      if(!component||!component.localIds.length||(total+=component.localIds.length)>256)throw new Error('未知构件或诊断几何数量超过范围');
      const localIds=Object.freeze([...component.localIds]);
      const runtimes=Object.freeze(localIds.map(runtimeId=>Object.freeze({runtimeId,...(federatedModel?.resolveId(runtimeId)??{sourceLocalId:runtimeId})})));
      const source=component.source?Object.freeze({modelKey:component.source.modelKey,sourceStableId:component.source.sourceStableId,
        localIds:Object.freeze([...component.source.localIds])}):null;
      return Object.freeze({stableId,localIds,runtimes,source,floorIds:Object.freeze([...(component.floorIds??[])])});
    }));
  },
  async readDisplayedMaterials(localIds) {
  if (!isSample || viewerDisposed || !model || nativeExplosion?.isBusy()) throw new Error('样例模型未准备好或正在更新');
  const captured = model, capturedSelection = selectedComponent, capturedAction = actionGeneration;
  const draw = await readDisplayedMaterialSnapshot({ model: captured, localIds, geometryIds: geometryLocalIds });
  if (viewerDisposed || captured !== model || capturedSelection !== selectedComponent || capturedAction !== actionGeneration || nativeExplosion?.isBusy()) throw new Error('模型显示已变化，请重新读取');
  return Object.freeze({ schemaVersion: 'sample-viewer-draw-state/1', ...draw,
    selection: Object.freeze({ stableId: selectedComponent?.stableId ?? null,
      localIds: Object.freeze([...(selectedComponent?.localIds ?? [])]) }),
    explosion: Object.freeze({ percent: Math.round(explosion * 100), mode: nativeExplosion ? 'NATIVE_EDITOR' : 'DISPLAY_TRANSFORMS', busy: nativeExplosion?.isBusy() ?? false }) });
} });
if (isSample) Object.defineProperty(window, '__BIM_VIEWER_SAMPLE_DIAGNOSTICS__', { value: sampleDiagnostics, configurable: true });
signal?.addEventListener('abort',()=>void dispose(),{once:true,signal:lifetime.signal});
reviewMeasurements=createViewerMeasurements({container:wrap,toolbar:document.querySelector('#viewer-toolbar'),document,scene,camera,canvas,
  getContext:()=>({ready:!!model&&loading.hidden&&!viewerDisposed&&!graphicsRecovery?.isUnavailable(),model,baseModel:nativeExplosion?.getBaseModel()??model,
    waitForDisplay:waitReviewDisplay,unit:measurementUnit(),revisionKey:measurementRevisionKey(),geometryIds:geometryLocalIds,hiddenIds:hiddenLocalIds,planes:sectionTools.getPlanes(),explosion:Math.max(explosion,explosionTarget),busy:explosionBusy,
    resolveComponent(id){const value=resolveSemanticSelection(semanticComponentIndex,id);return value?.stableId?{key:value.stableId??`render:${id}`,name:componentLabel(id),localIds:[...value.localIds]}:null;}}),
  onMode(next){if(next!=='browse'){if(mobileViewport()){componentPanels.toggleTree(false);componentPanels.closeDetails({restoreFocus:false});}reviewPanel?.close();roamControls?.exit({restoreFocus:false});cancelLineSection?.();sectionTools.cancelDrag();stopSectionOrbitMotion();toolOverlay.closeMenu();viewerToolbar?.closeAll();}
    sectionPresentationPaused=next!=='browse'||!!roamControls?.isActive()||!!graphicsRecovery?.isUnavailable();sectionTools.setEnabled(next==='browse'&&!explosionBusy&&!roamControls?.isActive());
    if(sectionPresentationPaused){sectionCaps.clear();clearSectionContours();}else scheduleSectionAppearance();},
  requestRender:()=>renderLoop.request(),renderFrame:()=>{axisDimensions.update();renderViewerFrame();},onChange:()=>emitViewerState(),
});
reviewPanel=createViewerReviewPanel({container:wrap,toolbar:document.querySelector('#viewer-toolbar'),document,store:review?.store,allowed:!review?.account,
  getSnapshot:captureReviewViewpoint,getBinding:()=>reviewLiveContext(false).binding,restoreSnapshot:restoreReviewViewpoint,captureImage:captureReviewImage,
  onLoginRequired:review?.account?()=>reviewAccount?.open():undefined,
  onOpen(){reviewMeasurements?.setMode('browse');roamControls?.exit({restoreFocus:false});viewerToolbar?.closeAll();toolOverlay.closeMenu();},
});
if(review?.account)reviewAccount=createViewerReviewAccount({container:document.querySelector('.model-header'),document,store:review.store,account:review.account,
  getBinding:()=>reviewLiveContext(false).binding,onAccessChange:(allowed,reason,{loginRequired}={})=>reviewPanel?.setAllowed(allowed,{reason,loginRequired})});
toolbarOverflowHint=createViewerToolbarOverflow({toolbar:document.querySelector('#viewer-toolbar'),window});
navigationPreference=createViewerNavigationPreference({controls,camera,input:document.querySelector('#viewer-inertia'),output:document.querySelector('#viewer-inertia-state'),
  stopMotion:stopSectionOrbitMotion,requestRender:()=>renderLoop.request()});
const ready = start();
const capabilities=Object.freeze({apiVersion:1,runtimeVersion:'0.4.0',sharedWebRuntime:true,federation:true,teamReviewConnected:!!review?.store,tools:Object.freeze(['hide','select-similar','dimensions','isolate','roam','section-x','section-y','section-z','section-box','section-line','section-contours','section-fill','point-measure','clearance-measure','angle-measure','area-measure','shared-viewpoint','screenshot-annotation']),
  dimensions:'COMPONENT_FRAME_EXACT_BOUNDS_WITH_SOURCE_FIELDS',units:'EXPLICIT_GEOMETRY_UNIT_REQUIRED',maxDimensionRenderIds:256});
async function execute(command) {
  if(!command || typeof command!=='object')throw new Error('Viewer命令格式无效');
  if(viewerDisposed)throw new Error('Viewer已销毁');
  if(command.type==='session.invalidate')return dispose();
  if(command.revisionKey!==undefined && command.revisionKey!==toolRevisionKey())throw new Error('模型修订已变化，请重新读取Viewer状态');
  if(command.type==='measurement.enter'){
    const mode=command.kind==='clearance'?'clearance-measure':command.kind==='angle'?'angle-measure':command.kind==='area'?'area-measure':'point-measure';
    reviewMeasurements.setMode(mode);return true;
  }
  if(command.type==='measurement.clear'){reviewMeasurements.clear();return true;}
  if(command.type==='selection.similar')return selectSimilarComponents();
  if(command.type==='selection.single')return cancelSimilarSelection();
  if(command.type==='roam.enter')return roamControls.enter();
  if(command.type==='roam.exit')return roamControls.exit();
  if(command.type==='roam.speed')return roamControls.setSpeed(command.metersPerSecond);
  roamControls?.exit({restoreFocus:false});
  if(command.type==='model.visibility')return setFederationVisibility(command.modelKey,command.visible);
  if(command.type==='alignment.set')return applyFederationMemberAlignment(command.modelKey,command.transform);
  if(command.type==='alignment.reset')return applyFederationMemberAlignment(command.modelKey,createIdentityAlignmentTransform('AUTO_SHARED_COORDS'));
  if(command.type==='alignment.mode')return command.active?openAlignmentStudio(command.modelKey??null):(alignmentStudio?.close(),true);
  if(command.type==='tool.activate')return dispatchToolCommand({type:command.kind});
  if(command.type==='tool.close')return dispatchToolCommand({type:'close',id:command.id});
  if(command.type==='section.add')return command.kind==='line'?startLineSection():addSection(command.kind);
  if(command.type==='section.move')return dispatchToolCommand({type:'move',id:command.id,value:command.value});
  if(command.type==='section.resize')return dispatchToolCommand({...command,type:'resize'});
  if(command.type==='section.flip')return dispatchToolCommand({type:'flip',id:command.id});
  if(command.type==='section.helpers')return dispatchToolCommand({type:'helpers',id:command.id,value:command.visible});
  if(command.type==='view.fit'||command.type==='view.reset')return resetView();
  throw new Error('不支持的Viewer命令');
}
return Object.freeze({ready,dispose,execute,captureViewpoint:captureReviewViewpoint,restoreViewpoint:restoreReviewViewpoint,captureReviewImage,getState:getViewerState,getCapabilities:()=>capabilities,
  subscribe(listener){if(typeof listener!=='function')throw new TypeError('listener must be a function');viewerListeners.add(listener);return()=>viewerListeners.delete(listener);}});
}
