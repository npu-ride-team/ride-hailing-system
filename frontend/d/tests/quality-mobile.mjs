// 只启动随机回环端口的隔离 H2，拒绝连接外部服务或操作共享数据。
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { mkdir, writeFile } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { chromium } from 'playwright-core';
import { contractFixture } from './map-contract.mjs';
import { planRoute } from './unified-amap.mjs';
import { answerDialog } from './ride-demo.mjs';
import { waitForReady } from './backend-ready.mjs';

if (!process.argv.includes('--map-contract')) throw Error('请指定 --map-contract 以隔离地图调用');
const jar = resolve(process.argv[2]);
const output = resolve(process.argv[3]);
await mkdir(output, { recursive: true });
const password = randomUUID();
const maps = await contractFixture();
const env = { ...maps.env, RIDE_ADMIN_USERNAME: 'mobile_admin', RIDE_ADMIN_PASSWORD: password };
for (const name of [
  'PATH',
  'JAVA_HOME',
  'SystemRoot',
  'TEMP',
  'TMP',
  'LANG',
  'SPRING_WEB_RESOURCES_STATIC_LOCATIONS',
]) {
  if (process.env[name]) env[name] = process.env[name];
}
const backend = spawn(
  'java',
  [
    '-XX:TieredStopAtLevel=1',
    '-jar',
    jar,
    '--server.address=127.0.0.1',
    '--server.port=0',
    '--spring.datasource.url=jdbc:h2:mem:quality_mobile;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1',
    '--spring.data.redis.host=127.0.0.1',
    '--spring.data.redis.port=1',
  ],
  { cwd: output, env, windowsHide: true, stdio: ['ignore', 'pipe', 'ignore'] },
);

function backendUrl() {
  return new Promise((resolveUrl, reject) => {
    let port;
    const timer = setTimeout(() => reject(Error('等待临时测试服务超时')), 90000);
    backend.once('error', reject);
    backend.once('exit', () => {
      clearTimeout(timer);
      reject(Error('测试服务已退出'));
    });
    createInterface({ input: backend.stdout }).on('line', (line) => {
      const match = line.match(/Tomcat started on port (\d+)/);
      if (match) port = match[1];
      if (port && line.includes('Started RideApplication')) {
        clearTimeout(timer);
        resolveUrl('http://127.0.0.1:' + port);
      }
    });
  });
}

let browser;
const errors = [];
const measurements = {};
const layouts = [];
async function shot(page, name) {
  const size = await page.evaluate(() => ({
    width: innerWidth,
    content: document.documentElement.scrollWidth,
  }));
  layouts.push({ name, ...size });
  await page.screenshot({
    path: join(output, name + '.png'),
    fullPage: true,
    mask: [page.locator('input[type=password]')],
  });
  console.log('layout', name, size);
  assert.ok(size.content <= size.width, name + ' 横向溢出');
}

