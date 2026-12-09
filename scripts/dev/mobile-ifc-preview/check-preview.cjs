#!/usr/bin/env node
// Real-browser acceptance against the converted sample, with no platform login.
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs/promises');
const path = require('node:path');
const { chromium } = require('playwright');

const url = process.env.PREVIEW_URL || 'http://127.0.0.1:15443/';
const output = process.env.PREVIEW_QA_DIR;
if (!output) throw new Error('Set PREVIEW_QA_DIR to a new evidence directory');
const hash = value => crypto.createHash('sha256').update(value).digest('hex');
const qaScope = process.env.PREVIEW_QA_MODE || 'FULL_MOBILE_AND_DESKTOP';
assert(['FULL_MOBILE_AND_DESKTOP', 'CUSTOM_PALETTE_NATIVE'].includes(qaScope));
const report = { url, scope: qaScope, startedAt: new Date().toISOString(), checks: [] };
const previewOrigin = new URL(url).origin;
const vectorDistance = (a, b) => Math.hypot(...a.map((value, index) => value - b[index]));
let localProperties;
let localManifest;
let localManifestChecksum;
let styleEvidence;
const expectedPalette = { DUCT: '#5B8DB8', PIPE: '#6FA493', ELECTRICAL: '#B78D62',
  EQUIPMENT: '#7C88A5', COVERING: '#A89983', PROXY: '#8195A3', OTHER: '#8FA1B3' };

async function readLocalPreviewManifest() {
  const response = await fetch(new URL('/assets/manifest.json', url));
  assert(response.ok, 'The local preview manifest must be readable');
  const manifestBytes = Buffer.from(await response.arrayBuffer());
  const manifest = JSON.parse(manifestBytes);
  localManifest = manifest;
  localManifestChecksum = hash(manifestBytes);
  assert.equal(manifest.manifestSchemaVersion, 'bim-lw-local-preview-artifact-set/1');
  assert.equal(manifest.profile, 'MAC_PREVIEW_SHARDED');
  assert.equal(manifest.publicationState, 'LOCAL_PREVIEW_ONLY');
  assert.equal(manifest.readyForBimView, false);
  assert.equal(manifest.standardCandidateCompliant, false);
  assert.equal(manifest.componentCoverage?.complete, true);
  assert.equal(manifest.componentCoverage?.sourceGeometryComponents, manifest.componentCoverage?.mappedGeometryComponents);
  const properties = manifest.localPreview?.properties;
  assert.equal(properties?.layout, 'PER_COMPONENT');
  assert.equal(properties.shardSchemaVersion, 'bim-lw-local-component-properties/1');
  assert.equal(properties.standardPropertiesBudgetBytes, 134_217_728);
  assert(properties.originalPropertiesJsonBytes > properties.standardPropertiesBudgetBytes,
    'The local-only profile must retain its real standard-budget limitation');
  assert.equal(properties.summary?.path, 'properties.json');
  assert(Number.isSafeInteger(properties.summary.sizeBytes) && properties.summary.sizeBytes > 0
    && properties.summary.sizeBytes < properties.standardPropertiesBudgetBytes);
  assert(/^[a-f0-9]{64}$/.test(properties.summary.checksum));
  assert(Array.isArray(properties.shards) && properties.shards.length === properties.recordCount);
  const ids = new Set();
  for (const shard of properties.shards) {
    assert(Number.isSafeInteger(shard.localId) && shard.localId > 0 && !ids.has(shard.localId));
    ids.add(shard.localId);
    assert.equal(shard.path, `properties/component-${shard.localId}.json`);
    assert(/^[a-f0-9]{64}$/.test(shard.checksum));
    assert(Number.isSafeInteger(shard.sizeBytes) && shard.sizeBytes > 0 && shard.sizeBytes <= properties.maxShardSizeBytes);
  }
  assert.equal(properties.shards.reduce((sum, shard) => sum + shard.sizeBytes, 0), properties.totalShardBytes);
  const head = await fetch(new URL('/assets/properties.json', url), { method: 'HEAD' });
  assert(head.ok);
  assert.equal(Number(head.headers.get('content-length')), properties.summary.sizeBytes,
    'The served properties.json must be the small summary, never the original giant package');
  report.checks.push({ label: 'local-preview-profile-and-property-shards',
    profile: manifest.profile, standardCandidateCompliant: false, readyForBimView: false,
    sourceSha256: manifest.source?.checksum,
    recordCount: properties.recordCount, originalPropertiesJsonBytes: properties.originalPropertiesJsonBytes,
    summarySizeBytes: properties.summary.sizeBytes, totalShardBytes: properties.totalShardBytes,
    maxShardSizeBytes: properties.maxShardSizeBytes });
  return properties;
}

async function readStyleEvidence() {
  const load = async (assetPath, descriptor) => {
    const response = await fetch(new URL(assetPath, url));
    assert(response.ok, `The explicit style evidence must be readable: ${assetPath}`);
    const bytes = Buffer.from(await response.arrayBuffer());
    assert.equal(bytes.length, descriptor.sizeBytes);
    assert.equal(hash(bytes), descriptor.checksum);
    return JSON.parse(bytes);
  };
  const indexDescriptor = localManifest.artifacts.find(asset => asset.path === 'component-index.json');
  const [classification, appearance, index, metadata] = await Promise.all([
    load('/assets/engineering-classification.json', { sizeBytes: 3_131_050,
      checksum: '984dc283a1e81a2bec70690a0f7dcb3712a85553a7f7792484191f9a6d7b4ab6' }),
    load('/assets/model-appearance.json', { sizeBytes: 89_547,
      checksum: '8967c72734f6e54ccfdda70a25040739a70667a78b879e7878fba66f00a5da1b' }),
    load('/assets/component-index.json', indexDescriptor),
    load('/assets/model-metadata.json', localManifest.artifacts.find(asset => asset.path === 'model-metadata.json')),
  ]);
  assert.equal(classification.schemaVersion, 'bim-lw-engineering-classification-evidence/1');
  assert.equal(classification.deriveEvidence.method, 'IFC_REL_DEFINES_BY_TYPE_V1');
  assert.equal(classification.deriveEvidence.noNameInference, true);
  assert.equal(classification.deriveEvidence.originalIfcClassPreserved, true);
  assert.equal(appearance.schemaVersion, 'bim-lw-fragments-material-class-crosscheck/1');
  for (const evidence of [classification, appearance]) {
    assert.equal(evidence.sourceSha256, localManifest.source.checksum);
    assert.equal(evidence.componentIndexSha256, indexDescriptor.checksum);
    assert.equal(evidence.baseArtifactManifestSha256, localManifestChecksum);
  }
  assert.equal(appearance.fragmentSha256, localManifest.artifacts.find(asset => asset.path === 'model.frag').checksum);
  assert.equal(appearance.mixedMaterialItemCount, 0);
  const components = new Map(index.components.map(item => [item.localId, item]));
  const typeGroups = { IfcDuctSegmentType: 'DUCT', IfcDuctFittingType: 'DUCT', IfcAirTerminalType: 'DUCT',
    IfcCableCarrierSegmentType: 'ELECTRICAL', IfcCableCarrierFittingType: 'ELECTRICAL',
    IfcPipeSegmentType: 'PIPE', IfcPipeFittingType: 'PIPE', IfcValveType: 'PIPE', IfcFireSuppressionTerminalType: 'PIPE' };
  const itemGroups = new Map(), counts = {};
  for (const item of [...classification.instances, ...classification.unresolved]) {
    const original = components.get(item.localId);
    assert(original && original.sourceStableId === item.sourceStableId && original.ifcClass === item.sourceIfcClass);
    assert(!itemGroups.has(item.localId), 'One source identity appears once in explicit classification evidence');
    const group = item.sourceIfcClass === 'IfcBuildingElementProxy' ? 'PROXY'
      : item.sourceIfcClass === 'IfcSpace' ? 'OTHER' : typeGroups[item.resolvedIfcTypeClass];
    assert(group, 'This immutable sample has an explicit known type or preserved neutral source class');
    itemGroups.set(item.localId, group);
    counts[group] = (counts[group] || 0) + 1;
  }
  assert.equal(itemGroups.size, components.size);
  const sourceOpacity = new Map();
  for (const group of appearance.sourceOpacityGroups) {
    assert.equal(group.opacity, group.rawAlpha / 255);
    for (const localId of group.localIds) {
      assert(components.has(localId) && !sourceOpacity.has(localId));
      sourceOpacity.set(localId, group.opacity);
    }
  }
  assert.equal(sourceOpacity.size, components.size);
  report.checks.push({ label: 'classification-and-native-opacity-evidence', counts,
    typed: classification.instances.length, unresolved: classification.unresolved.length,
    opacityGroups: appearance.sourceOpacityGroups.map(group => ({ opacity: group.opacity, count: group.localIds.length })) });
  return { components, itemGroups, counts, sourceOpacity, bounds: metadata.bounds,
    typedCount: classification.instances.length, unresolvedCount: classification.unresolved.length };
}

