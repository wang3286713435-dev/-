// GPU displayed-vertex bounds probe. No source-model mutation or CPU copy.
export const DISPLAYED_BOUNDS_STATUS = 'PROTOTYPE';

export function supportsGpuDisplayedBounds(renderer) {
  return renderer.extensions.has('EXT_color_buffer_float')
    && renderer.extensions.has('EXT_float_blend');
}

export function validateGpuBoundsPixels(minimum, maximum) {
  const valid = [minimum, maximum].every((pixel) =>
    pixel.length === 4 && [...pixel].every(Number.isFinite)
      && Math.abs(pixel[3] - 1) < 1e-5
      && [...pixel].slice(0, 3).every((value) => value >= -1e-5 && value <= 1 + 1e-5));
  if (!valid || [0, 1, 2].some((axis) => minimum[axis] > maximum[axis] + 1e-5)) {
    throw new Error('INVALID_GPU_BOUNDS_RESULT');
  }
}

export function intersectVisibleDrawRanges({
  chunk, groups, drawRange, indexCount, materials,
}) {
  const ranges = [];
  const effectiveGroups = groups.length > 0 ? groups : [{
    start: 0, count: indexCount, materialIndex: 0,
  }];
  for (let index = 0; index < chunk.position.length; index += 1) {
    const chunkStart = chunk.position[index];
    const chunkEnd = chunkStart + chunk.size[index];
    for (const group of effectiveGroups) {
      const material = materials[group.materialIndex];
      if (!material || !material.visible || material.opacity === 0) continue;
      const start = Math.max(0, chunkStart, group.start, drawRange.start);
      const end = Math.min(indexCount, chunkEnd, group.start + group.count,
        drawRange.start + drawRange.count);
      if (end > start) ranges.push({ start, count: end - start });
    }
  }
  return ranges;
}

function visibleInTree(object) {
  for (let current = object; current; current = current.parent) {
    if (!current.visible) return false;
  }
  return true;
}

const vertexShader = `
uniform vec3 boundsOrigin;
uniform vec3 boundsSpan;
varying vec3 vCoordinate;
void main() {
  vec3 world = (modelMatrix * vec4(position, 1.0)).xyz;
  vCoordinate = (world - boundsOrigin) / boundsSpan;
  gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
  gl_PointSize = 1.0;
}`;
const fragmentShader = `
varying vec3 vCoordinate;
void main() { gl_FragColor = vec4(vCoordinate, 1.0); }
`;

