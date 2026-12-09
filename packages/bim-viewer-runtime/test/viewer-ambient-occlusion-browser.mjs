import {
  BoxGeometry, Color, Mesh, MeshBasicMaterial, PerspectiveCamera, Plane, PlaneGeometry,
  Raycaster, Scene, Vector2, Vector3, WebGLRenderer,
} from 'three';
import { createViewerAmbientOcclusion } from '/modules/viewer-ambient-occlusion.mjs';
import { createViewerInteractiveDpr } from '/modules/viewer-interactive-dpr.mjs';
import { captureViewerReviewImage } from '/modules/viewer-review-capture.mjs';
import { pickViewerSurface } from '/modules/viewer-surface-pick.mjs';

const width = 640;
const height = 400;
const canvas = document.querySelector('canvas');
const container = document.querySelector('main');

function require(condition, message) {
  if (!condition) throw new Error(message);
}

function diff(first, second, [x = 0, y = 0, w = width, h = height] = []) {
  require(first.length === second.length, 'Frame sizes changed unexpectedly');
  let changed = 0;
  let darker = 0;
  for (let row = y; row < y + h; row++) {
    const rowStart = (height - row - 1) * width * 4;
    for (let column = x; column < x + w; column++) {
      const index = rowStart + column * 4;
      const d = first[index] - second[index] + first[index + 1] - second[index + 1]
        + first[index + 2] - second[index + 2];
      if (Math.abs(d) > 9) changed++;
      if (d > 9) darker++;
    }
  }
  return { pixels: w * h, changed, darker };
}

function toDataURL(blob) {
  return new Promise((resolve, reject) => {
    const fileReader = new FileReader();
    fileReader.onerror = reject;
    fileReader.onload = () => resolve(fileReader.result);
    fileReader.readAsDataURL(blob);
  });
}

async function screenshot(renderer, scene, render) {
  const size = [canvas.width, canvas.height];
  const image = await captureViewerReviewImage({ canvas, container, scene, render });
  const bitmap = await createImageBitmap(image);
  const copy = document.createElement('canvas');
  copy.width = bitmap.width;
  copy.height = bitmap.height;
  const ctx = copy.getContext('2d');
  ctx.drawImage(bitmap, 0, 0);
  const label = Array.from(ctx.getImageData(Math.floor(53 * size[0] / width), Math.floor(27 * size[1] / height), 1, 1).data);
  bitmap.close();
  require(label.slice(0, 3).every(value => value >= 244), 'Measurement label moved outside its CSS anchor');
  require(renderer.getRenderTarget() === null, 'Screenshot did not restore the default target');
  return { size, labelPixel: label, png: await toDataURL(image) };
}

