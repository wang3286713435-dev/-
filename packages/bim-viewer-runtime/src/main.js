import * as THREE from 'three';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';
import { FragmentsModels, RenderedFaces } from '@thatopen/fragments';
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
import { CoveringDepthPriorityController } from './covering-depth-priority.mjs';
import { ViewerRenderLoop } from './viewer-render-loop.mjs';
import { computeDefaultHomeView } from './viewer-home-view.mjs';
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
import { readViewerResponseBuffer } from './viewer-response-stream.mjs';
import { createViewerWorkerUrl } from './viewer-worker-url.mjs';
import './style.css';

const canvas = document.querySelector('#stage');
const wrap = document.querySelector('.stage-wrap');
const loading = document.querySelector('#loading');
const progress = document.querySelector('#progress');
const progressPhase = document.querySelector('#progress-phase');
const progressBar = document.querySelector('#progress-bar');
const status = document.querySelector('#status');
const hideButton = document.querySelector('#hide');
const explodeSlider = document.querySelector('#explode');
const explodeValue = document.querySelector('#explode-value');
const colorsToggle = document.querySelector('#colors-toggle');
const colorPanel = document.querySelector('#color-panel');
const colorList = document.querySelector('#color-list');
const closeColors = document.querySelector('#close-colors');
const resetColors = document.querySelector('#reset-colors');
const selectionColorInput = document.querySelector('#selection-color');
const selectionColorValue = document.querySelector('#selection-color-value');
const resetSelectionColorButton = document.querySelector('#reset-selection-color');
const componentCount = document.querySelector('#component-count');
const geometrySize = document.querySelector('#geometry-size');
const revisionLabel = document.querySelector('#revision-label');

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

const renderer = new THREE.WebGLRenderer({
  canvas,
  antialias: true,
  alpha: false,
  powerPreference: 'high-performance',
});
renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
renderer.setClearColor(0xe8eef5, 1);
renderer.outputColorSpace = THREE.SRGBColorSpace;

const scene = new THREE.Scene();
scene.background = new THREE.Color(0xe8eef5);

const camera = new THREE.PerspectiveCamera(42, 1, 0.01, 10000);
camera.position.set(90, -100, 75);

const controls = new OrbitControls(camera, canvas);
controls.enableDamping = true;
controls.dampingFactor = 0.075;
controls.screenSpacePanning = true;
controls.zoomToCursor = true;
controls.mouseButtons.LEFT = THREE.MOUSE.ROTATE;
controls.mouseButtons.MIDDLE = THREE.MOUSE.DOLLY;
controls.mouseButtons.RIGHT = THREE.MOUSE.PAN;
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
let selectionController = null;
let coveringDepthController = null;
let homeView = null;
let modelDiagonal = null;
let cameraClippingUpdateCount = 0;
let explosion = 0;
let categoryIndex = buildCategoryIndex({});
let semanticComponentIndex = buildSemanticComponentIndex(null);
let viewerRelationIndex = buildViewerRelationIndex(null, null);
let viewerStyle = loadStoredViewerStyle();
let groupPaintQueue = Promise.resolve();
let panelCloseTimer = null;
let pointerStart = null;
let pointerMoved = false;
const baseTransforms = new Map();
const baseWorldCenters = new Map();
const selectionGuard = createLatestSelectionGuard();
const groupColorTimers = new Map();
let selectionColorTimer = null;
let modelViewRenderListener = null;
const pickDurations = [];
let activeViewerRequest = null;
let fragmentsWorkerUrl = null;
let viewerConnection = null;
let viewerProgressState = createViewerLoadProgressState(1);

