import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import http from 'node:http';
import { createRequire } from 'node:module';
import path from 'node:path';
import test from 'node:test';

const fixture = process.env.PANEL_SMOKE_ARTIFACTS;
const dist = new URL('../viewer-dist/', import.meta.url);
const require = createRequire(import.meta.url);

// Point this only at the converted repo fixture mac-native-preview-smoke.ifc.
test('实际 Fragments 首帧、画布拾取和分片属性兼容根入口与手机子路径', {skip:!fixture}, async t => {
  const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
  const manifest = JSON.parse(await readFile(path.join(fixture,'manifest.json')));
  const context = {title:'合成墙构件预览', projectId:null, geometryUnit:manifest.geometryUnit,
    expiresAtUnix:Math.floor(Date.now()/1000)+3600, serverNowUnix:Math.floor(Date.now()/1000)};
  const files = ['manifest.json',...manifest.artifacts.map(row=>row.path),
    ...manifest.localPreview.properties.shards.map(row=>row.path)];
  const requests = [];
  const server = http.createServer(async (req,res) => {
    const url = new URL(req.url,'http://localhost');
    const scoped = url.pathname.replace(/^\/viewer-panel(?=\/)/,'');
    const name = scoped.replace(/^\/p\/employee\//, '/p/smoke/');
    requests.push(url.pathname);
    let payload;
    let file;
    if (name === '/p/smoke/') file = new URL('index.html',dist);
    else if (name.startsWith('/viewer-static/')) file = new URL(name.slice('/viewer-static/'.length),dist);
    else if (name === '/p/smoke/context.json') {
      payload = JSON.stringify({...context, projectId: scoped.startsWith('/p/employee/') ? '42' : null});
    } else if (name.startsWith('/api/collaboration/')) {
      const viewerApi = name.slice('/api/collaboration/'.length);
      const expiresAt = new Date(Date.now()+3600000).toISOString();
      if (viewerApi === 'auth/csrf:bootstrap')
        payload = JSON.stringify({code:'OK',data:{csrfToken:'synthetic-test',expiresAt}});
      else if (viewerApi === 'auth/me')
        payload = JSON.stringify({code:'OK',data:{userId:17,username:'tester',displayName:'合成员工',accountType:'COMPANY',expiresAt}});
      else if (viewerApi === 'projects/42:enter' && req.headers['x-csrf-token'] === 'synthetic-test')
        payload = JSON.stringify({code:'OK',data:{projectId:'42'}});
      else {res.writeHead(403).end();return;}
    }
    else if (name.startsWith('/p/smoke/assets/') && files.includes(name.slice('/p/smoke/assets/'.length)))
      file = path.join(fixture,name.slice('/p/smoke/assets/'.length));
    else {res.writeHead(404).end();return;}
    const mime = file instanceof URL && file.pathname.endsWith('.html') ? 'text/html' :
      /\.m?js$/.test(name) ? 'text/javascript' : name.endsWith('.css') ? 'text/css' :
      name.endsWith('.frag') ? 'application/octet-stream' : 'application/json';
    try {res.writeHead(200,{'Content-Type':mime}).end(payload || await readFile(file));}
    catch {res.destroy();}
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  t.after(()=>new Promise(resolve=>server.close(resolve)));
  const browser = await chromium.launch({
    ...(process.env.PANEL_CHROMIUM ? {executablePath:process.env.PANEL_CHROMIUM} : {}),
    args:['--use-gl=angle','--use-angle=swiftshader','--enable-unsafe-swiftshader'],
  });
  try {
    for (const mobile of [false,true]) {
      const prefix = mobile ? '/viewer-panel' : '';
      const page = await browser.newPage({viewport:mobile ? {width:390,height:844} : {width:1440,height:900},
        isMobile:mobile, hasTouch:mobile});
      const errors = [];
      page.on('pageerror', err=>errors.push(err.message));
      const start = requests.length;
      try {
        await page.goto('http://127.0.0.1:'+server.address().port+prefix+'/p/smoke/');
        await page.waitForFunction(()=>document.documentElement.dataset.viewerReady === 'true' ||
          document.querySelector('#loading')?.classList.contains('is-error'),null,{timeout:45000});
        const state = await page.evaluate(()=>({ready:document.documentElement.dataset.viewerReady,
          count:document.documentElement.dataset.componentCount, overflow:document.documentElement.scrollWidth>innerWidth,
          error:document.querySelector('#progress')?.textContent, status:document.querySelector('#status')?.textContent}));
        assert.equal(state.ready,'true',JSON.stringify({state,errors,requests:requests.slice(start)}));
        assert.equal(Number(state.count),1); assert.equal(state.overflow,false);
        const canvas = await page.locator('#stage').boundingBox();
        assert.ok(canvas.width>260 && canvas.height>250);
        assert.ok(!requests.slice(start).some(name=>name.includes('/properties/component-')));
        for (const [x,y] of [[.5,.5],[.48,.48],[.55,.5],[.45,.5],[.5,.43],[.5,.55]]) {
          const px = canvas.x+canvas.width*x, py = canvas.y+canvas.height*y;
          if (mobile) await page.touchscreen.tap(px,py); else await page.mouse.click(px,py);
          if (await page.waitForFunction(()=>document.querySelector('#status')?.textContent.includes('已选择构件'),
              null,{timeout:1100}).then(()=>true,()=>false)) break;
        }
        assert.match(await page.locator('#status').innerText(),/已选择构件/);
        const details=page.locator('#component-details-content');
        if (mobile) {
          const handle=page.locator('#component-details-drag-handle');
          await page.waitForFunction(()=>document.querySelector('#component-details-content')?.textContent.includes('2000'));
          await handle.click({trial:true});
          const h=await handle.boundingBox();
          assert.ok(h && h.width>0 && h.height>0);
          const cdp=await page.context().newCDPSession(page);
          const origin = {x:h.x+h.width/2,y:h.y+h.height/2};
          await cdp.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:[origin]});
          for(const dy of [45,140,260,400]) {
            await cdp.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:[{...origin,y:Math.max(15,origin.y-dy)}]});
          }
          await cdp.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});
          await page.waitForFunction(()=>document.querySelector('#component-details-drag-handle')?.getAttribute('aria-expanded') === 'true',null,{timeout:2000});
          await cdp.detach();
        }
        await page.waitForFunction(()=>document.querySelector('#component-details-content')?.textContent.includes('2000'),null,{timeout:6000});
        assert.match(await details.textContent(),/Pset_Smoke/);
        assert.ok(requests.slice(start).includes(prefix+'/viewer-static/fragments-worker.mjs'));
        assert.ok(requests.slice(start).includes(prefix+'/p/smoke/assets/properties/component-16.json'));
        assert.ok(requests.slice(start).every(name=>name === '/favicon.ico' || name.startsWith(prefix+'/')));
        assert.ok(!requests.slice(start).some(name=>name.includes('/api/collaboration/')));
        assert.deepEqual(errors,[]);
        t.diagnostic((mobile?'手机 390×844':'电脑 1440×900')+'，画布 '+canvas.width+'×'+canvas.height+'，首帧 1 构件，真实点选并读取 Pset_Smoke.Length = 2000。');
      } catch (error) {
        t.diagnostic(JSON.stringify({errors,requests:requests.slice(start),status:await page.locator('body').innerText().catch(()=>null)}));
        throw error;
      } finally { await page.close(); }
    }
    // Employee bridge must stay in this mount, even if the production host has
    // unrelated login/project routes at its root. This server simulates DataHub.
    const employee = await browser.newPage();
    try {
      const start = requests.length;
      await employee.goto('http://127.0.0.1:'+server.address().port+'/viewer-panel/p/employee/');
      await employee.getByText('合成员工',{exact:true}).first().waitFor({timeout:10000});
      const seen = requests.slice(start);
      for (const route of ['auth/me','auth/csrf:bootstrap','projects/42:enter'])
        assert.ok(seen.includes('/viewer-panel/api/collaboration/'+route));
      assert.ok(!seen.some(name=>name.startsWith('/api/')));
    } finally { await employee.close(); }
  } finally { await browser.close(); }
});
