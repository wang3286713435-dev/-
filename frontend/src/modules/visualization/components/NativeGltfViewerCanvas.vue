<template>
  <section
    ref="shellRef"
    class="native-viewer"
    data-testid="native-gltf-viewer"
    :data-viewer-ready="ready"
    :data-camera-position="cameraPosition"
    :aria-busy="loading"
  >
    <div class="native-viewer__toolbar" :aria-label="`${providerLabel}预览工具`">
      <el-tooltip content="主视角 / 重置" placement="bottom">
        <button type="button" aria-label="重置主视角" :disabled="!ready" @click="resetView">
          <el-icon aria-hidden="true"><RefreshRight /></el-icon>
        </button>
      </el-tooltip>
      <el-tooltip :content="autoRotate ? '停止自动旋转' : '自动旋转'" placement="bottom">
        <button
          type="button"
          :aria-label="autoRotate ? '停止自动旋转' : '开始自动旋转'"
          :aria-pressed="autoRotate"
          :disabled="!ready"
          @click="toggleAutoRotate"
        >
          <el-icon aria-hidden="true"><VideoPause v-if="autoRotate" /><VideoPlay v-else /></el-icon>
        </button>
      </el-tooltip>
      <el-tooltip :content="fullscreen ? '退出全屏' : '全屏'" placement="bottom">
        <button type="button" :aria-label="fullscreen ? '退出全屏' : '进入全屏'" @click="toggleFullscreen">
          <el-icon aria-hidden="true"><FullScreen /></el-icon>
        </button>
      </el-tooltip>
    </div>

    <div ref="canvasHostRef" class="native-viewer__canvas" />

    <div v-if="loading" class="native-viewer__state" role="status">
      <strong>准备预览</strong>
      <span>{{ loadingDescription }}</span>
    </div>
    <div v-else-if="errorMessage" class="native-viewer__state is-error" role="alert">
      <strong>预览失败</strong>
      <span>{{ errorMessage }}</span>
      <el-button type="primary" @click="loadModel">重新加载</el-button>
    </div>

    <footer v-if="!publicMode" class="native-viewer__caption">
      <div>
        <strong>{{ fileName }}</strong>
        <span>QUICK_3D · {{ provider }}</span>
      </div>
      <p>{{ viewerBoundary }}</p>
    </footer>
  </section>
</template>

<script setup lang="ts">
import { FullScreen, RefreshRight, VideoPause, VideoPlay } from '@element-plus/icons-vue';
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import * as THREE from 'three';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';

const props = defineProps<{
  accessUrl: string;
  fileName: string;
  provider: 'NATIVE_GLTF' | 'BLENDER';
  publicMode?: boolean;
}>();

const emit = defineEmits<{
  'ready-change': [ready: boolean];
}>();

const shellRef = ref<HTMLElement | null>(null);
const canvasHostRef = ref<HTMLElement | null>(null);
const loading = ref(true);
const ready = ref(false);
const errorMessage = ref('');
const autoRotate = ref(false);
const fullscreen = ref(false);
const cameraPosition = ref('');

let renderer: THREE.WebGLRenderer | null = null;
let scene: THREE.Scene | null = null;
let camera: THREE.PerspectiveCamera | null = null;
let controls: OrbitControls | null = null;
let modelRoot: THREE.Object3D | null = null;
let resizeObserver: ResizeObserver | null = null;
let animationFrame = 0;
let loadSequence = 0;

const reducedMotion = computed(() => window.matchMedia?.('(prefers-reduced-motion: reduce)').matches ?? false);
const providerLabel = computed(() => props.provider === 'BLENDER' ? '快速' : '原生三维');
const viewerBoundary = computed(() => props.provider === 'BLENDER'
  ? '快速预览 / 低精度，仅用于查看几何外形，不提供构件属性、构件树或 BIM 审查结论。'
  : '用于查看几何外形和空间关系，不提供构件属性、构件树或正式工程审查结论。');
const loadingDescription = computed(() => props.publicMode
  ? '正在读取模型资源。'
  : `正在通过平台短时票据读取${props.provider === 'BLENDER' ? '低精度快速模型' : '原生三维模型'}。`);

onMounted(async () => {
  await nextTick();
  initializeScene();
  document.addEventListener('fullscreenchange', handleFullscreenChange);
  await loadModel();
});

watch(() => props.accessUrl, () => {
  void loadModel();
});

