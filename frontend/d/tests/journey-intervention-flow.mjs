// node frontend/d/tests/journey-intervention-flow.mjs <backend.jar> [output] [--seed-check]
// --seed-check 供旧版界面验证种子和写入接口，丢失回包后通过刷新页面读取结果。
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { mkdir } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { chromium } from 'playwright-core';
import { waitForReady } from './backend-ready.mjs';

const [jar, output] = process.argv.slice(2).filter((arg) => !arg.startsWith('--'));
const seedCheck = process.argv.includes('--seed-check');
if (!jar) throw Error('请指定后端 JAR 文件');
const reason = '已逐一核实乘客与司机的情况，车辆故障，乘客已在安全位置下车。';
const adminPassword = randomUUID();
const env = { RIDE_ADMIN_USERNAME: 'admin', RIDE_ADMIN_PASSWORD: adminPassword };
for (const key of ['PATH', 'JAVA_HOME', 'SystemRoot', 'TEMP', 'TMP', 'TMPDIR', 'LANG']) {
  if (process.env[key]) env[key] = process.env[key];
}
const backend = spawn(
  'java',
  [
    '-Duser.timezone=UTC',
    '-jar',
    resolve(jar),
    '--server.address=127.0.0.1',
    '--server.port=0',
    '--spring.datasource.url=jdbc:h2:mem:intervention;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1',
    '--spring.sql.init.data-locations=' + new URL('./journey-intervention.sql', import.meta.url).href,
    '--spring.data.redis.host=127.0.0.1',
    '--spring.data.redis.port=1',
  ],
  { cwd: new URL('./', import.meta.url), env, windowsHide: true, stdio: ['ignore', 'pipe', 'inherit'] },
);

function waitForPort() {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(Error('隔离服务启动超时')), 95000);
    backend.once('error', (error) => {
      clearTimeout(timer);
      reject(error);
    });
    backend.once('exit', (code) => {
      clearTimeout(timer);
      reject(Error('隔离服务提前退出，退出码 ' + code));
    });
    createInterface({ input: backend.stdout }).on('line', (line) => {
      const match = /Tomcat started on port (\d+)/.exec(line);
      if (match) {
        clearTimeout(timer);
        resolve('http://127.0.0.1:' + match[1]);
      }
      if (line.includes(' ERROR ') || line.includes('Caused by: org.h2.')) console.error(line.slice(0, 300));
    });
  });
}

async function capture(page, name, width) {
  await page.setViewportSize({ width, height: 844 });
  await page.waitForFunction(
    (width) => {
      const assistant = document.getElementById('tang-xiaotian');
      const docked = width <= 740 || !!document.querySelector('[data-assistant-dock]');
      return (
        innerWidth === width &&
        (!assistant || assistant.hasAttribute('docked') === docked) &&
        document.documentElement.scrollWidth <= width &&
        [...document.querySelectorAll('#workspace, #stopPanel, #links, #interventionStatus, #events')].every(
          (node) => node.scrollWidth <= node.clientWidth + 1,
        )
      );
    },
    width,
    { timeout: 5000 },
  );
  if (output) {
    await page.screenshot({ fullPage: true, animations: 'disabled', path: join(output, name + '-' + width + '.png') });
  }
}

