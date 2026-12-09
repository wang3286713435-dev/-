import {
  BufferGeometry, Camera, DepthTexture, Float32BufferAttribute, Matrix4, Mesh,
  NoBlending, NoToneMapping, Scene, ShaderMaterial, Vector2, WebGLRenderTarget,
} from 'three';

const MAX_DRAWING_PIXELS = 2_400_000;

const vertexShader = /* glsl */ `
  varying vec2 screenUV;
  void main() {
    screenUV = uv;
    gl_Position = vec4(position.xy, 0.0, 1.0);
  }
`;

const contactShader = /* glsl */ `
  varying vec2 screenUV;
  uniform sampler2D sceneDepth;
  uniform mat4 inverseProjection;
  uniform vec2 bufferSize;

  vec3 viewPosition(ivec2 pixel, float depth) {
    // Nearest depth describes a specific drawing-buffer pixel, even when the
    // half-size mask sample lies between two of those pixels.
    vec2 uv = (vec2(pixel) + 0.5) / bufferSize;
    vec4 p = inverseProjection * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return p.xyz / p.w;
  }

  vec3 positionAt(ivec2 pixel) {
    ivec2 clamped = clamp(pixel, ivec2(0), ivec2(bufferSize) - 1);
    return viewPosition(clamped, texelFetch(sceneDepth, clamped, 0).r);
  }

  float contribution(ivec2 pixel, vec3 center, vec3 normal, float radius) {
    if (any(lessThan(pixel, ivec2(0))) || any(greaterThanEqual(pixel, ivec2(bufferSize)))) return 0.0;
    float depth = texelFetch(sceneDepth, pixel, 0).r;
    if (depth >= 1.0) return 0.0;
    vec3 offset = viewPosition(pixel, depth) - center;
    float span = length(offset);
    if (span > radius || span < radius * 0.006) return 0.0;
    float rise = max(0.0, dot(normal, offset) / span - 0.035);
    return rise * (1.0 - smoothstep(radius * 0.14, radius, span));
  }

  void main() {
    ivec2 pixel = clamp(ivec2(screenUV * bufferSize), ivec2(0), ivec2(bufferSize) - 1);
    float depth = texelFetch(sceneDepth, pixel, 0).r;
    if (depth >= 1.0) { gl_FragColor = vec4(1.0); return; }
    vec3 center = viewPosition(pixel, depth);
    ivec2 dx = ivec2(1, 0);
    ivec2 dy = ivec2(0, 1);
    vec3 right = positionAt(pixel + dx) - center;
    vec3 left = center - positionAt(pixel - dx);
    vec3 above = positionAt(pixel + dy) - center;
    vec3 below = center - positionAt(pixel - dy);
    // Use the slope nearest this surface on either side of a depth edge.
    vec3 plane = cross(abs(left.z) < abs(right.z) ? left : right,
                       abs(below.z) < abs(above.z) ? below : above);
    float normalLength = length(plane);
    if (normalLength < 1e-12) { gl_FragColor = vec4(1.0); return; }
    vec3 normal = plane / normalLength;
    if (normal.z < 0.0) normal = -normal;

    float radius = max(0.001, abs(center.z) * 0.035);
    int spread = int(round(clamp(bufferSize.y * 0.009, 4.0, 10.0)));
    int diagonal = int(round(float(spread) * 1.2));
    float occlusion =
        contribution(pixel + ivec2( spread, 0), center, normal, radius)
      + contribution(pixel + ivec2(-spread, 0), center, normal, radius)
      + contribution(pixel + ivec2(0,  spread), center, normal, radius)
      + contribution(pixel + ivec2(0, -spread), center, normal, radius)
      + contribution(pixel + ivec2( diagonal,  diagonal), center, normal, radius)
      + contribution(pixel + ivec2(-diagonal,  diagonal), center, normal, radius)
      + contribution(pixel + ivec2(-diagonal, -diagonal), center, normal, radius)
      + contribution(pixel + ivec2( diagonal, -diagonal), center, normal, radius);
    float lighting = 1.0 - min(occlusion * 0.18, 0.30);
    gl_FragColor = vec4(vec3(lighting), 1.0);
  }
`;

const compositeShader = /* glsl */ `
  varying vec2 screenUV;
  uniform sampler2D sceneColor;
  uniform sampler2D sceneDepth;
  uniform sampler2D contactMask;
  void main() {
    vec4 color = texture2D(sceneColor, screenUV);
    if (texture2D(sceneDepth, screenUV).r < 1.0) color.rgb *= texture2D(contactMask, screenUV).r;
    gl_FragColor = color;
    #include <colorspace_fragment>
  }
`;

function passMaterial(fragmentShader, uniforms) {
  return new ShaderMaterial({
    uniforms, vertexShader, fragmentShader,
    depthTest: false, depthWrite: false, blending: NoBlending, toneMapped: false,
  });
}

function createScreenPasses() {
  const geometry = new BufferGeometry();
  geometry.setAttribute('position', new Float32BufferAttribute([-1,-1,0, 3,-1,0, -1,3,0], 3));
  geometry.setAttribute('uv', new Float32BufferAttribute([0,0, 2,0, 0,2], 2));
  const contact = passMaterial(contactShader, {
    sceneDepth: { value: null }, inverseProjection: { value: new Matrix4() }, bufferSize: { value: new Vector2() },
  });
  const composite = passMaterial(compositeShader, {
    sceneColor: { value: null }, sceneDepth: { value: null }, contactMask: { value: null },
  });
  const mesh = new Mesh(geometry, contact);
  mesh.frustumCulled = false;
  const scene = new Scene();
  scene.add(mesh);
  return { scene, mesh, geometry, camera: new Camera(), contact, composite };
}

