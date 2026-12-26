// node frontend/d/tests/browser-accounts.mjs <backend.jar> [output] [--ride-demo --manual-trip]
// 始终启动独立进程和内存库，不接收外部 URL，不接触正在运行的联调库。
import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { spawn } from 'node:child_process';
import { waitForReady } from './backend-ready.mjs';
import { mkdir } from 'node:fs/promises';
import { join, resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { chromium } from 'playwright-core';
import { unifiedRide } from './unified-ride.mjs';
import { verifyAvatarFlow } from './avatar-flow.mjs';
import { verifySupplyFlow } from './supply-flow.mjs';
import { verifyDirectoryFlow } from './directory-flow.mjs';
import { verifyDocumentsFlow } from './documents-flow.mjs';
import { verifyJourneyLiveFlow } from './journey-live-flow.mjs';
import { verifyInboxOrderFlow } from './inbox-order-flow.mjs';
import { verifyHistoryRecoveryFlow } from './history-recovery-flow.mjs';
import { verifySupportRecoveryFlow } from './support-recovery-flow.mjs';
import { verifyReservationFlow } from './reservation-flow.mjs';
import { teamRide } from './team-ride.mjs';
import { contractFixture } from './map-contract.mjs';
import { verifyPhoneFlow } from './phone-flow.mjs';
import { writeDemoReport } from './ride-demo.mjs';
import { verifyPersonalPages } from './personal-flow.mjs';

const [jar, output] = process.argv.slice(2).filter((arg) => !arg.startsWith('--'));
if (!jar) throw Error('请指定刚构建的后端 JAR 文件');
const password = randomUUID();
const adminPassword = randomUUID();
const manualTrip = process.argv.includes('--manual-trip');
// planRoute 同样通过命令行选项识别离线地图。手动行程演示始终使用隔离契约。
if (manualTrip && !process.argv.includes('--map-contract')) process.argv.push('--map-contract');
const offline = process.argv.includes('--map-contract');
const throughTeam = process.argv.includes('--team');
const demo = process.argv.includes('--ride-demo');
const show = demo && process.argv.includes('--show');
if (manualTrip && !demo) throw Error('--manual-trip 需与 --ride-demo 一起使用');
if (demo && (!offline || throughTeam)) throw Error('行程演示仅支持本机 --map-contract 模式');
if (throughTeam && !offline) throw Error('--team 需要同时指定 --map-contract，仅测试本机隔离服务');
if (offline && process.argv.includes('--amap')) throw Error('请选择高德实测或隔离契约测试之一');
const fixture = offline ? await contractFixture() : null;
const backend = spawn(
  'java',
  [
    '-jar',
    resolve(jar),
    '--server.address=127.0.0.1',
    '--server.port=0',
    '--spring.datasource.url=jdbc:h2:mem:auth_web;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1',
    '--spring.data.redis.host=127.0.0.1',
    '--spring.data.redis.port=1',
  ],
  {
    env: { ...process.env, ...fixture?.env, RIDE_ADMIN_USERNAME: 'admin', RIDE_ADMIN_PASSWORD: adminPassword },
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'inherit'],
  },
);

