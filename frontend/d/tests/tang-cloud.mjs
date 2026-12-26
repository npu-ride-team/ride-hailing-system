// No network traffic leaves this browser context. Even the page URL uses a test fixture.
import { chromium } from 'playwright-core';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const browser = await chromium.launch({ channel: 'msedge', headless: true });
try {
  const page = await browser.newPage();
  page.setDefaultTimeout(6000);
  const errors = [];
  page.on('pageerror', (e) => errors.push(e.message));
  await page.route('**/*', async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === '/') {
      return route.fulfill({
        contentType: 'text/html;charset=utf-8',
        body: `<meta charset="UTF-8"><div id="appHeader"></div>
        <script type="module">
          import {mount} from '/tang/start.js'
          window.calls=0
          mount({token:'fixture',async api(p,m,d){
            if(p==='/auth/me')return {id:1,role:'PASSENGER'}
            if(p.startsWith('/order-history?'))return {items:[]}
            if(p==='/tang/cloud'&&m==='POST'){
              window.calls++
              if(!d.consent)throw Error('consent required')
              return window.calls===1?{mode:'cloud',reply:'欢迎乘车。',intent:'help'}:{mode:'local',reason:'limit'}
            }
            if(p==='/tang/cloud')return {configured:true}
            return []
          }},true)
        </script>`,
      });
    }
    if (!/^\/tang\/(start|answers|intent|support|panel|tang)\.(js|css|png)$/.test(path)) return route.abort();
    const body = await readFile(new URL('../../../backend/src/main/resources/static' + path, import.meta.url));
    return route.fulfill({
      body,
      contentType: path.endsWith('.css') ? 'text/css' : path.endsWith('.png') ? 'image/png' : 'application/javascript',
    });
  });
  await page.goto('http://127.0.0.1:8084/');
  await page.locator('#orb').click();
  page.once('dialog', (d) => d.accept());
  await page.getByText('开启智谱 GLM').click();
  async function ask(expected) {
    await page.locator('#chat textarea').fill('唐小天，你好');
    await page.locator('#send').click();
    await page.locator('#log .msg:not(.me)').last().filter({ hasText: expected }).waitFor();
  }
  await ask('智谱 GLM 云端回答');
  await ask('云端请求较多');
  await page.getByText('切回本地').click();
  await ask('我是唐小天');
  assert.equal(await page.evaluate(() => window.calls), 2);
  assert.deepEqual(errors, []);
  console.log('PASS 智谱模式切换、云端回复、限流回退及关闭后不再请求云端（隔离模拟接口）');
} finally {
  await browser.close();
}
