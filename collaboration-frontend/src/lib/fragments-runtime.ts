import {
  FragmentsModels,
  RenderedFaces,
  type FragmentsModel
} from '@thatopen/fragments';
import fragmentsWorkerUrl from '@thatopen/fragments/worker?url';
import {
  AmbientLight,
  Color,
  DirectionalLight,
  PerspectiveCamera,
  Scene,
  Spherical,
  Vector2,
  Vector3,
  WebGLRenderer
} from 'three';

import {
  createRuntimeModelId,
  fitCameraToBox,
  normalizeRuntimeExternalId
} from './fragments-runtime-math';

export type RuntimeSelection = {
  localId: number;
  externalId: string | null;
  category: string | null;
};

export class FragmentsRuntime {
  private readonly scene = new Scene();
  private readonly camera = new PerspectiveCamera(42, 1, 0.01, 100_000);
  private readonly target = new Vector3();
  private readonly manager = new FragmentsModels(fragmentsWorkerUrl);
  private readonly renderer: WebGLRenderer;
  private model: FragmentsModel | null = null;
  private modelId = '';
  private frame = 0;
  private disposed = false;

  constructor(private readonly canvas: HTMLCanvasElement) {
    this.renderer = new WebGLRenderer({ canvas, antialias: true, alpha: false });
    this.renderer.setClearColor(new Color('#e9f0f8'), 1);
    this.scene.add(new AmbientLight(0xffffff, 1.55));
    const key = new DirectionalLight(0xffffff, 2.4);
    key.position.set(8, 14, 10);
    this.scene.add(key);
    const fill = new DirectionalLight(0xb9d7ff, 1.1);
    fill.position.set(-8, 5, -5);
    this.scene.add(fill);
  }

  async load(bytes: Uint8Array, signal?: AbortSignal): Promise<void> {
    if (this.disposed || signal?.aborted) throw signal?.reason ?? new Error('模型加载已取消');
    if (this.model) throw new Error('当前 Viewer 已加载模型');
    this.modelId = createRuntimeModelId();
    const abort = () => this.manager.abort(this.modelId);
    signal?.addEventListener('abort', abort, { once: true });
    try {
      const model = await this.manager.load(bytes.slice(), {
        modelId: this.modelId,
        camera: this.camera,
        raw: false
      });
      if (signal?.aborted || this.disposed) {
        this.manager.abort(this.modelId);
        throw signal?.reason ?? new Error('模型加载已取消');
      }
      this.model = model;
      model.useCamera(this.camera);
      this.scene.add(model.object);
      fitCameraToBox(this.camera, this.target, model.box);
      await this.manager.update(true);
      this.startRenderLoop();
    } finally {
      signal?.removeEventListener('abort', abort);
    }
  }

  rotate(deltaX: number, deltaY: number): void {
    this.requireModel();
    const spherical = new Spherical().setFromVector3(
      this.camera.position.clone().sub(this.target)
    );
    spherical.theta -= deltaX * 0.005;
    spherical.phi -= deltaY * 0.005;
    spherical.makeSafe();
    this.camera.position.copy(this.target).add(new Vector3().setFromSpherical(spherical));
    this.lookAtTarget();
    void this.manager.update();
  }

  pan(deltaX: number, deltaY: number): void {
    this.requireModel();
    this.camera.updateMatrixWorld();
    const distance = this.camera.position.distanceTo(this.target);
    const height = Math.max(1, this.canvas.getBoundingClientRect().height);
    const scale = 2 * distance * Math.tan((this.camera.fov * Math.PI) / 360) / height;
    const movement = new Vector3()
      .setFromMatrixColumn(this.camera.matrixWorld, 0)
      .multiplyScalar(-deltaX * scale)
      .add(new Vector3().setFromMatrixColumn(this.camera.matrixWorld, 1).multiplyScalar(deltaY * scale));
    this.camera.position.add(movement);
    this.target.add(movement);
    this.lookAtTarget();
    void this.manager.update();
  }

  zoom(delta: number): void {
    const model = this.requireModel();
    const direction = this.camera.position.clone().sub(this.target);
    const size = model.box.getSize(new Vector3()).length();
    const distance = clamp(
      direction.length() * Math.exp(delta * 0.001),
      Math.max(size * 0.01, 0.05),
      Math.max(size * 80, 100)
    );
    this.camera.position.copy(this.target).add(direction.setLength(distance));
    this.lookAtTarget();
    void this.manager.update();
  }

  reset(): void {
    fitCameraToBox(this.camera, this.target, this.requireModel().box);
    void this.manager.update(true);
  }

  async pick(clientX: number, clientY: number): Promise<RuntimeSelection | null> {
    const model = this.requireModel();
    const hit = await model.raycast({
      camera: this.camera,
      mouse: new Vector2(clientX, clientY),
      dom: this.canvas
    });
    if (!hit) return null;
    const data = (await model.getItems([hit.localId])).get(hit.localId);
    return {
      localId: hit.localId,
      externalId: normalizeRuntimeExternalId(data?.guid),
      category: typeof data?.category === 'string' ? data.category : null
    };
  }