async function displayedState(page, localIds) {
  let snapshot, lastError;
  for (let attempt = 0; attempt < 8; attempt++) {
    try { snapshot = await page.evaluate(async ids => {
    const descriptor = Object.getOwnPropertyDescriptor(window, '__BIM_VIEWER_SAMPLE_DIAGNOSTICS__');
    if (!descriptor || descriptor.writable !== false || !Object.isFrozen(descriptor.value)) throw new Error('The sample diagnostics must be read-only');
    const result = await descriptor.value.readDisplayedMaterials(ids);
    if (!Object.isFrozen(result) || !Object.isFrozen(result.samples)) throw new Error('The actual draw snapshot must be frozen');
    return result;
      }, [...new Set(localIds)].slice(0, 8)); break;
    } catch (error) { lastError = error; await page.waitForTimeout(100); }
  }
  if (!snapshot) throw lastError;
  assert.equal(snapshot.schemaVersion, 'sample-viewer-draw-state/1');
  assert.equal(snapshot.truncated, false, 'Material evidence must not silently omit bounded requested draw groups');
  return snapshot;
}

function verifyDisplayedMaterialSamples(snapshot, { selectedIds = snapshot.selection.localIds, selectionColor = '#FFD400',
  requireDraw = true, palette = expectedPalette } = {}) {
  const selected = new Set(selectedIds);
  const shells = snapshot.samples.filter(sample => !sample.lodGeometry);
  if (requireDraw) assert(shells.length > 0, 'At least one actual used shell material must be observable');
  for (const sample of shells) {
    const group = styleEvidence.itemGroups.get(sample.localId);
    assert(group, 'The rendered local identity belongs to the bound original model');
    assert.equal(sample.color, selected.has(sample.localId) ? selectionColor : palette[group],
      `Actual used draw material RGB must follow the shared style for ${sample.localId}`);
    assert(Math.abs(sample.opacity - Math.min(styleEvidence.sourceOpacity.get(sample.localId), 0.72)) < 1e-6,
      `Actual used draw material preserves native alpha and the shared ceiling for ${sample.localId}`);
    assert.equal(sample.transparent, true);
  }
  return shells.length;
}

async function verifySharedModelStyle(page, label, ids) {
  const facts = await page.evaluate(() => ({
    groupCounts: JSON.parse(document.documentElement.dataset.categoryGroupCounts || '{}'),
    method: document.documentElement.dataset.engineeringClassification,
    typedCount: Number(document.documentElement.dataset.engineeringTypedCount),
    unresolvedCount: Number(document.documentElement.dataset.engineeringUnresolvedCount),
    preset: document.documentElement.dataset.modelMaterialPreset,
    opacityCeiling: Number(document.documentElement.dataset.modelOpacityCeiling),
    opacityGroups: JSON.parse(document.documentElement.dataset.modelOpacityGroups || '[]'),
    selectionColor: document.querySelector('#selection-color').value.toUpperCase(),
  }));
  assert.deepEqual(facts.groupCounts, styleEvidence.counts);
  assert.equal(facts.method, 'IFC_REL_DEFINES_BY_TYPE_V1');
  assert.equal(facts.typedCount, styleEvidence.typedCount);
  assert.equal(facts.unresolvedCount, styleEvidence.unresolvedCount);
  assert.equal(facts.preset, 'LIGHT_TRANSLUCENT');
  assert.equal(facts.opacityCeiling, 0.72);
  assert.deepEqual(facts.opacityGroups, [{ opacity: 127 / 255, count: 91 }, { opacity: 0.72, count: 11_510 }]);
  const snapshot = await displayedState(page, ids);
  const actualShellSamples = verifyDisplayedMaterialSamples(snapshot, { selectionColor: facts.selectionColor });
  report.checks.push({ label, ...facts, actualShellSamples, draw: snapshot });
  return { facts, snapshot };
}

async function propertyResponses(result) {
  const responses = await Promise.all(result.propertyResponses);
  for (const asset of responses) {
    assert(!asset.error, `Property response must be readable: ${asset.pathname}: ${asset.error}`);
    assert.equal(asset.status, 200, `Property response must succeed: ${asset.pathname}`);
    const descriptor = asset.pathname === '/assets/properties.json'
      ? localProperties.summary
      : localProperties.shards.find(shard => `/assets/${shard.path}` === asset.pathname);
    assert(descriptor, `Only manifest-declared property assets may be requested: ${asset.pathname}`);
    assert.equal(asset.sizeBytes, descriptor.sizeBytes);
    assert.equal(asset.checksum, descriptor.checksum);
    if (asset.pathname === '/assets/properties.json') {
      assert.equal(asset.payload.complete, false, 'Search summary must not claim complete properties');
      assert.equal(asset.payload.contentScope, 'SUMMARY_ONLY', 'Search summary must carry its explicit scope');
      assert.equal(asset.payload.profile, 'MAC_PREVIEW_SHARDED');
      assert.equal(asset.payload.schemaVersion, 'bim-lw-properties/1');
      assert.equal(asset.payload.records.length, localProperties.recordCount);
      assert(asset.payload.records.every(record => Array.isArray(record.propertySets) && record.propertySets.length === 0),
        'The summary is separate from complete per-component property sets');
    } else {
      assert.equal(asset.payload.schemaVersion, localProperties.shardSchemaVersion);
      assert.equal(asset.payload.record?.localId, descriptor.localId);
      assert.equal(asset.payload.record?.sourceStableId, descriptor.sourceStableId);
      assert(asset.payload.record.attributes && Array.isArray(asset.payload.record.propertySets));
    }
  }
  assert(responses.filter(asset => asset.pathname === '/assets/properties.json').length <= 1,
    'One model view must not repeatedly download its search summary');
  assert(responses.reduce((sum, asset) => sum + asset.sizeBytes, 0) < localProperties.originalPropertiesJsonBytes,
    'The browser must not download the original giant properties package');
  return responses;
}

async function verifyCompleteDetail(page, result, identity) {
  const descriptors = identity.localIds.map(localId => localProperties.shards.find(shard => shard.localId === localId));
  assert(descriptors.length > 0 && descriptors.every(Boolean), 'Every selected localId must have its complete property record');
  assert(descriptors.every(shard => shard.sourceStableId === identity.stableId));
  const responses = await propertyResponses(result);
  const shards = responses.filter(asset => asset.pathname !== '/assets/properties.json');
  const records = descriptors.map(descriptor => {
    const response = shards.find(asset => asset.pathname === `/assets/${descriptor.path}`);
    assert(response, `Selected component must request its complete shard: ${descriptor.path}`);
    return response.payload.record;
  });
  assert(shards.every(asset => descriptors.some(descriptor => asset.pathname === `/assets/${descriptor.path}`)),
    'A short tap must not pre-download unrelated component shards');
  const displayValue = value => value == null ? null : typeof value === 'object' ? JSON.stringify(value) : String(value);
  const nonempty = value => typeof value === 'string' && value.trim() ? value.trim() : null;
  const rows = [];
  const dimensions = [];
  const dimensionName = /(length|width|height|diameter|radius|thickness|depth|长度|宽度|高度|直径|半径|厚度|深度)$/i;
  for (const record of records) {
    for (const [name, value] of Object.entries(record.attributes)) {
      rows.push(['属性', name, displayValue(value) || '未提供']);
      if (dimensionName.test(name)) dimensions.push([name, displayValue(value), null]);
    }
    for (const set of record.propertySets) {
      assert(Array.isArray(set.properties), 'Complete IFC property sets retain all property entries');
      for (const property of set.properties) {
        const name = nonempty(property.name);
        const value = displayValue(property.value);
        const unit = nonempty(property.unit ?? property.attributes?.Unit);
        rows.push([nonempty(set.name) ?? '未命名属性集', name ?? '未提供属性名', unit ? `${value ?? '未提供'} ${unit}` : value || '未提供']);
        if (dimensionName.test(name ?? '')) dimensions.push([name ?? '未提供尺寸名', value, unit]);
      }
    }
  }
  const expectedRows = dimensions.length
    ? dimensions.map(([name, value, unit]) => ['模型提供的尺寸', name, value == null || value === '' ? '未提供' : `${value}${unit ? ` ${unit}` : '（单位未提供）'}`])
    : [['模型提供的尺寸', '尺寸', '未提供']];
  expectedRows.push(...rows);
  const renderedRows = [];
  let pages = 0;
  while (true) {
    assert(++pages <= 51, 'Detail pagination must remain bounded by the existing complete-detail budget');
    const snapshot = await page.locator('#component-details-content').evaluate(content => ({
      rows: [...content.querySelectorAll('dl')].slice(1).flatMap(list => [...list.querySelectorAll('dt')]
        .map(term => [list.previousElementSibling?.textContent, term.textContent, term.nextElementSibling?.textContent])),
      page: content.querySelector('nav[aria-label="构件属性分页"] span')?.textContent ?? null,
    }));
    renderedRows.push(...snapshot.rows);
    const next = page.locator('#component-details-content').getByRole('button', { name: '下一页属性', exact: true });
    if (!(await next.count()) || await next.isDisabled()) break;
    await next.click();
    await page.waitForFunction(previous => document.querySelector('#component-details-content nav[aria-label="构件属性分页"] span')?.textContent !== previous,
      snapshot.page, { timeout: 3_000 });
  }
  const normalized = values => values.map(value => JSON.stringify(value)).sort();
  assert.deepEqual(normalized(renderedRows), normalized(expectedRows),
    'All attribute/set names, group assignments, values, units and derived dimension rows must remain available across detail pages');
  report.checks.push({ label: 'complete-component-properties-served-on-demand', stableId: identity.stableId,
    localIds: identity.localIds, shardCount: records.length, expectedPropertyRows: expectedRows.length,
    renderedPropertyRows: renderedRows.length, detailPages: pages,
    requestedPropertyBytes: responses.reduce((sum, asset) => sum + asset.sizeBytes, 0),
    originalPropertiesJsonBytes: localProperties.originalPropertiesJsonBytes,
    responses: responses.map(({ pathname, sizeBytes, checksum }) => ({ pathname, sizeBytes, checksum })) });
}