onBeforeUnmount(() => {
  loadSequence += 1;
  cancelAnimationFrame(animationFrame);
  document.removeEventListener('fullscreenchange', handleFullscreenChange);
  resizeObserver?.disconnect();
  controls?.dispose();
  disposeObject(modelRoot);
  renderer?.dispose();
  renderer?.domElement.remove();
});

function initializeScene() {
  const host = canvasHostRef.value;
  if (!host || renderer) return;
  scene = new THREE.Scene();
  scene.background = new THREE.Color('#e8eef7');
  camera = new THREE.PerspectiveCamera(42, 1, 0.01, 10_000);
  camera.position.set(3, 2.4, 4);
  renderer = new THREE.WebGLRenderer({ antialias: true, alpha: false, preserveDrawingBuffer: true });
  renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2));
  renderer.outputColorSpace = THREE.SRGBColorSpace;
  renderer.domElement.setAttribute('aria-label', '原生三维模型画布');
  renderer.domElement.setAttribute('role', 'img');
  host.appendChild(renderer.domElement);

  scene.add(new THREE.HemisphereLight(0xffffff, 0x7890aa, 2.2));
  const keyLight = new THREE.DirectionalLight(0xffffff, 2.6);
  keyLight.position.set(5, 8, 6);
  scene.add(keyLight);
  const fillLight = new THREE.DirectionalLight(0xb8d3ff, 1.2);
  fillLight.position.set(-5, 3, -4);
  scene.add(fillLight);

  controls = new OrbitControls(camera, renderer.domElement);
  controls.enableDamping = true;
  controls.dampingFactor = 0.08;
  controls.screenSpacePanning = true;
  controls.minDistance = 0.01;
  controls.maxDistance = 50_000;
  controls.addEventListener('change', updateCameraTelemetry);

  resizeObserver = new ResizeObserver(resizeRenderer);
  resizeObserver.observe(host);
  resizeRenderer();
  animate();
}

async function loadModel() {
  const currentSequence = ++loadSequence;
  loading.value = true;
  ready.value = false;
  errorMessage.value = '';
  emit('ready-change', false);
  if (!renderer) initializeScene();
  if (!props.accessUrl || !scene) {
    showError(props.publicMode ? '预览入口无效。' : '预览入口无效，请返回文件管理重新准备。');
    return;
  }
  try {
    const gltf = await new GLTFLoader().loadAsync(props.accessUrl);
    if (currentSequence !== loadSequence || !scene) return;
    disposeObject(modelRoot);
    if (modelRoot) scene.remove(modelRoot);
    modelRoot = gltf.scene;
    scene.add(modelRoot);
    resetView();
    loading.value = false;
    ready.value = true;
    emit('ready-change', true);
  } catch {
    if (currentSequence !== loadSequence) return;
    showError(props.publicMode
      ? '模型读取失败或分享已失效。'
      : '模型读取失败或短时票据已过期，请返回文件管理重新打开。');
  }
}

function showError(message: string) {
  loading.value = false;
  ready.value = false;
  errorMessage.value = message;
  emit('ready-change', false);
}

function resetView() {
  if (!modelRoot || !camera || !controls) return;
  const box = new THREE.Box3().setFromObject(modelRoot);
  if (box.isEmpty()) return;
  const sphere = box.getBoundingSphere(new THREE.Sphere());
  const radius = Math.max(sphere.radius, 0.1);
  const distance = radius / Math.sin(THREE.MathUtils.degToRad(camera.fov / 2));
  controls.target.copy(sphere.center);
  camera.position.copy(sphere.center).add(new THREE.Vector3(distance * 0.8, distance * 0.55, distance));
  camera.near = Math.max(radius / 100, 0.001);
  camera.far = Math.max(radius * 100, 100);
  camera.updateProjectionMatrix();
  controls.update();
  updateCameraTelemetry();
}

function toggleAutoRotate() {
  autoRotate.value = !autoRotate.value;
}

async function toggleFullscreen() {
  const shell = shellRef.value;
  if (!shell) return;
  if (document.fullscreenElement === shell) {
    await document.exitFullscreen();
    return;
  }
  if (shell.requestFullscreen) await shell.requestFullscreen();
}

function handleFullscreenChange() {
  fullscreen.value = document.fullscreenElement === shellRef.value;
  resizeRenderer();
}

function resizeRenderer() {
  const host = canvasHostRef.value;
  if (!host || !renderer || !camera) return;
  const width = Math.max(host.clientWidth, 1);
  const height = Math.max(host.clientHeight, 1);
  renderer.setSize(width, height, false);
  camera.aspect = width / height;
  camera.updateProjectionMatrix();
}