let browser;
let preview;
const errors = [];
async function restrictFixtureNetwork(context, url) {
  if (!offline) return;
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === url ? route.continue() : route.abort(),
  );
}
async function page(url, width = 1280, height = 800) {
  const p = await browser.newPage({ viewport: { width, height }, locale: 'zh-CN' });
  await restrictFixtureNetwork(p.context(), url);
  p.setDefaultTimeout(18000);
  p.on('pageerror', (error) => errors.push(error.message));
  return p;
}
async function shot(p, name) {
  if (show) {
    await p.bringToFront();
    await p.waitForTimeout(1100);
  }
  assert.equal(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true, name);
  if (output)
    await p.screenshot({
      animations: 'disabled',
      path: join(output, name + '.png'),
      fullPage: true,
      mask: [p.locator('input[type=password]:not(:placeholder-shown)')],
      maskColor: '#f2f2ef',
    });
}
async function anonymous(p) {
  await p.waitForSelector('#accessForm');
  // 登录脚本位于表单后面，表单出现时失效提示和按钮绑定可能还未初始化。
  await p.waitForLoadState('domcontentloaded');
  assert.equal(await p.locator('nav, #workspace, #role:visible, #confirmPassword:visible').count(), 0);
}
async function login(p, name, secret) {
  await p.fill('#username', name);
  await p.fill('#password', secret);
  await p.click('#login');
}
async function register(p, name, driver = false) {
  await p.click('#register');
  if (driver) await p.check('input[value=DRIVER]');
  await p.fill('#username', name);
  await p.fill('#nickname', driver ? '测试司机' : '小秦');
  await p.fill('#password', password);
  await p.fill('#confirmPassword', password);
  await p.click('#login');
  await p.waitForSelector('#workspace');
}
try {
  if (output) await mkdir(output, { recursive: true });
  const url = await new Promise((resolve, reject) => {
    let port;
    const timer = setTimeout(() => reject(Error('后端启动超时')), 95000);
    backend.once('error', reject);
    backend.once('exit', () => {
      clearTimeout(timer);
      reject(Error('后端提前退出'));
    });
    createInterface({ input: backend.stdout }).on('line', (line) => {
      const match = /Tomcat started on port (\d+)/.exec(line);
      if (match) port = match[1];
      if (port && line.includes('Started RideApplication')) {
        clearTimeout(timer);
        resolve('http://127.0.0.1:' + port);
      }
      if (line.includes(' ERROR ')) console.error(line.slice(0, 170).replace(/[a-f0-9]{32}/gi, '[hidden]'));
      const failure = line.match(/^(?:Caused by: )?([\w.]+(?:Exception|Error))\b/);
      if (failure) console.error('Server exception type', failure[1]);
    });
  });
  await waitForReady(url);
  if (manualTrip) {
    const { startPreview } = await import('../../driver/preview-trip.mjs');
    preview = await startPreview({ backendPort: Number(new URL(url).port), port: 0 });
  }
  browser = await chromium.launch({
    headless: !show,
    slowMo: show ? 95 : 0,
    ...(process.env.D_BROWSER_EXE ? { executablePath: process.env.D_BROWSER_EXE } : { channel: 'msedge' }),
  });
  const { integrated } = await (await fetch(url + '/api/ui/manifest')).json();
  if (demo || throughTeam || process.argv.includes('--require-unified'))
    assert.equal(integrated, true, '缺少一体化前端');
  if (process.argv.includes('--personal-flow')) await checkPersonalFlow(url);
  else if (process.argv.includes('--personal')) await checkPersonal(url);
  else if (process.argv.includes('--reservation-flow')) await verifyReservationFlow({ page, url, register, shot });
  else if (process.argv.includes('--support-recovery-flow'))
    await verifySupportRecoveryFlow({ page, url, register, login, adminPassword, shot });
  else if (process.argv.includes('--history-recovery-flow'))
    await verifyHistoryRecoveryFlow({ page, url, register, shot });
  else if (process.argv.includes('--inbox-order-flow')) await verifyInboxOrderFlow({ page, url, register, shot });
  else if (process.argv.includes('--journey-live-flow')) await verifyJourneyLiveFlow({ page, url, register, shot });
  else if (process.argv.includes('--documents-flow'))
    await verifyDocumentsFlow({ page, url, login, register, password, adminPassword, shot });
  else if (process.argv.includes('--directory-flow'))
    await verifyDirectoryFlow({ page, url, login, adminPassword, shot });
  else if (process.argv.includes('--supply-flow')) await verifySupplyFlow({ page, url, login, adminPassword, shot });
  else if (process.argv.includes('--avatar-flow')) await verifyAvatarFlow({ page, url, register, anonymous, shot });
  else if (process.argv.includes('--phone-flow')) await verifyPhoneFlow({ page, url, register, anonymous, shot });
  else {
    if (!demo) await checkAccounts(url, integrated);
    await checkRide(preview?.origin ?? url, integrated);
  }
  assert.deepEqual(errors, []);
  if (demo && !manualTrip && output) await writeDemoReport(output);
} finally {
  backend.kill();
  fixture?.close();
  try {
    await browser?.close();
  } finally {
    await preview?.close();
  }
}