  async focusExternalId(externalId: string): Promise<boolean> {
    const model = this.requireModel();
    const localId = await this.localIdForExternalId(model, externalId);
    if (localId == null) return false;
    const box = await model.getMergedBox([localId]);
    await this.animateCameraToBox(box, 1.8);
    await this.manager.update(true);
    return true;
  }

  async selectExternalId(externalId: string, focus = true): Promise<boolean> {
    const model = this.requireModel();
    const localId = await this.localIdForExternalId(model, externalId);
    if (localId == null) return false;
    await this.selectLocalId(localId, focus);
    return true;
  }

  async selectLocalId(localId: number, focus = false): Promise<void> {
    const model = this.requireModel();
    await model.resetHighlight();
    await model.highlight([localId], {
      color: new Color('#1683ff'),
      renderedFaces: RenderedFaces.TWO,
      opacity: 0.82,
      transparent: true,
      preserveOriginalMaterial: true,
      customId: 'zhuoyu-selection'
    });
    if (focus) {
      const box = await model.getMergedBox([localId]);
      await this.animateCameraToBox(box, 1.8);
    }
    await this.manager.update(true);
  }

  async hideExternalId(externalId: string): Promise<boolean> {
    const model = this.requireModel();
    const localId = await this.localIdForExternalId(model, externalId);
    if (localId == null) return false;
    await model.setVisible([localId], false);
    await model.resetHighlight([localId]);
    await this.manager.update(true);
    return true;
  }

  async isolateExternalId(externalId: string): Promise<boolean> {
    const model = this.requireModel();
    const localId = await this.localIdForExternalId(model, externalId);
    if (localId == null) return false;
    await model.setVisible(undefined, false);
    await model.setVisible([localId], true);
    await this.selectLocalId(localId, true);
    return true;
  }

  async restoreAll(): Promise<void> {
    const model = this.requireModel();
    await model.resetVisible();
    await model.resetHighlight();
    await this.manager.update(true);
  }

  resize(): void {
    if (this.disposed) return;
    const bounds = this.canvas.getBoundingClientRect();
    const width = Math.max(1, bounds.width);
    const height = Math.max(1, bounds.height);
    this.renderer.setPixelRatio(Math.min(2, Math.max(1, window.devicePixelRatio || 1)));
    this.renderer.setSize(width, height, false);
    this.camera.aspect = width / height;
    this.camera.updateProjectionMatrix();
    if (this.model) void this.manager.update(true);
  }

  async dispose(): Promise<void> {
    if (this.disposed) return;
    this.disposed = true;
    if (this.frame) cancelAnimationFrame(this.frame);
    if (this.model) this.scene.remove(this.model.object);
    if (this.modelId) await this.manager.disposeModel(this.modelId);
    await this.manager.dispose();
    this.renderer.dispose();
    this.scene.clear();
    this.model = null;
  }

  private startRenderLoop(): void {
    const render = () => {
      if (this.disposed || !this.model) return;
      this.renderer.render(this.scene, this.camera);
      this.frame = requestAnimationFrame(render);
    };
    this.frame = requestAnimationFrame(render);
  }

  private lookAtTarget(): void {
    this.camera.lookAt(this.target);
    this.camera.updateMatrixWorld();
  }

  private async localIdForExternalId(
    model: FragmentsModel,
    externalId: string
  ): Promise<number | null> {
    const [localId] = await model.getLocalIdsByGuids([externalId]);
    return localId ?? null;
  }

  private animateCameraToBox(box: import('three').Box3, padding: number): Promise<void> {
    const destinationCamera = this.camera.clone();
    const destinationTarget = this.target.clone();
    fitCameraToBox(destinationCamera, destinationTarget, box, padding);
    const startPosition = this.camera.position.clone();
    const startTarget = this.target.clone();
    const startNear = this.camera.near;
    const startFar = this.camera.far;
    const startedAt = performance.now();
    const reduceMotion = typeof globalThis.matchMedia === 'function'
      && globalThis.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const duration = reduceMotion ? 0 : 280;
    return new Promise((resolve) => {
      const step = (now: number) => {
        const progress = duration === 0 ? 1 : Math.min(1, (now - startedAt) / duration);
        const eased = 1 - Math.pow(1 - progress, 3);
        this.camera.position.lerpVectors(startPosition, destinationCamera.position, eased);
        this.target.lerpVectors(startTarget, destinationTarget, eased);
        this.camera.near = startNear + (destinationCamera.near - startNear) * eased;
        this.camera.far = startFar + (destinationCamera.far - startFar) * eased;
        this.camera.updateProjectionMatrix();
        this.lookAtTarget();
        if (progress < 1 && !this.disposed) requestAnimationFrame(step);
        else resolve();
      };
      requestAnimationFrame(step);
    });
  }

  private requireModel(): FragmentsModel {
    if (this.disposed || !this.model) throw new Error('模型尚未加载完成');
    return this.model;
  }
}

function clamp(value: number, minimum: number, maximum: number): number {
  return Math.min(maximum, Math.max(minimum, value));
}
