#!/usr/bin/env node
// Local synthetic IFC -> pinned real SDK -> private thin host -> public Viewer API.
// No business artifact, remote preview, sidecar, installed dependency, or user browser.
const fs = require('node:fs/promises');
const path = require('node:path');
const os = require('node:os');
const http = require('node:http');
const crypto = require('node:crypto');
const zlib = require('node:zlib');
const assert = require('node:assert/strict');
const { createRequire } = require('node:module');
const { pathToFileURL } = require('node:url');
const root = path.resolve(__dirname, '../../..');
const req = createRequire(path.join(root, 'workers/bim-fragments-worker/viewer-preview/package.json'));
const { chromium } = require('playwright');
const hash = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const jsonBytes = value => Buffer.from(JSON.stringify(value, null, 2));

// Screenshot pixels, rather than an unclipped bounding box or a plane equation,
// are the independent visual evidence accompanying each actual pointer pick.
function pngPixels(bytes) {
  assert.equal(bytes.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
  let width, height, channels, data = [];
  for (let offset = 8; offset < bytes.length;) {
    const length = bytes.readUInt32BE(offset), type = bytes.toString('ascii', offset + 4, offset + 8);
    const body = bytes.subarray(offset + 8, offset + 8 + length);
    if (type === 'IHDR') {
      width = body.readUInt32BE(0); height = body.readUInt32BE(4);
      assert.equal(body[8], 8); assert.equal(body[12], 0);
      channels = ({ 2: 3, 6: 4 })[body[9]]; assert(channels, 'RGB/RGBA screenshot required');
    } else if (type === 'IDAT') data.push(body);
    offset += length + 12;
  }
  const packed = zlib.inflateSync(Buffer.concat(data)), stride = width * channels;
  const pixels = Buffer.alloc(height * stride);
  const paeth = (a, b, c) => { const p = a + b - c, x = Math.abs(p - a), y = Math.abs(p - b), z = Math.abs(p - c); return x <= y && x <= z ? a : y <= z ? b : c; };
  for (let y = 0; y < height; y++) {
    const filter = packed[y * (stride + 1)]; assert(filter <= 4);
    for (let x = 0; x < stride; x++) {
      const a = x >= channels ? pixels[y * stride + x - channels] : 0;
      const b = y ? pixels[(y - 1) * stride + x] : 0;
      const c = y && x >= channels ? pixels[(y - 1) * stride + x - channels] : 0;
      const add = [0, a, b, Math.floor((a + b) / 2), paeth(a, b, c)][filter];
      pixels[y * stride + x] = (packed[y * (stride + 1) + x + 1] + add) & 255;
    }
  }
  const rgb = [0, 0, 0];
  for (let i = 0; i < pixels.length; i += channels) for (let c = 0; c < 3; c++) rgb[c] += pixels[i + c];
  return { width, height, sha256: hash(pixels), meanRgb: rgb.map(value => value / (width * height)) };
}

async function sourceHashes(directory) {
  const rows = [];
  for (const entry of await fs.readdir(directory, { withFileTypes: true })) {
    const file = path.join(directory, entry.name);
    if (entry.isDirectory()) rows.push(...await sourceHashes(file));
    else rows.push({ path: path.relative(root, file), sha256: hash(await fs.readFile(file)) });
  }
  return rows;
}

(async () => {
  // Vite/Rollup requires a canonical root on macOS (/var is /private/var).
  const directory = await fs.realpath(await fs.mkdtemp(path.join(process.env.MODEL_REUSE_QA_DIR || os.tmpdir(), 'viewer-model-reuse-')));
  const input = path.join(directory, 'host'), output = path.join(directory, 'build');
  await fs.mkdir(input);
  await fs.copyFile(__filename, path.join(directory, 'check-model-reuse.cjs'));
  const report = { schemaVersion: 'viewer-model-reuse-browser-qa/1', scope: 'LOCAL_SYNTHETIC_IFC_REAL_PINNED_SDK_PUBLIC_MOUNT_API',
    startedAt: new Date().toISOString(), result: 'FAIL', directory, models: [], scenarios: [], requests: [], sourceFiles: [] };
  report.allBoxFacesEnabled = process.env.MODEL_REUSE_ALL_BOX_FACES === '1';
  report.helperNavigationEnabled = process.env.MODEL_REUSE_HELPER_NAVIGATION === '1';
  report.inputInterruptionsEnabled = process.env.MODEL_REUSE_INPUT_INTERRUPTION === '1';
  const configurations = [
    { key: 'metre-box', dimensions: [2, 1, 3], millimetres: false },
    { key: 'millimetre-box', dimensions: [1000, 250, 500], millimetres: true },
    { key: 'metre-multipart', dimensions: [2, 1, 3], millimetres: false, multipleParts: true },
  ];
  let server, activeModel;
  try {
    report.sourceFiles = await sourceHashes(path.join(root, 'packages/bim-viewer-runtime/src'));
    for (const file of [__filename, path.join(root, 'packages/bim-viewer-runtime/test/fixtures/exploded-picking-fixture.mjs')]) {
      report.sourceFiles.push({ path: path.relative(root, file), sha256: hash(await fs.readFile(file)) });
    }
    if(report.inputInterruptionsEnabled){
      const file=path.join(__dirname,'check-section-input-interruptions.cjs');
      report.sourceFiles.push({path:path.relative(root,file),sha256:hash(await fs.readFile(file))});
      await fs.copyFile(file,path.join(directory,'check-section-input-interruptions.cjs'));
    }
    const { createRealSdkGeometryFixture } = await import(pathToFileURL(path.join(root, 'packages/bim-viewer-runtime/test/fixtures/exploded-picking-fixture.mjs')).href);
    const fixtures = new Map();
    for (const config of configurations) {
      const fixture = await createRealSdkGeometryFixture(config);
      try {
        const { model, three, bytes, rawIfcBytes } = fixture;
        const ids = model.getItemsIdsWithGeometry(), guids = model.getGuidsByLocalIds(ids), records = model.getItemsData(ids);
        const geometries = model.getItemsGeometry(ids);
        const componentRecords = ids.map((localId, i) => {
          assert.equal(records[i]._guid.value, guids[i]);
          assert.match(guids[i], /^[0-9A-Za-z_$]{22}$/);
          assert(new TextDecoder().decode(rawIfcBytes).includes(`'${guids[i]}'`));
          return { localId, sourceStableId: guids[i], ifcClass: records[i]._category.value };
        });
        const bounds = parts => {
          const box = new three.Box3();
          for (const part of parts) for (let i = 0; i < part.positions.length; i += 3) {
            box.expandByPoint(new three.Vector3().fromArray(part.positions, i).applyMatrix4(part.transform));
          }
          return { min: box.min.toArray(), max: box.max.toArray(), center: box.getCenter(new three.Vector3()).toArray(), lengths: box.getSize(new three.Vector3()).toArray() };
        };
        const target = { stableId: guids[0], localIds: ids.filter((id, i) => guids[i] === guids[0]), bounds: bounds(geometries[0]),
          // Each individual synthetic part is a convex extruded rectangle; its
          // center is occupied. The multipart GROUP AABB center is deliberately unused.
          convexPart: bounds([geometries[0][0]]), convexParts: geometries[0].map(part => bounds([part])),
          componentLengths:config.dimensions.map((value,index)=>(value*(config.millimetres?.001:1))+(config.multipleParts&&index===0?100:0)) };
        if (!config.multipleParts) {
          const expected = config.dimensions.map(x => x * (config.millimetres ? .001 : 1)).sort((a, b) => a - b);
          target.bounds.lengths.slice().sort((a, b) => a - b).forEach((x, i) => assert(Math.abs(x - expected[i]) < 1e-5));
        }
        const modelDirectory = path.join(directory, 'models', config.key); await fs.mkdir(modelDirectory, { recursive: true });
        const artifacts = new Map([
          ['model.frag', Buffer.from(bytes)],
          ['component-index.json', jsonBytes({ schemaVersion: 'bim-lw-component-index/1', sourceSystem: 'IFC_GLOBAL_ID', components: componentRecords })],
          ['relations.json', jsonBytes({ schemaVersion: 'bim-lw-relations/1', spatialTree: [] })],
          ['properties.json', jsonBytes({ schemaVersion: 'bim-lw-properties/1', records: componentRecords.map((record, i) => ({
            localId: record.localId, sourceStableId: record.sourceStableId, ifcType: record.ifcClass,
            attributes: Object.fromEntries(Object.entries(records[i]).filter(([key]) => !key.startsWith('_')).map(([key, value]) => [key, value.value])), propertySets: [],
          })) })],
          ['model-metadata.json', jsonBytes({ schemaVersion: 'bim-lw-model-metadata/1', ifcSchema: 'IFC4',
            lengthUnit: config.millimetres ? 'MILLI_METRE' : 'METRE',
            sourceLengthUnit: config.millimetres ? 'MILLI_METRE' : 'METRE',
            geometryCoordinateUnit: 'METRE', geometryMetersPerUnit: 1,
            geometryUnitEvidence: 'Pinned IfcImporter SI conversion; actual SDK geometry independently measured against synthetic IFC source dimensions',
          })],
        ]);
        const slots = ['FRAGMENTS_MODEL', 'COMPONENT_INDEX', 'RELATIONS', 'PROPERTIES', 'MODEL_METADATA'];
        const manifest = { profile: 'BIM_VIEW', publicationState: 'CANDIDATE_UNBOUND',
          source: { checksum: hash(rawIfcBytes), sizeBytes: rawIfcBytes.byteLength, ifcSchema: 'IFC4' },
          artifacts: [...artifacts].map(([file, data], i) => ({ slot: slots[i], path: file, checksum: hash(data), sizeBytes: data.byteLength })) };
        artifacts.set('manifest.json', jsonBytes(manifest));
        await fs.writeFile(path.join(modelDirectory, 'source.ifc'), rawIfcBytes);
        for (const [file, data] of artifacts) await fs.writeFile(path.join(modelDirectory, file), data);
        const evidence = { ...config, source: manifest.source, sdkPath: fixture.sdkPath, localIds: ids, guids,
          artifacts: manifest.artifacts, target, geometryPartCounts: geometries.map(parts => parts.length),
          axisLabelsRemainUncalibrated: true, dimensionUnitExplanation: 'Viewer 0.2.0 labels original SDK world-coordinate sizes as uncalibrated model units; source IFC unit is recorded separately and never silently applied twice.' };
        fixtures.set(config.key, { artifacts, evidence, three }); report.models.push(evidence);
      } finally { fixture.model.dispose(); }
    }
    assert.equal(new Set(report.models.map(model => model.source.checksum)).size, configurations.length);
    assert.equal(new Set(report.models.map(model => model.artifacts[0].checksum)).size, configurations.length);
    const main = path.join(root, 'packages/bim-viewer-runtime/src/main.js');
    await fs.writeFile(path.join(input, 'index.html'), '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"><link rel="icon" href="data:,"><title>Private Viewer cross-model QA</title></head><body><div id="app"></div><script type="module" src="/entry.mjs"></script></body></html>');
    await fs.writeFile(path.join(input, 'entry.mjs'), `import {mountViewer} from ${JSON.stringify(main)};
const life=new AbortController();const unitMode=new URLSearchParams(location.search).get('unit');
const descriptor=unitMode?await fetch('/qa-geometry-unit.json').then(r=>r.json()):undefined;
const geometryUnit=unitMode==='mismatch'?{...descriptor,fragmentSha256:'0'.repeat(64)}:descriptor;
const viewer=mountViewer({mode:'sample',title:'本地合成 IFC 跨模型验收',workerPath:'/fragments-worker.mjs',signal:life.signal,geometryUnit});
const pointerEvents=[];for(const type of ['pointerdown','pointerup'])document.addEventListener(type,event=>{if(event.target.id==='stage')pointerEvents.push({type,pointerType:event.pointerType,pointerId:event.pointerId,targetId:event.target.id,x:event.clientX,y:event.clientY,time:performance.now(),publicView:viewer.getState().view,toolCards:[...document.querySelectorAll('[data-tool-id]')].map(e=>{const r=e.getBoundingClientRect();return {id:e.dataset.toolId,rect:{x:r.x,y:r.y,width:r.width,height:r.height}};})});},{capture:true});
window.qa=Object.freeze({state:()=>viewer.getState(),command:command=>viewer.execute(command),capabilities:()=>viewer.getCapabilities(),abort:()=>life.abort(),pointerEvents:()=>pointerEvents.slice()});`);
    const { build } = await import(pathToFileURL(req.resolve('vite')).href), threeDir = path.dirname(req.resolve('three'));
    await build({ configFile: false, root: input, logLevel: 'error', resolve: { alias: [
      { find: /^three$/, replacement: path.join(threeDir, 'three.module.js') },
      { find: /^three\/(.*)$/, replacement: path.resolve(threeDir, '..') + '/$1' },
      { find: /^@thatopen\/fragments$/, replacement: req.resolve('@thatopen/fragments').replace(/index\.cjs$/, 'index.mjs') },
    ] }, build: { target: 'es2022', outDir: output, emptyOutDir: true } });
    await fs.copyFile(path.join(path.dirname(req.resolve('@thatopen/fragments')), 'Worker/worker.mjs'), path.join(output, 'fragments-worker.mjs'));
    report.builtFiles = await sourceHashes(output);
    server = http.createServer(async (request, response) => {
      try {
        const relative = decodeURIComponent(new URL(request.url, 'http://localhost').pathname).replace(/^\//, '') || 'index.html';
        const file = path.resolve(output, relative); if (!file.startsWith(output + path.sep)) throw Error('Invalid path');
        let bytes;
        if(relative==='qa-geometry-unit.json')bytes=jsonBytes({evidence:'CONVERTER_GEOMETRY_FRAME',symbol:'m',metersPerUnit:1,fragmentSha256:fixtures.get(activeModel).evidence.artifacts[0].checksum});
        else try { bytes = await fs.readFile(file); }
        catch { if (!/^assets\/(manifest\.json|model\.frag|component-index\.json|relations\.json|properties\.json|model-metadata\.json)$/.test(relative)) throw Error('Unknown artifact'); bytes = fixtures.get(activeModel).artifacts.get(relative.slice(7)); }
        report.requests.push({ model: activeModel, path: relative, sizeBytes: bytes.length, sha256: hash(bytes) });
        response.setHeader('Content-Type', relative.endsWith('.html') ? 'text/html' : relative.endsWith('.css') ? 'text/css' : /\.(m?js)$/.test(relative) ? 'text/javascript' : relative.endsWith('.json') ? 'application/json' : 'application/octet-stream');
        response.setHeader('Cache-Control', 'no-store'); response.end(bytes);
      } catch { response.statusCode = 404; response.end(); }
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    report.url = `http://127.0.0.1:${server.address().port}/`;
    const devices=[
      { key: 'desktop', viewport: { width: 1280, height: 900 }, isMobile: false, hasTouch: false },
      { key: 'phone', viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true },
    ];
    let cases=configurations.flatMap(config=>devices.map(device=>({config,device,unitMode:''})));
    cases.push({config:configurations[0],device:devices[0],unitMode:'bound'},
      {config:configurations[1],device:devices[1],unitMode:'bound'},
      {config:configurations[1],device:devices[1],unitMode:'mismatch'});
    if(process.env.MODEL_REUSE_CASES){
      const selected=process.env.MODEL_REUSE_CASES.split(',');
      const candidateDevices=[...devices,{key:'phone-landscape',viewport:{width:844,height:390},isMobile:true,hasTouch:true}];
      cases=configurations.flatMap(config=>candidateDevices.flatMap(device=>['','bound','mismatch'].map(unitMode=>({config,device,unitMode}))))
        .filter(({config,device,unitMode})=>selected.includes(config.key+'/'+device.key+'/'+(unitMode||'missing')));
      assert.equal(cases.length,selected.length,'Each explicitly selected case must exist exactly once');report.selectedCases=selected;
    }
    for (const {config,device,unitMode} of cases) {
      activeModel = config.key;
      const fixture = fixtures.get(config.key), scenario = { model: config.key, device: device.key, unitMode:unitMode||'missing', viewport: device.viewport,
        result: 'FAIL', checks: [], states: [], stableLayouts: [], pageErrors: [], consoleErrors: [], pointerEvents: [], screenshots: [] };
      report.scenarios.push(scenario);
      const caseDirectory = path.join(directory, config.key + '-' + device.key+(unitMode?'-'+unitMode:'')); await fs.mkdir(caseDirectory);
      let browser, context, page;
      try {
        const executablePath=chromium.executablePath();
        browser = await chromium.launch({ executablePath, headless: true, args: ['--use-angle=metal'] });
        scenario.browser = { version: browser.version(), executablePath, args: ['--use-angle=metal'], ownership:'OWN_LAUNCHED_CHROME_FOR_TESTING_NO_EXTERNAL_CDP_ATTACH' };
        context = await browser.newContext({ viewport: device.viewport, isMobile: device.isMobile, hasTouch: device.hasTouch, deviceScaleFactor: 1 });
        page = await context.newPage(); page.setDefaultTimeout(15000);
        page.on('pageerror', error => scenario.pageErrors.push(error.message));
        page.on('console', message => { if (message.type() === 'error') scenario.consoleErrors.push(message.text()); });
        await page.goto(report.url+(unitMode?'?unit='+unitMode:''));
        await page.waitForFunction(() => window.qa?.state().ready || document.querySelector('#loading')?.classList.contains('is-error'), null, { timeout: 120000 });
        assert.equal(await page.evaluate(() => window.qa.state().ready), true, await page.locator('#progress').innerText());
        scenario.capabilities = await page.evaluate(() => window.qa.capabilities());
        scenario.gpu = await page.evaluate(() => { const canvas = document.querySelector('#stage'), gl = canvas.getContext('webgl2'), ext = gl.getExtension('WEBGL_debug_renderer_info'); return { vendor: gl.getParameter(gl.VENDOR), renderer: gl.getParameter(gl.RENDERER), version: gl.getParameter(gl.VERSION), unmaskedVendor: ext && gl.getParameter(ext.UNMASKED_VENDOR_WEBGL), unmaskedRenderer: ext && gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) }; });
        assert.match(scenario.gpu.unmaskedRenderer || '', /Metal/i, 'Actual own-browser GPU must use Metal');
        const state = async label => { const value = await page.evaluate(() => window.qa.state()); scenario.states.push({ label, ...value }); return value; };
        const command = async value => assert.notEqual(await page.evaluate(value => window.qa.command(value), value), false, JSON.stringify(value));
        const settle = () => page.waitForTimeout(450);
        const twoFrames = () => page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
        const readLayout = () => page.evaluate(() => {
          const canvas = document.querySelector('#stage'), rect = canvas.getBoundingClientRect();
          return { canvas: { x: rect.x, y: rect.y, width: rect.width, height: rect.height },
            canvasAspect: rect.width / rect.height, view: window.qa.state().view,
            treeHidden: document.querySelector('#component-tree-panel').hidden,
            detailsHidden: document.querySelector('#component-details-panel').hidden,
            extraToolsHidden: document.querySelector('#extra-tools').hidden,
            sectionMenuHidden: document.querySelector('#section-menu').hidden,
            explosionPanelHidden: document.querySelector('#explode-panel').hidden };
        });
        const stabilizeCanvasLayout = async () => {
          // Keep one real, fixed layout for every pointer and screenshot. Closing
          // details restores focus to a tree row; explicitly close that tree and
          // focus canvas BEFORE Escape, so focus cannot silently resize the view.
          if (await page.locator('#component-details-panel').isVisible()) await page.locator('#component-details-close').click();
          if (await page.locator('#component-tree-panel').isVisible()) await page.locator('#component-tree-close').click();
          if (await page.locator('#extra-tools').isVisible()) await page.locator('#close-tools').click();
          if (await page.locator('#section-menu').isVisible()) await page.locator('#sections-toggle').click();
          if (await page.locator('#explode-panel').isVisible()) await page.locator('#explode-toggle').click();
          await page.locator('#stage').focus(); await page.keyboard.press('Escape');
          await twoFrames(); const first = await readLayout();
          await twoFrames(); const current = await readLayout();
          assert(current.treeHidden && current.detailsHidden && current.extraToolsHidden && current.sectionMenuHidden && current.explosionPanelHidden, 'All real panels must be hidden');
          assert.deepEqual(current, first, 'Canvas rectangle, canvas-derived camera aspect and public camera view must settle');
          scenario.stableLayouts.push(current); return current;
        };
        const tap = async point => {
          const before = await stabilizeCanvasLayout();
          assert.deepEqual(before.canvas, point.layout.canvas, 'A reused screen pixel requires exactly the same canvas rectangle');
          assert.equal(before.canvasAspect, point.layout.canvasAspect);
          assert.deepEqual(before.view, point.layout.view, 'A reused screen pixel requires the same public camera view');
          const hit = await page.evaluate(({ x, y }) => { const element = document.elementFromPoint(x, y); return { id: element?.id, tag: element?.tagName, className: String(element?.className) }; }, point);
          assert.equal(hit.id, 'stage', `Actual pointer must reach canvas: ${JSON.stringify(hit)}`);
          if (device.hasTouch) await page.touchscreen.tap(point.x, point.y); else await page.mouse.click(point.x, point.y);
          await settle(); await stabilizeCanvasLayout();
        };
        const closeMenus = stabilizeCanvasLayout;
        const closeX = async id => { await page.locator(`[data-tool-id="${id}"] .viewer-tool-overlay__close`).click(); await page.waitForFunction(id => !window.qa.state().tools.some(t => t.id === id) && !window.qa.state().sections.some(t => t.id === id), id); await settle(); };
        const screenshot = async label => { const file = path.join(caseDirectory, label + '.png'); await page.screenshot({ path: file, fullPage: true }); scenario.screenshots.push(file); };
        const clickPoint = async () => {
          const layout = await stabilizeCanvasLayout(), rect = layout.canvas;
          if (!config.multipleParts) return { x: rect.x + rect.width / 2, y: rect.y + rect.height / 2, layout, basis: 'actual fitted stage center; single convex box' };
          const view = layout.view, three = fixture.three;
          const camera = new three.PerspectiveCamera(42, rect.width / rect.height, .01, 10000);
          camera.position.fromArray(view.position); camera.up.fromArray(view.up); camera.lookAt(new three.Vector3().fromArray(view.target)); camera.updateMatrixWorld(true);
          // Use a measured occupied part, never the group's empty AABB center.
          // Prefer the upper reachable part so a legitimate mobile bottom dock
          // will not cover this same fixed pixel later in the section checks.
          // The point must reach the actual canvas; no overlay CSS is overridden.
          const candidates = fixture.evidence.target.convexParts.map(part => {
            const point = new three.Vector3().fromArray(part.center).project(camera);
            return { x: rect.x + (point.x + 1) * rect.width / 2, y: rect.y + (1 - point.y) * rect.height / 2, depth: point.z, worldPoint: part.center };
          }).filter(point=>Number.isFinite(point.x)&&Number.isFinite(point.y)&&point.depth>=-1&&point.depth<=1
            &&point.x>rect.x&&point.x<rect.x+rect.width&&point.y>rect.y&&point.y<rect.y+rect.height).sort((a, b) => a.y - b.y);
          for(const candidate of candidates){
            const target=await page.evaluate(point=>document.elementFromPoint(point.x,point.y)?.id,candidate);
            if(target==='stage')return {...candidate,layout,basis:'public camera state projects measured occupied upper canvas-reachable convex part; never group AABB center'};
          }
          assert.fail('A measured occupied convex part must be reachable on the actual canvas');
        };
        const readyState=await state('geometry-ready'); scenario.checks.push('real converted geometry ready without sampleSidecars');
        assert.equal(readyState.geometryUnit.status,unitMode==='bound'?'BOUND':unitMode==='mismatch'?'BINDING_MISMATCH':'MISSING');
        await closeMenus(); let point = await clickPoint(); scenario.initialPickPoint = point;
        await tap(point);
        assert.deepEqual((await state('short-press-selected')).selectedLocalIds, fixture.evidence.target.localIds);
        scenario.pointerEvents = await page.evaluate(() => window.qa.pointerEvents());
        const down = scenario.pointerEvents.find(e => e.type === 'pointerdown'), up = scenario.pointerEvents.find(e => e.type === 'pointerup');
        assert.equal(down.pointerType, device.hasTouch ? 'touch' : 'mouse'); assert(up.time - down.time < 350);
        scenario.checks.push('actual short mouse/touch press selects every local ID in the real IFC GUID group');
        await command({ type: 'tool.activate', kind: 'dimensions' });
        await command({ type: 'tool.activate', kind: 'isolate' });
        let value = await state('dimensions-plus-isolation');
        assert.deepEqual(value.tools.map(t => t.kind).sort(), ['dimensions', 'isolate']);
        const readDimensions = () => page.locator('[data-axis-dimensions="true"] [data-axis]').evaluateAll(nodes => Object.fromEntries(nodes.map(n => [n.dataset.axis, n.textContent])));
        const dimensions = await readDimensions(); scenario.actualAxisText = dimensions;
        for (const [i, axis] of ['x', 'y', 'z'].entries()) {
          const actual = Number(dimensions[axis].split(' ')[1]);
          assert(Math.abs(actual - fixture.evidence.target.componentLengths[i]) <= Math.max(1e-5, Math.abs(actual) * 1e-5), `actual ${axis} ${actual} != source component-frame extent ${fixture.evidence.target.componentLengths[i]}`);
          if(unitMode==='bound')assert.match(dimensions[axis], / m$/);else assert.match(dimensions[axis], /模型单位（未校准）/);
        }
        await closeMenus(); await screenshot('dimensions-isolation');
        scenario.dimensionLayout=await page.evaluate(()=>{
          const group=document.querySelector('[data-axis-dimensions="true"]'),root=group.getBoundingClientRect();
          const rect=e=>{const r=e.getBoundingClientRect();return {left:r.left,top:r.top,right:r.right,bottom:r.bottom};};
          return {layout:group.dataset.layout,viewport:rect(group),summary:group.querySelector('[data-dimension-summary]')?.hidden?null:rect(group.querySelector('[data-dimension-summary]')),
            labels:[...group.querySelectorAll('[data-axis]')].map(e=>({axis:e.dataset.axis,text:e.textContent,hidden:e.hidden,rect:rect(e)})),
            obstacles:[...document.querySelectorAll('.viewer-tool-overlay__selection,.viewer-tool-overlay__tool')].filter(e=>!e.hidden&&getComputedStyle(e).display!=='none').map(rect)};
        });
        assert.notEqual(scenario.dimensionLayout.layout,'blocked','Phone canvas must have room for complete dimension labels');
        assert.equal(scenario.dimensionLayout.labels.length,3);assert(scenario.dimensionLayout.labels.every(e=>!e.hidden));
        const overlap=(a,b)=>a.left<b.right&&a.right>b.left&&a.top<b.bottom&&a.bottom>b.top;
        const visibleRects=scenario.dimensionLayout.summary?[scenario.dimensionLayout.summary]:scenario.dimensionLayout.labels.map(e=>e.rect);
        for(const rect of visibleRects){assert(rect.left>=scenario.dimensionLayout.viewport.left&&rect.right<=scenario.dimensionLayout.viewport.right+1);assert(rect.top>=scenario.dimensionLayout.viewport.top&&rect.bottom<=scenario.dimensionLayout.viewport.bottom+1);assert(scenario.dimensionLayout.obstacles.every(o=>!overlap(rect,o)),'Dimension text must avoid actual tool cards');}
        scenario.checks.push('all three dimension values avoid current tool cards inside the actual canvas');
        const isolationId = value.tools.find(t => t.kind === 'isolate').id, dimensionId = value.tools.find(t => t.kind === 'dimensions').id;
        await command({ type: 'tool.activate', kind: 'hide' }); value = await state('hide-with-other-tools');
        assert.equal(value.hiddenCount, fixture.evidence.target.localIds.length); assert.equal(value.tools.length, 3);
        await closeX(value.tools.find(t => t.kind === 'hide').id);
        value = await state('hide-own-X-restored'); assert.equal(value.hiddenCount, 0); assert.equal(value.tools.length, 2);
        await closeX(dimensionId); value = await state('dimensions-own-X'); assert.deepEqual(value.tools.map(t => t.kind), ['isolate']);
        assert.equal(await page.locator('[data-axis-dimensions="true"]').count(), 0);
        await closeMenus(); await tap(point); assert.deepEqual((await state('reselect-after-hide')).selectedLocalIds, fixture.evidence.target.localIds);
        await command({ type: 'tool.activate', kind: 'dimensions' });
        await closeX(isolationId); value = await state('isolation-own-X'); assert.deepEqual(value.tools.map(t => t.kind), ['dimensions']);
        assert.deepEqual(await readDimensions(), dimensions);
        scenario.checks.push('model-specific three-axis values; dimensions/isolation/hide coexist and each own X restores/closes independently');
        await closeMenus(); if (!await page.locator('#explode-panel').isVisible()) await page.locator('#explode-toggle').click();
        for (const percent of [0, 50, 0]) {
          await page.locator('#explode').fill(String(percent)); await page.locator('#explode').dispatchEvent('change');
          await page.waitForFunction(percent => window.qa.state().explosion === percent / 100 && !window.qa.state().busy, percent, { timeout: 120000 });
          await settle(); assert.deepEqual(await readDimensions(), dimensions); await state('explosion-' + percent);
        }
        await closeMenus(); scenario.checks.push('0/50/0 explosion retains the original model-specific dimensions');
        for (const tool of (await state('before-section-cleanup')).tools) await closeX(tool.id);
        await command({ type: 'view.fit' }); await settle(); point = await clickPoint(); scenario.clippingPickPoint = point;
        await closeMenus(); await tap(point);
        assert.deepEqual((await state('clip-before-pick')).selectedLocalIds, fixture.evidence.target.localIds);
        await closeMenus();
        const pixels = async label => { const bytes = await page.screenshot({ path: path.join(caseDirectory, label + '-pixels.png'), clip: { x: Math.floor(point.x) - 2, y: Math.floor(point.y) - 2, width: 5, height: 5 } }); return pngPixels(bytes); };
        const beforePixels = await pixels('clip-before'); await screenshot('clip-before');
        scenario.clipping=[];
        for(const [axisIndex,axis] of ['x','y','z'].entries()){
        await command({ type: 'section.add', kind: axis }); value = await state('clip-plane-added-'+axis);
        const section = value.sections[0]; assert.deepEqual(section.normal, [0,1,2].map(i=>i===axisIndex?1:0));
        {
          const layout=await stabilizeCanvasLayout(),view=layout.view,three=fixture.three;
          const camera=new three.PerspectiveCamera(42,layout.canvasAspect,.01,1e6);
          camera.position.fromArray(view.position);camera.up.fromArray(view.up);camera.lookAt(new three.Vector3().fromArray(view.target));camera.updateMatrixWorld(true);
          const project=world=>{const p=new three.Vector3().fromArray(world).project(camera);return {x:layout.canvas.x+(p.x+1)*layout.canvas.width/2,y:layout.canvas.y+(1-p.y)*layout.canvas.height/2};};
          const start=project(section.position),along=project(section.position.map((v,i)=>v+section.normal[i]*Math.max(.001,section.controls.max-section.controls.min)*.25));
          const length=Math.hypot(along.x-start.x,along.y-start.y);assert(length>1,'A section normal must project to a measurable drag direction');
          const end={x:start.x+(along.x-start.x)/length*48,y:start.y+(along.y-start.y)/length*48};
          const hit=await page.evaluate(p=>document.elementFromPoint(p.x,p.y)?.id,start);assert.equal(hit,'stage','Actual 3D knob pointer must reach canvas');
          const selected=[...value.selectedLocalIds],samples=[];
          const card=page.locator(`[data-tool-id="${section.id}"]`),cardBefore=await card.boundingBox();
          let touch;
          if(device.hasTouch){touch=await context.newCDPSession(page);await touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{...start,id:1,radiusX:3,radiusY:3,force:1}]});}
          else{await page.mouse.move(start.x,start.y);await page.mouse.down();}
          try{
            assert.equal(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing','The real 3D manipulator must own the pointer');
            for(let step=1;step<=8;step++){
              const p={x:start.x+(end.x-start.x)*step/8,y:start.y+(end.y-start.y)*step/8};
              if(touch)await touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{...p,id:1,radiusX:3,radiusY:3,force:1}]});else await page.mouse.move(p.x,p.y);
              await twoFrames();const current=await page.evaluate(()=>window.qa.state());
              assert.deepEqual(current.view,view,'Dragging a 3D section handle must never rotate/pan the camera');
              assert.deepEqual(current.selectedLocalIds,selected,'Dragging a 3D section handle must not select another component');
              const position=current.sections.find(s=>s.id===section.id).position;
              for(const i of [0,1,2].filter(i=>i!==axisIndex))assert(Math.abs(position[i]-section.position[i])<1e-6,'Handle moves only along its normal');
              samples.push(position);
              const rect=await card.boundingBox();for(const key of ['x','y','width','height'])assert(Math.abs(rect[key]-cardBefore[key])<1,'The section control card stays fixed during its 3D handle drag');
            }
          }finally{if(touch){await touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await touch.detach();}else await page.mouse.up();}
          await twoFrames();const after=await state('actual-3d-handle-drag-'+axis);
          assert(Math.abs(after.sections.find(s=>s.id===section.id).position[axisIndex]-section.position[axisIndex])>1e-5,'Actual pointer drag must move the world clipping plane');
          assert.deepEqual(after.view,view);assert.deepEqual(after.selectedLocalIds,selected);assert.notEqual(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing');
          (scenario.handleDrags??=[]).push({axis,pointerType:device.hasTouch?'touch':'mouse',start,end,before:section,after:after.sections.find(s=>s.id===section.id),positions:samples,view,cardBefore,cardAfter:await card.boundingBox()});
          await screenshot('actual-3d-handle-drag-'+axis);await command({type:'section.move',id:section.id,value:section.controls.value});await settle();
          scenario.checks.push(axis.toUpperCase()+': actual mouse/touch 3D knob drag moves only its normal, keeps camera/selection/card fixed, and releases ownership');
        }
        const span = Math.max(1e-3, section.controls.max - section.controls.min), outside = section.controls.max + span * 2;
        await command({ type: 'section.move', id: section.id, value: outside });
        await command({ type: 'section.helpers', id: section.id, visible: false });
        await closeMenus(); await settle();
        value = await state('whole-model-clipped-'+axis); assert.equal(value.sections[0].helpersVisible, false); assert(value.sections[0].position[axisIndex] > section.controls.max + span);
        await tap(point); assert.deepEqual((await state('clipped-same-pixel-pick')).selectedLocalIds, []);
        await closeMenus(); const clippedPixels = await pixels('clip-hidden-'+axis); await screenshot('clip-hidden-'+axis);
        const distance = Math.hypot(...beforePixels.meanRgb.map((v, i) => v - clippedPixels.meanRgb[i]));
        assert(distance > 10, `clipped canvas patch must visibly change, RGB distance ${distance}`);
        await closeX(section.id); await closeMenus(); await tap(point);
        assert.deepEqual((await state('clip-closed-same-pixel-pick')).selectedLocalIds, fixture.evidence.target.localIds);
        await closeMenus(); const restoredPixels = await pixels('clip-restored-'+axis); await screenshot('clip-restored-'+axis);
        const restoredDistance = Math.hypot(...beforePixels.meanRgb.map((v, i) => v - restoredPixels.meanRgb[i]));
        assert(restoredDistance < 5, `restored canvas patch must match baseline, RGB distance ${restoredDistance}`);
        scenario.clipping.push({axis,samePoint: point, plane: section, outside, beforePixels, clippedPixels, restoredPixels, distance, restoredDistance,
          pickedBefore: fixture.evidence.target.localIds, pickedClipped: [], pickedRestored: fixture.evidence.target.localIds });
        }
        scenario.checks.push('X/Y/Z clipping each removes rendered geometry AND same-pixel pointer selection; own X restores actual pixels and GUID group hit');
        const projectBoxFaces = (box, layout) => {
          const view=layout.view,three=fixture.three,camera=new three.PerspectiveCamera(42,layout.canvasAspect,.01,1e6);
          camera.position.fromArray(view.position);camera.up.fromArray(view.up);camera.lookAt(new three.Vector3().fromArray(view.target));camera.updateMatrixWorld(true);
          const project=world=>{const p=new three.Vector3().fromArray(world).project(camera);return {x:layout.canvas.x+(p.x+1)*layout.canvas.width/2,y:layout.canvas.y+(1-p.y)*layout.canvas.height/2,z:p.z};};
          const faces=[0,1,2].flatMap(axisIndex=>['min','max'].map(side=>{const world=box.position.slice();world[axisIndex]=box.bounds[side][axisIndex];return {axisIndex,side,world,point:project(world),normal:[0,1,2].map(i=>i===axisIndex?(side==='min'?1:-1):0)};}));
          return {faces,project};
        };
        const assertReleaseCamera = (before,after,box,layout) => {
          assert.deepEqual(after.target,before.target,'Release keeps the exact public Orbit target');
          assert.deepEqual(after.up,before.up,'Release keeps the exact public camera up vector');
          const delta=after.position.map((value,i)=>value-before.position[i]);
          const radius=Math.hypot(...before.position.map((value,i)=>value-before.target[i]));
          const scale=Math.max(1,...before.position.map(Math.abs),radius),tolerance=1e-12*scale;
          const original=projectBoxFaces(box,{...layout,view:before}).faces,next=projectBoxFaces(box,{...layout,view:after}).faces;
          const faceProjectionDifferences=original.map((face,i)=>({axisIndex:face.axisIndex,side:face.side,before:face.point,after:next[i].point,
            errorPx:Math.hypot(face.point.x-next[i].point.x,face.point.y-next[i].point.y)}));
          const maxProjectionErrorPx=Math.max(...faceProjectionDifferences.map(face=>face.errorPx));
          const evidence={classification:delta.every(value=>value===0)?'EXACT':'NUMERICAL_ROUNDING_ONLY',positionDelta:delta,positionTolerance:tolerance,positionScale:scale,orbitRadius:radius,
            projectionTolerancePx:1e-8,maxProjectionErrorPx,faceProjectionDifferences,before,after,scope:'RELEASE_ONLY_EIGHT_ACTIVE_DRAG_STEPS_REMAIN_STRICT_DEEP_EQUAL'};
          assert(delta.every(value=>Math.abs(value)<=tolerance),`Release camera moved beyond numerical roundoff: ${JSON.stringify(evidence)}`);
          assert(maxProjectionErrorPx<=1e-8,`Release camera projection moved beyond numerical roundoff: ${JSON.stringify(evidence)}`);
          return evidence;
        };
        const dragBoxFace = async ({box,face,layout,end,label,trace={}}) => {
          if(trace.useCapturedPointerDownView){
            // Aim at a moving native view without demanding global camera
            // stasis. This is read-only and occurs before the first pointerdown.
            const observations=trace.preDownAim=[];let aimed=false;
            for(let frameGroup=1;frameGroup<=90;frameGroup++){
              await twoFrames();const current=await readLayout(),faces=projectBoxFaces(box,current).faces,target=faces.find(value=>value.axisIndex===face.axisIndex&&value.side===face.side);
              assert.deepEqual(current.canvas,layout.canvas);assert.equal(current.canvasAspect,layout.canvasAspect);
              observations.push({frameGroup,view:current.view,targetCenter:target.point});
              const recent=observations.slice(-4),motion=recent.length===4?Math.max(...recent.map(value=>Math.hypot(value.targetCenter.x-target.point.x,value.targetCenter.y-target.point.y))):Infinity;
              if(motion<=.2){
                layout={...layout,...current};face=target;
                const {project}=projectBoxFaces(box,layout),outward=project(face.world.map((value,i)=>value-face.normal[i]*(box.bounds.max[face.axisIndex]-box.bounds.min[face.axisIndex])*.25));
                const length=Math.hypot(outward.x-face.point.x,outward.y-face.point.y);assert(length>2);
                end={x:face.point.x+(outward.x-face.point.x)/length*40,y:face.point.y+(outward.y-face.point.y)/length*40};
                trace.preDownAimWindowMotionPx=motion;aimed=true;break;
              }
            }
            assert(aimed,'Moving intended face did not enter a 0.2px aiming window within 90 bounded read-only frame groups');
          }
          const start={x:face.point.x,y:face.point.y},projectedView=layout.view,selected=[...(await page.evaluate(()=>window.qa.state())).selectedLocalIds];let view=projectedView;
          const card=page.locator(`[data-tool-id="${box.id}"]`),samples=[];let cardBefore=await card.boundingBox();
          const hit=await page.evaluate(p=>{const e=document.elementFromPoint(p.x,p.y);return {id:e?.id,tag:e?.tagName,className:String(e?.className)};},start);
          assert.equal(hit.id,'stage','Actual projected box-face center must reach the real canvas');
          Object.assign(trace,{pointerType:device.hasTouch?'touch':'mouse',face,start,end,before:box,samples,projectedViewBefore:projectedView,viewBefore:view,selectedBefore:selected,cardBefore,hitDom:hit});
          const eventOffset=(await page.evaluate(()=>window.qa.pointerEvents())).length;
          let touch;
          if(device.hasTouch){touch=await context.newCDPSession(page);await touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{...start,id:1,radiusX:3,radiusY:3,force:1}]});}
          else{await page.mouse.move(start.x,start.y);await page.mouse.down();}
          try{
            assert.equal(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing','The actual box face knob must own input');
            const confirmedClaimCard=await card.boundingBox();trace.confirmedClaimCard=confirmedClaimCard;
            if(trace.useCapturedPointerDownView){
              const down=(await page.evaluate(()=>window.qa.pointerEvents())).slice(eventOffset).find(event=>event.type==='pointerdown');
              assert(down?.publicView,'Document-capture pointerdown must record the public camera pose before section input ownership');
              view=down.publicView;trace.pointerDownEvidence=down;trace.viewBefore=view;
              const capturedCard=down.toolCards?.find(value=>value.id===box.id);assert(capturedCard,'Actual pointerdown must capture this section card DOM rectangle');
              trace.projectedCardBefore=cardBefore;trace.captureDownCard=capturedCard.rect;
              trace.claimShift=Object.fromEntries(['x','y','width','height'].map(key=>[key,confirmedClaimCard[key]-capturedCard.rect[key]]));
              trace.cardBaselineScope='CONFIRMED_GRABBING_CLAIM_TIME_SHIFT_RECORDED_SEPARATELY';cardBefore=confirmedClaimCard;trace.cardBefore=cardBefore;
              trace.hoverBeforeDownPositionDelta=view.position.map((value,i)=>value-projectedView.position[i]);
              const downFaces=projectBoxFaces(box,{...layout,view}).faces,target=downFaces.find(value=>value.axisIndex===face.axisIndex&&value.side===face.side);
              const plannedCenterErrorPx=Math.hypot(start.x-target.point.x,start.y-target.point.y),pointerCenterErrorPx=Math.hypot(down.x-target.point.x,down.y-target.point.y);
              const otherFaceSeparationPx=Math.min(...downFaces.filter(value=>value!==target).map(value=>Math.hypot(target.point.x-value.point.x,target.point.y-value.point.y)));
              trace.pointerDownProjection={source:'INDEPENDENT_PUBLIC_BOUNDS_AND_CAPTURE_DOWN_VIEW',faces:downFaces,target,plannedCenterErrorPx,pointerCenterErrorPx,otherFaceSeparationPx,
                targetDom:down.targetId,projectionTolerancePx:1,requiredIndependentCenterSeparationPx:50};
              assert.equal(down.targetId,'stage','The actual capture-down event must reach the canvas');
              assert(plannedCenterErrorPx<=1&&pointerCenterErrorPx<=1,'The real pointerdown must remain within 1px of the independently projected intended face center');
              assert(otherFaceSeparationPx>50,'The intended face center at actual pointerdown must remain independent of all other 44px hit spheres');
              assert.deepEqual((await page.evaluate(()=>window.qa.state())).view,view,'Claiming a box face preserves the exact pointerdown camera pose');
            }
            let previous=box.bounds[face.side][face.axisIndex];
            for(let step=1;step<=8;step++){
              const p={x:start.x+(end.x-start.x)*step/8,y:start.y+(end.y-start.y)*step/8};
              if(touch)await touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{...p,id:1,radiusX:3,radiusY:3,force:1}]});else await page.mouse.move(p.x,p.y);
              await twoFrames();const current=await page.evaluate(()=>window.qa.state()),state=current.sections.find(s=>s.id===box.id);
              samples.push(state.bounds);(trace.stepEvidence??=[]).push({step,pointer:p,bounds:state.bounds,view:current.view,selectedLocalIds:current.selectedLocalIds,card:await card.boundingBox()});
              assert.deepEqual(current.view,view);assert.deepEqual(current.selectedLocalIds,selected);
              for(const side of ['min','max'])for(const axis of [0,1,2])if(side!==face.side||axis!==face.axisIndex)assert(Math.abs(state.bounds[side][axis]-box.bounds[side][axis])<1e-6,'Only the grabbed box face may change');
              if(trace.requireEveryStepChange)assert(Math.abs(state.bounds[face.side][face.axisIndex]-previous)>1e-9,'Every actual drag step must change the intended face endpoint');
              previous=state.bounds[face.side][face.axisIndex];
              const rect=await card.boundingBox();for(const key of ['x','y','width','height'])assert(Math.abs(rect[key]-cardBefore[key])<1,'Box control card stays fixed during 3D face drag');
            }
          }finally{if(touch){await touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await touch.detach();}else await page.mouse.up();}
          await twoFrames();const after=await state(label),actual=after.sections.find(s=>s.id===box.id);
          Object.assign(trace,{after:actual,viewAfter:after.view,selectedAfter:after.selectedLocalIds,cardAfter:await card.boundingBox(),pointerEvents:(await page.evaluate(()=>window.qa.pointerEvents())).slice(eventOffset)});
          assert(Math.abs(actual.bounds[face.side][face.axisIndex]-box.bounds[face.side][face.axisIndex])>1e-5,'Real pointer drag must resize the selected box face');
          trace.releaseCamera=assertReleaseCamera(view,after.view,box,layout);assert.deepEqual(after.selectedLocalIds,selected);assert.notEqual(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing');
          const down=trace.pointerEvents.find(e=>e.type==='pointerdown'),up=trace.pointerEvents.find(e=>e.type==='pointerup'&&e.pointerId===down?.pointerId);
          assert(down&&up,'The real face drag must contain a matching pointerdown/pointerup pair');assert.equal(down.pointerType,trace.pointerType);
          trace.inputReleased=await page.locator('#stage').evaluate((e,id)=>!e.hasPointerCapture(id),down.pointerId);assert(trace.inputReleased,'The actual pointer capture must be released');
          trace.result='PASS';return trace;
        };
        await command({type:'section.add',kind:'box'});value=await state('box-initial');const box=value.sections[0];
        if(device.hasTouch){
          await page.getByRole('button',{name:'调整剖面框Y范围',exact:true}).tap();
          const range=page.getByLabel('剖面框Y下边界',{exact:true});await range.focus();await range.press('ArrowRight');await settle();
          const moved=(await state('phone-box-range')).sections.find(section=>section.id===box.id);
          assert(moved.bounds.min[1]>box.bounds.min[1],'Phone box range must change actual clipping bounds');
          assert.deepEqual(moved.bounds.max,box.bounds.max);assert.equal(moved.bounds.min[0],box.bounds.min[0]);assert.equal(moved.bounds.min[2],box.bounds.min[2]);
          await command({type:'section.resize',id:box.id,axis:'Y',min:box.bounds.min[1],max:box.bounds.max[1]});await settle();
          scenario.checks.push('phone box Y range changes actual clipping bounds only on requested face');
        }

        {
          const layout=await stabilizeCanvasLayout(),view=layout.view,three=fixture.three;
          const camera=new three.PerspectiveCamera(42,layout.canvasAspect,.01,1e6);camera.position.fromArray(view.position);camera.up.fromArray(view.up);camera.lookAt(new three.Vector3().fromArray(view.target));camera.updateMatrixWorld(true);
          const project=world=>{const p=new three.Vector3().fromArray(world).project(camera);return {x:layout.canvas.x+(p.x+1)*layout.canvas.width/2,y:layout.canvas.y+(1-p.y)*layout.canvas.height/2};};
          const faces=[0,1,2].flatMap(axisIndex=>['min','max'].map(side=>{const world=box.position.slice();world[axisIndex]=box.bounds[side][axisIndex];return {axisIndex,side,world,point:project(world),normal:[0,1,2].map(i=>i===axisIndex?(side==='min'?1:-1):0)};}));
          const targets=faces.filter(face=>faces.every(other=>face===other||Math.hypot(face.point.x-other.point.x,face.point.y-other.point.y)>26)).sort((a,b)=>b.point.y-a.point.y);
          let face;for(const candidate of targets)if(await page.evaluate(p=>document.elementFromPoint(p.x,p.y)?.id,candidate.point)==='stage'){face=candidate;break;}
          assert(face,'A visible, independently targetable box face knob must be available in the actual fitted viewport');
          const start=face.point,along=project(face.world.map((v,i)=>v+face.normal[i]*(box.bounds.max[face.axisIndex]-box.bounds.min[face.axisIndex])*.25));
          const length=Math.hypot(along.x-start.x,along.y-start.y);assert(length>1);
          const end={x:start.x+(along.x-start.x)/length*48,y:start.y+(along.y-start.y)/length*48};
          scenario.boxHandleDrag=await dragBoxFace({box,face,layout,end,label:'actual-box-face-drag'});await screenshot('actual-box-face-drag');
          await command({type:'section.resize',id:box.id,axis:['x','y','z'][face.axisIndex],min:box.bounds.min[face.axisIndex],max:box.bounds.max[face.axisIndex]});await settle();
          scenario.checks.push('actual mouse/touch box-face knob resizes only that face, preserves camera/selection/card, and releases ownership');
        }
        const boxSpan=Math.max(1e-3,box.bounds.max[0]-box.bounds.min[0]);
        await command({type:'section.resize',id:box.id,axis:'x',min:box.bounds.max[0]+boxSpan,max:box.bounds.max[0]+boxSpan*2});
        await command({type:'section.helpers',id:box.id,visible:false});await settle();await tap(point);
        assert.deepEqual((await state('resized-box-clipped-same-pixel')).selectedLocalIds,[]);
        await closeX(box.id);await tap(point);assert.deepEqual((await state('box-X-restored')).selectedLocalIds,fixture.evidence.target.localIds);
        scenario.checks.push('six-plane box resize clips picking and helper visibility preserves clipping; own X restores selection');
        await closeMenus();await command({type:'section.add',kind:'line'});
        const lineLayer=page.locator('.viewer-line-section-input');await lineLayer.waitFor({state:'visible'});
        const lineRect=await lineLayer.boundingBox();const linePoints=[{x:lineRect.x+lineRect.width*.35,y:lineRect.y+lineRect.height*.45},{x:lineRect.x+lineRect.width*.65,y:lineRect.y+lineRect.height*.55}];
        for(const p of linePoints)if(device.hasTouch)await page.touchscreen.tap(p.x,p.y);else await page.mouse.click(p.x,p.y);
        await lineLayer.waitFor({state:'detached'});value=await state('line-two-pointer-points');const line=value.sections[0];
        assert.equal(line.kind,'line');assert(Math.abs(Math.hypot(...line.normal)-1)<1e-6);
        await closeX(line.id);await tap(point);assert.deepEqual((await state('line-X-restored')).selectedLocalIds,fixture.evidence.target.localIds);
        scenario.lineSection={points:linePoints,state:line};scenario.checks.push('actual two mouse/touch points create a line section; own X exits and restores model input');
        if(device.key==='phone-landscape'){
          await closeMenus();await command({type:'section.add',kind:'x'});const section=(await state('orientation-section')).sections[0];
          const card=page.locator(`[data-tool-id="${section.id}"]`),range=page.getByLabel('移动X截面',{exact:true});await range.focus();
          const rangeNode=await range.elementHandle();scenario.orientationResize=[];
          for(const viewport of [{width:390,height:844},device.viewport]){
            await page.setViewportSize(viewport);await twoFrames();await twoFrames();const frame=await page.locator('#stage').boundingBox(),rect=await card.boundingBox();
            assert(rect.x>=frame.x-1&&rect.y>=frame.y-1&&rect.x+rect.width<=frame.x+frame.width+1&&rect.y+rect.height<=frame.y+frame.height+1,'A focused range card must stay within the resized viewport');
            assert(await rangeNode.evaluate(e=>e.isConnected&&document.activeElement===e),'Orientation resize keeps the same native focused range element');
            assert((await range.boundingBox()).height>=44);assert((await card.locator('.viewer-tool-overlay__close').boundingBox()).height>=44);
            for(let i=0;i<5;i++){await range.press('ArrowRight');await twoFrames();const next=await card.boundingBox();for(const key of ['x','y','width','height'])assert(Math.abs(next[key]-rect[key])<1,'Range edits after orientation must keep card fixed');}
            scenario.orientationResize.push({viewport,canvas:frame,card:rect,rangeValue:await range.inputValue(),nativeFocusPreserved:true});await screenshot('focused-orientation-'+viewport.width);
          }
          await card.locator('.viewer-tool-overlay__close').tap();await card.waitFor({state:'detached'});await rangeNode.dispose();
          assert.equal((await state('orientation-section-closed')).sections.length,0);scenario.checks.push('focused native range survives portrait/landscape resize, remains reachable and fixed during edits, and its X closes');
        }
        if(report.allBoxFacesEnabled&&((config.key==='metre-box'&&device.key==='desktop')||(config.key==='millimetre-box'&&device.key==='phone'))){
          // This opt-in terminal case navigates only through real Orbit input.
          // Every face is targeted before pointerdown; a mistaken face is a failure.
          await closeMenus();await command({type:'section.add',kind:'box'});await settle();
          const initial=(await state('all-six-box-faces-initial')).sections.find(section=>section.kind==='box');
          const allFaces=scenario.allBoxFaces={scope:'VWRSEC04_REAL_POINTER_ALL_SIX_BOX_FACES',result:'FAIL',expectedFaceCount:6,passedFaceCount:0,initial,faces:[]};
          const stableBoxLayout = async () => {
            // Panels and focus were established by closeMenus before this
            // terminal test. Native damping before pointerdown is legal. Wait
            // only for DOM geometry, record views and use the latest real pose.
            const read=async()=>({...await readLayout(),obstacles:await page.locator('.viewer-tool-overlay__tool,.viewer-tool-overlay__selection').evaluateAll(nodes=>nodes.filter(e=>!e.hidden&&getComputedStyle(e).display!=='none').map(e=>{const r=e.getBoundingClientRect();return {id:e.dataset.toolId??'selection',x:r.x,y:r.y,width:r.width,height:r.height};}))});
            const geometry=({view,...dom})=>dom;
            const observations=[];let previous=await read(),consecutive=0;
            for(let frameGroup=1;frameGroup<=120;frameGroup++){
              await twoFrames();const layout=await read();
              assert(layout.treeHidden&&layout.detailsHidden&&layout.extraToolsHidden,'Navigation keeps all real panels closed');
              const domExactlyEqual=JSON.stringify(geometry(layout))===JSON.stringify(geometry(previous));consecutive=domExactlyEqual?consecutive+1:0;
              observations.push({frameGroup,domExactlyEqual,consecutive,publicViewChanged:JSON.stringify(layout.view)!==JSON.stringify(previous.view),layout});
              if(consecutive>=3){assert.deepEqual(geometry(layout),geometry(previous));return {layout,stability:{method:'BOUNDED_STABLE_DOM_LATEST_PUBLIC_VIEW_CAPTURE_DOWN_IS_DRAG_BASELINE',requiresStaticPublicView:false,observations}};}
              previous=layout;
            }
            throw new Error(`Canvas geometry/aspect/obstacles did not settle within 120 pure-read frame groups: ${JSON.stringify(observations.slice(-8))}`);
          };
          const domAt = p => page.evaluate(p=>{const e=document.elementFromPoint(p.x,p.y);return {id:e?.id,tag:e?.tagName,className:String(e?.className)};},p);
          const faceStatus = async (face,faces,layout) => {
            const p=face.point,c=layout.canvas,dom=await domAt(p);
            const separation=Math.min(...faces.filter(other=>other!==face).map(other=>Math.hypot(p.x-other.point.x,p.y-other.point.y)));
            const margin=Math.min(p.x-c.x,c.x+c.width-p.x,p.y-c.y,c.y+c.height-p.y);
            const direction=projectBoxFaces(initial,layout).project(face.world.map((v,i)=>v+face.normal[i]*(initial.bounds.max[face.axisIndex]-initial.bounds.min[face.axisIndex])*.25));
            const normalLength=Math.hypot(direction.x-p.x,direction.y-p.y);
            return {dom,separation,margin,normalLength,depth:p.z,targetable:dom.id==='stage'&&separation>50&&margin>28&&normalLength>2&&p.z>-1&&p.z<1};
          };
          const geometryScreenBounds = (box,project) => {
            const points=[];for(const x of [box.bounds.min[0],box.bounds.max[0]])for(const y of [box.bounds.min[1],box.bounds.max[1]])for(const z of [box.bounds.min[2],box.bounds.max[2]])points.push(project([x,y,z]));
            return {left:Math.min(...points.map(p=>p.x))-12,right:Math.max(...points.map(p=>p.x))+12,top:Math.min(...points.map(p=>p.y))-12,bottom:Math.max(...points.map(p=>p.y))+12};
          };
          const blankPath = async (layout,faces,project,dx,dy,allowSurface=false) => {
            const rect=layout.canvas,occupied=geometryScreenBounds(initial,project);
            for(const fy of [.16,.28,.72,.84,.42,.58])for(const fx of [.15,.3,.7,.85,.5]){
              const start={x:rect.x+rect.width*fx,y:rect.y+rect.height*fy},end={x:start.x+dx,y:start.y+dy};let safe=true;
              for(let step=0;step<=8;step++){
                const p={x:start.x+dx*step/8,y:start.y+dy*step/8};
                if(p.x<rect.x+28||p.x>rect.x+rect.width-28||p.y<rect.y+28||p.y>rect.y+rect.height-28||
                  (!allowSurface&&((p.x>occupied.left&&p.x<occupied.right&&p.y>occupied.top&&p.y<occupied.bottom)||
                  faces.some(face=>Math.hypot(face.point.x-p.x,face.point.y-p.y)<52)))||(await domAt(p)).id!=='stage'){safe=false;break;}
              }
              if(safe){
                const patch=await page.screenshot({clip:{x:Math.round(start.x)-2,y:Math.round(start.y)-2,width:5,height:5}}),pixels=pngPixels(patch);
                if(allowSurface||Math.hypot(...pixels.meanRgb.map((value,i)=>value-[232,238,245][i]))<5)return {start,end,occupied,pixels,hitDom:await domAt(start),canvasSurfaceAllowed:allowSurface};
              }
            }
            return null;
          };
          const navigate = async (faceIndex,attempt,trace) => {
            const {layout}=await stableBoxLayout(),view=layout.view,{faces,project}=projectBoxFaces(initial,layout),three=fixture.three;
            const obstacles=await page.locator('.viewer-tool-overlay__tool,.viewer-tool-overlay__selection').evaluateAll(nodes=>nodes.filter(e=>!e.hidden&&getComputedStyle(e).display!=='none').map(e=>{const r=e.getBoundingClientRect();return {left:r.left,right:r.right,top:r.top,bottom:r.bottom};}));
            const candidates=[];
            for(const [fx,fy] of [[.22,0],[-.22,0],[.14,.09],[-.14,.09],[.14,-.09],[-.14,-.09],[0,.14],[0,-.14],[.26,.12],[-.26,-.12]]){
              const dx=layout.canvas.width*fx,dy=layout.canvas.height*fy;
              const up=new three.Vector3().fromArray(view.up),q=new three.Quaternion().setFromUnitVectors(up,new three.Vector3(0,1,0));
              const offset=new three.Vector3().fromArray(view.position).sub(new three.Vector3().fromArray(view.target)).applyQuaternion(q),spherical=new three.Spherical().setFromVector3(offset);
              spherical.theta-=Math.PI*2*dx/layout.canvas.height;spherical.phi-=Math.PI*2*dy/layout.canvas.height;spherical.makeSafe();
              const futurePosition=new three.Vector3().setFromSpherical(spherical).applyQuaternion(q.clone().invert()).add(new three.Vector3().fromArray(view.target)).toArray();
              const future=projectBoxFaces(initial,{...layout,view:{...view,position:futurePosition}}).faces,target=future[faceIndex].point;
              const separation=Math.min(...future.filter((_,i)=>i!==faceIndex).map(other=>Math.hypot(target.x-other.point.x,target.y-other.point.y)));
              const margin=Math.min(target.x-layout.canvas.x,layout.canvas.x+layout.canvas.width-target.x,target.y-layout.canvas.y,layout.canvas.y+layout.canvas.height-target.y);
              const blocked=obstacles.some(o=>target.x>o.left-8&&target.x<o.right+8&&target.y>o.top-8&&target.y<o.bottom+8);
              candidates.push({dx,dy,separation,margin,score:Math.min(separation,margin*1.5)-(blocked?500:0)});
            }
            candidates.sort((a,b)=>b.score-a.score);
            let path,plan;
            for(const candidate of candidates){path=await blankPath(layout,faces,project,candidate.dx,candidate.dy);if(path){plan=candidate;break;}}
            let helperVisibility;
            if(!path&&report.helperNavigationEnabled){
              const before=await page.evaluate(()=>window.qa.state()),box=before.sections.find(s=>s.id===initial.id);
              const checkbox=page.locator(`[data-tool-id="${initial.id}"]`).getByRole('checkbox',{name:'显示剖面框控制框',exact:true});
              assert.equal(box.helpersVisible,true);assert.equal(await checkbox.isChecked(),true);
              if(device.hasTouch)await checkbox.tap();else await checkbox.click();await twoFrames();
              const hidden=await page.evaluate(()=>window.qa.state()),current=hidden.sections.find(s=>s.id===initial.id);
              assert.equal(current.helpersVisible,false);assert.deepEqual(current.bounds,box.bounds);assert.deepEqual(current.position,box.position);
              assert.equal(hidden.sections.length,before.sections.length,'Hiding the frame keeps the clipping tool');
              helperVisibility={kind:'REAL_CONTROL_BOX_HIDE_FOR_SURFACE_ORBIT',before:before.sections,hidden:hidden.sections};
              trace.navigation.push(helperVisibility);
              for(const candidate of candidates){path=await blankPath(layout,faces,project,candidate.dx,candidate.dy,true);if(path){plan=candidate;break;}}
            }
            assert(path&&plan,'No real canvas Orbit path is available under the recorded helper/geometry navigation policy');
            const before=await page.evaluate(()=>window.qa.state()),eventOffset=(await page.evaluate(()=>window.qa.pointerEvents())).length;
            const action={attempt,kind:device.hasTouch?'REAL_ONE_FINGER_ORBIT':'REAL_LEFT_MOUSE_ORBIT',...path,plan,viewBefore:before.view,boundsBefore:before.sections.find(s=>s.id===initial.id).bounds};
            trace.navigation.push(action);let touch;
            if(device.hasTouch){touch=await context.newCDPSession(page);await touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[{...path.start,id:1,radiusX:3,radiusY:3,force:1}]});}
            else{await page.mouse.move(path.start.x,path.start.y);await page.mouse.down();}
            try{
              assert.notEqual(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing','A navigation start must never grab any section face');
              for(let step=1;step<=8;step++){
                const p={x:path.start.x+(path.end.x-path.start.x)*step/8,y:path.start.y+(path.end.y-path.start.y)*step/8};
                if(touch)await touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{...p,id:1,radiusX:3,radiusY:3,force:1}]});else await page.mouse.move(p.x,p.y);
                await twoFrames();assert.deepEqual((await page.evaluate(()=>window.qa.state())).sections,before.sections,'Orbit navigation cannot change section planes');
              }
            }finally{if(touch){await touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await touch.detach();}else await page.mouse.up();}
            action.stable=(await stableBoxLayout()).stability;const after=await page.evaluate(()=>window.qa.state());action.viewAfter=after.view;action.pointerEvents=(await page.evaluate(()=>window.qa.pointerEvents())).slice(eventOffset);
            assert.notDeepEqual(after.view,before.view,'Real canvas navigation must move the public camera');assert.deepEqual(after.sections,before.sections);assert.deepEqual(after.selectedLocalIds,before.selectedLocalIds);
            const down=action.pointerEvents.find(e=>e.type==='pointerdown'),up=action.pointerEvents.find(e=>e.type==='pointerup'&&e.pointerId===down?.pointerId);
            assert(down&&up);assert.equal(down.pointerType,device.hasTouch?'touch':'mouse');
            action.inputReleased=await page.locator('#stage').evaluate((e,id)=>!e.hasPointerCapture(id),down.pointerId);assert(action.inputReleased);
            if(helperVisibility){
              const checkbox=page.locator(`[data-tool-id="${initial.id}"]`).getByRole('checkbox',{name:'显示剖面框控制框',exact:true});
              if(device.hasTouch)await checkbox.tap();else await checkbox.click();await twoFrames();
              helperVisibility.restored=(await page.evaluate(()=>window.qa.state())).sections;
              assert.deepEqual(helperVisibility.restored,helperVisibility.before,'Showing the frame restores only its controls and preserves every clipping plane');
              assert.equal(await checkbox.isChecked(),true);helperVisibility.result='PASS';
            }
          };
          const pinchOut = async (attempt,trace) => {
            const {layout}=await stableBoxLayout(),{faces,project}=projectBoxFaces(initial,layout),rect=layout.canvas,occupied=geometryScreenBounds(initial,project);
            const scale=1.45,startRadius=22,endRadius=startRadius*scale;let chosen;
            for(const fy of [.84,.18,.72,.28]){
              for(const fx of [.5,.3,.7]){
                const center={x:rect.x+rect.width*fx,y:rect.y+rect.height*fy};let safe=true;const points=[];
                for(let step=0;step<=8;step++)for(const direction of [-1,1]){
                  const radius=startRadius+(endRadius-startRadius)*step/8,p={x:center.x+direction*radius,y:center.y};points.push(p);
                  if(p.x<rect.x+28||p.x>rect.x+rect.width-28||p.y<rect.y+28||p.y>rect.y+rect.height-28||
                    (p.x>occupied.left&&p.x<occupied.right&&p.y>occupied.top&&p.y<occupied.bottom)||faces.some(face=>Math.hypot(face.point.x-p.x,face.point.y-p.y)<52)||(await domAt(p)).id!=='stage'){safe=false;break;}
                }
                if(safe){chosen={center,points};break;}
              }
              if(chosen)break;
            }
            assert(chosen,'A real two-finger pinch requires two independent blank-canvas paths');
            const start=[-1,1].map((direction,i)=>({x:chosen.center.x+direction*startRadius,y:chosen.center.y,id:i+1,radiusX:3,radiusY:3,force:1}));
            const blankEvidence=[];
            for(const point of start){const bytes=await page.screenshot({clip:{x:Math.round(point.x)-2,y:Math.round(point.y)-2,width:5,height:5}}),pixels=pngPixels(bytes);assert(Math.hypot(...pixels.meanRgb.map((value,i)=>value-[232,238,245][i]))<5,'Both pinch contacts start on independently measured blank canvas');blankEvidence.push({point,pixels,dom:await domAt(point)});}
            const before=await page.evaluate(()=>window.qa.state()),eventOffset=(await page.evaluate(()=>window.qa.pointerEvents())).length;
            const action={attempt,kind:'REAL_TWO_FINGER_PINCH_OUT',scale,center:chosen.center,start,blankEvidence,viewBefore:before.view,touchSteps:[]};trace.navigation.push(action);
            const touch=await context.newCDPSession(page);await touch.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:start});
            try{
              assert.notEqual(await page.locator('#stage').evaluate(e=>e.style.cursor),'grabbing','A blank two-finger pinch must not grab a section face');
              for(let step=1;step<=8;step++){
                const radius=startRadius+(endRadius-startRadius)*step/8,points=[-1,1].map((direction,i)=>({x:chosen.center.x+direction*radius,y:chosen.center.y,id:i+1,radiusX:3,radiusY:3,force:1}));
                await touch.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:points});await twoFrames();action.touchSteps.push({step,points});
                assert.deepEqual((await page.evaluate(()=>window.qa.state())).sections,before.sections,'Real pinch must leave every section plane unchanged');
              }
            }finally{await touch.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await touch.detach();}
            action.stable=(await stableBoxLayout()).stability;const after=await page.evaluate(()=>window.qa.state());action.viewAfter=after.view;action.pointerEvents=(await page.evaluate(()=>window.qa.pointerEvents())).slice(eventOffset);
            assert.notDeepEqual(after.view,before.view,'A real pinch must change the public camera');assert.deepEqual(after.sections,before.sections);assert.deepEqual(after.selectedLocalIds,before.selectedLocalIds);
            const downs=action.pointerEvents.filter(event=>event.type==='pointerdown');assert.equal(downs.length,2);assert(downs.every(event=>event.pointerType==='touch'));
            for(const down of downs){assert(action.pointerEvents.some(event=>event.type==='pointerup'&&event.pointerId===down.pointerId));assert(await page.locator('#stage').evaluate((e,id)=>!e.hasPointerCapture(id),down.pointerId));}
            action.inputReleased=true;
          };
          for(const [axisIndex,axis] of ['x','y','z'].entries())for(const side of ['min','max']){
            const trace={axis,axisIndex,side,result:'FAIL',requireEveryStepChange:true,useCapturedPointerDownView:true,navigation:[],targeting:[]};allFaces.faces.push(trace);
            let selectedFace,layout;
            for(let attempt=0;attempt<=12;attempt++){
              const prepared=await stableBoxLayout();trace.stableBeforeTarget=prepared.stability;layout=prepared.layout;
              const current=(await page.evaluate(()=>window.qa.state())).sections.find(s=>s.id===initial.id),{faces}=projectBoxFaces(current,layout),face=faces.find(face=>face.axisIndex===axisIndex&&face.side===side);
              const status=await faceStatus(face,faces,layout);trace.targeting.push({attempt,face,status,view:layout.view});
              if(status.targetable){selectedFace=face;break;}
              assert(attempt<12,`${axis}-${side} unreachable after 12 real Orbit navigations: ${JSON.stringify(status)}`);
              if(device.hasTouch&&(attempt===2||attempt===5)&&(status.separation<50||status.dom.id!=='stage'))await pinchOut(attempt+1,trace);
              else await navigate(axisIndex*2+(side==='max'?1:0),attempt+1,trace);
            }
            assert(selectedFace);
            const before=await page.evaluate(()=>window.qa.state()),box=before.sections.find(s=>s.id===initial.id),{project}=projectBoxFaces(box,layout),face=selectedFace;
            const outward=project(face.world.map((v,i)=>v-face.normal[i]*(box.bounds.max[axisIndex]-box.bounds.min[axisIndex])*.25));
            const length=Math.hypot(outward.x-face.point.x,outward.y-face.point.y);assert(length>2);
            const end={x:face.point.x+(outward.x-face.point.x)/length*40,y:face.point.y+(outward.y-face.point.y)/length*40};
            await dragBoxFace({box,face,layout,end,label:`all-box-faces-${axis}-${side}-dragged`,trace});
            await screenshot(`all-box-faces-${axis}-${side}`);
            await command({type:'section.resize',id:box.id,axis,min:initial.bounds.min[axisIndex],max:initial.bounds.max[axisIndex]});await settle();
            const restored=await page.evaluate(()=>window.qa.state());trace.restored=restored.sections.find(s=>s.id===box.id);
            assert.deepEqual(trace.restored.bounds,initial.bounds,'Public section.resize must restore every box endpoint');
            assert.deepEqual(restored.sections.filter(s=>s.id!==box.id),before.sections.filter(s=>s.id!==box.id),'Restoring this face must preserve other section planes');
            trace.restoreCamera=assertReleaseCamera(trace.viewAfter,restored.view,initial,layout);assert.deepEqual(restored.selectedLocalIds,trace.selectedAfter);
            allFaces.passedFaceCount++;
          }
          assert.equal(allFaces.passedFaceCount,6);allFaces.result='PASS';await closeX(initial.id);
          assert.equal((await state('all-box-faces-own-X-closed')).sections.length,0);
          scenario.checks.push('VWRSEC04: all six min/max box faces each pass real eight-step mouse/touch drag, camera/selection/card invariance, pointer release and public bounds restore');
        }
        if(report.inputInterruptionsEnabled){
          const {runSectionInputInterruptions}=require('./check-section-input-interruptions.cjs');
          await runSectionInputInterruptions({page,context,three:fixture.three,isTouch:device.hasTouch,
            targetWorld:fixture.evidence.target.convexPart.center,expectedLocalIds:fixture.evidence.target.localIds,
            evidence:scenario.sectionInputInterruptions={},screenshot});
          scenario.checks.push('section input interruption scope: '+scenario.sectionInputInterruptions.result);
        }
        await page.evaluate(() => window.qa.abort());
        await page.waitForFunction(() => window.qa.state().disposed && !document.querySelector('#stage'));
        value = await state('host-aborted'); assert.equal(value.tools.length, 0); assert.equal(value.sections.length, 0);
        assert.equal(await page.locator('canvas,.viewer-tool-overlay,[data-axis-dimensions="true"]').count(), 0);
        scenario.checks.push('host AbortSignal disposes canvas, sections, dimensions and every tool overlay');
        assert.equal(scenario.pageErrors.length, 0, scenario.pageErrors.join('\n')); assert.equal(scenario.consoleErrors.length, 0, scenario.consoleErrors.join('\n'));
        scenario.result = scenario.sectionInputInterruptions?.result==='PARTIAL_UNVERIFIED_ENVIRONMENT'?'PARTIAL_UNVERIFIED_ENVIRONMENT':'PASS';
      } catch (error) {
        scenario.failure = error.stack;
        if (page) { scenario.failureState = await page.evaluate(() => window.qa?.state()).catch(() => null); await page.screenshot({ path: path.join(caseDirectory, 'failure.png'), fullPage: true }).catch(() => {}); }
      } finally {
        if (page) scenario.pointerEvents = await page.evaluate(() => window.qa?.pointerEvents()).catch(() => scenario.pointerEvents);
        await context?.close(); await browser?.close(); scenario.browserClosed = true;
        await fs.writeFile(path.join(caseDirectory, 'report.json'), JSON.stringify(scenario, null, 2));
        console.log(JSON.stringify({ model: config.key, device: device.key, result: scenario.result, checks: scenario.checks, failure: scenario.failure }));
      }
    }
    assert.equal(report.scenarios.length, cases.length);
    assert(report.scenarios.every(s => s.result === 'PASS'||s.result==='PARTIAL_UNVERIFIED_ENVIRONMENT'), 'One or more real-browser scenarios failed; all evidence is preserved');
    assert(!report.requests.some(r => /engineering-classification|model-appearance/.test(r.path)), 'No model-specific sidecar may be requested');
    report.result = report.scenarios.some(s=>s.result==='PARTIAL_UNVERIFIED_ENVIRONMENT')?'PARTIAL_UNVERIFIED_ENVIRONMENT':'PASS';
  } catch (error) { report.failure = error.stack; }
  finally {
    await new Promise(resolve => server ? server.close(resolve) : resolve());
    report.finishedAt = new Date().toISOString();
    await fs.writeFile(path.join(directory, 'report.json'), JSON.stringify(report, null, 2));
    console.log(JSON.stringify({ directory, result: report.result, scenarios: report.scenarios.map(s => ({ model: s.model, device: s.device, result: s.result })), failure: report.failure }));
    if (report.result !== 'PASS') process.exitCode = 1;
  }
})().catch(error => { console.error(error); process.exitCode = 1; });