async function viewerRequest() {
  viewerConnection = await receiveViewerConnection({
    windowObject: window,
    allowedParentOrigins: viewerParentOrigins(),
  });
  const request = viewerConnection.payload;
  reportViewerProgress('CREATING_SESSION');
  const { projectId, surface, session } = request;
  const root = resolveViewerApiRoot({
    surface,
    projectId,
    dataHubRoot: import.meta.env.VITE_DATAHUB_BASE_URL || 'https://datahub.zhuoyusmart.top',
    collaborationRoot: import.meta.env.VITE_COLLABORATION_BASE_URL || 'https://collab.zhuoyusmart.top',
    mobileRoot: import.meta.env.VITE_MOBILE_API_BASE_URL || 'https://datahub.zhuoyusmart.top',
  });
  const contentPath = (handle) =>
    `${root}/viewer-session/artifacts/${encodeURIComponent(handle)}/content`;
  return {
    surface,
    session,
    projectId,
    modelId: request.modelId,
    revisionId: request.revisionId,
    fragment: contentPath(request.fragment),
    componentIndex: contentPath(request.componentIndex),
    relations: contentPath(request.relations),
  };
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

function viewerFetch(path) {
  const request = activeViewerRequest;
  return fetch(path, buildViewerArtifactRequest(request.session));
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
  if (!currentStyle && legacyPalette) {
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
  renderer.setSize(width, height, false);
  camera.aspect = width / height;
  camera.updateProjectionMatrix();
  renderLoop.request();
}

function syncDynamicCameraClipping(force = false) {
  if (!Number.isFinite(modelDiagonal) || modelDiagonal <= 0) return false;
  const cameraDistance = camera.position.distanceTo(controls.target);
  const clipping = computeDynamicCameraClipping({ cameraDistance, modelDiagonal });
  if (!clipping) return false;
  controls.minDistance = clipping.minDistance;
  const changed = force || shouldUpdateCameraClipping({
    currentNear: camera.near,
    currentFar: camera.far,
    nextNear: clipping.near,
    nextFar: clipping.far,
  });
  if (changed) {
    camera.near = clipping.near;
    camera.far = clipping.far;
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

function fitModel(saveHome = false) {
  if (!model) return false;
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
  if (saveHome) {
    homeView = {
      position: [...view.position],
      target: [...view.target],
      near: view.near,
      far: view.far,
    };
  }
  document.documentElement.dataset.homeViewState = 'ready';
  document.documentElement.dataset.homeViewPitchDegrees = String(view.pitchDegrees);
  document.documentElement.dataset.homeViewPaddingPercent = String(view.padding * 100);
  document.documentElement.dataset.homeViewDistance = String(view.distance);
  document.documentElement.dataset.homeViewPosition = view.position.join(',');
  document.documentElement.dataset.homeViewTarget = view.target.join(',');
  document.documentElement.dataset.homeViewViewport = `${width}x${height}`;
  void fragments?.update(true);
  renderLoop.restart();
  return true;
}

function resetView() {
  if (!homeView) {
    status.textContent = '主视图尚未建立，请点击适配窗口重试';
    return;
  }
  camera.position.fromArray(homeView.position);
  camera.near = homeView.near;
  camera.far = homeView.far;
  camera.updateProjectionMatrix();
  controls.target.fromArray(homeView.target);
  syncDynamicCameraClipping(true);
  controls.update();
  void fragments?.update(true);
  renderLoop.restart();
  status.textContent = '已恢复模型全貌主视图';
}

function captureTileTransforms() {
  if (!model) return;
  model.object.updateMatrixWorld(true);
  model.object.traverse((child) => {
    if (child.isMesh && !baseTransforms.has(child.uuid)) {
      baseTransforms.set(child.uuid, child.position.clone());
      baseWorldCenters.set(
        child.uuid,
        child.getWorldPosition(new THREE.Vector3()),
      );
    }
  });
  document.documentElement.dataset.explosionMeshCount = String(
    baseTransforms.size,
  );
  document.documentElement.dataset.explosionCenterCount = String(
    new Set(
      [...baseWorldCenters.values()].map((value) =>
        value.toArray().map((coordinate) => coordinate.toFixed(4)).join(','),
      ),
    ).size,
  );
}

function applyExplosion(progress01) {
  if (!model) return;
  captureTileTransforms();
  const center = model.box.getCenter(new THREE.Vector3());
  const strength = progress01 * model.box.getSize(new THREE.Vector3()).length() * 0.14;
  model.object.traverse((child) => {
    if (!child.isMesh) return;
    const base = baseTransforms.get(child.uuid);
    const baseWorldCenter = baseWorldCenters.get(child.uuid);
    if (!base || !baseWorldCenter) return;
    const direction = baseWorldCenter.clone().sub(center);
    if (direction.lengthSq() < 1e-6) direction.set(0, 0, 1);
    direction.normalize();
    child.position.copy(base).addScaledVector(direction, strength);
    child.updateMatrix();
  });
  model.object.updateMatrixWorld(true);
  explosion = progress01;
  document.documentElement.dataset.explosionPercent = String(
    Math.round(progress01 * 100),
  );
}

function animateExplosion(target) {
  const from = explosion;
  const started = performance.now();
  const duration = 420;
  function step(now) {
    const t = Math.min(1, (now - started) / duration);
    const eased = t * (2 - t);
    applyExplosion(from + (target - from) * eased);
    renderLoop.request();
    if (t < 1) requestAnimationFrame(step);
  }
  requestAnimationFrame(step);
}

function exactCategoryPattern(category) {
  const escaped = category.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`^${escaped}$`, 'i');
}

async function buildModelCategoryIndex(geometryIds) {
  const categories = await model.getCategories();
  const itemsByCategory = await model.getItemsOfCategories(
    categories.map(exactCategoryPattern),
  );
  categoryIndex = buildCategoryIndex(
    itemsByCategory,
    new Set(geometryIds),
  );
  document.documentElement.dataset.categoryGroupCount = String(
    categoryIndex.groups.size,
  );
  document.documentElement.dataset.classifiedComponentCount = String(
    categoryIndex.itemToGroup.size,
  );
}

async function applyPaletteToModel() {
  await Promise.all(
    [...categoryIndex.groups].map(([group, itemIds]) =>
      model.setColor(
        itemIds,
        new THREE.Color(viewerStyle.palette[group] ?? DEFAULT_PALETTE.OTHER),
      ),
    ),
  );
}

function updatePalettePreference(group, color) {
  viewerStyle = resolveViewerStyle({
    ...viewerStyle,
    palette: { ...viewerStyle.palette, [group]: color },
  });
  persistViewerStyle();
}

function applyGroupColor(group) {
  const itemIds = categoryIndex.groups.get(group) ?? [];
  if (!model || itemIds.length === 0) return Promise.resolve();
  groupPaintQueue = groupPaintQueue.catch(() => {}).then(async () => {
    status.textContent = `正在更新${groupLabel(group)}颜色…`;
    await model.setColor(itemIds, new THREE.Color(viewerStyle.palette[group]));
    if (group === 'COVERING') {
      await coveringDepthController?.apply(viewerStyle.palette.COVERING);
    }
    await fragments?.update(true);
    coveringDepthController?.scanCurrentMaterials();
    renderLoop.request();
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
  viewerStyle = resolveViewerStyle();
  persistViewerStyle();
  renderColorPanel();
  await applyPaletteToModel();
  await coveringDepthController?.apply(viewerStyle.palette.COVERING);
  await fragments?.update(true);
  coveringDepthController?.scanCurrentMaterials();
  renderLoop.request();
  status.textContent = '已恢复平台默认分类色和高亮色';
}

function renderColorPanel() {
  selectionColorInput.value = viewerStyle.selectionColor;
  selectionColorValue.textContent = viewerStyle.selectionColor;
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
    colorList.append(row);
  }
}

function updateSelectionColorPreference(color) {
  viewerStyle = resolveViewerStyle({ ...viewerStyle, selectionColor: color });
  persistViewerStyle();
  selectionColorInput.value = viewerStyle.selectionColor;
  selectionColorValue.textContent = viewerStyle.selectionColor;
}

async function applyCurrentSelectionColor() {
  if (!model || !selectedComponent || !selectionController) {
    status.textContent = '选中高亮颜色已更新';
    return;
  }
  try {
    await selectionController.select({
      ...selectedComponent,
      color: viewerStyle.selectionColor,
    });
    coveringDepthController?.scanCurrentMaterials();
    renderLoop.request();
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
  window.clearTimeout(panelCloseTimer);
  colorPanel.hidden = false;
  colorsToggle.setAttribute('aria-expanded', 'true');
  requestAnimationFrame(() => colorPanel.classList.add('is-open'));
}

function closeColorPanel() {
  colorPanel.classList.remove('is-open');
  colorsToggle.setAttribute('aria-expanded', 'false');
  const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  panelCloseTimer = window.setTimeout(() => {
    colorPanel.hidden = true;
    panelCloseTimer = null;
  }, reducedMotion ? 0 : 200);
  colorsToggle.focus();
}

async function applySelectionResult(result) {
  const nextId = result?.localId ?? null;
  if (nextId === null) {
    await selectionController?.clear();
    selectedComponent = null;
    hideButton.disabled = true;
    document.documentElement.dataset.selectionMode = 'none';
    coveringDepthController?.scanCurrentMaterials();
    renderLoop.request();
    status.textContent = '未选择构件';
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
  const painted = await selectionController.select({
    ...nextSelection,
    color: viewerStyle.selectionColor,
  });
  if (!painted.accepted) return;
  selectedComponent = nextSelection;
  hideButton.disabled = false;
  document.documentElement.dataset.selectionMode = painted.mode;
  coveringDepthController?.scanCurrentMaterials();
  renderLoop.request();
  const group = categoryIndex.itemToGroup.get(nextId) ?? 'OTHER';
  const identityNotice = nextSelection.mode === 'LOCAL_ID_FALLBACK'
    ? ' · 构件身份信息不完整'
    : '';
  status.textContent = `已选择构件 #${nextId} · ${groupLabel(group)}${identityNotice}`;
}

async function selectAt(event) {
  if (!model || loading.hidden === false) return;
  if (pointerMoved) {
    pointerMoved = false;
    selectionGuard.invalidate();
    return;
  }
  const mouse = new THREE.Vector2(event.clientX, event.clientY);
  const startedAt = performance.now();
  const waitingMessage = window.setTimeout(() => {
    status.textContent = '正在识别构件…';
  }, 90);
  try {
    const pick = await selectionGuard.run(
      () => model.raycast({ camera, mouse, dom: canvas }),
    );
    if (!pick.accepted) return;
    await applySelectionResult(pick.value);
    recordPickDuration(performance.now() - startedAt);
  } catch {
    status.textContent = '构件识别失败，请重试';
  } finally {
    window.clearTimeout(waitingMessage);
  }
}

async function init() {
  resize();
  document.documentElement.dataset.viewerBootstrapReady = 'true';
  const request = await viewerRequest();
  activeViewerRequest = request;
  fragmentsWorkerUrl = await createViewerWorkerUrl({
    workerPath: '/bim-viewer/fragments-worker.mjs',
  });
  fragments = new FragmentsModels(fragmentsWorkerUrl, { maxWorkers: 2 });
  fragments.settings.graphicsQuality = 1;
  const componentIndexResponse = viewerFetch(request.componentIndex)
    .then((response) => response.ok ? response.json() : null)
    .catch(() => null);
  const relationsResponse = viewerFetch(request.relations)
    .then((response) => response.ok ? response.json() : null)
    .catch(() => null);
  const response = await viewerFetch(request.fragment);
  if (!response.ok) throw new Error(`几何包读取失败（HTTP ${response.status}）`);
  reportViewerProgress('DOWNLOADING_GEOMETRY');
  const buffer = await readViewerResponseBuffer(response, {
    onProgress: (event) => reportViewerProgress('DOWNLOADING_GEOMETRY', event),
  });
  geometrySize.textContent = `${(buffer.byteLength / 1024 / 1024).toFixed(2)} MB`;
  revisionLabel.textContent = `版本 ${request.revisionId}`;
  reportViewerProgress('PARSING_COMPONENTS');
  model = await fragments.load(buffer, {
    modelId: `bim-lw-v2-${request.projectId}-${request.modelId}-${request.revisionId}`,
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
  modelDiagonal = model.box.getSize(new THREE.Vector3()).length();
  scene.add(model.object);
  model.useCamera(camera);
  const geometryIds = await model.getItemsIdsWithGeometry();
  reportViewerProgress('BUILDING_INDEXES');
  const componentIndexPayload = await componentIndexResponse;
  semanticComponentIndex = buildSemanticComponentIndex(
    componentIndexPayload,
    new Set(geometryIds),
  );
  viewerRelationIndex = buildViewerRelationIndex(
    await relationsResponse,
    componentIndexPayload,
    new Set(geometryIds),
  );
  document.documentElement.dataset.semanticSelection =
    semanticComponentIndex.state.toLowerCase();
  document.documentElement.dataset.semanticComponentCount = String(
    semanticComponentIndex.localIdToStableId.size,
  );
  document.documentElement.dataset.semanticDiagnosticCount = String(
    semanticComponentIndex.diagnostics.length,
  );
  document.documentElement.dataset.relationPriority =
    viewerRelationIndex.state.toLowerCase();
  document.documentElement.dataset.prioritizedCoveringCount = String(
    viewerRelationIndex.prioritizedCoveringIds.size,
  );
  document.documentElement.dataset.relationDiagnosticCount = String(
    viewerRelationIndex.diagnostics.length,
  );
  try {
    await buildModelCategoryIndex(geometryIds);
    await applyPaletteToModel();
    renderColorPanel();
    document.documentElement.dataset.categoryColoring = 'ready';
  } catch {
    categoryIndex = buildCategoryIndex({});
    await model.setColor(undefined, new THREE.Color(DEFAULT_PALETTE.OTHER)).catch(() => {});
    renderColorPanel();
    document.documentElement.dataset.categoryColoring = 'fallback';
  }
  coveringDepthController = new CoveringDepthPriorityController({
    model,
    localIds: viewerRelationIndex.prioritizedCoveringIds,
    createColor: (value) => new THREE.Color(value),
    renderedFaces: RenderedFaces.ONE,
    onFallback: () => {
      document.documentElement.dataset.relationPriority = 'fallback';
    },
  });
  await coveringDepthController.apply(viewerStyle.palette.COVERING);
  document.documentElement.dataset.coveringDepthState =
    coveringDepthController.state.toLowerCase();
  selectionController = new NativeSelectionController({
    model,
    fragments,
    resolveBaseColor: baseColorForLocalId,
    createColor: (value) => new THREE.Color(value),
  });
  reportViewerProgress('RENDERING');
  await fragments.update(true);
  coveringDepthController.scanCurrentMaterials();
  const homeViewReady = fitModel(true);
  captureTileTransforms();
  explodeSlider.disabled = false;
  explodeValue.value = `${Math.round(explosion * 100)}%`;
  document.documentElement.dataset.explosionPercent = String(
    Math.round(explosion * 100),
  );
  reportViewerProgress('READY');
  loading.hidden = true;
  status.textContent = homeViewReady
    ? '模型已就绪 · 左键旋转，右键平移，滚轮缩放'
    : '模型已加载，但主视图暂不可用；请调整窗口后重试';
  document.documentElement.dataset.viewerReady = 'true';
  document.documentElement.dataset.modelId = request.modelId;
  document.documentElement.dataset.revisionId = request.revisionId;
  document.documentElement.dataset.componentCount = String(geometryIds.length);
  componentCount.textContent = geometryIds.length.toLocaleString('zh-CN');
  modelViewRenderListener = () => renderLoop.request();
  model.onViewUpdated.add(modelViewRenderListener);
  renderLoop.request();
}

document.querySelector('#reset').addEventListener('click', resetView);
document.querySelector('#fit').addEventListener('click', () => {
  if (fitModel(true)) status.textContent = '已按当前窗口适配模型全貌';
});
document.querySelector('#restore').addEventListener('click', async () => {
  if (!model) return;
  await selectionController?.clear();
  selectedComponent = null;
  hideButton.disabled = true;
  await model.resetVisible();
  await coveringDepthController?.apply(viewerStyle.palette.COVERING);
  await fragments?.update(true);
  coveringDepthController?.scanCurrentMaterials();
  explodeSlider.value = '0';
  explodeValue.value = '0%';
  animateExplosion(0);
  document.documentElement.dataset.selectionMode = 'none';
  renderLoop.restart();
  status.textContent = '已恢复全部构件';
});
hideButton.addEventListener('click', async () => {
  if (!model || !selectedComponent) return;
  const hiddenSelection = selectedComponent;
  await selectionController?.clear();
  selectedComponent = null;
  hideButton.disabled = true;
  await model.setVisible(hiddenSelection.localIds, false);
  document.documentElement.dataset.selectionMode = 'none';
  renderLoop.request();
  status.textContent = `已隐藏构件 #${hiddenSelection.pickedLocalId}`;
});
colorsToggle.addEventListener('click', () => {
  if (colorPanel.hidden) openColorPanel();
  else closeColorPanel();
});
closeColors.addEventListener('click', closeColorPanel);
resetColors.addEventListener('click', () => void resetAllColors());
selectionColorInput.addEventListener('input', () => {
  scheduleSelectionColor(selectionColorInput.value.toUpperCase());
});
resetSelectionColorButton.addEventListener('click', () => {
  void resetSelectionColor();
});
explodeSlider.addEventListener('input', () => {
  const value = Number(explodeSlider.value);
  explodeValue.value = `${value}%`;
  animateExplosion(value / 100);
});
canvas.addEventListener('pointerdown', (event) => {
  pointerStart = { x: event.clientX, y: event.clientY };
  pointerMoved = false;
});
canvas.addEventListener('pointermove', (event) => {
  if (!pointerStart || event.buttons === 0) return;
  const distance = Math.hypot(
    event.clientX - pointerStart.x,
    event.clientY - pointerStart.y,
  );
  if (distance > 4) pointerMoved = true;
});
canvas.addEventListener('pointerup', () => {
  pointerStart = null;
});
canvas.addEventListener('pointercancel', () => {
  pointerStart = null;
  pointerMoved = false;
});
canvas.addEventListener('click', (event) => void selectAt(event));
controls.addEventListener('change', () => {
  syncDynamicCameraClipping();
  void fragments?.update();
  renderLoop.request();
});
window.addEventListener('resize', resize);
window.addEventListener('beforeunload', () => {
  if (model && modelViewRenderListener) {
    model.onViewUpdated.remove(modelViewRenderListener);
  }
  coveringDepthController?.dispose();
  renderLoop.dispose();
  if (fragmentsWorkerUrl) {
    URL.revokeObjectURL(fragmentsWorkerUrl);
    fragmentsWorkerUrl = null;
  }
  viewerConnection?.close();
  viewerConnection = null;
});

const renderLoop = new ViewerRenderLoop({
  requestFrame: (callback) => requestAnimationFrame(callback),
  cancelFrame: (frameId) => cancelAnimationFrame(frameId),
  update: () => controls.update(),
  render: () => renderer.render(scene, camera),
  onError: (error) => {
    console.error('Viewer render stopped after an unrecoverable frame error', error);
    document.documentElement.dataset.viewerRenderState = 'failed';
    status.textContent = '三维画面渲染异常，已安全暂停；请点击重置视角重试';
  },
});
renderLoop.request();

init().catch((error) => {
  reportViewerProgress('FAILED');
  progress.textContent = error instanceof Error ? error.message : 'Viewer 初始化失败';
  loading.classList.add('is-error');
  document.documentElement.dataset.viewerReady = 'false';
});
