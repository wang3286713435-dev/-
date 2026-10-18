#!/usr/bin/env node
const fs = require('node:fs');
const path = require('node:path');

const { chromium } = require('playwright');
const { PNG } = require('pngjs');

const cases = JSON.parse(process.env.BIM_LW_VIEWER_CASES || '[]');
const evidenceDir = process.env.BIM_LW_VIEWER_EVIDENCE_DIR;
if (!Array.isArray(cases) || cases.length === 0 || !evidenceDir) {
  throw new Error('BIM Viewer browser gate configuration is incomplete');
}
fs.mkdirSync(evidenceDir, { recursive: true, mode: 0o700 });

function canvasMetrics(buffer) {
  const png = PNG.sync.read(buffer);
  const colors = new Set();
  let opaque = 0;
  let sum = 0;
  let squared = 0;
  for (let index = 0; index < png.data.length; index += 4) {
    const red = png.data[index];
    const green = png.data[index + 1];
    const blue = png.data[index + 2];
    const alpha = png.data[index + 3];
    if (alpha > 240) opaque += 1;
    const luminance = (red * 299 + green * 587 + blue * 114) / 1000;
    sum += luminance;
    squared += luminance * luminance;
    colors.add(`${red >> 4}:${green >> 4}:${blue >> 4}`);
  }
  const pixels = png.width * png.height;
  const mean = sum / pixels;
  const deviation = Math.sqrt(Math.max(0, squared / pixels - mean * mean));
  return {
    width: png.width,
    height: png.height,
    opaqueRatio: opaque / pixels,
    quantizedColorCount: colors.size,
    luminanceDeviation: deviation,
  };
}

function applicationConsoleFailures(messages) {
  return messages.filter((message) => !(
    message.includes('GL Driver Message')
    && message.includes('GPU stall due to ReadPixels')
  ));
}