async function checkPersonalFlow(url) {
  for (const role of ['rider', 'driver']) {
    const name = 'flow_' + role;
    const basic = await page(url);
    const preferences = await page(url);
    try {
      await basic.goto(url);
      await anonymous(basic);
      await register(basic, name, role === 'driver');
      await basic.waitForSelector('#appHeader #logout');
      await preferences.goto(url);
      await anonymous(preferences);
      await login(preferences, name, password);
      await preferences.waitForSelector('#appHeader #logout');
      await verifyPersonalPages(url, role, basic, preferences, shot);
      console.log('PASS 个人资料、偏好分区保存及失败重试', role);
    } finally {
      await Promise.all([basic.close(), preferences.close()]);
    }
  }
}

async function checkPersonal(url) {
  for (const role of ['rider', 'driver', 'admin']) {
    const p = await page(url);
    await p.goto(url);
    await p.waitForSelector('#accessForm');
    if (role === 'admin') await login(p, 'admin', adminPassword);
    else await register(p, 'personal_' + role, role === 'driver');
    await p.waitForSelector('#appHeader #logout');
    await p.goto(url + '/account.html');
    await p.waitForSelector('#overview');
    await p.click('.settings-nav a[href="#wardrobe"]');
    await p.waitForSelector('#dressSave:enabled');
    await p.click('#swatches [value=jade]');
    await p.click('#hats [value=flower]');
    await p.click('#themes [value=night]');
    await p.click('#playActions button:first-child');
    await p.click('#dressSave');
    await p.getByText('已保存，唐小天换好啦！').waitFor();
    await p.reload();
    await p.waitForSelector('#hats [value=flower][aria-pressed=true]');
    await p.waitForSelector('#swatches [value=jade][aria-pressed=true]');
    await p.waitForSelector('.account-landscape[data-theme=night]');
    await shot(p, 'wardrobe-' + role);
    await p.setViewportSize({ width: 390, height: 844 });
    await p.waitForFunction(() => innerWidth === 390 && document.querySelector('.mobile-menu').offsetWidth > 0);
    await p.evaluate(() =>
      Promise.all(
        document
          .getAnimations()
          .filter((a) => a.effect.getTiming().iterations === 1)
          .map((a) => a.finished.catch(() => {})),
      ),
    );
    await p.waitForFunction(() => document.documentElement.scrollWidth <= innerWidth);
    await shot(p, 'wardrobe-mobile-' + role);
    await p.setViewportSize({ width: 1280, height: 800 });
    await p.click('.settings-nav a[href="#profileForm"]');
    if (role !== 'admin') {
      await p.fill('#signature', '长安常安');
      await p.selectOption('#gender', '不公开');
      await p.fill('#birthday', '2000-01-02');
      await p.click('#personalForm button');
      await p
        .locator('#personalNote')
        .filter({ hasText: /^资料已保存$/ })
        .waitFor();
      await p.click('#prefsJump');
      if (role === 'rider') await p.check('#wishes input[value=安静乘车]');
      else await p.check('#voiceAlert');
      await p.click('#preferenceForm button');
      await p
        .locator('#prefNote')
        .filter({ hasText: /^偏好已保存$/ })
        .waitFor();
      await p.reload();
      await p.waitForSelector('#preferenceForm button:enabled');
      assert.equal(await p.isChecked(role === 'rider' ? '#wishes input[value=安静乘车]' : '#voiceAlert'), true);
      await p.click('.settings-nav a[href="#profileForm"]');
      assert.equal(await p.inputValue('#signature'), '长安常安');
      assert.equal(await p.inputValue('#birthday'), '2000-01-02');
      await p.waitForSelector('#summaryStrip');
      p.once('dialog', (d) => d.accept());
      await p.click('#portraits button:nth-child(2)');
      await p.waitForSelector('#avatar:not([hidden])');
      await p.click('#emergencyJump');
      await p.fill('#contactName', '家人');
      await p.fill('#contactPhone', '13000000011');
      await p.click('#emergencyForm button:first-child');
      await p.getByText('130****0011').waitFor();
      await p.click('#statsJump');
      await p.waitForSelector('.trip-trend');
      await p.selectOption('#period', 'month');
      await p.selectOption('#source', 'demo');
      await p.waitForSelector('#exportReport:enabled');
      const [file] = await Promise.all([p.waitForEvent('download'), p.click('#exportReport')]);
      assert.ok(file.suggestedFilename().endsWith('.png'));
      await p.click('#medalJump');
      await p.waitForSelector('.medal');
      await p.click('#statsJump');
      await p.locator('#orb').click();
      // 订单范围加载完毕时会重建快捷问题，等待最终按钮再点击。
      await p.locator('#tang-xiaotian #scope').waitFor();
      await p.locator('#choices').getByText('我的出行报告').click();
      await p
        .locator('[data-response=true]')
        .filter({ hasText: '暂无完成的行程' })
        .or(p.locator('[data-response=true]').filter({ hasText: '暂时没有完成的行程' }))
        .waitFor();
      await p.locator('#tang-xiaotian #close').click();
      if (role === 'driver') {
        await p.click('#docsJump');
        await p.waitForSelector('#expiryList .setting-row');
      } else {
        await p.click('#placesJump');
        await p.click('#addPlace');
        await p.fill('#placeKeyword', '西安钟楼');
        await p.click('#placeSearch button');
        await p.waitForSelector('#placeMatches button');
        await p.click('#placeMatches button:first-child');
        await p.fill('#placeName', '学校');
        await p.click('#placeEditorForm button:first-of-type');
        await p.waitForSelector('#placeList .setting-row');
        await p.getByText('去这里', { exact: true }).click();
        await p.locator('#map-destination').filter({ hasText: '西安钟楼' }).waitFor();
        await p.goto(url + '/account.html');
        await p.waitForSelector('#overview');
      }
    } else {
      assert.equal(await p.locator('#prefsJump').isVisible(), false);
      await p.click('#contactJump');
      await p.waitForSelector('#realName');
    }
    await p.click('.settings-nav a[href="#devices"]');
    await p.waitForSelector('#deviceList .setting-row');
    await p.click('.settings-nav a[href="#privacy"]');
    await p.click('#privacyForm button');
    await p.waitForSelector('#privacyNote:not(:empty)');
    await p.click('.settings-nav a[href="#profileForm"]');
    await shot(p, 'personal-' + role);
    await p.setViewportSize({ width: 390, height: 844 });
    await p.waitForFunction(() => innerWidth === 390 && document.querySelector('.mobile-menu').offsetWidth > 0);
    await p.evaluate(() =>
      Promise.all(
        document
          .getAnimations()
          .filter((a) => a.effect.getTiming().iterations === 1)
          .map((a) => a.finished.catch(() => {})),
      ),
    );
    await p.waitForFunction(() => document.documentElement.scrollWidth <= innerWidth);
    await shot(p, 'personal-mobile-' + role);
    console.log('PASS personal', role);
    await p.close();
  }
}

