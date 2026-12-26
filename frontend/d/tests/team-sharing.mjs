// node frontend/d/tests/team-sharing.mjs
// 只使用一体化 JAR、临时身份和进程内数据库，不接受外部服务地址。
import assert from 'node:assert/strict';
import { submitDocuments } from './driver-documents.mjs';
import { waitForReady } from './backend-ready.mjs';
import { exerciseIdentityPages } from './identity-pages.mjs';
import { spawn } from 'node:child_process';
import { randomBytes, randomUUID, X509Certificate } from 'node:crypto';
import { createInterface } from 'node:readline';
import { chromium } from 'playwright-core';
import { createIdentity, startShare } from '../../../tools/team/share.mjs';
import { connect } from '../../../tools/team/connect.mjs';

const host = '127.0.0.1';
const passcode = randomBytes(12).toString('hex');
const admin = 'admin_' + randomBytes(5).toString('hex');
const driver = 'driver_' + randomBytes(5).toString('hex');
const adminPassword = randomUUID();
const driverPassword = randomUUID();
const plate = '陕A62988';

// 从 target 启动，避免加载项目根目录及 backend 下的 .env.local。
const env = { RIDE_ADMIN_USERNAME: admin, RIDE_ADMIN_PASSWORD: adminPassword };
for (const name of ['PATH', 'JAVA_HOME', 'SystemRoot', 'TEMP', 'TMP', 'TMPDIR', 'LANG']) {
  if (process.env[name]) env[name] = process.env[name];
}
const backend = spawn(
  'java',
  [
    '-jar',
    'ride-combined-local.jar',
    '--server.address=' + host,
    '--server.port=0',
    '--spring.datasource.url=jdbc:h2:mem:team;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1',
    '--spring.sql.init.data-locations=file:../../frontend/d/tests/legacy-vehicle.sql',
    '--spring.data.redis.host=127.0.0.1',
    '--spring.data.redis.port=1',
  ],
  {
    cwd: new URL('../../../backend/target/', import.meta.url),
    env,
    windowsHide: true,
    stdio: ['ignore', 'pipe', 'ignore'],
  },
);

function waitForBackend() {
  return new Promise((resolve, reject) => {
    let port;
    const timer = setTimeout(() => reject(Error('后端启动超时')), 95000);
    backend.once('error', (error) => {
      clearTimeout(timer);
      reject(error);
    });
    backend.once('exit', () => {
      clearTimeout(timer);
      reject(Error('后端提前退出，请检查一体化 JAR 和 Java 版本'));
    });
    createInterface({ input: backend.stdout }).on('line', (line) => {
      const match = /Tomcat started on port (\d+)/.exec(line);
      if (match) port = Number(match[1]);
      if (port && line.includes('Started RideApplication')) {
        clearTimeout(timer);
        resolve(port);
      }
    });
  });
}

let browser;
let share;
let client;
async function enter(origin, asDriver = false) {
  // 每台设备一个独立上下文，临时证书例外仅在测试共享入口生效。
  const shared = origin === share.origin;
  const context = await browser.newContext({ locale: 'zh-CN', ignoreHTTPSErrors: shared });
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  const page = await context.newPage();
  page.setDefaultTimeout(18000);
  await page.goto(origin + '/');
  if (shared || origin === client.origin) {
    await page.fill('#team-code', passcode);
    await page.click('#join-team');
  }
  await page.waitForSelector('#accessForm');
  if (origin === client.origin) {
    for (const path of ['/api/operations', '/api/inbox', '/api/places']) {
      // 从已通过联调码的浏览器页面发请求，沿用入口会话，但不带业务登录令牌。
      const result = await page.evaluate(async (url) => {
        const r = await fetch(url);
        return { status: r.status, code: (await r.json()).code };
      }, path);
      assert.deepEqual(result, { status: 401, code: 'UNAUTHENTICATED' }, path);
    }
  }
  if (asDriver) {
    await page.click('#register');
    await page.check('input[value=DRIVER]');
    await page.fill('#nickname', '联调司机');
    await page.fill('#confirmPassword', driverPassword);
  }
  await page.fill('#username', asDriver ? driver : admin);
  await page.fill('#password', asDriver ? driverPassword : adminPassword);
  await page.click('#login');
  await page.waitForURL(origin + (asDriver ? '/driver/workbench' : '/admin/drivers/review'));
  await page.waitForSelector('#appHeader #logout');
  return page;
}

async function read(page, path, expected = 200) {
  const { status, data } = await page.evaluate(async (url) => {
    const token = sessionStorage.getItem('ride.token');
    const res = await fetch(url, { headers: { Authorization: 'Bearer ' + token } });
    return { status: res.status, data: res.ok ? await res.json() : null };
  }, path);
  assert.equal(status, expected, path);
  return data;
}

