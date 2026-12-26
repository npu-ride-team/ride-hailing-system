// 仅使用本地静态资源和虚构数据。真实接口由 browser-accounts 的 --inbox-flow 覆盖。
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

const assets = new URL('../../../backend/src/main/resources/static/', import.meta.url);
const origin = 'http://localhost';
const keyword = 'A'.repeat(64);
const item = {
  id: 330,
  category: 'WALLET',
  topic: '支付成功',
  content: '本次演示流水号为 ' + 'A'.repeat(105),
  order_id: 91000465,
  created_at: '2026-11-28T08:00:00Z',
};

async function checkLayout(browser, role) {
  const page = await browser.newPage({ locale: 'zh-CN' });
  page.setDefaultTimeout(8000);
  const user = { id: 35, role, username: 'layout', nickname: '行间出行测试' };
  const fixtures = {
    '/api/ui/manifest': { integrated: true },
    '/api/auth/me': user,
    '/api/identity': user,
    '/api/inbox': { items: [item], more: true, unread: 105, matchedUnread: 104 },
    '/api/tang/tickets': [],
  };
  await page.addInitScript(() => sessionStorage.setItem('ride.token', 'local-layout-only'));
  await page.route('**/*', (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== origin) return route.abort();
    if (url.pathname.startsWith('/api/')) return route.fulfill({ json: fixtures[url.pathname] ?? {} });
    if (!/^\/(?:tang\/)?[\w.-]+\.(?:js|css|html|png|svg)$/.test(url.pathname)) return route.abort();
    const path = fileURLToPath(new URL(url.pathname.slice(1), assets));
    return route.fulfill({ path }).catch(() => route.abort());
  });
  await page.goto(origin + '/inbox.html');
  await page.waitForSelector('#letters li');
  await page.click('button[data-category=WALLET]');
  await page.waitForSelector('button[data-category=WALLET][aria-pressed=true]');
  await page.fill('#mailSearch', keyword);
  await page.press('#mailSearch', 'Enter');
  await page.waitForSelector('#letters mark');
  assert.equal(await page.textContent('#mailCount'), '99+');
  for (const width of [1280, 390, 320, 360, 414, 1280]) {
    await page.setViewportSize({ width, height: 840 });
    await page.waitForFunction(
      (mobile) => document.querySelector('#tang-xiaotian')?.hasAttribute('docked') === mobile,
      width <= 740,
    );
    await page.evaluate(() => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))));
    const overflow = await page.evaluate(() => {
      const failures = ['html', '#appHeader', '.mailbox', '#tools', '#mailScope', '.mail-body'].filter((selector) => {
        const node = document.querySelector(selector);
        return node.scrollWidth > node.clientWidth;
      });
      const badge = document.getElementById('mailCount');
      if (badge.offsetHeight > parseFloat(getComputedStyle(badge).lineHeight) + 1) failures.push('#mailCount');
      return failures;
    });
    assert.deepEqual(overflow, [], role + ' ' + width + 'px');
  }
  await page.close();
  console.log('PASS', role, '消息长文本、未读数和桌面与窄屏切换');
}

const browser = await chromium.launch({
  headless: true,
  ...(process.env.D_BROWSER_EXE ? { executablePath: process.env.D_BROWSER_EXE } : { channel: 'msedge' }),
});
try {
  for (const role of ['PASSENGER', 'DRIVER', 'ADMIN']) await checkLayout(browser, role);
} finally {
  await browser.close();
}