async function runCase(browser, testCase) {
  const context = await browser.newContext({
    viewport: testCase.viewport,
    deviceScaleFactor: 1,
  });
  const page = await context.newPage();
  const consoleFailures = [];
  page.on('console', (message) => {
    if (message.type() === 'error' || message.type() === 'warning') {
      consoleFailures.push(`${message.type()}:${message.text()}`);
    }
  });
  page.on('pageerror', (error) => consoleFailures.push(`pageerror:${error.message}`));

  const hostUrl = testCase.hostUrl;
  await page.goto(hostUrl, { waitUntil: 'domcontentloaded', timeout: 30_000 });
  await page.waitForFunction(
    (url) => Array.from(document.querySelectorAll('iframe'))
      .some((frame) => frame.src === url),
    testCase.url,
    { timeout: 30_000 },
  );
  const viewerFrame = await waitForViewerFrame(page, testCase.url);
  await viewerFrame.waitForLoadState('domcontentloaded');
  try {
    await viewerFrame.waitForFunction(
      () => document.documentElement.dataset.viewerBootstrapReady === 'true',
      null,
      { timeout: 30_000 },
    );
  } catch (error) {
    const diagnostic = await viewerFrame.evaluate(() => ({
      url: window.location.href,
      htmlClass: document.documentElement.className,
      dataset: { ...document.documentElement.dataset },
      scripts: Array.from(document.scripts).map((script) => script.src || 'inline'),
      body: document.body?.innerText?.slice(0, 500) || '',
    })).catch((failure) => ({ evaluateError: failure.message }));
    throw new Error(`${testCase.name}: Viewer bootstrap readiness failed: ${JSON.stringify(diagnostic)}; console=${applicationConsoleFailures(consoleFailures).join(' | ')}; ${error.message}`);
  }
  await page.locator('#viewer').evaluate((element, payload) => {
    const channel = new MessageChannel();
    element.contentWindow.postMessage(
      { type: 'zhuoyu:bim-viewer:connect', protocolVersion: 1 },
      '*',
      [channel.port2],
    );
    channel.port1.postMessage({
      type: 'zhuoyu:bim-viewer:bootstrap',
      payload,
    });
  }, testCase.bootstrap);
  try {
    await viewerFrame.waitForFunction(
      () => ['true', 'false'].includes(document.documentElement.dataset.viewerReady),
      null,
      { timeout: 120_000 },
    );
    const viewerReady = await viewerFrame.evaluate(
      () => document.documentElement.dataset.viewerReady,
    );
    if (viewerReady !== 'true') throw new Error('Viewer reported a terminal load failure');
  } catch (error) {
    const diagnostic = await viewerFrame.evaluate(() => ({
      dataset: { ...document.documentElement.dataset },
      body: document.body?.innerText?.slice(0, 700) || '',
    })).catch((failure) => ({ evaluateError: failure.message }));
    throw new Error(`${testCase.name}: Viewer load failed: ${JSON.stringify(diagnostic)}; console=${applicationConsoleFailures(consoleFailures).join(' | ')}; ${error.message}`);
  }
  await page.waitForTimeout(1_000);

  const canvas = viewerFrame.locator('#stage');
  const canvasBox = await canvas.boundingBox();
  if (!canvasBox || canvasBox.width < 240 || canvasBox.height < 240) {
    throw new Error(`${testCase.name}: canvas is not stably framed`);
  }
  const layout = await viewerFrame.evaluate(() => {
    const stage = document.querySelector('.stage-wrap').getBoundingClientRect();
    const toolbar = document.querySelector('.toolbar').getBoundingClientRect();
    const loading = document.querySelector('#loading');
    return {
      viewerReady: document.documentElement.dataset.viewerReady,
      renderState: document.documentElement.dataset.viewerRenderState || 'ready',
      componentCount: Number(document.documentElement.dataset.componentCount),
      cameraDistance: Number(document.documentElement.dataset.cameraDistance),
      cameraNear: Number(document.documentElement.dataset.cameraNear),
      cameraFar: Number(document.documentElement.dataset.cameraFar),
      clippingUpdates: Number(document.documentElement.dataset.cameraClippingUpdateCount),
      loadingHidden: loading.hidden,
      stageTop: stage.top,
      toolbarBottom: toolbar.bottom,
      bodyWidth: document.body.scrollWidth,
      viewportWidth: window.innerWidth,
    };
  });
  if (layout.componentCount !== 5667 || !layout.loadingHidden) {
    throw new Error(`${testCase.name}: real component package did not finish loading`);
  }
  if (layout.toolbarBottom > layout.stageTop + 1 || layout.bodyWidth > layout.viewportWidth + 2) {
    throw new Error(`${testCase.name}: viewer controls overlap or overflow the viewport`);
  }
  if (!(layout.cameraNear > 0 && layout.cameraFar > layout.cameraNear)) {
    throw new Error(`${testCase.name}: dynamic clipping is invalid`);
  }

  const canvasPath = path.join(evidenceDir, `${testCase.name}-canvas.png`);
  const pagePath = path.join(evidenceDir, `${testCase.name}-page.png`);
  const canvasBuffer = await canvas.screenshot({ path: canvasPath });
  await page.screenshot({ path: pagePath, fullPage: true });
  const pixels = canvasMetrics(canvasBuffer);
  if (pixels.opaqueRatio < 0.98 || pixels.quantizedColorCount < 24 || pixels.luminanceDeviation < 7) {
    throw new Error(`${testCase.name}: canvas pixel gate detected a blank or flat frame`);
  }

  await page.mouse.move(
    canvasBox.x + canvasBox.width * 0.52,
    canvasBox.y + canvasBox.height * 0.48,
  );
  await page.mouse.wheel(0, -1_600);
  await page.waitForTimeout(1_200);
  const zoom = await viewerFrame.evaluate(() => ({
    distance: Number(document.documentElement.dataset.cameraDistance),
    near: Number(document.documentElement.dataset.cameraNear),
    far: Number(document.documentElement.dataset.cameraFar),
    updates: Number(document.documentElement.dataset.cameraClippingUpdateCount),
  }));
  if (!(zoom.distance < layout.cameraDistance && zoom.near > 0 && zoom.far > zoom.near)) {
    throw new Error(`${testCase.name}: wheel zoom did not move toward the cursor safely`);
  }
  if (zoom.updates < layout.clippingUpdates) {
    throw new Error(`${testCase.name}: clipping diagnostics regressed during zoom`);
  }
  const applicationFailures = applicationConsoleFailures(consoleFailures);
  if (applicationFailures.length > 0) {
    throw new Error(`${testCase.name}: console failures: ${applicationFailures.join(' | ')}`);
  }

  await context.close();
  return {
    name: testCase.name,
    viewport: testCase.viewport,
    componentCount: layout.componentCount,
    canvas: pixels,
    homeCamera: {
      distance: layout.cameraDistance,
      near: layout.cameraNear,
      far: layout.cameraFar,
    },
    zoomCamera: zoom,
    consoleFailures: 0,
    ignoredBrowserReadbackDiagnostics:
      consoleFailures.length - applicationFailures.length,
  };
}

async function waitForViewerFrame(page, url) {
  const deadline = Date.now() + 30_000;
  const expected = new URL(url);
  while (Date.now() < deadline) {
    const frame = page.frames().find((candidate) => {
      try {
        const actual = new URL(candidate.url());
        return actual.origin === expected.origin && actual.pathname === expected.pathname;
      } catch {
        return false;
      }
    });
    if (frame) return frame;
    await page.waitForTimeout(50);
  }
  throw new Error(`isolated Viewer frame did not load: ${page.frames().map((frame) => frame.url()).join(' | ')}`);
}

(async () => {
  const browser = await chromium.launch({
    headless: true,
    args: ['--use-angle=swiftshader', '--enable-webgl', '--ignore-gpu-blocklist'],
  });
  try {
    const results = [];
    for (const testCase of cases) results.push(await runCase(browser, testCase));
    fs.writeFileSync(
      path.join(evidenceDir, 'browser-summary.json'),
      `${JSON.stringify({ status: 'PASS', results }, null, 2)}\n`,
      { mode: 0o600 },
    );
    process.stdout.write(`BIM Viewer browser gate PASS=${results.length} FAIL=0\n`);
  } finally {
    await browser.close();
  }
})().catch((error) => {
  process.stderr.write(`${error.message}\n`);
  process.exitCode = 1;
});