let step = '启动隔离后端';
try {
  const backendPort = await waitForBackend();
  await waitForReady('http://' + host + ':' + backendPort);
  step = '创建临时共享入口';
  const identity = await createIdentity(host);
  share = await startShare({ host, port: 0, backendPort, passcode, ...identity });
  client = await connect(share.origin, new X509Certificate(identity.certificate).fingerprint256);
  assert.equal(new URL(share.origin).protocol, 'https:');
  assert.equal(new URL(share.origin).hostname, host);
  step = '打开测试浏览器';
  browser = await chromium.launch({
    headless: true,
    ...(process.env.D_BROWSER_EXE ? { executablePath: process.env.D_BROWSER_EXE } : { channel: 'msedge' }),
  });

  step = '主机与队友使用同一管理员账号登录';
  const local = await enter('http://' + host + ':' + backendPort);
  step = '组员登录同一管理员账号';
  const remote = await enter(share.origin);
  const user = await read(local, '/api/auth/me');
  assert.equal(user.username, admin);
  assert.equal(user.role, 'ADMIN');
  assert.deepEqual(await read(remote, '/api/auth/me'), user);
  step = '组员退出不影响主机';
  await remote.click('#appHeader #logout');
  await remote.waitForSelector('#accessForm');
  assert.deepEqual(await read(local, '/api/auth/me'), user);

  step = '旧版司机保留绑定，由管理员核实缺失的车辆资料';
  const legacy = local.locator('tr[data-driver-id]').filter({ hasText: 'legacy_archive' });
  await legacy.getByRole('link', { name: '补建档案' }).click();
  const form = local.locator('#car');
  await form.getByText('补建车辆档案').waitFor();
  assert.equal(await form.locator('[name=plateNo]').inputValue(), '陕A09017');
  assert.equal(await form.locator('[name=vehicleType]').inputValue(), 'ECONOMY');
  for (const field of ['cityCode', 'brand', 'color', 'model']) {
    assert.equal(await form.locator('[name=' + field + ']').inputValue(), '');
  }
  await form.locator('[name=cityCode]').selectOption('XIAN');
  for (const [field, value] of Object.entries({ brand: '测试品牌', color: '白色', model: '车型甲' })) {
    await form.locator('[name=' + field + ']').fill(value);
  }
  await form.getByRole('button', { name: '保存车辆' }).click();
  await local.locator('#records tr').filter({ hasText: 'legacy_archive' }).waitFor();
  await local.locator('#reviewLink').click();
  await legacy.getByText('陕A09017', { exact: false }).waitFor();
  assert.equal(await legacy.getByRole('link', { name: '补建档案' }).count(), 0);
  assert.equal((await read(local, '/api/admin/drivers')).find((d) => d.username === 'legacy_archive').eligible, true);
  console.log('PASS T02 历史车牌补档、核实字段留空、原绑定恢复运营资格');

  step = '队友注册司机，确认角色隔离';
  const applicant = await enter(client.origin, true);
  assert.equal(await applicant.evaluate(() => window.isSecureContext), true);
  const pending = await read(applicant, '/api/driver/eligibility');
  assert.equal(pending.username, driver);
  assert.equal(pending.approved, false);
  await read(applicant, '/api/admin/drivers', 403);
  step = '组员提交证件与车辆档案';
  await submitDocuments(applicant, plate);

  step = '主机审核队友注册的司机并绑定车辆';
  await local.reload();
  const row = local.locator('tr[data-driver-id]').filter({ hasText: driver });
  assert.equal(await row.getAttribute('data-driver-id'), String(pending.id));
  await row.getByRole('button', { name: '审核证件', exact: true }).click();
  await local.waitForSelector('dialog .photos img');
  assert.equal(await local.locator('dialog .photos img').count(), 6);
  await local.fill('dialog input[name=feedback]', '重新提交完整照片');
  await local.getByRole('button', { name: '驳回', exact: true }).click();
  await row.filter({ hasText: '已驳回' }).waitFor();
  assert.equal((await read(applicant, '/api/driver/eligibility')).feedback, '重新提交完整照片');
  step = '司机重新提交，主机审核通过';
  await submitDocuments(applicant, plate);
  await local.reload();
  await row.getByRole('button', { name: '审核证件', exact: true }).click();
  await local.getByRole('button', { name: '确认通过', exact: true }).click();
  await row.filter({ hasText: plate }).waitFor();

  step = '司机端读取同一审核结果和车牌';
  await applicant.reload();
  await applicant.locator('.summary .vehicle').filter({ hasText: plate }).waitFor();
  const approved = await read(applicant, '/api/driver/eligibility');
  assert.equal(approved.id, pending.id);
  assert.equal(approved.approved, true);
  assert.equal(approved.eligible, true);
  assert.equal(approved.plateNo, plate);
  console.log('PASS 主机与共享入口管理员登录、会话隔离、跨端司机注册审核与车辆绑定');
  step = '乘客资料、头像、车辆档案与管理员页面';
  await exerciseIdentityPages({ admin: local, rider: remote, password: driverPassword, plate });
} catch (error) {
  // Playwright 的 fill 失败日志可能包含输入值，临时凭据不进入测试输出。
  let message = error.message;
  for (const secret of [passcode, adminPassword, driverPassword]) {
    message = message.replaceAll(secret, '[hidden]');
  }
  throw Error(step + '失败，' + (step === '创建临时共享入口' ? error.name : message));
} finally {
  backend.kill();
  await browser?.close();
  await client?.close();
  await share?.close();
}
