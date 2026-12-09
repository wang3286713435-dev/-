import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { readFile } from 'node:fs/promises';
import test from 'node:test';

const require = createRequire(import.meta.url);
const { chromium } = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const origin = 'http://panel.test';
const modelName = '试验模型_地下室_暖通.ifc';
const model = {
  name: modelName, id:'m1', sizeBytes:2145728, status:'ready', createdAt:new Date().toISOString(),
  expiresAt:new Date(Date.now()+29*86400000).toISOString(),
};
const web = new URL('../web/', import.meta.url);
const mime = {'index.html':'text/html;charset=utf-8','brand.png':'image/png','panel.js':'text/javascript','panel.css':'text/css'};

for (const prefix of ['', '/viewer-panel']) test('员工拖放、预览和分享使用当前面板路径 ' + (prefix || '/'), async () => {
  const browser = await chromium.launch({
    ...(process.env.PANEL_CHROMIUM ? {executablePath:process.env.PANEL_CHROMIUM} : {}),
    args:['--no-first-run','--disable-default-apps'],
  });
  try {
    const page = await browser.newPage({ viewport:{width:1240,height:860} });
    page.setDefaultTimeout(8000);
    let signedIn = false;
    const uploads = [];
    const base = origin + prefix;
    const links = [{
      id:'s1', url:base+'/p/m1/?share=example-existing',
      expiresAt:new Date(Date.now()+6*86400000).toISOString(), qrUrl:prefix+'/qr/s1',
    }];
    const rows = [];
    const minted = [];
    await page.route('**/*', async route => {
      const request = route.request();
      const url = new URL(request.url());
      const json = (value,status=200) => route.fulfill({json:value,status});
      assert.equal(url.origin,origin);
      assert.ok(url.pathname.startsWith(prefix + '/'), url.pathname);
      const pathname = url.pathname.slice(prefix.length);
      if (pathname === '/api/session') return signedIn ? json({user:{name:'工程师'}}) : json({},401);
      if (pathname === '/api/collaboration/auth/password-login') {
        assert.deepEqual(request.postDataJSON(),{loginName:'employee',password:'fixture-password'});
        signedIn = true; return json({ok:true});
      }
      if (pathname === '/api/models') {
        if (request.method() === 'GET') return json({models:rows});
        uploads.push([url.searchParams.get('name'),request.postDataBuffer().toString()]);
        const existing = rows.find(item => item.name === url.searchParams.get('name'));
        if (existing) return json({model:existing,reused:true});
        rows.push({...model,id:'m'+uploads.length, name:url.searchParams.get('name')});
        return json({model:rows.at(-1),reused:false},201);
      }
      if (pathname === '/api/models/m1/shares') {
        if (request.method() === 'GET') return json({shares:links});
        const input = request.postDataJSON();
        minted.push(input);
        const result = {id:'s2',url:base+'/p/m1/?share=example-new',expiresAt:new Date(Date.now()+input.days*86400000).toISOString(),qrUrl:prefix+'/qr/s2'};
        links.unshift(result);
        return json(result,201);
      }
      const name = pathname.startsWith('/qr/') ? 'brand.png' : pathname === '/' ? 'index.html' : pathname.slice(1);
      assert.ok(Object.hasOwn(mime,name),name);
      return route.fulfill({contentType:mime[name],body:await readFile(new URL(name,web))});
    });
    await page.goto(base+'/');
    await page.getByLabel('账号',{exact:true}).fill('employee');
    await page.getByLabel('密码',{exact:true}).fill('fixture-password');
    await page.getByRole('button',{name:'登录',exact:true}).click();
    await page.getByRole('heading',{name:'还没有模型'}).waitFor();
    await page.evaluate(({modelName}) => {
      const d = new DataTransfer();
      d.items.add(new File(['first payload'],modelName));
      d.items.add(new File(['second payload'],'其他专业.IFC'));
      d.items.add(new File(['text'],'忽略.txt'));
      document.querySelector('#drop-zone').dispatchEvent(new DragEvent('drop',{bubbles:true,dataTransfer:d}));
    },{modelName});
    await page.getByRole('button',{name:'分享 其他专业.IFC',exact:true}).waitFor();
    assert.deepEqual(uploads, [[modelName,'first payload'],['其他专业.IFC','second payload']]);
    assert.match(await page.locator('#upload-messages').innerText(),/忽略.txt/);
    assert.equal(await page.getByRole('link',{name:'新标签预览 '+modelName}).evaluate(link => link.href),base+'/api/models/m1/preview');
    await page.getByRole('button',{name:'关闭上传提示'}).click();
    await page.locator('#file-picker').setInputFiles({name:modelName,mimeType:'application/octet-stream',buffer:Buffer.from('first payload')});
    await page.getByText(modelName + ' 已有轻量化成果，可直接预览或分享。',{exact:true}).waitFor();
    assert.equal(rows.length,2);
    await page.getByRole('button',{name:'分享 '+modelName,exact:true}).click();
    await page.locator('#share-url').waitFor();
    assert.equal(await page.locator('#share-url').inputValue(),links[0].url);
    assert.deepEqual(minted,[]);
    await page.getByLabel('显示二维码').check();
    await page.locator('#qr-image').waitFor();
    assert.equal(await page.locator('#qr-image').getAttribute('src'),links[0].qrUrl);
    await page.getByRole('button',{name:'新建链接'}).click();
    await page.getByLabel('新链接有效期').fill('3');
    await page.getByLabel('生成二维码').check();
    await page.getByRole('button',{name:'创建分享链接'}).click();
    await page.waitForFunction(() => document.getElementById('share-url').value.endsWith('example-new'));
    assert.deepEqual(minted,[{days:3,qr:true}]);
    assert.equal(await page.locator('#link-picker option').count(),2);
    await page.getByRole('button',{name:'完成',exact:true}).click();
    await page.getByRole('searchbox').fill('其他专业');
    assert.equal(await page.locator('#model-list li').count(),1);
    await page.getByRole('searchbox').fill('');
    if (process.env.PANEL_DESKTOP_SCREENSHOT) await page.screenshot({path:process.env.PANEL_DESKTOP_SCREENSHOT});
    await page.setViewportSize({width:375,height:780});
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),true);
    await page.getByRole('button',{name:'分享 '+modelName,exact:true}).click();
    await page.locator('#share-url').waitFor();
    assert.equal(await page.evaluate(() => {
      const rect = document.querySelector('dialog').getBoundingClientRect();
      return rect.left >= 0 && rect.right <= innerWidth && rect.bottom <= innerHeight;
    }),true);
    await page.keyboard.press('Escape');
    await page.waitForFunction(() => !document.querySelector('dialog').open);
    if (process.env.PANEL_SCREENSHOT) await page.screenshot({path:process.env.PANEL_SCREENSHOT});
  } finally { await browser.close(); }
});
