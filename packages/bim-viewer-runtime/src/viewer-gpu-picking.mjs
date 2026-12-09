// Public-SDK GPU picking feasibility implementation. Not yet wired into main.js.
export const GPU_PICKING_STATUS = 'PROTOTYPE';

import { decodeGpuItemId } from './viewer-exploded-picking-prototype.mjs';

const vertexShader = `
attribute vec4 id;
varying vec4 vPickId;
#include <clipping_planes_pars_vertex>
void main() {
  vPickId = id / 255.0;
  vec4 mvPosition = modelViewMatrix * vec4(position, 1.0);
  gl_Position = projectionMatrix * mvPosition;
  #include <clipping_planes_vertex>
}`;

const fragmentShader = `
varying vec4 vPickId;
#include <clipping_planes_pars_fragment>
void main() {
  #include <clipping_planes_fragment>
  gl_FragColor = vPickId;
}`;

function idMaterial(three, original) {
  if (original.alphaMap || original.map || original.alphaTest > 0 || original.alphaHash) {
    throw new Error('UNSUPPORTED_PICK_MATERIAL');
  }
  return new three.ShaderMaterial({
    vertexShader, fragmentShader,
    side: original.side,
    visible: original.visible && original.opacity !== 0,
    depthTest: original.depthTest,
    depthWrite: original.depthWrite,
    colorWrite: original.colorWrite,
    polygonOffset: original.polygonOffset,
    polygonOffsetFactor: original.polygonOffsetFactor,
    polygonOffsetUnits: original.polygonOffsetUnits,
    clipping: true,
    clippingPlanes: original.clippingPlanes,
    clipIntersection: original.clipIntersection,
    blending: three.NoBlending,
    transparent: original.transparent,
    toneMapped: false,
    dithering: false,
  });
}

function visibleInTree(object) {
  for (let current = object; current; current = current.parent) {
    if (!current.visible) return false;
  }
  return true;
}

export function createGpuPicker({
  three, renderer, scene, camera, model, canvas, getTransformVersion, onDiagnostic = null,
}) {
  let disposed = false;
  let generation = 0;
  return {
    async pick({ clientX, clientY }) {
      const requestGeneration = ++generation;
      if (disposed) return null;
      const rect = canvas.getBoundingClientRect();
      if (clientX < rect.left || clientX >= rect.left + rect.width
        || clientY < rect.top || clientY >= rect.top + rect.height) return null;
      const version = getTransformVersion();
      const bufferSize = renderer.getDrawingBufferSize(new three.Vector2());
      const pixelX = Math.floor((clientX - rect.left) / rect.width * bufferSize.x);
      const pixelY = Math.floor((clientY - rect.top) / rect.height * bufferSize.y);
      const state = {
        target: renderer.getRenderTarget(),
        cubeFace: renderer.getActiveCubeFace(),
        mipmapLevel: renderer.getActiveMipmapLevel(),
        viewport: renderer.getViewport(new three.Vector4()),
        scissor: renderer.getScissor(new three.Vector4()),
        scissorTest: renderer.getScissorTest(),
        clearColor: renderer.getClearColor(new three.Color()),
        clearAlpha: renderer.getClearAlpha(),
        autoClear: renderer.autoClear,
        background: scene.background,
        view: camera.view ? { ...camera.view } : null,
        aspect: camera.aspect,
        projection: camera.projectionMatrix.clone(),
        inverseProjection: camera.projectionMatrixInverse.clone(),
      };
      const changedMaterials = [];
      const changedVisibility = [];
      const temporaryMaterials = [];
      const modelMeshes = new Set();
      const pixel = new Uint8Array(4);
      let target;
      try {
        target = new three.WebGLRenderTarget(1, 1, {
          format: three.RGBAFormat, type: three.UnsignedByteType,
          minFilter: three.NearestFilter, magFilter: three.NearestFilter,
          depthBuffer: true, stencilBuffer: false, generateMipmaps: false,
        });
        target.texture.colorSpace = three.NoColorSpace;
        model.object.traverse((object) => {
          if (!object.isMesh) return;
          modelMeshes.add(object);
          if (!visibleInTree(object)) return;
          const attribute = object.geometry.getAttribute('id');
          if (!attribute || attribute.itemSize !== 4 || attribute.normalized) {
            throw new Error('UNSUPPORTED_PICK_GEOMETRY');
          }
          const originals = Array.isArray(object.material) ? object.material : [object.material];
          const replacements = originals.map((original) => {
            const material = idMaterial(three, original);
            temporaryMaterials.push(material);
            return material;
          });
          changedMaterials.push([object, object.material]);
          object.material = Array.isArray(object.material) ? replacements : replacements[0];
        });
        scene.traverse((object) => {
          if ((object.isMesh || object.isLine || object.isPoints || object.isSprite)
            && !modelMeshes.has(object)) {
            changedVisibility.push([object, object.visible]);
            object.visible = false;
          }
        });
        scene.background = null;
        camera.setViewOffset(bufferSize.x, bufferSize.y, pixelX, pixelY, 1, 1);
        renderer.setRenderTarget(target);
        renderer.setViewport(0, 0, 1, 1);
        renderer.setScissorTest(false);
        renderer.setClearColor(0x000000, 0);
        renderer.autoClear = false;
        renderer.clear(true, true, true);
        renderer.render(scene, camera);
        renderer.readRenderTargetPixels(target, 0, 0, 1, 1, pixel);
      } finally {
        for (const [object, material] of changedMaterials) object.material = material;
        for (const [object, visible] of changedVisibility) object.visible = visible;
        scene.background = state.background;
        camera.view = state.view;
        camera.aspect = state.aspect;
        camera.projectionMatrix.copy(state.projection);
        camera.projectionMatrixInverse.copy(state.inverseProjection);
        try {
          renderer.setRenderTarget(state.target, state.cubeFace, state.mipmapLevel);
          renderer.setViewport(state.viewport);
          renderer.setScissor(state.scissor);
          renderer.setScissorTest(state.scissorTest);
          renderer.setClearColor(state.clearColor, state.clearAlpha);
          renderer.autoClear = state.autoClear;
        } finally {
          for (const material of temporaryMaterials) material.dispose();
          target?.dispose();
        }
      }
      const itemId = decodeGpuItemId(pixel);
      onDiagnostic?.({ rgba: [...pixel], itemId, version });
      if (itemId === null) return null;
      const [localId] = await model.getLocalIdsFromItemIds([itemId]);
      if (disposed || requestGeneration !== generation || getTransformVersion() !== version) return null;
      if (!Number.isSafeInteger(localId) || localId <= 0) return null;
      const [visible] = await model.getVisible([localId]);
      if (visible !== true || disposed || requestGeneration !== generation
        || getTransformVersion() !== version) return null;
      return { localId, version };
    },
    dispose() { disposed = true; generation += 1; },
  };
}