async function pose(page) {
  const value = await page.evaluate(() => {
    const data = document.documentElement.dataset;
    return {
      position: (data.currentCameraPosition || '').split(',').map(Number),
      target: (data.currentCameraTarget || '').split(',').map(Number),
      distance: Number(data.cameraDistance),
    };
  });
  assert(value.position.length === 3 && value.target.length === 3
    && [...value.position, ...value.target, value.distance].every(Number.isFinite)
    && value.distance > 0, 'The runtime must report its real camera pose');
  return value;
}

function direction(value) {
  return value.position.map((coordinate, index) => (coordinate - value.target[index]) / value.distance);
}

function assertIsolatedRequests(requests, label) {
  const safeUrls = [];
  for (const requestUrl of requests) {
    if (requestUrl.startsWith('data:')) { safeUrls.push('data:[local-resource]'); continue; }
    const request = new URL(requestUrl);
    const safeUrl = `${request.origin}${request.pathname}`;
    assert.equal(request.origin, previewOrigin, `Sample must not request another service: ${safeUrl}`);
    assert(!/(?:^|\/)api(?:\/|$)/i.test(request.pathname), `Sample must not request a production API: ${safeUrl}`);
    safeUrls.push(request.protocol === 'blob:' ? `blob:${request.origin}/[worker]` : safeUrl);
  }
  report.checks.push({ label, passed: true, requests: [...new Set(safeUrls)] });
}

async function touchTargets(page, selectors, label) {
  const targets = [];
  const viewport = page.viewportSize();
  for (const selector of selectors) {
    const element = page.locator(selector);
    assert(await element.isVisible(), `${selector} must be visible`);
    const handle = await element.elementHandle();
    assert(handle, `${selector} must remain mounted`);
    await handle.waitForElementState('stable', { timeout: 5_000 });
    const box = await element.boundingBox();
    assert(box && box.width >= 43.9 && box.height >= 43.9, `${selector} must have a 44px touch target`);
    assert(box.x >= -1 && box.y >= -1 && box.x + box.width <= viewport.width + 1
      && box.y + box.height <= viewport.height + 1, `${selector} must fit the viewport: ${JSON.stringify(box)}`);
    targets.push({ selector, width: box.width, height: box.height });
  }
  report.checks.push({ label, targets });
}

async function openTool(page, selector) {
  assert(['#component-tree-toggle', '#colors-toggle', '#restore'].includes(selector), 'Use the real top-level entry or a settings action');
  if (selector === '#component-tree-toggle') assert(await page.locator(selector).isVisible(), 'The component tree has its own visible toolbar entry');
  else if (!(await page.locator('#extra-tools').isVisible())) await page.locator('#tools-toggle').click();
  await page.locator(selector).click();
  if (await page.locator('#extra-tools').isVisible()) await page.locator('#close-tools').click();
}

async function closeComponentPanels(page) {
  for (const [panel, close] of [['#component-details-panel', '#component-details-close'], ['#component-tree-panel', '#component-tree-close']]) {
    if (await page.locator(panel).isVisible()) await page.locator(close).click();
  }
}

async function selectComponentFromTree(page, localId) {
  const component = styleEvidence.components.get(localId);
  assert(component, 'Tree selection refers to an actual source component');
  await closeComponentPanels(page);
  await openTool(page, '#component-tree-toggle');
  await page.locator('#component-tree-panel').waitFor({ state: 'visible' });
  await page.locator('#component-tree-search').fill(component.sourceStableId);
  const result = page.locator(`#component-tree-list [data-stable-id=${JSON.stringify(component.sourceStableId)}]`).first();
  await result.waitFor({ state: 'visible', timeout: 20_000 });
  await result.click();
  await page.waitForFunction(async id => {
    try { return (await window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials([id])).selection.localIds.includes(id); }
    catch { return false; }
  }, localId, { timeout: 20_000, polling: 250 });
  // A native paint commits before the asynchronous detail selection updates its
  // mobile drawers. Wait for that actual UI transition before closing either.
  await page.locator('#component-details-panel').waitFor({ state: 'visible', timeout: 30_000 });
  if (page.viewportSize().width < 768) await page.locator('#component-tree-panel').waitFor({ state: 'hidden' });
  return component;
}

