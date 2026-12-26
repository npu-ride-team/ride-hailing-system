import assert from 'node:assert/strict';

const keys = ['identityFront', 'identityBack', 'licenceMain', 'licenceCopy', 'registrationMain', 'registrationCopy'];
const driverPath = '/api/driver/documents';
const adminPath = '/api/admin/drivers/';
const photosPath = '/api/identity/documents/';
const button = (root, name) => root.getByRole('button', { name, exact: true });
const fail = (route) => route.fulfill({ status: 503, json: { message: '服务暂时不可用，请重试' } });
const vehicle = {
  plateNo: '陕A63082',
  brand: '测试品牌',
  model: '测试车型',
  color: '白色',
  cityCode: 'XIAN',
  vehicleType: 'ECONOMY',
};
const drivers = [681, 682].map((id) => ({
  id,
  username: 'test_driver_' + id,
  reviewState: 'PENDING',
  approved: false,
  online: false,
  busy: false,
  disabled: false,
}));

function application(id, state = 'PENDING') {
  return {
    state,
    applicationId: 'application-' + id,
    realName: id === 681 ? '测试甲' : '测试乙',
    identityNumber: '000000000000000000',
    licenceNumber: 'TEST-DRIVER',
    registrationNumber: 'TEST-CAR',
    identityExpiry: '2099-12-31',
    licenceExpiry: '2099-12-31',
    registrationExpiry: '2099-12-31',
    submittedAt: '2026-12-01T09:30:00+08:00',
    vehicle,
    photos: Object.fromEntries(keys.map((key) => [key, id + '-' + key])),
  };
}

// 仅使用测试色块。旧图与本次选图宽度不同，能检测旧预览覆盖新选择。
async function testPhoto(page, width) {
  const data = await page.evaluate((width) => {
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = 100;
    const ctx = canvas.getContext('2d');
    ctx.fillStyle = width === 192 ? '#1e6872' : '#945e43';
    ctx.fillRect(0, 0, width, 100);
    ctx.fillStyle = 'white';
    ctx.font = 'bold 16px sans-serif';
    ctx.fillText('TEST ' + width, 28, 55);
    return canvas.toDataURL('image/jpeg').split(',')[1];
  }, width);
  return Buffer.from(data, 'base64');
}

async function options(page, failFirst = false) {
  const cities = [{ code: 'XIAN', name: '西安', enabled: true, archived: false, carTypes: ['ECONOMY'] }];
  await page.route('**/api/identity/options', (route) => {
    if (failFirst) {
      failFirst = false;
      return fail(route);
    }
    return route.fulfill({ json: { cities, types: { ECONOMY: '经济型' } } });
  });
  await page.route('**/api/pricing/cities', (route) => route.fulfill({ json: cities }));
}

async function screenshots(page, shot, selector, name) {
  const original = page.viewportSize();
  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 844 });
    await page.waitForFunction(
      ({ selector, width }) => {
        const panel = document.querySelector(selector);
        if (!panel || innerWidth !== width || document.documentElement.scrollWidth > width) return false;
        const rect = panel.getBoundingClientRect();
        return rect.left >= 0 && rect.right <= width && panel.scrollWidth <= panel.clientWidth;
      },
      { selector, width },
    );
    await shot(page, name + '-' + width);
  }
  await page.setViewportSize(original);
}