export function createDisplayedBoundsReader({ three, renderer, model, getTransformVersion }) {
  let disposed = false;
  let generation = 0;
  return {
    async read(localIds) {
      const request = ++generation;
      if (disposed) return null;
      if (!supportsGpuDisplayedBounds(renderer)) throw new Error('UNSUPPORTED_FLOAT_BOUNDS');
      const version = getTransformVersion();
      // Native draw groups may still reflect the preceding asynchronous view
      // update. User visibility is authoritative even while those groups lag.
      const visibility = await model.getVisible(localIds);
      if (disposed || request !== generation || version !== getTransformVersion()) return null;
      const visibleIds = localIds.filter((_id, index) => visibility[index] === true);
      if (visibleIds.length === 0) return null;
      const chunks = await model.getItemDrawChunks(visibleIds);
      if (disposed || request !== generation || version !== getTransformVersion()) return null;
      model.object.updateMatrixWorld(true);
      const normalization = new three.Box3();
      const selected = [];
      const selectedByMesh = new Map();
      for (const chunk of chunks) {
        const mesh = model.tiles.get(chunk.tileId);
        if (!mesh || !visibleInTree(mesh)) continue;
        if (!mesh.geometry.boundingBox || !mesh.geometry.index) throw new Error('UNSUPPORTED_BOUNDS_GEOMETRY');
        const materials = Array.isArray(mesh.material) ? mesh.material : [mesh.material];
        const ranges = intersectVisibleDrawRanges({
          chunk, groups: mesh.geometry.groups, drawRange: mesh.geometry.drawRange,
          indexCount: mesh.geometry.index.count, materials,
        });
        if (ranges.length === 0) continue;
        normalization.union(mesh.geometry.boundingBox.clone().applyMatrix4(mesh.matrixWorld));
        if (selectedByMesh.has(mesh)) selectedByMesh.get(mesh).ranges.push(...ranges);
        else {
          const selection = { mesh, ranges };
          selectedByMesh.set(mesh, selection);
          selected.push(selection);
        }
      }
      if (selected.length === 0 || normalization.isEmpty()) return null;
      const origin = normalization.min.clone();
      const span = normalization.getSize(new three.Vector3());
      const floor = Math.max(span.length() * 1e-7, Number.EPSILON
        * Math.max(1, ...origin.toArray().map(Math.abs)) * 32);
      span.set(Math.max(span.x, floor), Math.max(span.y, floor), Math.max(span.z, floor));
      const scene = new three.Scene();
      const camera = new three.Camera();
      const geometryState = new Map();
      const state = {
        target: renderer.getRenderTarget(),
        cubeFace: renderer.getActiveCubeFace?.() ?? 0,
        mipmapLevel: renderer.getActiveMipmapLevel?.() ?? 0,
        viewport: renderer.getViewport(new three.Vector4()),
        scissor: renderer.getScissor(new three.Vector4()),
        scissorTest: renderer.getScissorTest(),
        color: renderer.getClearColor(new three.Color()), alpha: renderer.getClearAlpha(),
        autoClear: renderer.autoClear,
      };
      const minimum = new Float32Array(4).fill(NaN);
      const maximum = new Float32Array(4).fill(NaN);
      let target;
      let material;
      try {
        target = new three.WebGLRenderTarget(1, 1, {
          format: three.RGBAFormat, type: three.FloatType,
          minFilter: three.NearestFilter, magFilter: three.NearestFilter,
          depthBuffer: false, stencilBuffer: false, generateMipmaps: false,
        });
        target.texture.internalFormat = 'RGBA32F';
        target.texture.colorSpace = three.NoColorSpace;
        material = new three.ShaderMaterial({
          vertexShader, fragmentShader,
          uniforms: { boundsOrigin: { value: origin }, boundsSpan: { value: span } },
          depthTest: false, depthWrite: false, blending: three.CustomBlending,
          blendSrc: three.OneFactor, blendDst: three.OneFactor,
          blendEquation: three.MinEquation, toneMapped: false, dithering: false,
        });
        for (const { mesh, ranges } of selected) {
          const geometry = mesh.geometry;
          if (geometryState.has(geometry)) throw new Error('SHARED_GEOMETRY_RANGE_AMBIGUOUS');
          geometryState.set(geometry, {
            groups: geometry.groups.map((group) => ({ ...group })),
            drawRange: { ...geometry.drawRange },
          });
          // Shared BufferGeometry is temporarily narrowed. Its attributes and
          // index are neither copied nor disposed, including on setup errors.
          geometry.clearGroups();
          geometry.setDrawRange(0, geometry.index.count);
          for (const range of ranges) geometry.addGroup(range.start, range.count, 0);
          const points = new three.Points(geometry, [material]);
          points.matrixAutoUpdate = false;
          points.matrix.copy(mesh.matrixWorld);
          points.frustumCulled = false;
          scene.add(points);
        }
        renderer.setRenderTarget(target);
        renderer.setViewport(0, 0, 1, 1);
        renderer.setScissorTest(false);
        renderer.autoClear = false;
        renderer.setClearColor(new three.Color().setRGB(1, 1, 1), 1);
        renderer.clear(true, false, false);
        renderer.render(scene, camera);
        renderer.readRenderTargetPixels(target, 0, 0, 1, 1, minimum);
        material.blendEquation = three.MaxEquation;
        material.needsUpdate = true;
        renderer.setClearColor(0x000000, 0);
        renderer.clear(true, false, false);
        renderer.render(scene, camera);
        renderer.readRenderTargetPixels(target, 0, 0, 1, 1, maximum);
      } finally {
        for (const [geometry, saved] of geometryState) {
          geometry.clearGroups();
          for (const group of saved.groups) geometry.addGroup(group.start, group.count, group.materialIndex);
          geometry.setDrawRange(saved.drawRange.start, saved.drawRange.count);
        }
        try {
          renderer.setRenderTarget(state.target, state.cubeFace, state.mipmapLevel);
          renderer.setViewport(state.viewport);
          renderer.setScissor(state.scissor);
          renderer.setScissorTest(state.scissorTest);
          renderer.setClearColor(state.color, state.alpha);
          renderer.autoClear = state.autoClear;
        } finally {
          material?.dispose(); target?.dispose(); scene.clear();
        }
      }
      if (disposed || request !== generation || version !== getTransformVersion()) return null;
      validateGpuBoundsPixels(minimum, maximum);
      const min = origin.toArray().map((value, axis) => value + minimum[axis] * span.getComponent(axis));
      const max = origin.toArray().map((value, axis) => value + maximum[axis] * span.getComponent(axis));
      if (![...min, ...max].every(Number.isFinite) || min.some((value, axis) => value > max[axis])) {
        throw new Error('INVALID_GPU_BOUNDS_RESULT');
      }
      return { bounds: { min, max }, version };
    },
    dispose() { disposed = true; generation += 1; },
  };
}