async function run() {
  const renderer = new WebGLRenderer({ canvas, antialias: false, alpha: false, stencil: true });
  renderer.setSize(width, height);
  renderer.localClippingEnabled = true;
  const gl = renderer.getContext();
  const debugInfo = gl.getExtension('WEBGL_debug_renderer_info');
  const graphics = gl.getParameter(debugInfo?.UNMASKED_RENDERER_WEBGL ?? gl.RENDERER);
  const scene = new Scene();
  scene.background = new Color('#b9d0e0');
  const camera = new PerspectiveCamera(42, width / height, 0.08, 40);
  camera.position.set(3.3, 2.7, 5.2);
  camera.lookAt(0, 0.45, 0);
  camera.updateMatrixWorld();

  const floor = new Mesh(new PlaneGeometry(9, 8), new MeshBasicMaterial({ color: '#d6dce0' }));
  floor.rotation.x = -Math.PI / 2;
  floor.userData.localId = 1;
  const wall = new Mesh(new BoxGeometry(4, 2.2, 0.2), new MeshBasicMaterial({ color: '#b1bec7' }));
  wall.position.set(0, 1.1, -0.72);
  wall.userData.localId = 2;
  const column = new Mesh(new BoxGeometry(0.9, 1.5, 0.85), new MeshBasicMaterial({ color: '#96a9b7' }));
  column.position.set(-0.45, 0.75, 0.18);
  column.userData.localId = 3;
  const meshes = [floor, wall, column];
  scene.add(...meshes);
  scene.updateMatrixWorld(true);

  const faults = [];
  const effects = createViewerAmbientOcclusion({ renderer, scene, camera, onError: error => faults.push(error.message) });
  let onIdleRestored;
  const resolution = createViewerInteractiveDpr({
    setRatio: ratio => renderer.setPixelRatio(ratio),
    onMotionChange: moving => { if (!moving) onIdleRestored?.(); },
  });
  resolution.setBaseRatio(1);
  const draw = (enabled, compatible = true) => {
    const usedEffect = effects.render({ enabled: enabled && !resolution.isMoving(), compatible,
      width: canvas.width, height: canvas.height });
    if (!usedEffect) renderer.render(scene, camera);
    return usedEffect;
  };
  const pixels = () => {
    const values = new Uint8Array(canvas.width * canvas.height * 4);
    gl.readPixels(0, 0, canvas.width, canvas.height, gl.RGBA, gl.UNSIGNED_BYTE, values);
    return values;
  };

  try {
    require(!draw(false), 'AO off must draw directly');
    const normal = pixels();
    require(draw(true), faults[0] ?? 'AO must run on eligible idle frames');
    const shaded = pixels();
    const pixelDiff = diff(normal, shaded);
    const flatWallDiff = diff(normal, shaded, [380, 90, 100, 65]);
    const flatFloorDiff = diff(normal, shaded, [45, 300, 550, 75]);
    const contactDiff = diff(normal, shaded, [220, 211, 282, 57]);
    const appearanceError = contactDiff.darker <= 20 ? 'Contact shader did not darken the base of the wall or column'
      : flatWallDiff.changed > 5 || flatFloorDiff.changed > 5 ? 'Contact shader introduced banding across the wall or floor interior' : null;
    const snapshots = {
      direct: await screenshot(renderer, scene, () => draw(false)),
      ambient: await screenshot(renderer, scene, () => draw(true)),
    };

    renderer.clippingPlanes = [new Plane(new Vector3(-1, 0, 0), 0.1)];
    draw(false);
    const clipped = pixels();
    require(!draw(true), 'Clipping must select the direct render path');
    const clippingDiff = diff(clipped, pixels());
    require(clippingDiff.changed === 0 && diff(normal, clipped).changed > 100, 'Clipping bypass changed the actual cut');
    renderer.clippingPlanes = [];

    column.material.transparent = true;
    column.material.opacity = 0.35;
    column.material.depthWrite = false;
    draw(false);
    const transparent = pixels();
    require(!draw(true, false), 'Transparency must select the direct render path');
    const opacityDiff = diff(transparent, pixels());
    require(opacityDiff.changed === 0 && diff(normal, transparent).changed > 100, 'Opacity bypass changed the actual translucency');
    column.material.transparent = false;
    column.material.opacity = 1;
    column.material.depthWrite = true;

    // Exercise the Viewer CSS-to-world surface picker with a tiny Three raycast
    // adapter. This isolates canvas invariance from Fragments streaming.
    const target = new Vector3(-0.45, 0.76, 0.605).project(camera);
    const box = canvas.getBoundingClientRect();
    const clientX = box.left + (target.x + 1) * box.width / 2;
    const clientY = box.top + (1 - target.y) * box.height / 2;
    const raycaster = new Raycaster();
    const model = {
      raycast({ camera, mouse, dom }) {
        const rect = dom.getBoundingClientRect();
        raycaster.setFromCamera(new Vector2((mouse.x - rect.left) / rect.width * 2 - 1,
          1 - (mouse.y - rect.top) / rect.height * 2), camera);
        const hit = raycaster.intersectObjects(meshes)[0];
        return hit && { point: hit.point, localId: hit.object.userData.localId, representationClass: 1 };
      },
    };
    const samplePick = () => pickViewerSurface({ model, camera, canvas, clientX, clientY });
    draw(true);
    const idleSelection = await samplePick();
    require(idleSelection?.localId === 3, 'Fixture pointer did not select the column');
    const idlePixels = canvas.width * canvas.height;
    const restored = new Promise(resolve => { onIdleRestored = resolve; });
    resolution.markMotion();
    const movingPixels = canvas.width * canvas.height;
    require(movingPixels < idlePixels && !draw(true), 'Interaction did not reduce pixels and bypass AO');
    const movingBox = canvas.getBoundingClientRect();
    require(movingBox.width === box.width && movingBox.height === box.height, 'DPR changed the CSS picking viewport');
    const movingSelection = await samplePick();
    require(JSON.stringify(idleSelection) === JSON.stringify(movingSelection), 'DPR changed the CSS pick');
    snapshots.interactive = await screenshot(renderer, scene, () => draw(true));
    await restored;
    require(canvas.width * canvas.height === idlePixels && draw(true), 'Stable DPR and AO did not recover');
    require(gl.getError() === gl.NO_ERROR, 'WebGL error after optional passes or screenshot');
    return {
      status: appearanceError ? 'FAIL' : 'PASS', error: appearanceError, graphics, pixelDiff,
      flatWallDiff, flatFloorDiff, contactDiff, clippingDiff, opacityDiff,
      pick: idleSelection, idlePixels, movingPixels,
      cssViewport: [box.width, box.height], snapshots,
    };
  } finally {
    resolution.dispose();
    effects.dispose();
    for (const mesh of meshes) { mesh.geometry.dispose(); mesh.material.dispose(); }
    renderer.dispose();
    renderer.forceContextLoss();
  }
}

run().then(result => { window.viewerFixtureResult = result; }, error => {
  window.viewerFixtureResult = { status: 'FAIL', error: error?.message ?? String(error) };
});
