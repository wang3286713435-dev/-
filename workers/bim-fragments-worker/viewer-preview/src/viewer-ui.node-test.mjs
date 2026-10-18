import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';

const html = await readFile(new URL('../index.html', import.meta.url), 'utf8');
const css = await readFile(new URL('./style.css', import.meta.url), 'utf8');
const main = await readFile(new URL('./main.js', import.meta.url), 'utf8');

test('exposes an accessible category-color control panel', () => {
  assert.match(html, /id="colors-toggle"/);
  assert.match(html, /aria-controls="color-panel"/);
  assert.match(html, /id="color-panel"/);
  assert.match(html, /id="color-list"/);
  assert.match(html, /id="reset-colors"/);
  assert.match(html, /id="close-colors"/);
});

test('exposes an editable selection highlight with its own reset control', () => {
  assert.match(html, /id="selection-color"/);
  assert.match(html, /aria-label="修改选中高亮颜色"/);
  assert.match(html, /id="selection-color-value"/);
  assert.match(html, /id="reset-selection-color"/);
  assert.match(html, />选中高亮</);
});

test('keeps color controls touchable, responsive, and reduced-motion safe', () => {
  assert.match(css, /\.color-input[\s\S]*?width:\s*44px/);
  assert.match(css, /\.color-input[\s\S]*?height:\s*44px/);
  assert.match(css, /@media \(max-width:\s*700px\)[\s\S]*?\.color-panel/);
  assert.match(css, /@media \(prefers-reduced-motion:\s*reduce\)/);
});

test('uses native semantic selection and ignores stale picks', () => {
  assert.match(main, /NativeSelectionController/);
  assert.match(main, /buildSemanticComponentIndex/);
  assert.match(main, /resolveSemanticSelection/);
  assert.match(main, /createLatestSelectionGuard/);
  assert.match(main, /selectionGuard\.run/);
  assert.doesNotMatch(main, /SelectionOverlayController/);
  assert.doesNotMatch(main, /getItemDrawChunks/);
});

test('loads the component index without making it a geometry-load blocker', () => {
  assert.match(main, /fetch\('\/assets\/component-index\.json'\)/);
  assert.match(main, /componentIndexResponse/);
  assert.match(main, /semanticSelection/);
  assert.match(main, /semanticComponentCount/);
  assert.match(main, /catch\(\(\) => null\)/);
});

test('applies hide and restore actions to the complete semantic component', () => {
  assert.match(main, /selectedComponent/);
  assert.match(main, /setVisible\(hiddenSelection\.localIds, false\)/);
  assert.match(main, /selectionController\?\.clear\(\)/);
  assert.doesNotMatch(main, /setVisible\(\[hiddenId\], false\)/);
});

test('explodes only native model meshes without any selection overlay branch', () => {
  assert.match(main, /if \(!child\.isMesh\) return/);
  assert.match(main, /child\.getWorldPosition\(new THREE\.Vector3\(\)\)/);
  assert.match(main, /child\.updateMatrix\(\)/);
  assert.match(main, /model\.object\.updateMatrixWorld\(true\)/);
  assert.doesNotMatch(main, /child\.geometry\.computeBoundingBox\(\)/);
  assert.doesNotMatch(main, /zhuoyuSelectionOverlay/);
  assert.doesNotMatch(main, /getItemDrawChunks/);
});

test('enables the linear explosion control only after the model is ready', () => {
  assert.match(html, /id="explode"[^>]*disabled/);
  assert.match(html, /id="explode-value">0%</);
  assert.match(main, /explodeSlider\.disabled = false/);
  assert.match(main, /dataset\.explosionPercent = String/);
  assert.match(main, /const duration = 420/);
});

test('uses deployment-neutral READY artifact wording', () => {
  assert.match(html, /READY 产物验收/);
  assert.match(html, /数据来源与发布状态由平台运行环境决定/);
  assert.doesNotMatch(html, /未写入正式 DataHub/);
  assert.doesNotMatch(html, /待平台适配/);
});

test('builds and applies the color index from the loaded fragment model', () => {
  assert.match(main, /getCategories\(\)/);
  assert.match(main, /getItemsOfCategories/);
  assert.match(main, /getItemsIdsWithGeometry\(\)/);
  assert.match(main, /buildCategoryIndex/);
  assert.match(main, /applyPaletteToModel/);
});

test('persists editable group colors and supports per-group and full reset', () => {
  assert.match(main, /parseStoredPreference\(STYLE_STORAGE_KEY\)/);
  assert.match(main, /parseStoredPreference\(LEGACY_PALETTE_STORAGE_KEY\)/);
  assert.match(main, /localStorage\.setItem\(STYLE_STORAGE_KEY/);
  assert.match(main, /renderColorPanel/);
  assert.match(main, /addEventListener\('input'/);
  assert.match(main, /resetGroupColor/);
  assert.match(main, /resetAllColors/);
});

test('uses the persisted V2 highlight instead of a fixed selection color', () => {
  assert.doesNotMatch(main, /const SELECTION_COLOR/);
  assert.match(main, /zhuoyu\.viewer\.ifc-style\.v2/);
  assert.match(main, /zhuoyu\.viewer\.ifc-palette\.v1/);
  assert.match(main, /viewerStyle\.selectionColor/);
  assert.match(main, /selectionColorInput\.addEventListener\('input'/);
  assert.match(main, /resetSelectionColor/);
});

test('does not interpret orbit dragging as a component click', () => {
  assert.match(main, /addEventListener\('pointerdown'/);
  assert.match(main, /addEventListener\('pointermove'/);
  assert.match(main, /pointerMoved/);
  assert.match(main, /if \(pointerMoved\)[\s\S]*?return/);
});

test('uses the stable home-view calculator for initial, fit, and reset views', () => {
  assert.match(main, /computeDefaultHomeView/);
  assert.match(main, /fitModel\(true\)/);
  assert.match(main, /homeView = \{[\s\S]*?near:[\s\S]*?far:/);
  assert.match(main, /camera\.near = homeView\.near/);
  assert.match(main, /camera\.far = homeView\.far/);
  assert.doesNotMatch(main, /const maxSize = Math\.max/);
  assert.doesNotMatch(main, /new THREE\.Vector3\(1, -1\.25, 0\.82\)/);
});

test('exposes explicit and unit-safe home-view diagnostics', () => {
  assert.match(main, /homeViewState = 'ready'/);
  assert.match(main, /homeViewState = 'fallback'/);
  assert.match(main, /homeViewPitchDegrees = String\(view\.pitchDegrees\)/);
  assert.match(main, /homeViewPaddingPercent = String\(view\.padding \* 100\)/);
  assert.match(main, /homeViewDistance = String\(view\.distance\)/);
});

test('zooms toward the cursor and adapts clipping at component distance', () => {
  assert.match(main, /controls\.zoomToCursor = true/);
  assert.match(main, /controls\.mouseButtons\.LEFT = THREE\.MOUSE\.ROTATE/);
  assert.match(main, /controls\.mouseButtons\.RIGHT = THREE\.MOUSE\.PAN/);
  assert.match(main, /computeDynamicCameraClipping/);
  assert.match(main, /shouldUpdateCameraClipping/);
  assert.match(main, /camera\.position\.distanceTo\(controls\.target\)/);
  assert.match(main, /controls\.minDistance = clipping\.minDistance/);
  assert.match(main, /cameraClippingUpdateCount/);
  assert.match(main, /cursorZoomEnabled = 'true'/);
});