async function verify(page, origin, id) {
  const stop = id === 801;
  const action = stop ? 'interrupt' : 'meter-recovered';
  const detail = origin + '/api/journeys/' + id;
  const endpoint = stop ? detail + '/interrupt' : origin + '/api/orders/' + id + '/meter/recover';
  const read = () => page.waitForResponse((r) => r.url() === detail && r.request().method() === 'GET');
  const [initial] = await Promise.all([read(), page.goto(origin + '/journey.html?id=' + id)]);
  const { order } = await initial.json();
  assert.equal(order.id, id);
  assert.equal(order.status, stop ? 'IN_PROGRESS' : 'FINISHED');
  assert.equal(order.bill_id ?? null, null);
  assert.ok(order.quote_id);
  const submit = stop
    ? page.locator(seedCheck ? '#stop button' : '#stop button[type=submit]')
    : seedCheck
      ? page.getByRole('button', { name: '恢复历史账单' })
      : page.locator('#recoverBill');
  const field = page.locator('#stop textarea[name=reason]');
  if (stop) await field.fill(reason);
  await submit.waitFor();

  const requests = [];
  const dialogs = [];
  let receipt;
  const confirm = async (dialog) => {
    dialogs.push(dialog.type());
    if (dialog.type() === 'confirm') await dialog.accept();
    else await dialog.dismiss();
  };
  // 只替换已成功落库的写入回包。独立的计费轮询、消息角标均由隔离服务照常处理。
  const matches = (u) => [detail, endpoint].includes(u.origin + u.pathname);
  const intercept = async (route) => {
    const request = route.request();
    requests.push([request.method(), request.url()]);
    if (request.method() === 'GET') return route.fallback();
    if (requests.length !== 1 || request.method() !== 'POST' || request.url() !== endpoint) {
      return route.fulfill({ status: 409, json: { message: '不允许重复操作行程' } });
    }
    const result = await route.fetch({ maxRedirects: 0, timeout: 12000 });
    if (!result.ok()) return route.fulfill({ response: result });
    receipt = await result.json();
    return route.fulfill({ status: 503, json: { message: '行程处理结果暂时无法确认' } });
  };
  page.on('dialog', confirm);
  await page.route(matches, intercept);
  try {
    const [failed] = await Promise.all([
      page.waitForResponse((r) => r.url() === endpoint && r.request().method() === 'POST'),
      submit.click(),
    ]);
    assert.equal(failed.status(), 503, await failed.text());
    if (stop) {
      assert.equal(receipt.finished, true);
      assert.deepEqual(failed.request().postDataJSON(), { version: order.version, reason });
    } else {
      assert.ok(receipt.endedAt);
      assert.equal(receipt.samples, 2);
      assert.equal(receipt.durationSeconds, 120);
      assert.equal(receipt.amount, 11);
    }
    const check = page.locator('#interventionCheck');
    if (!seedCheck) {
      await check.waitFor();
      assert.ok((await page.locator('#interventionStatus').innerText()).trim());
      assert.ok(await submit.isDisabled());
      if (stop) {
        assert.equal(await field.inputValue(), reason);
        await page.locator('#stop').evaluate((form) => form.requestSubmit());
      }
      await capture(page, action + '-pending', 390);
    }
    assert.deepEqual(requests, [['POST', endpoint]]);
    const [checked] = await Promise.all([read(), seedCheck ? page.reload() : check.click()]);
    assert.equal(checked.status(), 200);
    const data = await checked.json();
    const state = stop ? 'PAYMENT_REQUESTED' : 'FINISHED';
    assert.equal(data.order.id, id);
    assert.equal(data.order.status, state);
    assert.ok(data.order.bill_id);
    assert.equal(data.order.actual_minutes, stop ? 1 : 2);
    assert.equal(data.order.amount, stop ? 10.5 : receipt.amount);
    assert.equal(data.calculation.total, data.order.amount);
    const audit = data.events.filter((event) => event.action === action);
    assert.equal(audit.length, 1);
    assert.equal(audit[0].actor_role, 'ADMIN');
    if (stop) assert.equal(audit[0].note, reason);
    assert.equal(data.events.filter((event) => event.action === 'request-payment').length, stop ? 1 : 0);
    await page.locator('#workspace[data-status=' + state + ']').waitFor();
    await page.locator('.j-amount', { hasText: data.order.amount.toFixed(2) }).waitFor();
    await page.locator('#events', { hasText: stop ? reason : '恢复历史账单' }).waitFor();
    await check.waitFor({ state: 'hidden' });
    if (!seedCheck) {
      await page.locator('#interventionStatus', { hasText: data.order.amount.toFixed(2) }).waitFor();
      const timeline = await page.locator('#events').innerText();
      if (stop) {
        assert.match(timeline, /行程中 → 已提前结束/);
        assert.doesNotMatch(timeline, /已到达/);
      } else assert.doesNotMatch(timeline, /已到达 → 已到达/);
    }
    assert.ok(!(await submit.isVisible()) || (await submit.isDisabled()));
    for (const width of [1280, 390, 320]) await capture(page, action, width);
    assert.deepEqual(dialogs, ['confirm']);
    assert.deepEqual(requests, [
      ['POST', endpoint],
      ['GET', detail],
    ]);
    console.log('PASS', action, state, data.order.amount, seedCheck ? '旧版刷新回查' : '503 后仅核对详情');
  } finally {
    page.off('dialog', confirm);
    await page.unroute(matches, intercept);
  }
}

let browser;
try {
  const origin = await waitForPort();
  await waitForReady(origin);
  if (output) await mkdir(output, { recursive: true });
  browser = await chromium.launch({
    headless: true,
    ...(process.env.D_BROWSER_EXE ? { executablePath: process.env.D_BROWSER_EXE } : { channel: 'msedge' }),
  });
  const page = await browser.newPage({ locale: 'zh-CN', timezoneId: 'Asia/Shanghai', serviceWorkers: 'block' });
  const errors = [];
  page.setDefaultTimeout(18000);
  page.on('pageerror', (error) => errors.push(error.message));
  await page
    .context()
    .route('**/*', (route) => (new URL(route.request().url()).origin === origin ? route.continue() : route.abort()));
  await page.goto(origin);
  await page.fill('#username', 'admin');
  await page.fill('#password', adminPassword);
  await page.click('#login');
  await page.waitForSelector('#appHeader #logout');
  await verify(page, origin, 801);
  await verify(page, origin, 802);
  assert.deepEqual(errors, []);
} finally {
  backend.kill();
  await browser?.close();
}