async function selectedLocalId(page) {
  const status = await page.locator('#status').innerText();
  const match = status.match(/已选择构件 #(\d+)/);
  assert(match, `A completed geometry pick must report a real local identity: ${status}`);
  return Number(match[1]);
}

const explosionProbeIds = [234, 1879400, 3728326];

async function waitNativeProgress(page, percent) {
  await page.waitForFunction(target => document.documentElement.dataset.explosionState === 'idle'
    && Number(document.documentElement.dataset.explosionPercent) === target,
    percent, { timeout: 180_000, polling: 250 });
  const snapshot = await displayedState(page, explosionProbeIds);
  assert.equal(snapshot.explosion.mode, 'NATIVE_EDITOR');
  assert.equal(snapshot.explosion.percent, percent);
  assert.equal(snapshot.explosion.busy, false);
  assert(snapshot.items.every(item => item.bounds && [...item.bounds.min, ...item.bounds.max].every(Number.isFinite)));
  assert.equal(await page.evaluate(() => document.documentElement.dataset.geometryPrecisionMode), 'DEFAULT',
    'Native explosion must not switch the large model to ALL_VISIBLE');
  return snapshot;
}

async function setNativeProgress(page, percent, { touchInput = false } = {}) {
  if (!(await page.locator('#explode-panel').isVisible())) await page.locator('#explode-toggle').click();
  const slider = page.locator('#explode');
  assert.equal(await slider.isDisabled(), false, 'The real large model must expose usable explosion rather than a disabled slider');
  await (await slider.elementHandle()).waitForElementState('stable');
  if (percent === 50) {
    const box = await slider.boundingBox();
    if (touchInput) await page.touchscreen.tap(box.x + box.width / 2, box.y + box.height / 2);
    else await slider.click({ position: { x: box.width / 2, y: box.height / 2 } });
    assert.equal(await slider.inputValue(), '50', 'The native range midpoint must request exactly 50%');
  } else {
    assert([0, 100].includes(percent));
    await slider.press(percent === 0 ? 'Home' : 'End');
    assert.equal(await slider.inputValue(), String(percent));
  }
  if (await page.locator('#explode-panel').isVisible()) await page.locator('#explode-toggle').click();
  return waitNativeProgress(page, percent);
}

function compareExplosionBounds(before, after, { restored = false, previous = null } = {}) {
  const offsets = [];
  for (const id of explosionProbeIds) {
    const original = before.items.find(item => item.localId === id).bounds;
    const current = after.items.find(item => item.localId === id).bounds;
    const deltaMin = current.min.map((value, axis) => value - original.min[axis]);
    const deltaMax = current.max.map((value, axis) => value - original.max[axis]);
    assert(vectorDistance(deltaMin, deltaMax) < 1e-4, 'Explosion translates each source component without changing its own box size');
    if (restored) assert(vectorDistance(deltaMin, [0, 0, 0]) < 1e-6, '0% restores the exact original source position');
    else assert(vectorDistance(deltaMin, [0, 0, 0]) > 1e-3, 'A committed nonzero expansion actually moves source component bounds');
    if (previous) {
      const previousBounds = previous.items.find(item => item.localId === id).bounds;
      const previousDelta = previousBounds.min.map((value, axis) => value - original.min[axis]);
      assert(vectorDistance(deltaMin, previousDelta.map(value => value * 2)) < 1e-4,
        '100% derives from the immutable source and moves twice the 50% offset, without accumulation');
    }
    offsets.push({ localId: id, offset: deltaMin });
  }
  return offsets;
}

async function pickDesktopAtCurrentView(page, label) {
  await closeComponentPanels(page);
  const box = await page.locator('#stage').boundingBox();
  const ratios = [.5, .4, .6, .3, .7, .2, .8];
  const candidates = [[.65, .67], ...ratios.flatMap(y => ratios.map(x => [x, y]))].slice(0, 49);
  const attempts = [];
  let picked = null;
  for (const [x, y] of candidates) {
    const previous = await page.evaluate(() => Number(document.documentElement.dataset.selectionSampleCount || 0));
    await page.mouse.click(box.x + box.width * x, box.y + box.height * y);
    const completed = await page.waitForFunction(count => Number(document.documentElement.dataset.selectionSampleCount || 0) > count,
      previous, { timeout: 5_000 }).then(() => true, () => false);
    const status = await page.locator('#status').innerText();
    const selected = completed && /已选择构件 #\d+/.test(status);
    attempts.push({ x, y, completed, selected, status });
    if (selected) { picked = Number(status.match(/#(\d+)/)[1]); break; }
  }
  assert(picked, 'A real screen point must pick geometry from the active exploded model within the bounded grid');
  report.checks.push({ label, pickedLocalId: picked, attempts });
  return picked;
}

async function waitItemVisible(page, id, visible) {
  await page.waitForFunction(async ({ id, visible }) => {
    try {
      const state = await window.__BIM_VIEWER_SAMPLE_DIAGNOSTICS__.readDisplayedMaterials([id]);
      return state.items[0]?.visible === visible;
    } catch { return false; }
  }, { id, visible }, { timeout: 30_000, polling: 250 });
}

async function focusSelectedForActualDraw(page, localId) {
  const current = await displayedState(page, [localId]);
  assert(current.selection.localIds.includes(localId), 'A draw fixture may focus only the already selected real component');
  const component = await selectComponentFromTree(page, localId);
  await page.locator('#component-focus').click();
  await page.waitForFunction(stableId => document.documentElement.dataset.focusedComponent === stableId
    && document.querySelector('#status').textContent.startsWith('已定位构件'), component.sourceStableId, { timeout: 30_000 });
  if (page.viewportSize().width < 768) await page.waitForFunction(() => document.querySelector('#component-details-panel').hidden
    && document.querySelector('#component-tree-panel').hidden);
  await page.waitForTimeout(800);
  const draw = await displayedState(page, [localId]);
  assert(draw.samples.some(sample => sample.localId === localId && !sample.lodGeometry),
    'The real UI focus fixture must produce an observable used shell draw in DEFAULT LOD');
  return draw;
}

async function verifyDesktopExplosion(page) {
  const baseline = await waitNativeProgress(page, 0);
  const half = await setNativeProgress(page, 50);
  assert.equal(half.parentModelId, baseline.modelId);
  const halfOffsets = compareExplosionBounds(baseline, half);
  await screenshot(page, 'desktop-explosion-50');
  const full = await setNativeProgress(page, 100);
  assert.equal(full.parentModelId, baseline.modelId);
  const fullOffsets = compareExplosionBounds(baseline, full, { previous: half });
  await screenshot(page, 'desktop-explosion-100');
  const picked = await pickDesktopAtCurrentView(page, 'desktop-exploded-100-real-screen-pick');
  const component = styleEvidence.components.get(picked);
  assert(component);
  await page.locator('#component-details-panel').waitFor({ state: 'visible', timeout: 30_000 });
  await page.waitForFunction(() => document.querySelector('#component-details-panel').getAttribute('aria-busy') === 'false',
    null, { timeout: 60_000 });
  assert((await page.locator('#component-details-content').innerText()).includes(component.sourceStableId),
    'Exploded screen geometry resolves to its original IFC detail identity');
  const selectedDraw = await displayedState(page, [picked, 234].filter((id, index, list) => list.indexOf(id) === index));
  assert(selectedDraw.selection.localIds.includes(picked));
  assert.equal(selectedDraw.explosion.percent, 100);
  verifyDisplayedMaterialSamples(selectedDraw, { selectionColor: (await page.locator('#selection-color').inputValue()).toUpperCase() });
  await page.locator('#component-focus').click();
  await page.waitForFunction(id => document.documentElement.dataset.focusedComponent === id,
    component.sourceStableId, { timeout: 30_000 });
  assert.equal(await page.evaluate(() => document.documentElement.dataset.focusBoundsMode), 'CONSERVATIVE_ITEM_BOX');
  await page.waitForTimeout(700);
  await screenshot(page, 'desktop-exploded-component-focus');
  await closeComponentPanels(page);
  await page.getByRole('button', { name: '隐藏构件', exact: true }).click();
  await waitItemVisible(page, picked, false);
  const hiddenTool = page.locator('.viewer-tool-overlay__tool[data-kind="hide"]');
  await hiddenTool.waitFor({ state: 'visible' });
  await hiddenTool.locator('.viewer-tool-overlay__close').click();
  await hiddenTool.waitFor({ state: 'detached' });
  await waitItemVisible(page, picked, true);
  // Hiding clears selection. Re-select through the real directory before using
  // the component menu; global hard-hide/isolate controls no longer exist.
  await selectComponentFromTree(page, picked);
  await closeComponentPanels(page);
  await page.getByRole('button', { name: '淡化隔离构件', exact: true }).click();
  const isolationTool = page.locator('.viewer-tool-overlay__tool[data-kind="isolate"]');
  await isolationTool.waitFor({ state: 'visible' });
  await page.waitForFunction(() => document.querySelector('#status').textContent === '已启用淡化隔离', null, { timeout: 30_000 });
  const other = explosionProbeIds.find(id => id !== picked);
  await waitItemVisible(page, picked, true);
  await waitItemVisible(page, other, true);
  await screenshot(page, 'desktop-exploded-ghost-isolated-component');
  const isolated = await displayedState(page, [picked, other]);
  const observedBackgroundDraws = isolated.samples.filter(sample => sample.localId === other && !sample.lodGeometry);
  for (const sample of observedBackgroundDraws) assert(Math.abs(sample.opacity - Math.min(styleEvidence.sourceOpacity.get(other), 0.06)) < 1e-6,
    'Ghost isolation fades observed background Shells while retaining their visibility');
  await isolationTool.locator('.viewer-tool-overlay__close').click();
  await isolationTool.waitFor({ state: 'detached' });
  const isolationClosed = await displayedState(page, [picked, other]);
  verifyDisplayedMaterialSamples(isolationClosed, { selectionColor: (await page.locator('#selection-color').inputValue()).toUpperCase() });
  await openTool(page, '#restore');
  const restored = await waitNativeProgress(page, 0);
  const restoredOffsets = compareExplosionBounds(baseline, restored, { restored: true });
  assert.equal(restored.modelId, baseline.modelId);
  assert.equal(restored.parentModelId, null);
  await waitItemVisible(page, picked, true);
  await waitItemVisible(page, other, true);
  await page.locator('#reset').click();
  await page.waitForTimeout(700);
  await verifySharedModelStyle(page, 'desktop-restored-original-materials', [234, picked].filter((id, index, list) => list.indexOf(id) === index));
  await screenshot(page, 'desktop-explosion-restored-0');
  report.checks.push({ label: 'desktop-native-explosion-0-50-100-0', halfOffsets, fullOffsets, restoredOffsets,
    baseline, half, full, selectedDraw, isolated, isolationClosed, restored, pickedLocalId: picked,
    sourceStableId: component.sourceStableId, focus: true, hide: true, hideOwnXRestores: true, ghostIsolationOwnX: true,
    ghostBackgroundVisibilityRetained: true, observedBackgroundShellCount: observedBackgroundDraws.length, restore: true });
}

async function verifyPhoneExplosion(phone, cdp, canvasBox) {
  await closeComponentPanels(phone);
  await phone.locator('#reset').click();
  await phone.waitForTimeout(700);
  const baseline = await waitNativeProgress(phone, 0);
  const half = await setNativeProgress(phone, 50, { touchInput: true });
  const halfOffsets = compareExplosionBounds(baseline, half);
  assert.equal(half.parentModelId, baseline.modelId);
  const selectedBefore = half.selection;
  const samplesBefore = await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0');
  const cx = canvasBox.x + canvasBox.width / 2, cy = canvasBox.y + canvasBox.height / 2;
  const beforePose = await pose(phone);
  await touch(cdp, 'touchStart', [[1, cx - 30, cy]]);
  for (let i = 1; i <= 8; i++) await touch(cdp, 'touchMove', [[1, cx - 30 + i * 10, cy + i * 2]]);
  await touch(cdp, 'touchEnd', []);
  await phone.waitForTimeout(800);
  const afterPose = await pose(phone);
  assert(vectorDistance(direction(beforePose), direction(afterPose)) > .001, 'An exploded model still rotates with a real one-finger gesture');
  await touch(cdp, 'touchStart', [[1, cx - 40, cy], [2, cx + 40, cy]]);
  await touch(cdp, 'touchMove', [[1, cx - 50, cy], [2, cx + 50, cy]]);
  await touch(cdp, 'touchMove', [[1, cx - 50, cy]]);
  await touch(cdp, 'touchEnd', []);
  await phone.waitForTimeout(800);
  assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), samplesBefore,
    'Exploded orbit and multi-touch release must not create a component pick');
  const afterGestures = await displayedState(phone, explosionProbeIds);
  assert.deepEqual(afterGestures.selection, selectedBefore, 'Exploded camera gestures retain the latest resolved selection');
  await screenshot(phone, 'mobile-explosion-50');
  const restored = await setNativeProgress(phone, 0, { touchInput: true });
  const restoredOffsets = compareExplosionBounds(baseline, restored, { restored: true });
  assert.equal(restored.modelId, baseline.modelId);
  await phone.locator('#reset').click();
  await phone.waitForTimeout(700);
  await verifySharedModelStyle(phone, 'mobile-explosion-restored-materials',
    [234, ...(restored.selection.localIds || [])].filter((id, index, list) => list.indexOf(id) === index));
  await screenshot(phone, 'mobile-explosion-restored-0');
  report.checks.push({ label: 'mobile-native-explosion-50-to-0-and-gestures', baseline, half, halfOffsets,
    afterGestures, beforePose, afterPose, restored, restoredOffsets });
}

async function verifyResolvedSelectionStability(phone, cdp, canvasBox, discovered) {
  const a = styleEvidence.components.get(234);
  assert.notEqual(discovered, 234, 'The prior real short tap supplies a different source component for the near-view fixture');
  const x = canvasBox.x + canvasBox.width * 0.5, y = canvasBox.y + canvasBox.height * 0.5;
  const selectionColor = await phone.locator('#selection-color').inputValue();
  const discoveryDraw = await displayedState(phone, [234, discovered]);
  const fixtureDraw = await focusSelectedForActualDraw(phone, discovered);
  const fixturePose = await pose(phone);
  report.checks.push({ label: 'real-touch-hit-prepares-near-shell-draw-fixture',
    discoveredLocalId: discovered, discoveryDraw, fixtureDraw, fixturePose, geometryPrecisionMode: 'DEFAULT' });
  let b = null, immediately = null;
  const attempts = [];
  const ratios = [.5, .4, .6, .3, .7, .2, .8];
  const candidates = ratios.flatMap(y => ratios.map(x => [x, y]));
  for (const [rx, ry] of candidates) {
    await selectComponentFromTree(phone, 234);
    await closeComponentPanels(phone);
    const previous = await phone.evaluate(() => Number(document.documentElement.dataset.selectionSampleCount || 0));
    const px = canvasBox.x + canvasBox.width * rx, py = canvasBox.y + canvasBox.height * ry;
    await touch(cdp, 'touchStart', [[1, px - 5, py]]);
    await touch(cdp, 'touchMove', [[1, px, py]]);
    await touch(cdp, 'touchEnd', []);
    const completed = await phone.waitForFunction(count => Number(document.documentElement.dataset.selectionSampleCount || 0) > count,
      previous, { timeout: 5_000 }).then(() => true, () => false);
    const status = await phone.locator('#status').innerText();
    const id = completed ? Number(status.match(/已选择构件 #(\d+)/)?.[1]) : null;
    const state = id && id !== 234 ? await displayedState(phone, [234, id]) : null;
    const usedShell = state?.samples.some(sample => sample.localId === id && !sample.lodGeometry) ?? false;
    attempts.push({ x: rx, y: ry, completed, localId: id, usedShell });
    if (usedShell) { b = id; immediately = state; break; }
  }
  assert(b && immediately, 'A real 5px short touch must change A to an actual near-view B shell within the bounded grid');
  assert(immediately.selection.localIds.includes(b) && !immediately.selection.localIds.includes(234));
  assert(immediately.samples.some(sample => sample.localId === b && !sample.lodGeometry),
    'Resolved B must have an actual used shell draw material before checking its highlight');
  verifyDisplayedMaterialSamples(immediately, { selectionColor: selectionColor.toUpperCase() });
  await phone.locator('#component-details-panel').waitFor({ state: 'visible', timeout: 30_000 });
  await closeComponentPanels(phone);
  await phone.mouse.move(x, y);
  await phone.mouse.wheel(0, 1);
  await phone.waitForTimeout(2_500);
  const settled = await displayedState(phone, [234, b]);
  assert(settled.selection.localIds.includes(b) && !settled.selection.localIds.includes(234),
    'Damping or a later camera movement must not roll a resolved B selection back to A');
  assert.equal(settled.selection.stableId, styleEvidence.components.get(b).sourceStableId);
  assert(settled.samples.some(sample => sample.localId === b && !sample.lodGeometry),
    'The actual selected B draw material remains observable after damping');
  verifyDisplayedMaterialSamples(settled, { selectionColor: selectionColor.toUpperCase() });
  await screenshot(phone, 'mobile-A-to-B-selection-stable');
  report.checks.push({ label: 'resolved-A-to-B-selection-survives-camera-change',
    a: { localId: 234, stableId: a.sourceStableId, selectedVia: 'component-tree' },
    b: { localId: b, stableId: settled.selection.stableId, selectedVia: 'real-5px-touch' },
    attempts, fixturePose, subsequentWheelDelta: 1, settleMilliseconds: 2_500, immediately, settled });
  return { localId: b, stableId: settled.selection.stableId };
}

async function verifyCustomPaletteAcrossNativeModels(phone, b) {
  await phone.setViewportSize({ width: 375, height: 812 });
  await phone.waitForTimeout(800);
  await phone.locator('#reset').click();
  await phone.waitForTimeout(700);
  const group = styleEvidence.itemGroups.get(b.localId);
  assert(group);
  const labels = { DUCT: '风管与风口', PIPE: '管道与管件', ELECTRICAL: '桥架与电气', EQUIPMENT: '机电设备',
    COVERING: '保温与覆层', PROXY: '通用构件', OTHER: '其他构件' };
  await focusSelectedForActualDraw(phone, b.localId);
  const sameGroup = [...styleEvidence.itemGroups].filter(([id, candidateGroup]) => candidateGroup === group && id !== b.localId
    && styleEvidence.components.get(id).ifcClass === styleEvidence.components.get(b.localId).ifcClass)
    .map(([id]) => id).sort((a, c) => Math.abs(a - b.localId) - Math.abs(c - b.localId)).slice(0, 112);
  const modelCenter = await phone.evaluate(() => document.documentElement.dataset.homeViewTarget.split(',').map(Number));
  const explosionDistance = Math.hypot(...styleEvidence.bounds.maximum.map((value, axis) => value - styleEvidence.bounds.minimum[axis])) * 0.14;
  const centerOf = bounds => bounds.min.map((value, axis) => (value + bounds.max[axis]) / 2);
  const fullCenter = center => {
    const vector = center.map((value, axis) => value - modelCenter[axis]);
    const length = Math.hypot(...vector);
    return center.map((value, axis) => value + (length > 1e-10 ? vector[axis] / length * explosionDistance : 0));
  };
  const bDraw = await displayedState(phone, [b.localId]);
  const bBounds = bDraw.items[0].bounds;
  const bCenter = centerOf(bBounds);
  const bDiagonal = vectorDistance(bBounds.min, bBounds.max);
  const peers = [];
  for (let start = 0; start < sameGroup.length; start += 7) {
    const candidate = await displayedState(phone, [b.localId, ...sameGroup.slice(start, start + 7)]);
    assert(candidate.selection.localIds.includes(b.localId));
    for (const item of candidate.items) {
      if (item.localId === b.localId || !item.bounds
        || !candidate.samples.some(sample => sample.localId === item.localId && !sample.lodGeometry)) continue;
      const diagonal = vectorDistance(item.bounds.min, item.bounds.max);
      if (diagonal < bDiagonal * .5) continue;
      const center = centerOf(item.bounds);
      const score = Math.max(vectorDistance(center, bCenter), vectorDistance(fullCenter(center), fullCenter(bCenter)));
      peers.push({ localId: item.localId, bounds: item.bounds, diagonal, score });
    }
  }
  peers.sort((a, c) => a.score - c.score);
  const counterpart = peers[0]?.localId;
  assert(counterpart, 'A bounded actual draw probe must find a visible parallel-scale peer in B’s engineering group');
  report.checks.push({ label: 'custom-palette-peer-view-fixture', selectedLocalId: b.localId,
    maxCandidates: 112, testedCandidates: sameGroup.length, modelCenter, explosionDistance, peer: peers[0] });
  const ids = [b.localId, counterpart];
  const customColor = '#D74F79';
  await closeComponentPanels(phone);
  await openTool(phone, '#colors-toggle');
  await phone.locator('#color-panel').waitFor({ state: 'visible' });
  const colorInput = phone.getByLabel(`修改${labels[group]}颜色`, { exact: true });
  await colorInput.evaluate((input, value) => {
    input.value = value;
    input.dispatchEvent(new Event('input', { bubbles: true }));
  }, customColor);
  await phone.waitForFunction(() => /颜色已更新$/.test(document.querySelector('#status').textContent),
    null, { timeout: 30_000 });
  await phone.locator('#close-colors').click();
  await phone.locator('#color-panel').waitFor({ state: 'hidden' });
  const palette = { ...expectedPalette, [group]: customColor };
  const selectionColor = (await phone.locator('#selection-color').inputValue()).toUpperCase();
  const assertState = async label => {
    const state = await displayedState(phone, ids);
    assert(state.selection.localIds.includes(b.localId) && state.selection.stableId === b.stableId,
      'The latest B identity must survive base palette changes and model rebinding');
    assert(state.samples.some(sample => sample.localId === b.localId && !sample.lodGeometry));
    verifyDisplayedMaterialSamples(state, { palette, selectionColor });
    const peerDraw = state.samples.some(sample => sample.localId === counterpart && !sample.lodGeometry)
      ? state : await panToPeerForActualDraw(phone, b, counterpart);
    assert(peerDraw.samples.some(sample => sample.localId === counterpart && !sample.lodGeometry));
    assert(peerDraw.selection.localIds.includes(b.localId) && peerDraw.selection.stableId === b.stableId);
    verifyDisplayedMaterialSamples(peerDraw, { palette, selectionColor });
    const returnDraw = peerDraw === state ? state : await focusSelectedForActualDraw(phone, b.localId);
    verifyDisplayedMaterialSamples(returnDraw, { palette, selectionColor });
    report.checks.push({ label, group, customColor, counterpart, bDraw: state, peerDraw, returnDraw });
    return returnDraw;
  };
  await assertState('custom-palette-keeps-B-highlight-before-native-edit');
  for (const percent of [50, 100, 0]) {
    const beforePose = await pose(phone);
    await setNativeProgress(phone, percent, { touchInput: true });
    const currentPose = await pose(phone);
    assert(vectorDistance(beforePose.position, currentPose.position) < 1e-4
      && vectorDistance(beforePose.target, currentPose.target) < 1e-4,
    'Changing native explosion preserves the camera pose');
    const beforeFocus = await displayedState(phone, ids);
    assert(beforeFocus.selection.localIds.includes(b.localId) && beforeFocus.selection.stableId === b.stableId);
    // Native expansion preserves the camera; an explicit user focus then makes
    // small moved geometry observable without forcing a global precision mode.
    await focusSelectedForActualDraw(phone, b.localId);
    const state = await assertState(`custom-palette-and-B-highlight-native-${percent}`);
    await screenshot(phone, `mobile-custom-palette-explosion-${percent}`);
    if (percent === 0) assert.equal(state.parentModelId, null);
  }
  await openTool(phone, '#colors-toggle');
  await phone.locator('#color-panel').waitFor({ state: 'visible' });
  await phone.locator('#reset-colors').click();
  await phone.waitForFunction(() => document.querySelector('#status').textContent === '已恢复平台默认分类色和高亮色',
    null, { timeout: 30_000 });
  await phone.locator('#close-colors').click();
  await phone.locator('#color-panel').waitFor({ state: 'hidden' });
  const reset = await displayedState(phone, ids);
  assert(reset.selection.localIds.includes(b.localId));
  verifyDisplayedMaterialSamples(reset, { selectionColor: '#FFD400' });
  const box = await phone.locator('#stage').boundingBox();
  let cleared = null;
  let clearAction = 'empty-canvas';
  for (const [x, y] of [[.02, .02], [.98, .02], [.02, .98], [.98, .98]]) {
    const previous = await phone.evaluate(() => Number(document.documentElement.dataset.selectionSampleCount || 0));
    await phone.touchscreen.tap(box.x + box.width * x, box.y + box.height * y);
    await phone.waitForFunction(count => Number(document.documentElement.dataset.selectionSampleCount || 0) > count,
      previous, { timeout: 5_000 });
    const state = await displayedState(phone, ids);
    if (!state.selection.localIds.length) { cleared = state; break; }
    await closeComponentPanels(phone);
  }
  if (!cleared) {
    // A near view can be fully occupied by real room/pipe geometry. The public
    // restore-all action is also a real clear and preserves this viewing pose.
    await openTool(phone, '#restore');
    await waitNativeProgress(phone, 0);
    cleared = await displayedState(phone, ids);
    clearAction = 'restore-all-button';
  }
  assert.equal(cleared.selection.localIds.length, 0, 'A real public viewer action clears selection');
  verifyDisplayedMaterialSamples(cleared, { selectionColor: '#FFD400' });
  await screenshot(phone, 'mobile-default-palette-after-clear');
  report.checks.push({ label: 'custom-palette-reset-and-real-clear', group, counterpart, clearAction, reset, cleared });
}

async function panToPeerForActualDraw(phone, b, peerId) {
  const cdp = await phone.context().newCDPSession(phone);
  const canvas = await phone.locator('#stage').boundingBox();
  const initialPicks = await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0');
  const dot = (a, c) => a.reduce((sum, value, index) => sum + value * c[index], 0);
  const cross = (a, c) => [a[1] * c[2] - a[2] * c[1], a[2] * c[0] - a[0] * c[2], a[0] * c[1] - a[1] * c[0]];
  const unit = a => { const length = Math.hypot(...a); return a.map(value => value / length); };
  const attempts = [];
  try {
    for (let attempt = 0; attempt < 8; attempt++) {
      const draw = await displayedState(phone, [b.localId, peerId]);
      assert(draw.selection.localIds.includes(b.localId) && draw.selection.stableId === b.stableId);
      if (draw.samples.some(sample => sample.localId === peerId && !sample.lodGeometry)) {
        report.checks.push({ label: 'real-two-finger-pan-observes-unselected-color-peer', peerId, attempts, draw });
        await screenshot(phone, `mobile-peer-${peerId}-native-${draw.explosion.percent}`);
        return draw;
      }
      const bounds = draw.items.find(item => item.localId === peerId).bounds;
      const peerCenter = bounds.min.map((value, axis) => (value + bounds.max[axis]) / 2);
      const camera = await pose(phone);
      const forward = unit(camera.target.map((value, axis) => value - camera.position[axis]));
      const right = unit(cross(forward, [0, 1, 0]));
      const up = unit(cross(right, forward));
      const delta = peerCenter.map((value, axis) => value - camera.target[axis]);
      // The shared source camera has a 42-degree vertical FOV. This only
      // chooses real pan input; no camera/model property is assigned by QA.
      const metersPerPixel = 2 * camera.distance * Math.tan(42 * Math.PI / 360) / canvas.height;
      const dx = Math.max(-100, Math.min(100, -dot(delta, right) / metersPerPixel));
      const dy = Math.max(-150, Math.min(150, dot(delta, up) / metersPerPixel));
      const cx = canvas.x + canvas.width / 2, cy = canvas.y + canvas.height / 2;
      await touch(cdp, 'touchStart', [[1, cx - 35, cy], [2, cx + 35, cy]]);
      for (let step = 1; step <= 8; step++) await touch(cdp, 'touchMove',
        [[1, cx - 35 + dx * step / 8, cy + dy * step / 8], [2, cx + 35 + dx * step / 8, cy + dy * step / 8]]);
      await touch(cdp, 'touchEnd', []);
      await phone.waitForTimeout(800);
      assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), initialPicks);
      attempts.push({ dx, dy, before: camera, after: await pose(phone) });
    }
  } finally { await cdp.detach(); }
  throw new Error('The bounded real pan could not make the unselected peer shell observable');
}

async function ready(page, label) {
  const errors = [];
  const requests = new Set();
  const propertyResponses = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('request', request => requests.add(request.url()));
  page.on('response', response => {
    const pathname = new URL(response.url()).pathname;
    if (new URL(response.url()).origin !== previewOrigin || !/^\/assets\/properties(?:\.json|\/)/.test(pathname)) return;
    propertyResponses.push((async () => {
      const body = await response.body();
      return { pathname, status: response.status(), sizeBytes: body.length, checksum: hash(body), payload: JSON.parse(body.toString('utf8')) };
    })().catch(error => ({ pathname, error: error.message })));
  });
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  let startupError = null;
  try {
    await page.waitForFunction(() => document.documentElement.dataset.viewerReady === 'true'
      || document.querySelector('#loading')?.classList.contains('is-error')
      || (document.documentElement.dataset.viewerReady === 'false' && !document.querySelector('#stage')),
      null, { timeout: 180_000 });
  } catch (error) { startupError = error.message; }
  const facts = await page.evaluate(() => ({
    ...document.documentElement.dataset,
    overflow: document.documentElement.scrollWidth > innerWidth,
    title: document.title,
    canvasWidth: document.querySelector('#stage')?.clientWidth ?? 0,
    canvasHeight: document.querySelector('#stage')?.clientHeight ?? 0,
    loadingMessage: document.querySelector('#progress')?.textContent ?? document.querySelector('#app')?.textContent?.slice(0, 500),
    statusMessage: document.querySelector('#status')?.textContent,
  }));
  if (startupError || facts.viewerReady !== 'true') {
    report.checks.push({ label, status: 'error', facts, errors, error: startupError || facts.loadingMessage });
    await screenshot(page, `${label}-failed`);
    throw new Error(`${label}: ${startupError || facts.loadingMessage || 'Model did not reach READY'}`);
  }
  assert(Number(facts.componentCount) > 0, 'The real model must have geometry');
  assert(!facts.overflow, 'The mobile page must not scroll horizontally');
  assert(facts.canvasWidth > 250 && facts.canvasHeight > 140, 'Usable model canvas');
  assert.deepEqual(errors, [], 'No uncaught browser errors');
  report.checks.push({ label, facts, errors });
  assert(![...requests].some(requestUrl => new URL(requestUrl).pathname.startsWith('/assets/properties/')),
    'Initial model loading must not download component property shards before a selection');
  return { errors, requests, propertyResponses };
}

async function screenshot(page, name) {
  const file = path.join(output, name + '.png');
  await page.screenshot({ path: file });
  return file;
}

async function touch(cdp, type, points) {
  await cdp.send('Input.dispatchTouchEvent', {
    type, touchPoints: points.map(([id, x, y]) => ({ id, x, y })),
  });
}

(async () => {
  await fs.mkdir(output, { recursive: false });
  let browser;
  let activePage;
  try {
    localProperties = await readLocalPreviewManifest();
    styleEvidence = await readStyleEvidence();
    browser = await chromium.launch({ headless: true });
    if (qaScope === 'CUSTOM_PALETTE_NATIVE') {
      const context = await browser.newContext({ viewport: { width: 375, height: 812 },
        deviceScaleFactor: 1, isMobile: true, hasTouch: true });
      activePage = await context.newPage();
      const result = await ready(activePage, 'custom-palette-mobile-real-model');
      const source = await selectComponentFromTree(activePage, 3727757);
      await verifyCustomPaletteAcrossNativeModels(activePage, { localId: 3727757, stableId: source.sourceStableId });
      await propertyResponses(result);
      assert.deepEqual(result.errors, []);
      assertIsolatedRequests(result.requests, 'custom-palette-sample-network-isolation');
      await context.close();
      report.status = 'PASS';
      return;
    }
    const desktop = await browser.newContext({ viewport: { width: 1440, height: 960 } });
    const page = await desktop.newPage();
    activePage = page;
    const desktopResult = await ready(page, 'desktop-real-model');
    await screenshot(page, 'desktop');
    const canvas = page.locator('#stage');
    const box = await canvas.boundingBox();
    let selected = false;
    const desktopRatios = [.5, .4, .6, .3, .7, .2, .8];
    // The first point comes from this immutable sample's rendered pipe cluster;
    // the remaining candidates are a bounded screen grid, never API selection.
    const desktopCandidates = [[.65, .67], ...desktopRatios.flatMap(y => desktopRatios.map(x => [x, y]))].slice(0, 49);
    const desktopAttempts = [];
    for (const [x, y] of desktopCandidates) {
      const previousSamples = await page.evaluate(() => Number(document.documentElement.dataset.selectionSampleCount || 0));
      await page.mouse.click(box.x + box.width * x, box.y + box.height * y);
      const completed = await page.waitForFunction(previous => Number(document.documentElement.dataset.selectionSampleCount || 0) > previous,
        previousSamples, { timeout: 3_000 }).then(() => true, () => false);
      selected = await page.locator('#status').innerText().then(s => s.includes('已选择构件'));
      desktopAttempts.push({ x, y, completed, selected });
      if (selected) break;
    }
    assert(selected, 'A real component can be picked in the model');
    report.checks.push({ label: 'desktop-component-pick', status: await page.locator('#status').innerText(), attempts: desktopAttempts });
    await verifySharedModelStyle(page, 'desktop-shared-palette-and-actual-materials', [234, await selectedLocalId(page)]);
    await screenshot(page, 'desktop-selected');
    await verifyDesktopExplosion(page);
    assert.deepEqual(desktopResult.errors, []);
    await propertyResponses(desktopResult);
    assertIsolatedRequests(desktopResult.requests, 'desktop-sample-network-isolation');
    await desktop.close();

    const mobile = await browser.newContext({ viewport: { width: 375, height: 812 },
      deviceScaleFactor: 1, isMobile: true, hasTouch: true });
    const phone = await mobile.newPage();
    activePage = phone;
    const mobileResult = await ready(phone, 'mobile-portrait-real-model');
    const security = await phone.evaluate(() => ({ origin: location.origin, secureContext: isSecureContext, webCryptoAvailable: Boolean(globalThis.crypto?.subtle) }));
    assert(!['localhost', '127.0.0.1', '[::1]'].includes(new URL(security.origin).hostname),
      'Phone acceptance must use the actual LAN origin rather than the loopback secure-context exception');
    assert.equal(new URL(security.origin).protocol, 'http:');
    assert.equal(security.secureContext, false, 'Property hashes and workers must work on the actual insecure LAN origin');
    report.checks.push({ label: 'mobile-lan-origin-without-secure-context', ...security });
    await screenshot(phone, 'mobile-portrait');
    await touchTargets(phone, ['#reset', '#fit', '#component-tree-toggle', '#sections-toggle', '#explode-toggle', '#tools-toggle', '#fullscreen'], 'mobile-main-controls-44px');
    const cdp = await mobile.newCDPSession(phone);
    const phoneCanvas = phone.locator('#stage');
    const b = await phoneCanvas.boundingBox();
    const cx = b.x + b.width / 2, cy = b.y + b.height / 2;
    const selectionBefore = await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0');
    const before = hash(await phoneCanvas.screenshot());
    const orbitBefore = await pose(phone);
    await touch(cdp, 'touchStart', [[1, cx-30, cy]]);
    for (let i=1; i<=8; i++) await touch(cdp, 'touchMove', [[1, cx-30+i*10, cy+i*2]]);
    await touch(cdp, 'touchEnd', []);
    await phone.waitForTimeout(800);
    const orbitAfter = await pose(phone);
    assert(vectorDistance(direction(orbitBefore), direction(orbitAfter)) > .001,
      'Single-finger orbit changes the actual camera direction');
    assert.notEqual(hash(await phoneCanvas.screenshot()), before, 'Single-finger orbit changes the model view');
    assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), selectionBefore,
      'Dragging must not pick a component');
    report.checks.push({ label: 'single-finger-orbit-no-mispick', passed: true, before: orbitBefore, after: orbitAfter });

    const distanceBefore = Number(await phone.evaluate(() => document.documentElement.dataset.cameraDistance));
    await touch(cdp, 'touchStart', [[1,cx-40,cy],[2,cx+40,cy]]);
    for (let i=1; i<=8; i++) await touch(cdp,'touchMove',[[1,cx-40-i*6,cy],[2,cx+40+i*6,cy]]);
    await touch(cdp, 'touchEnd', []);
    await phone.waitForTimeout(800);
    const distanceAfter = Number(await phone.evaluate(() => document.documentElement.dataset.cameraDistance));
    assert(distanceAfter < distanceBefore * .95, 'Two-finger spread zooms into real geometry');
    assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), selectionBefore,
      'Pinch must not pick a component');
    report.checks.push({ label: 'two-finger-zoom-no-mispick', distanceBefore, distanceAfter });

    const beforePan = hash(await phoneCanvas.screenshot());
    const panBefore = await pose(phone);
    await touch(cdp, 'touchStart', [[1,cx-40,cy],[2,cx+40,cy]]);
    for (let i=1; i<=8; i++) await touch(cdp,'touchMove',[[1,cx-40+i*4,cy+i*3],[2,cx+40+i*4,cy+i*3]]);
    await touch(cdp, 'touchEnd', []);
    await phone.waitForTimeout(800);
    const panAfter = await pose(phone);
    assert(vectorDistance(panBefore.target, panAfter.target) > panBefore.distance * .001,
      'Two-finger movement changes the actual camera target');
    assert(vectorDistance(panBefore.position, panAfter.position) > panBefore.distance * .001,
      'Two-finger movement translates the actual camera position');
    assert.notEqual(hash(await phoneCanvas.screenshot()), beforePan, 'Two-finger movement pans the real model');
    assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), selectionBefore);
    report.checks.push({ label: 'two-finger-pan-no-mispick', passed: true, before: panBefore, after: panAfter });

    await phone.evaluate(() => {
      window.__previewQaPointerEvents = [];
      for (const type of ['pointerdown', 'pointerup', 'pointercancel']) {
        document.querySelector('#stage').addEventListener(type,
          event => window.__previewQaPointerEvents.push({ type: event.type, id: event.pointerId }));
      }
    });
    await touch(cdp, 'touchStart', [[1,cx-40,cy],[2,cx+40,cy]]);
    // CDP touchMove supplies the active set; removing one point releases it.
    await touch(cdp, 'touchMove', [[1,cx-40,cy]]);
    await touch(cdp, 'touchEnd', []);
    await phone.waitForTimeout(500);
    const multiEvents = await phone.evaluate(() => window.__previewQaPointerEvents);
    assert(multiEvents.filter(event => event.type === 'pointerup').length >= 2,
      'The browser must deliver both pointer releases');
    assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), selectionBefore,
      'Releasing one finger after a multi-touch gesture must not create a tap');
    await touch(cdp, 'touchStart', [[1,cx,cy]]);
    await touch(cdp, 'touchCancel', []);
    await phone.waitForTimeout(500);
    assert(await phone.evaluate(() => window.__previewQaPointerEvents.some(event => event.type === 'pointercancel')),
      'The browser must deliver a real pointercancel');
    assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), selectionBefore,
      'A cancelled touch must not pick a component');
    await touch(cdp, 'touchStart', [[1,cx,cy]]);
    await phone.waitForTimeout(650);
    await touch(cdp, 'touchEnd', []);
    await phone.waitForTimeout(500);
    assert.equal(await phone.evaluate(() => document.documentElement.dataset.selectionSampleCount || '0'), selectionBefore,
      'Holding beyond the 500ms short-tap limit must not pick a component');
    report.checks.push({ label: 'multi-release-cancel-and-long-press-no-mispick', passed: true, multiEvents });

    await phone.locator('#reset').click();
    await phone.waitForTimeout(600);
    const resetDistance = Number(await phone.evaluate(() => document.documentElement.dataset.cameraDistance));
    const homeDistance = Number(await phone.evaluate(() => document.documentElement.dataset.homeViewDistance));
    assert(Math.abs(resetDistance-homeDistance) < homeDistance*.02, 'Reset returns to saved home view');
    let mobilePick = null;
    const ratios = [.5, .4, .6, .3, .7, .2, .8];
    for (const y of ratios) {
      for (const x of ratios) {
        await touch(cdp, 'touchStart', [[1,b.x+b.width*x,b.y+b.height*y]]);
        await touch(cdp, 'touchEnd', []);
        await phone.waitForFunction(() => document.querySelector('#status').textContent.includes('已选择构件'),
          null, { timeout: 1_500 }).catch(() => {});
        if ((await phone.locator('#status').innerText()).includes('已选择构件')) { mobilePick = { x, y }; break; }
      }
      if (mobilePick) break;
    }
    assert(mobilePick, 'A real short touch must select a component within the bounded 49-point scan');
    await phone.locator('#component-details-panel').waitFor({ state: 'visible', timeout: 30_000 });
    await phone.waitForFunction(() => document.querySelector('#component-details-panel').getAttribute('aria-busy') === 'false',
      null, { timeout: 60_000 });
    const detail = await phone.locator('#component-details-content').evaluate(element => ({
      stableId: [...element.querySelectorAll('dt')].find(item => item.textContent === 'IFC GlobalId / sourceStableId')?.nextElementSibling?.textContent,
      localIds: ([...element.querySelectorAll('dt')].find(item => item.textContent === '内部几何 localId')?.nextElementSibling?.textContent ?? '')
        .split(',').map(value => Number(value.trim())).filter(value => Number.isSafeInteger(value) && value > 0),
      text: element.textContent,
    }));
    assert(detail.stableId && detail.stableId !== '未提供', 'Selected geometry has its real IFC component identity');
    assert(!/失败|出错/.test(await phone.locator('#component-details-status').innerText()), 'Component detail loads without an error');
    await verifyCompleteDetail(phone, mobileResult, detail);
    await verifySharedModelStyle(phone, 'mobile-shared-palette-and-actual-materials', [234, ...detail.localIds]);
    await touchTargets(phone, ['#component-details-close', '#component-focus'], 'mobile-component-detail-controls-44px');
    report.checks.push({ label: 'mobile-short-tap-real-component-and-details', mobilePick, stableId: detail.stableId, detailCharacters: detail.text.length });
    await screenshot(phone, 'mobile-selected-details');
    await phone.locator('#component-details-close').click();

    await openTool(phone, '#component-tree-toggle');
    await phone.locator('#component-tree-panel').waitFor({ state: 'visible' });
    await touchTargets(phone, ['#component-tree-search', '#component-tree-close', '#component-tree-focus'], 'mobile-component-tree-controls-44px');
    await phone.locator('#component-tree-search').fill(detail.stableId);
    const treeMatch = phone.locator(`#component-tree-list [data-stable-id=${JSON.stringify(detail.stableId)}]`).first();
    await treeMatch.waitFor({ state: 'visible', timeout: 20_000 });
    await treeMatch.click();
    // On a phone, choosing a tree result opens its detail and closes the tree.
    await phone.locator('#component-details-panel').waitFor({ state: 'visible' });
    await phone.locator('#component-focus').click();
    await phone.waitForFunction(id => document.documentElement.dataset.focusedComponent === id,
      detail.stableId, { timeout: 30_000 });
    const focusedView = await phone.evaluate(() => ({
      boundsMode: document.documentElement.dataset.focusBoundsMode,
      geometryPrecisionMode: document.documentElement.dataset.geometryPrecisionMode,
      precisionAdmission: document.documentElement.dataset.precisionAdmission,
    }));
    assert.equal(focusedView.boundsMode, 'CONSERVATIVE_ITEM_BOX',
      'This large undeformed model must use bounded item-box focus rather than bypass the precision gate');
    assert.equal(focusedView.geometryPrecisionMode, 'DEFAULT',
      'Focusing a component must not switch the whole large model to ALL_VISIBLE');
    await phone.waitForFunction(() => document.querySelector('#component-tree-panel').hidden
      && document.querySelector('#component-details-panel').hidden
      && document.activeElement === document.querySelector('#stage'), null, { timeout: 5_000 });
    await phone.waitForTimeout(700);
    report.checks.push({ label: 'component-tree-search-and-focus', stableId: detail.stableId, focused: true, ...focusedView });
    await verifySharedModelStyle(phone, 'mobile-focused-component-actual-material', detail.localIds);
    await screenshot(phone, 'mobile-tree-search-focus');
    await openTool(phone, '#component-tree-toggle');
    await phone.locator('#component-tree-panel').waitFor({ state: 'visible' });
    await phone.locator('#component-tree-search').fill(detail.stableId);
    await treeMatch.waitFor({ state: 'visible' });
    await treeMatch.click();
    await phone.locator('#component-details-panel').waitFor({ state: 'visible', timeout: 10_000 });
    assert((await phone.locator('#component-details-content').innerText()).includes(detail.stableId),
      'Reopening the same selected component after focus must still show its detail');
    report.checks.push({ label: 'reopen-same-component-details-after-focus', stableId: detail.stableId, passed: true });
    await phone.locator('#component-details-close').click();
    if (await phone.locator('#component-tree-panel').isVisible()) await phone.locator('#component-tree-close').click();
    await phone.locator('#reset').click();
    await phone.waitForTimeout(600);

    const stableB = await verifyResolvedSelectionStability(phone, cdp, b, detail.localIds[0]);
    await verifyPhoneExplosion(phone, cdp, b);

    await openTool(phone, '#colors-toggle');
    await phone.locator('#color-panel').waitFor({ state: 'visible' });
    await (await phone.locator('#color-panel').elementHandle()).waitForElementState('stable', { timeout: 5_000 });
    const panel = await phone.locator('#color-panel').boundingBox();
    assert(panel.x >= -1 && panel.x+panel.width <= 376, 'Settings panel fits phone width');
    await touchTargets(phone, ['#close-colors', '#reset-colors'], 'mobile-color-controls-44px');
    await screenshot(phone, 'mobile-colors');
    await phone.locator('#close-colors').click();
    await phone.locator('#color-panel').waitFor({ state: 'hidden' });

    for (const forcedFallback of [false, true]) {
      if (forcedFallback) await phone.evaluate(() => {
        const app = document.querySelector('#app');
        window.__previewQaFullscreenDescriptor = Object.getOwnPropertyDescriptor(app, 'requestFullscreen');
        Object.defineProperty(app, 'requestFullscreen', { configurable: true, value: undefined });
      });
      try {
        await phone.locator('#fullscreen').click();
        await phone.waitForFunction(() => Boolean(document.fullscreenElement)
          || document.documentElement.classList.contains('viewer-expanded'));
        const fullscreenMode = await phone.evaluate(() => document.fullscreenElement ? 'native' : 'css-fallback');
        if (forcedFallback) assert.equal(fullscreenMode, 'css-fallback');
        assert.equal(await phone.locator('#fullscreen').getAttribute('aria-pressed'), 'true');
        await phone.locator('#fullscreen').click();
        await phone.waitForFunction(() => !document.fullscreenElement
          && !document.documentElement.classList.contains('viewer-expanded'));
        assert.equal(await phone.locator('#fullscreen').getAttribute('aria-pressed'), 'false');
        assert.equal(await phone.evaluate(() => document.documentElement.dataset.viewerReady), 'true');
        report.checks.push({ label: 'fullscreen-enter-exit', mode: fullscreenMode, forcedFallback });
      } finally {
        if (forcedFallback) await phone.evaluate(() => {
          const app = document.querySelector('#app');
          if (window.__previewQaFullscreenDescriptor) Object.defineProperty(app, 'requestFullscreen', window.__previewQaFullscreenDescriptor);
          else delete app.requestFullscreen;
          delete window.__previewQaFullscreenDescriptor;
        });
      }
    }
    await phone.setViewportSize({ width: 812, height: 375 });
    await phone.waitForTimeout(800);
    const landscape = await phoneCanvas.boundingBox();
    assert(landscape.width > 600 && landscape.height > 140, 'Landscape keeps a usable model surface');
    await screenshot(phone, 'mobile-landscape');
    report.checks.push({ label: 'reset-settings-and-landscape', landscape, resetDistance, homeDistance });
    await touchTargets(phone, ['#reset', '#fit', '#component-tree-toggle', '#sections-toggle', '#explode-toggle', '#tools-toggle', '#fullscreen'], 'mobile-landscape-controls-44px');
    const customB = await selectComponentFromTree(phone, 3727757);
    await verifyCustomPaletteAcrossNativeModels(phone, { localId: 3727757, stableId: customB.sourceStableId });
    assert.deepEqual(mobileResult.errors, []);
    await propertyResponses(mobileResult);
    assertIsolatedRequests(mobileResult.requests, 'mobile-sample-network-isolation');
    await mobile.close();
    report.status = 'PASS';
  } catch (error) {
    report.status = 'error';
    report.error = error.message;
    if (activePage && !activePage.isClosed()) {
      report.failureState = await activePage.evaluate(() => ({
        ...document.documentElement.dataset,
        status: document.querySelector('#status')?.textContent,
        detailsVisible: document.querySelector('#component-details-panel')?.hidden === false,
        treeVisible: document.querySelector('#component-tree-panel')?.hidden === false,
        activeElement: document.activeElement?.id,
      })).catch(failure => ({ observationError: failure.message }));
      report.failureScreenshot = await screenshot(activePage, 'failure-state').catch(() => null);
    }
    throw error;
  } finally {
    await browser?.close();
    report.completedAt = new Date().toISOString();
    await fs.writeFile(path.join(output, 'browser-qa.json'), JSON.stringify(report, null, 2) + '\n');
  }
  console.log(JSON.stringify(report, null, 2));
})().catch(error => { console.error(error.stack); process.exitCode=1; });
