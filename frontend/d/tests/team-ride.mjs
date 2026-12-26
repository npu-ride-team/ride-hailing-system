import assert from 'node:assert/strict';
import { randomBytes, X509Certificate } from 'node:crypto';
import { connect } from '../../../tools/team/connect.mjs';
import { createIdentity, startShare } from '../../../tools/team/share.mjs';
import { unifiedRide } from './unified-ride.mjs';
import { setTestDevice } from './unified-amap.mjs';

// 在一次性 H2 的三端行程中复用正式的局域网入口和证书校验。仅绑定回环地址。
export async function teamRide({ browser, backendPort, password, adminPassword, shot }) {
  const host = '127.0.0.1';
  const identity = await createIdentity(host);
  const passcode = randomBytes(12).toString('hex');
  const share = await startShare({ host, port: 0, backendPort, passcode, ...identity });
  const contexts = [];
  const errors = [];
  let client;
  try {
    client = await connect(share.origin, new X509Certificate(identity.certificate).fingerprint256);
    const url = client.origin;
    async function join(mobile = false) {
      const context = await browser.newContext({
        locale: 'zh-CN',
        serviceWorkers: 'block',
        viewport: mobile ? { width: 390, height: 844 } : { width: 1280, height: 860 },
        permissions: ['geolocation'],
        geolocation: { longitude: 87.61, latitude: 43.82, accuracy: 500000 },
      });
      contexts.push(context);
      await context.route('**/*', (route) =>
        new URL(route.request().url()).origin === url ? route.continue() : route.abort(),
      );
      const page = await context.newPage();
      page.setDefaultTimeout(25000);
      page.on('pageerror', (error) => errors.push(error.name));
      await page.goto(url);
      await page.fill('#team-code', passcode);
      await page.click('#join-team');
      await page.waitForSelector('#accessForm');
      assert.equal(await page.evaluate(() => window.isSecureContext && !sessionStorage.getItem('ride.token')), true);
      return page;
    }
    const [rider, driver, admin] = await Promise.all([join(), join(true), join()]);
    console.log('PASS T01/T13 三个独立浏览器会话分别通过证书校验入口和联调码');
    await unifiedRide({
      rider,
      driver,
      admin,
      url,
      password,
      adminPassword,
      shot,
      checkMap: true,
      checkServices: true,
      afterAcceptance: verifyReconnect,
      afterBoarding: verifyPositionRetry,
    });
    assert.deepEqual(errors, []);
  } finally {
    await Promise.all(contexts.map((context) => context.close()));
    await client?.close();
    await share.close();
  }
}

async function verifyReconnect({ driver, rider, id }) {
  await driver.waitForSelector('.sse.connected');
  const endpoint = (path) => (res) => new URL(res.url()).pathname === path && res.ok();
  const snapshot = () =>
    driver.evaluate(async () => {
      const response = await fetch('/api/work-status', {
        headers: { Authorization: 'Bearer ' + sessionStorage.getItem('ride.token') },
      });
      const { data } = await response.json();
      return [data.workStatus, String(data.currentOrderId)];
    });
  assert.deepEqual(await snapshot(), ['BUSY', id]);
  await driver.context().setOffline(true);
  await driver.waitForSelector('#networkStatus:visible');
  await driver.waitForSelector('.sse:not(.connected)');
  // 司机断线时，乘客必须能刷新出原订单。
  await rider.reload();
  await rider.waitForSelector('#track-status');
  assert.equal(new URL(rider.url()).pathname, '/passenger/track/' + id);
  await Promise.all([
    driver.waitForResponse(endpoint('/api/sse/ticket')),
    driver.waitForResponse(endpoint('/api/work-status')),
    driver.waitForRequest((req) => new URL(req.url()).pathname === '/api/connect'),
    driver.context().setOffline(false),
  ]);
  await driver.waitForSelector('.sse.connected');
  await driver.waitForSelector('#networkStatus', { state: 'hidden' });
  assert.deepEqual(await snapshot(), ['BUSY', id]);
  assert.equal(
    await driver
      .locator('.dock__order')
      .filter({ hasText: '订单 #' + id })
      .count(),
    1,
  );
  console.log('PASS T10 接单后独立断网，乘客恢复原单，司机重取票据并补查在途状态');
}

async function verifyPositionRetry({ driver, id, origin }) {
  // 行程中仅中断一次自动上报。下一次必须用新采样恢复，不能重放旧坐标。
  const path = '**/api/point/upload';
  let lost;
  await driver.route(
    path,
    async (route) => {
      lost = route.request().postDataJSON();
      await route.abort('connectionreset');
      // Playwright 的固定位置会复用原来的采集时间。故障后移动约 16 米，给下轮一个可辨别的新点。
      await setTestDevice(driver.context(), { lng: Number(origin.lng) + 0.00018, lat: origin.lat });
    },
    { times: 1 },
  );
  const retry = await driver.waitForResponse(
    (res) => lost && new URL(res.url()).pathname === '/api/point/upload' && res.ok(),
    { timeout: 17000 },
  );
  const sample = retry.request().postDataJSON();
  assert.equal(String(sample.orderId), id);
  assert.ok(sample.seq > lost.seq, '应使用新的采样序号');
  assert.ok(Date.parse(sample.collectedAt) > Date.parse(lost.collectedAt), '应使用新的采集时间');
  assert.notEqual(sample.lng, lost.lng, '不应重传丢失的旧点');
  assert.equal((await retry.json()).data.accepted, true);
  console.log('PASS T05/T10 在途上报中断一次后自动重新采样，订单归属与序号正确');
}