async function checkAccounts(url, integrated) {
  const rider = await page(url);
  await rider.goto(url + '/orders.html');
  await anonymous(rider);
  await shot(rider, 'login');
  await rider.click('#register');
  const duplicate = await rider.request.post(url + '/api/auth/register', {
    data: { username: 'test_driver', password, role: 'DRIVER' },
  });
  assert.equal(duplicate.status(), 200);
  await rider.fill('#username', 'test_driver');
  await rider.getByText(/用户名已存在/).waitFor();
  await shot(rider, 'registration');
  await rider.fill('#username', 'rider_a');
  await rider.getByText('用户名可用').waitFor();
  await rider.fill('#password', '短密码');
  await rider.fill('#confirmPassword', 'mismatch');
  await rider.click('#login');
  assert.match(await rider.innerText('#passwordStatus'), /至少/);
  assert.match(await rider.innerText('#confirmPasswordStatus'), /不一致/);
  await rider.fill('#password', '中'.repeat(25));
  assert.match(await rider.innerText('#passwordStatus'), /72 字节/);
  await rider.click('#register');
  await register(rider, 'rider_a');
  await rider.waitForSelector('#historyList', { state: 'attached' });
  await rider.waitForSelector('#identity');
  assert.match(await rider.innerText('#identity'), /小秦\s*乘客/);
  if (integrated) {
    assert.equal(new URL(rider.url()).pathname, '/history.html');
    assert.equal(await rider.locator('#create, #estimate').count(), 0);
    await rider.goto(url + '/pricing.html');
    await rider.waitForURL(url + '/passenger/');
    await rider.waitForSelector('#map-origin');
  } else {
    assert.equal(await rider.locator('nav a[href="/pricing.html"]').count(), 0);
  }
  await rider.click('nav a[href="/finance.html"]');
  await rider.waitForSelector('#balance dt');
  console.log('PASS login, duplicate username, validation, passenger, pricing, wallet');
  const mobile = await page(url, 390, 844);
  await mobile.goto(url + '/');
  await anonymous(mobile);
  await shot(mobile, 'mobile-login');
  await mobile.click('#register');
  await mobile.check('input[value=DRIVER]');
  await shot(mobile, 'mobile-registration');
  await mobile.close();
  await rider.click('a[href="/account.html"]');
  await rider.click('.settings-nav a[href="#profileForm"]');
  await rider.fill('#nickname', '小秦改名');
  await rider.click('#personalForm button');
  await rider.getByText('资料已保存').waitFor();
  await shot(rider, 'account');
  const previous = await page(url);
  await previous.goto(url + '/finance.html');
  await login(previous, 'rider_a', password);
  await previous.waitForSelector('#balance dt');
  const next = randomUUID();
  await rider.click('.settings-nav a[href="#passwordForm"]');
  await rider.fill('#currentPassword', 'bad-password');
  await rider.fill('#newPassword', next);
  await rider.fill('#confirmPassword', next);
  await rider.click('#passwordForm button[type=submit]');
  await rider.getByText('原密码错误').waitFor();
  await rider.fill('#currentPassword', password);
  await rider.click('#passwordForm button[type=submit]');
  await anonymous(rider);
  await previous.evaluate(() => window.dispatchEvent(new Event('focus')));
  await anonymous(previous);
  await previous
    .locator('#feedback')
    .filter({ hasText: /登录已失效/ })
    .waitFor();
  await login(rider, 'rider_a', password);
  await rider.getByText('用户名或密码错误').waitFor();
  await login(rider, 'rider_a', next);
  await rider.waitForSelector('#identity');
  assert.match(await rider.innerText('#identity'), /小秦改名/);
  await rider.click('nav a[href="/history.html"]');
  await rider.waitForSelector('#historyTitle');
  await rider.click('#logout');
  await anonymous(rider);
  await rider.goBack();
  await anonymous(rider);
  await rider.goto(url + '/finance.html?orderId=82');
  await anonymous(rider);
  await login(rider, 'rider_a', next);
  await rider.waitForSelector('#balance dt');
  assert.equal(await rider.inputValue('#paymentForm [name=orderId]'), '82');
  await rider.click('#logout');
  await anonymous(rider);
  await rider.goto(url + '/pricing.html');
  await anonymous(rider);
  await login(rider, 'admin', adminPassword);
  await rider.waitForSelector('#admin');
  console.log('PASS nickname, password, logout, back, deep links, role change');
}