// 明确挂起请求，验证响应到达前的交互。切换司机主动中止旧图片请求也允许。
async function hold(page, path, gate, start, pending) {
  let request;
  try {
    [request] = await Promise.all([page.waitForRequest((r) => new URL(r.url()).pathname === path), start()]);
    await pending();
  } finally {
    gate.resolve();
  }
  const response = await request.response();
  if (response) await response.finished();
  else assert.match(request.failure()?.errorText || '', /ERR_ABORTED/);
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

async function driverFlow(page, register, shot) {
  const save = Promise.withResolvers();
  const previous = await testPhoto(page, 160);
  const file = { name: 'test.jpg', mimeType: 'image/jpeg', buffer: await testPhoto(page, 192) };
  let reads = 0;
  const writes = [];
  const state = () => (writes.length < 2 ? 'REJECTED' : 'PENDING');
  await options(page, true);
  await page.route('**/api/driver/eligibility', (route) =>
    route.fulfill({ json: { reviewState: state(), eligible: false, approved: false } }),
  );
  await page.route('**/api/driver/documents', async (route) => {
    if (route.request().method() === 'GET') {
      reads++;
      return route.fulfill({ json: application(682, state()) });
    }
    writes.push(route.request().postDataJSON());
    if (writes.length === 1) {
      await save.promise;
      return fail(route);
    }
    return route.fulfill({ json: { state: 'PENDING' } });
  });
  await page.route('**/api/identity/documents/*', (route) =>
    route.fulfill({ contentType: 'image/jpeg', body: previous }),
  );
  await register(page, 'document_driver', true);
  await page.waitForSelector('#retryDocuments');
  assert.equal(await page.isVisible('#application'), false);
  await page.click('#retryDocuments');
  await page.locator('#reviewState').filter({ hasText: '已驳回' }).waitFor();
  await page.waitForFunction(() => document.querySelectorAll('#documentPhotos [data-state=previous]').length === 6);
  assert.equal(await page.locator('[name=cityCode] option[value=XIAN]').count(), 1);
  assert.equal(await page.inputValue('[name=plateNo]'), vehicle.plateNo);
  await page.fill('[name=realName]', '测试司机');
  const first = page.locator('#documentPhotos .document-photo').first();
  const input = first.locator('input');
  await input.setInputFiles(file);
  await page.waitForSelector('#documentPhotos [data-state=ready]');
  await page.waitForFunction(
    () => document.querySelector('#documentPhotos [data-state=ready] img')?.naturalWidth === 192,
  );
  await first.locator('.clear-photo:visible').click();
  await page.waitForSelector('#documentPhotos [data-state=empty]');
  assert.equal(await first.locator('img').getAttribute('src'), null);
  await input.setInputFiles({ ...file, buffer: Buffer.from('invalid jpeg') });
  await page.waitForSelector('#documentPhotos [data-state=error]');
  assert.equal(await input.inputValue(), '');
  assert.equal(await first.locator('a').getAttribute('href'), null);
  assert.ok(await page.isDisabled('#submitApplication'));
  await page.click('#findPhoto');
  assert.ok(await input.evaluate((element) => document.activeElement === element));
  assert.match(await page.innerText('#photoProgress'), /0\s*\/\s*6/);
  for (const key of keys)
    await page.setInputFiles('#documentPhotos [name=' + key + ']', { ...file, name: key + '.jpg' });
  await page.waitForSelector('#submitApplication:enabled');
  assert.equal(await page.isVisible('#findPhoto'), false);
  assert.equal(await page.locator('#documentPhotos [data-state=ready]').count(), 6);
  await hold(
    page,
    driverPath,
    save,
    () => page.click('#submitApplication'),
    async () => {
      assert.ok(await page.isDisabled('#submitApplication'));
      assert.equal(await page.locator('#application :is(input,select):enabled').count(), 0);
      await page.locator('#application').evaluate((form) => form.requestSubmit());
      assert.equal(writes.length, 1);
    },
  );
  await page.waitForSelector('#checkApplication');
  assert.ok(await page.isDisabled('#submitApplication'));
  assert.deepEqual(writes[0].vehicle, vehicle);
  assert.deepEqual(Object.keys(writes[0].photos).sort(), [...keys].sort());
  for (const data of Object.values(writes[0].photos)) assert.ok(data.startsWith('data:image/jpeg;base64,'));
  await screenshots(page, shot, '#application', 'documents-driver');
  const before = reads;
  await page.click('#checkApplication');
  await page.waitForSelector('#submitApplication:enabled');
  assert.equal(reads, before + 1);
  assert.equal(writes.length, 1);
  assert.equal(await page.inputValue('[name=realName]'), '测试司机');
  assert.equal(await page.locator('#documentPhotos [data-state=ready]').count(), 6);
  await page.click('#submitApplication');
  await page.locator('#reviewState').filter({ hasText: '审核中' }).waitFor();
  assert.equal(writes.length, 2);
  assert.deepEqual(writes[1], writes[0]);
}

async function adminFlow(page, login, adminPassword, shot) {
  const details = Promise.withResolvers();
  const slow = Promise.withResolvers();
  const save = Promise.withResolvers();
  const old = await testPhoto(page, 160);
  const fresh = await testPhoto(page, 192);
  const reads = new Map();
  const writes = [];
  let first = true;
  await options(page);
  await page.route('**/api/admin/drivers/**', async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname.slice(adminPath.length);
    if (path === 'page') return route.fulfill({ json: { items: drivers, total: drivers.length, size: 12, page: 1 } });
    if (request.method() === 'GET' && path.endsWith('/documents')) {
      if (first) {
        first = false;
        await details.promise;
        return fail(route);
      }
      return route.fulfill({ json: application(Number(path.split('/')[0])) });
    }
    writes.push({ path, data: request.postDataJSON() });
    await save.promise;
    return fail(route);
  });
  await page.route('**/api/identity/documents/*', async (route) => {
    const id = new URL(route.request().url()).pathname.slice(photosPath.length);
    const count = (reads.get(id) || 0) + 1;
    reads.set(id, count);
    if (id === '681-identityFront') await slow.promise;
    if (id === '682-identityFront') {
      if (count === 1) return fail(route);
      if (count === 2) return route.fulfill({ contentType: 'image/jpeg', body: 'invalid jpeg' });
    }
    return route.fulfill({ contentType: 'image/jpeg', body: id.startsWith('681-') ? old : fresh });
  });
  await login(page, 'admin', adminPassword);
  const open = (id) => button(page.locator('tr[data-driver-id="' + id + '"]'), '审核证件').click();
  const dialog = page.locator('.review dialog[open]');
  const close = button(dialog, '关闭');
  const approve = button(dialog, '确认通过');
  const feedback = dialog.locator('input[name=feedback]');
  const note = '已核对证件和车辆信息';
  const photo = dialog.locator('[data-photo=identityFront]');
  await hold(
    page,
    adminPath + '681/documents',
    details,
    () => open(681),
    async () => {
      await dialog.locator('#driverDialogTitle').filter({ hasText: 'test_driver_681' }).waitFor();
      assert.ok(await close.isEnabled());
      assert.ok(await approve.isDisabled());
    },
  );
  await dialog.locator('#retryReview').waitFor();
  await hold(
    page,
    photosPath + '681-identityFront',
    slow,
    () => page.click('#retryReview'),
    async () => {
      await dialog.locator('[data-photo=identityFront][data-state=loading]').waitFor();
      assert.ok(await approve.isDisabled());
      await close.click();
      await dialog.waitFor({ state: 'hidden' });
      await open(682);
      await photo.locator('.retry-photo').waitFor();
      await page.waitForFunction(() => document.querySelectorAll('dialog .photos [data-state=ready]').length === 5);
      assert.ok(await approve.isDisabled());
      await feedback.fill(note);
    },
  );
  assert.match(await dialog.locator('#driverDialogTitle').innerText(), /test_driver_682/);
  assert.equal(await photo.getAttribute('data-state'), 'error');
  assert.equal(await dialog.locator('.photos img:visible').count(), 5);
  await screenshots(page, shot, '.review dialog[open]', 'documents-review');
  assert.equal(await dialog.locator('#tang-xiaotian').isVisible(), false);
  const [badImage] = await Promise.all([
    page.waitForResponse((r) => r.url().endsWith('/682-identityFront')),
    photo.locator('.retry-photo').click(),
  ]);
  assert.equal(badImage.status(), 200);
  await photo.locator('.retry-photo').waitFor();
  assert.ok(await approve.isDisabled());
  assert.equal(await feedback.inputValue(), note);
  await photo.locator('.retry-photo').click();
  await dialog.locator('footer button[type=submit]:enabled').waitFor();
  assert.equal(await dialog.locator('.photos img:visible').count(), 6);
  assert.ok(
    await dialog
      .locator('.photos img:visible')
      .evaluateAll((images) => images.every((img) => img.naturalWidth === 192)),
  );
  assert.equal(await feedback.inputValue(), note);
  for (const key of keys) assert.equal(reads.get('682-' + key), key === 'identityFront' ? 3 : 1);
  await feedback.press('Enter');
  assert.ok(await approve.isEnabled(), '填写意见后回车不应直接通过审核');
  assert.equal(writes.length, 0);
  await hold(
    page,
    adminPath + '682/approve',
    save,
    () => approve.click(),
    async () => {
      assert.ok(await close.isDisabled());
      assert.ok(await feedback.isDisabled());
      await dialog.locator(':scope > form').evaluate((form) => form.requestSubmit());
      await page.keyboard.press('Escape');
      assert.ok(await dialog.isVisible());
    },
  );
  await dialog.locator('.error').first().waitFor();
  assert.equal(await feedback.inputValue(), note);
  assert.equal(writes.length, 1);
  assert.equal(writes[0].path, '682/approve');
  assert.equal(writes[0].data.applicationId, 'application-682');
  assert.equal(writes[0].data.feedback, note);
  await close.click();
}

export async function verifyDocumentsFlow({ page, url, login, register, password, adminPassword, shot }) {
  const driver = await page(url);
  try {
    await driver.goto(url + '/login.html?next=credentials');
    await driverFlow(driver, register, shot);
    console.log('PASS 司机旧资料加载重试、照片清空与校验、提交互斥及失败后的只读核对');
  } finally {
    await driver.close();
  }
  const admin = await page(url);
  try {
    await admin.goto(url + '/login.html');
    await adminFlow(admin, login, adminPassword, shot);
    console.log('PASS 审核弹框跨司机隔离、单图重试及损坏检测、提交失败保留意见');
  } finally {
    await admin.close();
  }
}