/** A single scene draw with its original materials, plus two screen passes. */
export function createViewerAmbientOcclusion({ renderer, scene, camera, onError = () => {} } = {}) {
  let screen = null;
  let buffers = null;
  let status = 'idle';
  let failed = false;
  let disposed = false;

  function releaseBuffers() {
    if (!buffers) return;
    buffers.beauty.dispose();
    buffers.mask.dispose();
    buffers = null;
    screen.contact.uniforms.sceneDepth.value = null;
    screen.composite.uniforms.sceneColor.value = null;
    screen.composite.uniforms.sceneDepth.value = null;
    screen.composite.uniforms.contactMask.value = null;
  }

  // Keep the screen passes and any shader failure while releasing the larger
  // render targets. The host bypasses the effect until heavy work is complete.
  function suspend() {
    if (disposed) return;
    releaseBuffers();
    status = failed ? 'failed' : 'bypassed';
  }

  function reset() {
    releaseBuffers();
    if (screen) {
      screen.geometry.dispose();
      screen.contact.dispose();
      screen.composite.dispose();
      screen = null;
    }
    failed = false;
    status = 'idle';
  }

  function render({ enabled = false, compatible = true, width, height } = {}) {
    if (disposed) return false;
    const drawingToCanvas = renderer.getRenderTarget() === null;
    if (!enabled || !compatible || !drawingToCanvas || renderer.getScissorTest?.()
      || renderer.clippingPlanes?.length || renderer.autoClear === false || renderer.xr?.isPresenting) {
      if (!enabled && drawingToCanvas) releaseBuffers();
      status = 'bypassed';
      return false;
    }
    if (failed) {
      status = 'failed';
      return false;
    }
    const gl = renderer.getContext();
    const capabilities = renderer.capabilities;
    if (gl.isContextLost() || capabilities.precision !== 'highp'
      || capabilities.logarithmicDepthBuffer || capabilities.reversedDepthBuffer
      || renderer.toneMapping !== NoToneMapping || !camera.isPerspectiveCamera
      || !Number.isInteger(width) || !Number.isInteger(height) || width < 2 || height < 2
      || width * height > MAX_DRAWING_PIXELS
      || Math.max(width, height) > capabilities.maxTextureSize) {
      releaseBuffers();
      status = 'unsupported';
      return false;
    }

    const debugging = renderer.debug;
    const originalOnShaderError = debugging?.onShaderError;
    const originalShaderChecks = debugging?.checkShaderErrors;
    let error = null;
    let pass = 'offscreen scene';
    try {
      screen ??= createScreenPasses();
      const resize = !buffers || buffers.beauty.width !== width || buffers.beauty.height !== height;
      if (resize) {
        releaseBuffers();
        const depth = new DepthTexture(width, height);
        buffers = {
          beauty: new WebGLRenderTarget(width, height, { depthTexture: depth }),
          mask: new WebGLRenderTarget(Math.ceil(width / 2), Math.ceil(height / 2), { depthBuffer: false }),
        };
        screen.contact.uniforms.sceneDepth.value = depth;
        screen.contact.uniforms.bufferSize.value.set(width, height);
        screen.composite.uniforms.sceneDepth.value = depth;
        screen.composite.uniforms.sceneColor.value = buffers.beauty.texture;
        screen.composite.uniforms.contactMask.value = buffers.mask.texture;
      }
      screen.contact.uniforms.inverseProjection.value.copy(camera.projectionMatrixInverse);

      renderer.setRenderTarget(buffers.beauty);
      if (resize && gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) {
        throw new Error('Depth render target unavailable');
      }
      if (debugging) {
        debugging.checkShaderErrors = true;
        debugging.onShaderError = () => { error = new Error(`Contact shadow shader unavailable for ${pass}`); };
      }
      renderer.render(scene, camera);
      if (error) throw error;
      pass = 'contact mask';
      renderer.setRenderTarget(buffers.mask);
      if (resize && gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) {
        throw new Error('Contact shadow mask unavailable');
      }
      screen.mesh.material = screen.contact;
      renderer.render(screen.scene, screen.camera);
      if (error) throw error;
      pass = 'canvas composite';
      renderer.setRenderTarget(null);
      screen.mesh.material = screen.composite;
      renderer.render(screen.scene, screen.camera);
      if (error) throw error;
    } catch (cause) {
      error = cause;
    } finally {
      if (debugging) {
        debugging.onShaderError = originalOnShaderError;
        debugging.checkShaderErrors = originalShaderChecks;
      }
      try {
        if (renderer.getRenderTarget() !== null) renderer.setRenderTarget(null);
      } catch (cause) {
        error ??= cause;
      }
    }
    if (error) {
      reset();
      failed = true;
      status = 'failed';
      try { onError(error); } catch { /* Keep the direct-draw fallback available. */ }
      return false;
    }
    status = 'active';
    return true;
  }

  return Object.freeze({
    render, suspend, reset, getStatus: () => status,
    dispose() {
      if (disposed) return;
      disposed = true;
      reset();
    },
  });
}
