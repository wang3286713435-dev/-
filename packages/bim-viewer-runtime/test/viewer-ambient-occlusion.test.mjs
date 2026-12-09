import { strict as assert } from 'node:assert';
import { test } from 'node:test';
import { PerspectiveCamera, Scene } from 'three';
import { createViewerAmbientOcclusion } from '../src/viewer-ambient-occlusion.mjs';

function fixture() {
  const scene = new Scene();
  const camera = new PerspectiveCamera();
  const calls = [];
  let target = null;
  const gl = {
    FRAMEBUFFER: 0x8d40,
    FRAMEBUFFER_COMPLETE: 0x8cd5,
    isContextLost: () => false,
    checkFramebufferStatus: () => gl.FRAMEBUFFER_COMPLETE,
  };
  const renderer = {
    autoClear: true, toneMapping: 0,
    capabilities: { maxTextureSize: 4096, precision: 'highp' },
    debug: { checkShaderErrors: true, onShaderError: null },
    getContext: () => gl, getRenderTarget: () => target,
    setRenderTarget: value => { target = value; },
    render: (scene, camera) => calls.push({ scene, camera, target }),
  };
  const errors = [];
  const effect = createViewerAmbientOcclusion({ renderer, scene, camera, onError: error => errors.push(error) });
  const input = { enabled: true, width: 1200, height: 700 };
  return { scene, camera, renderer, gl, calls, effect, input, errors };
}

test('original scene draws only once into reusable beauty and depth, then AO resolves to the canvas', () => {
  const { scene, camera, renderer, calls, effect, input } = fixture();
  assert.equal(effect.render({ ...input, enabled: false }), false);
  assert.equal(effect.render({ ...input, compatible: false }), false);
  assert.deepEqual(calls, []);

  assert.equal(effect.render(input), true);
  const [beauty, mask, composite] = calls;
  assert.equal(beauty.scene, scene);
  assert.equal(beauty.camera, camera);
  assert.equal(scene.overrideMaterial, null);
  assert.equal(beauty.target.depthTexture.isDepthTexture, true);
  assert.deepEqual([beauty.target.width, beauty.target.height], [1200, 700]);
  assert.deepEqual([mask.target.width, mask.target.height], [600, 350]);
  assert.equal(composite.target, null);
  assert.equal(renderer.getRenderTarget(), null);
  assert.equal(effect.getStatus(), 'active');

  let disposals = 0;
  for (const target of [beauty.target, mask.target]) target.addEventListener('dispose', () => disposals++);
  assert.equal(effect.render(input), true);
  assert.equal(calls[3].target, beauty.target);
  assert.equal(calls[4].target, mask.target);
  assert.equal(disposals, 0);

  assert.equal(effect.render({ ...input, width: 900 }), true);
  assert.equal(disposals, 2);
  assert.deepEqual([calls[6].target.width, calls[7].target.width], [900, 450]);
  effect.dispose();
  assert.equal(effect.render(input), false);
});

test('a failed optional mask disables the effect, restores the canvas target and permits context reset', () => {
  const { scene, renderer, effect, input, errors, calls } = fixture();
  const originalRender = renderer.render;
  renderer.render = (renderedScene, camera) => {
    if (renderedScene !== scene) throw new Error('optional mask failed');
    originalRender(renderedScene, camera);
  };
  assert.equal(effect.render(input), false);
  assert.equal(renderer.getRenderTarget(), null);
  assert.equal(effect.getStatus(), 'failed');
  assert.equal(errors.length, 1);
  assert.equal(effect.render(input), false);
  assert.equal(calls.length, 1);
  assert.equal(errors.length, 1);
  assert.equal(effect.render({ ...input, enabled: false }), false);
  assert.equal(effect.getStatus(), 'bypassed');
  assert.equal(effect.render(input), false);
  assert.equal(effect.getStatus(), 'failed');

  renderer.render = originalRender;
  effect.reset();
  assert.equal(effect.render(input), true);
  assert.equal(effect.getStatus(), 'active');
  effect.dispose();
});

test('low capability, oversized, offscreen and context-loss renders do not allocate effects', () => {
  const { renderer, gl, calls, effect, input } = fixture();
  renderer.capabilities.precision = 'mediump';
  assert.equal(effect.render(input), false);
  renderer.capabilities.precision = 'highp';
  assert.equal(effect.render({ ...input, width: 4000 }), false);
  const pickingTarget = {};
  renderer.setRenderTarget(pickingTarget);
  assert.equal(effect.render(input), false);
  assert.equal(renderer.getRenderTarget(), pickingTarget);
  renderer.setRenderTarget(null);
  gl.isContextLost = () => true;
  assert.equal(effect.render(input), false);
  assert.deepEqual(calls, []);
});

test('link failures in offscreen scene and effect shaders leave normal renderer diagnostics intact', () => {
  for (const failurePass of [1, 2, 3]) {
    const { renderer, effect, input, errors } = fixture();
    const originalErrorHandler = () => {};
    renderer.debug.onShaderError = originalErrorHandler;
    renderer.debug.checkShaderErrors = false;
    let draw = 0;
    renderer.render = () => {
      if (++draw === failurePass) renderer.debug.onShaderError();
    };
    assert.equal(effect.render(input), false);
    assert.equal(draw, failurePass);
    assert.equal(effect.getStatus(), 'failed');
    assert.equal(errors.length, 1);
    assert.equal(renderer.debug.onShaderError, originalErrorHandler);
    assert.equal(renderer.debug.checkShaderErrors, false);
    assert.equal(renderer.getRenderTarget(), null);
  }
});

test('heavy-work suspension releases AO targets once and lazily resumes with the existing screen passes', () => {
  const { calls, effect, input } = fixture();
  assert.equal(effect.render(input), true);
  const [beauty, mask, composite] = calls;
  let disposals = 0;
  for (const { target } of [beauty, mask]) target.addEventListener('dispose', () => disposals++);

  effect.suspend();
  effect.suspend();
  assert.equal(disposals, 2);
  assert.equal(effect.getStatus(), 'bypassed');
  assert.equal(effect.render({ ...input, compatible: false }), false);
  assert.equal(calls.length, 3);

  assert.equal(effect.render(input), true);
  assert.notEqual(calls[3].target, beauty.target);
  assert.notEqual(calls[4].target, mask.target);
  assert.equal(calls[5].scene, composite.scene);
  effect.dispose();
});

test('disabling AO releases its buffers while a transient draw bypass retains them', () => {
  const { calls, effect, input } = fixture();
  assert.equal(effect.render(input), true);
  const [beauty, mask] = calls;
  let disposals = 0;
  for (const { target } of [beauty, mask]) target.addEventListener('dispose', () => disposals++);

  assert.equal(effect.render({ ...input, compatible: false }), false);
  assert.equal(disposals, 0);
  assert.equal(effect.render(input), true);
  assert.equal(calls[3].target, beauty.target);
  assert.equal(effect.render({ ...input, enabled: false }), false);
  assert.equal(disposals, 2);
  effect.dispose();
});

test('an unsupported drawing size releases prior AO targets', () => {
  const { calls, effect, input } = fixture();
  assert.equal(effect.render(input), true);
  const [beauty, mask] = calls;
  let disposals = 0;
  for (const { target } of [beauty, mask]) target.addEventListener('dispose', () => disposals++);

  assert.equal(effect.render({ ...input, width: 4000 }), false);
  assert.equal(effect.getStatus(), 'unsupported');
  assert.equal(disposals, 2);
  assert.equal(calls.length, 3);
  effect.dispose();
});
