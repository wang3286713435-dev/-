const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const http = require('node:http');
const { homedir } = require('node:os');
const path = require('node:path');

const playwright = process.env.VIEWER_PLAYWRIGHT || path.join(homedir(),
  '.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright');

const html = `<!doctype html>
<meta charset="utf-8">
<title>Viewer contact shadow fixture</title>
<script type="importmap">{"imports":{"three":"/three/three.module.js"}}</script>
<style>
body{margin:0;background:#e8eef5}
main{position:relative;width:640px;height:400px;margin:23px 37px}
canvas{display:block}
[data-measurement-label]{position:absolute;left:48px;top:22px;width:100px;height:24px;color:#123451}
</style>
<main><canvas></canvas><div data-measurement-label>构件尺寸</div></main>
<script type="module" src="/fixture.mjs"></script>`;

const modules = [
  'viewer-ambient-occlusion.mjs', 'viewer-interactive-dpr.mjs', 'viewer-review-capture.mjs',
  'viewer-surface-pick.mjs', 'viewer-surface-witness.mjs', 'viewer-surface-geometry.mjs',
];
const files = new Map([
  ['/fixture.mjs', path.join(__dirname, 'viewer-ambient-occlusion-browser.mjs')],
  ...modules.map(file => ['/modules/' + file, path.join(__dirname, '..', 'src', file)]),
  ...['three.module.js', 'three.core.js'].map(file =>
    ['/three/' + file, path.join(__dirname, '..', 'node_modules', 'three', 'build', file)]),
]);

async function main() {
  assert(process.argv[2], 'Supply a new absolute output directory');
  const output = process.argv[2];
  assert(path.isAbsolute(output), 'The output directory must be absolute');
  await fs.mkdir(output);
  const { chromium } = require(playwright);
  const server = http.createServer(async (request, response) => {
    if (request.url === '/') {
      response.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      response.end(html);
      return;
    }
    const file = files.get(request.url);
    if (!file) { response.writeHead(404).end(); return; }
    try {
      const body = await fs.readFile(file);
      response.writeHead(200, { 'Content-Type': 'text/javascript; charset=utf-8', 'Cache-Control': 'no-store' });
      response.end(body);
    } catch {
      response.writeHead(404).end();
    }
  });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  let browser;
  const report = { status: 'FAIL', scope: 'SYNTHETIC_CHROME_WEBGL_SAME_SOURCE_MODULES', pageErrors: [] };
  try {
    const args = ['--enable-webgl', '--ignore-gpu-blocklist'];
    if (process.env.VIEWER_AO_SOFTWARE === '1') args.push('--use-angle=swiftshader', '--enable-unsafe-swiftshader');
    browser = await chromium.launch({
      executablePath: process.env.VIEWER_CHROME || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
      headless: true, args, timeout: 10000,
    });
    const page = await browser.newPage({ viewport: { width: 740, height: 480 }, deviceScaleFactor: 1 });
    page.on('pageerror', error => report.pageErrors.push(error.message));
    await page.goto('http://127.0.0.1:' + server.address().port + '/', { timeout: 7000 });
    await page.waitForFunction(() => window.viewerFixtureResult, null, { timeout: 12000 });
    const { snapshots, ...result } = await page.evaluate(() => window.viewerFixtureResult);
    Object.assign(report, result);
    if (snapshots) {
      report.snapshots = {};
      for (const [name, { png, size, labelPixel }] of Object.entries(snapshots)) {
        const file = path.join(output, name + '.png');
        const bytes = png.replace(/^data:image\/png;base64,/, '');
        await fs.writeFile(file, Buffer.from(bytes, 'base64'));
        report.snapshots[name] = { file, size, labelPixel };
      }
    }
    assert.equal(report.status, 'PASS', report.error);
    assert.deepEqual(report.pageErrors, []);
  } catch (error) {
    report.status = 'FAIL';
    report.error = error?.message ?? String(error);
  } finally {
    await browser?.close().catch(() => {});
    await new Promise(resolve => server.close(resolve));
    await fs.writeFile(path.join(output, 'report.json'), JSON.stringify(report, null, 2) + '\n');
  }
  console.log(JSON.stringify(report));
  if (report.status !== 'PASS') process.exitCode = 1;
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
