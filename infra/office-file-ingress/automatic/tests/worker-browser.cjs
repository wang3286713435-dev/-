const assert = require('node:assert/strict');
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || '/Users/vc/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright');
const [appPort, gatePort, pin, chrome] = process.argv.slice(2);
const set = new Set();
const host = 'collab.zhuoyusmart.top';
const prefix = '/api/collaboration/asset-content/';
const endpoint = (key) => 'https://'+host+prefix+key+'?office-route=v1';
(async()=>{
  const browser = await chromium.launch({executablePath:chrome,headless:true,args:['--no-proxy-server','--disable-background-networking',
    '--ignore-certificate-errors-spki-list='+pin,
    '--host-resolver-rules=MAP '+host+' 127.0.0.1:'+appPort+',MAP files-lan.zhuoyusmart.top 127.0.0.1:'+gatePort+',MAP * ~NOTFOUND']});
  try {
    const ctx = await browser.newContext({acceptDownloads:true});
    const page = await ctx.newPage();
    const errors=[];
    page.on('console',m=>{if(m.type()==='error')errors.push(m.text().slice(0,240));});
    await page.goto('https://'+host+'/pdf-fixture');
    await page.evaluate(async (scope)=>{
      const reg=await navigator.serviceWorker.register('/office-file-route-worker.js',{scope});
      if(reg.active?.state==='activated') return;
      const sw=reg.installing||reg.waiting||reg.active;
      await new Promise((ok,bad)=>{
        const poll=()=>{if(sw.state==='activated')ok();else if(sw.state==='redundant')bad(new Error('worker not active'));};
        sw.addEventListener('statechange',poll);poll();
      });
    },prefix);
    async function navigate(key) {
      const url=endpoint(key);
      const response=page.waitForResponse(r=>r.url()===url&&r.fromServiceWorker());
      await page.evaluate((url)=>{
        document.getElementById('testFrame')?.remove();
        const f=document.createElement('iframe');f.id='testFrame';document.body.append(f);f.src=url;
      },url);
      return await response;
    }
    await page.evaluate((scope)=>{
      const f=document.createElement('iframe');f.src=scope+'proof-document';document.body.append(f);
    },prefix);
    const controlled=page.frameLocator('iframe').first();
    await controlled.locator('title').waitFor({state:'attached'});
    const child=page.frames().find(f=>f.url().endsWith('/proof-document'));
    assert(child);assert(await child.evaluate(()=>!!navigator.serviceWorker.controller));
    const wrapped=await child.evaluate(async (url)=>{
      const r=await fetch(url);
      const bytes=await r.arrayBuffer();
      return {headers:Object.fromEntries(r.headers),pdf:new TextDecoder().decode(bytes).startsWith('%PDF')};
    },endpoint('pdf'));
    assert(wrapped.pdf);assert.match(wrapped.headers['content-security-policy'],/base-uri 'none'/);
    assert.match(wrapped.headers['content-security-policy'],/frame-ancestors 'self'/);
    set.add('complete upstream and gateway CSP in service worker Response');
    const pdf=await navigate('pdf');
    assert.equal(pdf.status(),200);const h=await pdf.allHeaders();
    assert.match(h['content-type'],/application\/pdf/);
    assert.match(h['content-disposition'],/^inline/);
    assert.equal(decodeURIComponent(h['content-disposition']).includes('调研.pdf'),true);
    const fromGateway=await page.evaluate(async()=>Object.fromEntries((await fetch('https://files-lan.zhuoyusmart.top/api/collaboration/asset-content/pdf',{mode:'cors',credentials:'omit'})).headers));
    const allCsp=(await pdf.headersArray()).filter(x=>x.name.toLowerCase()==='content-security-policy').map(x=>x.value).join(', ');
    assert.match(fromGateway['content-security-policy'],/base-uri 'none'/);
    assert.match(allCsp,/frame-ancestors 'self'/);
    assert(!h['content-security-policy'].includes("frame-ancestors 'none'"));set.add('PDF from actual worker retains upstream CSP and inline Chinese filename');
    const client = await ctx.newCDPSession(page);
    let tree;
    for(let i=0;i<40;i++) {
      tree=(await client.send('Page.getFrameTree')).frameTree;
      const params=JSON.stringify(tree);
      if (params.includes('application/pdf') || params.includes('chrome-extension://mhjfbmdgcfjbbpaeojofohoefgiehjai')) break;
      await new Promise(resolve=>setTimeout(resolve,100));
    }
    assert(JSON.stringify(tree).includes('application/pdf')||JSON.stringify(tree).includes('chrome-extension://mhjfbmdgcfjbbpaeojofohoefgiehjai'),
      'native PDF frame absent; frame types '+JSON.stringify(tree).match(/"mimeType":"[^"]+"/g)+'; console '+errors.join('|'));
    assert(!errors.some(x=>/Refused to frame|frame-ancestors|blocked by Content Security Policy/.test(x)),'CSP blocked embedded PDF');
    set.add('native PDF iframe committed by Chromium without CSP refusal');
    const image=await navigate('png');const imageHeaders=await image.allHeaders();
    assert.equal(imageHeaders['content-type'],'image/png');
    await page.frameLocator('#testFrame').locator('img').waitFor({state:'attached'});
    assert.equal(await page.frameLocator('#testFrame').locator('img').evaluate(el=>el.naturalWidth),2);
    set.add('safe image rendered inline as an actual PNG');
    const compressed=await child.evaluate(async url=>{
      const r=await fetch(url);
      return {headers:Object.fromEntries(r.headers),text:await r.text()};
    },endpoint('compressed'));
    const ch=compressed.headers;assert(!ch['content-length']);assert(!ch['content-encoding']);
    assert.equal(compressed.text,'内网解码测试'.repeat(1000));set.add('decoded gzip body length and encoding corrected');
    for(const key of ['activeHtml','activeSvg']){
      const download=page.waitForEvent('download',{timeout:10000});
      const response=await navigate(key);const headers=await response.allHeaders();assert.match(headers['content-disposition'],/^attachment/);
      await download;set.add(key+' downloads rather than running inline');
    }
    process.stdout.write(JSON.stringify(Object.fromEntries([...set].map(k=>[k,true]))));
  } finally {await browser.close();}
})().catch(err=>{console.error(err);process.exitCode=1});