try {
  const origin = await backendUrl();
  await waitForReady(origin);
  const launch = process.env.D_BROWSER_EXE ? { executablePath: process.env.D_BROWSER_EXE } : { channel: 'msedge' };
  browser = await chromium.launch({ headless: true, ...launch });
  async function open(role, width) {
    const context = await browser.newContext({
      viewport: { width, height: 800 },
      isMobile: true,
      hasTouch: true,
      locale: 'zh-CN',
      serviceWorkers: 'block',
    });
    await context.route('**/*', (route) =>
      new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
    );
    const page = await context.newPage();
    page.setDefaultTimeout(20000);
    page.on('pageerror', (e) => errors.push(e.name));
    await page.goto(origin + '/login.html');
    if (role !== 'admin') {
      await page.click('#register');
      if (role === 'driver') await page.check('input[value=DRIVER]');
      await page.fill('#nickname', role === 'driver' ? '测试司机' : '联调乘客');
      await page.fill('#confirmPassword', password);
    }
    await page.fill('#username', 'mobile_' + role);
    await page.fill('#password', password);
    await page.click('#login');
    await page.waitForSelector('#appHeader #logout');
    const session = await context.newCDPSession(page);
    await session.send('Network.enable');
    async function network(offline) {
      await session.send('Network.emulateNetworkConditions', {
        offline,
        latency: 200,
        downloadThroughput: -1,
        uploadThroughput: -1,
      });
    }
    await network(false);
    const observed = await page.evaluate(async () => {
      const start = performance.now();
      const res = await fetch('/api/health', { cache: 'no-store' });
      if (!res.ok) throw Error('health');
      await res.text();
      return Math.round(performance.now() - start);
    });
    measurements[role + 'ProbeMs'] = observed;
    console.log(role, 'probe', observed);
    assert.ok(observed >= 170, '网络延迟未启用');
    return { page, network };
  }
  const [
    { page: rider, network: riderNetwork },
    { page: driver, network: driverNetwork },
    { page: admin, network: adminNetwork },
  ] = await Promise.all([open('rider', 360), open('driver', 375), open('admin', 320)]);
  await driver.waitForSelector('.sse.connected');
  await shot(driver, 'driver-workbench');
  await shot(admin, 'admin-review');
  assert.ok(
    await admin.locator('#appHeader nav').evaluate((nav) => nav.scrollWidth === nav.clientWidth),
    '小屏应可直接浏览所有管理入口',
  );
  await rider.waitForSelector('#fare-vehicle:enabled');
  await shot(rider, 'rider-home');
  await admin.goto(origin + '/finance.html');
  await admin.waitForSelector('#balance dt');
  await shot(admin, 'admin-finance');

  const id = await rider.evaluate(async () => {
    const response = await fetch('/api/auth/me', {
      headers: { Authorization: 'Bearer ' + sessionStorage.getItem('ride.token') },
    });
    return (await response.json()).id;
  });
  await admin.click('#openTopup');
  const topup = admin.locator('#topupForm');
  await topup.locator('[name=ownerId]').fill(String(id));
  await topup.locator('[name=amount]').fill('6.25');
  await adminNetwork(true);
  await admin.waitForSelector('#networkStatus:visible');
  await shot(admin, 'admin-offline');
  await adminNetwork(false);
  await admin.waitForSelector('#networkStatus', { state: 'hidden' });
  assert.equal(await topup.locator('[name=amount]').inputValue(), '6.25');
  await topup.locator('[name=password]').fill(password);
  const topups = [];
  admin.on('request', (req) => {
    if (req.url() === origin + '/api/finance/topups') topups.push(req.postDataJSON().requestKey);
  });
  const submit = () =>
    topup.evaluate((f) => {
      f.requestSubmit();
      f.requestSubmit();
    });
  await admin.route(
    '**/api/finance/topups',
    async (route) => {
      const res = await route.fetch();
      assert.equal(res.status(), 200);
      await route.abort('failed');
    },
    { times: 1 },
  );
  await submit();
  await admin.locator('#dialogError').filter({ hasText: /\S/ }).waitFor();
  assert.equal(topups.length, 1);
  assert.equal(await topup.locator('[name=password]').inputValue(), '');
  assert.equal(await topup.locator('[name=amount]').inputValue(), '6.25');
  await topup.locator('[name=password]').fill(password);
  await submit();
  await admin.waitForSelector('#moneyDialog', { state: 'hidden' });
  await admin.locator('#notice').filter({ hasText: '6.25' }).waitFor();
  assert.equal(topups.length, 2);
  assert.ok(topups[0] && topups[0] === topups[1]);
  console.log('PASS 充值响应丢失，双击只发一次，手动重试复用原键');

  await driverNetwork(true);
  await driver.waitForSelector('#networkStatus:visible');
  await driver.waitForSelector('.sse:not(.connected)');
  const newStream = driver.waitForRequest((r) => new URL(r.url()).pathname === '/api/connect');
  const status = driver.waitForResponse((r) => new URL(r.url()).pathname === '/api/work-status' && r.ok());
  const restore = Date.now();
  await driverNetwork(false);
  await Promise.all([newStream, status]);
  await driver.waitForSelector('.sse.connected');
  measurements.driverRestoreMs = Date.now() - restore;
  console.log('PASS 司机 SSE 重新取票与工作状态补查', measurements.driverRestoreMs);

  await planRoute(rider, shot);
  await riderNetwork(true);
  await rider.waitForSelector('#networkStatus:visible');
  await riderNetwork(false);
  await rider.waitForSelector('#networkStatus', { state: 'hidden' });
  await rider.waitForSelector('#book-trip:enabled');
  let creates = 0;
  rider.on('request', (r) => {
    if (r.url() === origin + '/api/order/add') creates++;
  });
  const begin = Date.now();
  await rider.locator('#book-trip').evaluate((button) => {
    button.click();
    button.click();
  });
  await rider.waitForSelector('#cancel-trip:enabled');
  measurements.callToOrderMs = Date.now() - begin;
  assert.equal(creates, 1);
  await shot(rider, 'rider-waiting');
  await rider.reload();
  await rider.waitForSelector('#cancel-trip:enabled');
  assert.equal(creates, 1);
  // 取消订单先弹原生确认：拒绝后订单保留且不提交撤销，确认后才隐藏。
  const isCancel = (source) => /^\/api\/orders\/[1-9]\d*\/cancel$/.test(new URL(source.url()).pathname);
  const cancels = [];
  const recordCancel = (request) => {
    if (isCancel(request) && request.method() !== 'GET') cancels.push(request.url());
  };
  rider.on('request', recordCancel);
  try {
    const cancelDialog = /^确认取消订单 #[1-9]\d*？取消后无法恢复。$/;
    await Promise.all([answerDialog(rider, cancelDialog, false), rider.click('#cancel-trip')]);
    assert.equal(cancels.length, 0, '拒绝取消确认不得提交撤销请求');
    await rider.waitForSelector('#cancel-trip:enabled');
    const [cancelResponse] = await Promise.all([
      rider.waitForResponse((response) => isCancel(response) && response.ok()),
      answerDialog(rider, cancelDialog, true),
      rider.click('#cancel-trip'),
    ]);
    assert.equal(cancelResponse.status(), 200);
    assert.equal(cancels.length, 1, '一次确认只提交一次撤销请求');
  } finally {
    rider.off('request', recordCancel);
  }
  await rider.waitForSelector('#cancel-trip', { state: 'hidden' });
  await rider.goto(origin + '/finance.html');
  await rider.locator('#balance').filter({ hasText: '¥6.25' }).waitFor();
  await rider.click('#bookNav [aria-controls="ledgerPanel"]');
  await rider.waitForSelector('#ledger tbody tr');
  await shot(rider, 'rider-wallet');
  assert.equal(await rider.locator('#ledger tbody tr').count(), 1);
  assert.ok(
    await rider.locator('#ledger .data').evaluate((table) => table.scrollWidth === table.clientWidth),
    '流水明细不应横向滚动',
  );
  assert.deepEqual(errors, []);
  await writeFile(join(output, 'quality.json'), JSON.stringify({ latencyMs: 200, measurements, layouts }, null, 2));
  console.log('PASS 叫车重连与重复点击、资金流水唯一性', JSON.stringify(measurements));
} finally {
  await browser?.close();
  backend.kill();
  maps.close();
}