async function checkRide(url, integrated) {
  if (throughTeam) {
    await teamRide({ browser, backendPort: Number(new URL(url).port), password, adminPassword, shot });
  } else if (integrated) {
    // 同一浏览器上下文的三个标签页。设备只返回 500 公里精度的位置，不能让它参加派单。
    const context = await browser.newContext({
      locale: 'zh-CN',
      permissions: ['geolocation'],
      geolocation: { longitude: 87.61, latitude: 43.82, accuracy: 500000 },
    });
    await restrictFixtureNetwork(context, url);
    async function tab(width = 1280, height = 860) {
      const p = await context.newPage();
      await p.setViewportSize({ width, height });
      p.setDefaultTimeout(demo ? 30000 : 16000);
      p.on('pageerror', (e) => errors.push(e.message));
      return p;
    }
    const clients = { rider: await tab(), driver: demo ? await tab() : await tab(390, 844), admin: await tab() };
    try {
      await unifiedRide({
        ...clients,
        password,
        adminPassword,
        url,
        shot,
        demo,
        manualTrip,
        checkMap: offline || process.argv.includes('--amap'),
      });
    } catch (error) {
      for (const p of Object.values(clients)) {
        console.error(new URL(p.url()).pathname, (await p.innerText('body')).slice(0, 480));
      }
      console.error(errors);
      throw error;
    }
    await context.close();
  }
}