function animate() {
  animationFrame = requestAnimationFrame(animate);
  if (controls) {
    controls.autoRotate = autoRotate.value && !reducedMotion.value;
    controls.autoRotateSpeed = 1.4;
    controls.update();
  }
  if (renderer && scene && camera) renderer.render(scene, camera);
}

function updateCameraTelemetry() {
  if (!camera) return;
  cameraPosition.value = camera.position.toArray().map((value) => value.toFixed(4)).join(',');
}

function disposeObject(root: THREE.Object3D | null) {
  root?.traverse((object) => {
    const mesh = object as THREE.Mesh;
    mesh.geometry?.dispose?.();
    const materials = Array.isArray(mesh.material) ? mesh.material : mesh.material ? [mesh.material] : [];
    materials.forEach((material) => material.dispose());
  });
}

defineExpose({ loadModel, resetView, toggleFullscreen });
</script>

<style scoped>
.native-viewer {
  background: #e8eef7;
  border: 1px solid var(--zy-line);
  border-radius: var(--zy-radius-base);
  display: grid;
  grid-template-rows: minmax(420px, 1fr) auto;
  min-height: min(720px, calc(100dvh - 190px));
  min-width: 0;
  overflow: hidden;
  position: relative;
}

.native-viewer:fullscreen {
  border: 0;
  border-radius: 0;
  grid-template-rows: minmax(0, 1fr) auto;
  height: 100dvh;
  width: 100%;
}

.native-viewer__canvas {
  min-height: 420px;
  min-width: 0;
  touch-action: none;
}

.native-viewer__canvas :deep(canvas) {
  display: block;
  height: 100%;
  width: 100%;
}

.native-viewer__toolbar {
  display: flex;
  gap: 8px;
  position: absolute;
  right: 12px;
  top: 12px;
  z-index: 20;
}

.native-viewer__toolbar button {
  align-items: center;
  background: #ffffff;
  border: 1px solid #cad5e5;
  border-radius: 6px;
  color: #15325b;
  cursor: pointer;
  display: inline-flex;
  height: 40px;
  justify-content: center;
  width: 40px;
}

.native-viewer__toolbar button:focus-visible {
  outline: 2px solid var(--zy-blue-600);
  outline-offset: 2px;
}

.native-viewer__toolbar button:disabled {
  cursor: not-allowed;
  opacity: 0.48;
}

.native-viewer__state {
  align-items: center;
  background: rgb(232 238 247 / 92%);
  display: flex;
  flex-direction: column;
  gap: 8px;
  inset: 0 0 76px;
  justify-content: center;
  padding: 24px;
  position: absolute;
  text-align: center;
  z-index: 10;
}

.native-viewer__state strong {
  color: var(--zy-ink);
  font-size: var(--zy-fs-xl);
}

.native-viewer__state span,
.native-viewer__caption p {
  color: var(--zy-muted);
  font-size: var(--zy-fs-sm);
}

.native-viewer__state.is-error strong {
  color: var(--el-color-danger);
}

.native-viewer__caption {
  align-items: center;
  background: #ffffff;
  border-top: 1px solid var(--zy-line);
  display: flex;
  gap: 24px;
  justify-content: space-between;
  min-width: 0;
  padding: 12px 16px;
}

.native-viewer__caption div {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.native-viewer__caption strong {
  color: var(--zy-ink);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.native-viewer__caption span {
  color: var(--zy-blue-600);
  font-size: var(--zy-fs-xs);
  font-weight: var(--zy-fw-semi);
}

.native-viewer__caption p {
  margin: 0;
  max-width: 620px;
  text-align: right;
}

@media (max-width: 767px) {
  .native-viewer {
    border: 0;
    border-radius: 0;
    grid-template-rows: minmax(0, 1fr) auto;
    height: 100%;
    min-height: 0;
  }

  .native-viewer__canvas {
    min-height: 0;
  }

  .native-viewer__toolbar {
    right: 12px;
    top: 12px;
  }

  .native-viewer__toolbar button {
    height: 44px;
    width: 44px;
  }

  .native-viewer__caption {
    align-items: flex-start;
    display: grid;
    gap: 6px;
    padding: 10px 12px calc(10px + env(safe-area-inset-bottom));
  }

  .native-viewer__caption p {
    text-align: left;
  }
}
</style>
