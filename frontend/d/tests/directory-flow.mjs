import assert from 'node:assert/strict';

const passengers = [
  { id: 802, username: 'rider_sky', nickname: '云间', avatarId: 'sky', enabled: true, trips: 3 },
  { id: 801, username: 'rider_lake', nickname: '青湖', avatarId: 'lake', enabled: true, trips: 16 },
];
const vehicle = {
  cityCode: 'XIAN',
  vehicleType: 'ECONOMY',
  plateNo: '陕A81632',
  brand: '秦川',
  model: '远山',
  color: '白色',
};
const newVehicle = { ...vehicle, plateNo: '陕A85206', brand: '长安', model: '逸动', color: '蓝色' };
const cars = '/api/admin/vehicles';
const history = cars + '/changes';
const portraits = '/api/identity/avatars/';
const button = (root, name) => root.getByRole('button', { name, exact: true });
const row = (page, text) => page.locator('#records tr').filter({ hasText: text });
const list = (items) => ({ items, size: 12, total: items.length, page: 1 });
const fail = (route, message) => route.fulfill({ status: 503, json: { message } });

// 使用不同尺寸的 JPEG，便于发现上一位乘客的图片在重试后覆盖当前头像。
async function portrait(page, size, color) {
  const encoded = await page.evaluate(
    ({ size, color }) => {
      const canvas = document.createElement('canvas');
      canvas.width = canvas.height = size;
      const ctx = canvas.getContext('2d');
      ctx.fillStyle = color;
      ctx.fillRect(0, 0, size, size);
      ctx.fillStyle = '#fff';
      ctx.beginPath();
      ctx.arc(size / 2, size * 0.36, size * 0.19, 0, 2 * Math.PI);
      ctx.fill();
      ctx.beginPath();
      ctx.arc(size / 2, size, size * 0.39, 0, 2 * Math.PI);
      ctx.fill();
      return canvas.toDataURL('image/jpeg').split(',')[1];
    },
    { size, color },
  );
  return { contentType: 'image/jpeg', body: Buffer.from(encoded, 'base64') };
}

async function mockDirectory(page, state) {
  const sky = await portrait(page, 96, '#ad6451');
  const lake = await portrait(page, 128, '#408783');
  const cities = [{ code: 'XIAN', name: '西安', enabled: true, archived: false, carTypes: ['ECONOMY'] }];
  const vehicles = [
    { vehicle },
    { vehicle: { ...vehicle, plateNo: '陕A56218', color: '银色' }, driverId: 55, username: null },
  ];
  await page.route('**/api/**', async (route) => {
    const request = route.request();
    const { pathname, searchParams } = new URL(request.url());
    const method = request.method();
    if (method === 'POST' && pathname === '/api/auth/login') return route.fallback();
    if (method === 'POST' && pathname === '/api/auth/activity') return route.fulfill({ json: {} });
    if (method === 'POST' && pathname === cars) {
      const data = request.postDataJSON();
      state.writes.push(data);
      if (state.writes.length === 1) {
        await state.save.promise;
        return fail(route, '车辆保存暂时不可用');
      }
      vehicles.unshift({ vehicle: data });
      state.failVehicleList = true;
      return route.fulfill({ json: data });
    }
    if (method !== 'GET') {
      state.unexpected.push(method + ' ' + pathname);
      return route.abort();
    }
    if (pathname === '/api/admin/passengers') {
      if (++state.passengerReads === 1) return fail(route, '乘客列表暂时不可用');
      return route.fulfill({ json: list(passengers) });
    }
    if (pathname === portraits + 'sky') {
      await state.avatar.promise;
      return route.fulfill(sky);
    }
    if (pathname === portraits + 'lake') {
      if (++state.lakeReads === 1) return fail(route, '头像暂时不可用');
      return route.fulfill(lake);
    }
    if (pathname === '/api/identity/options') {
      if (++state.optionReads === 1) return fail(route, '选项暂时不可用');
      return route.fulfill({ json: { cities, types: { ECONOMY: '经济型' } } });
    }
    if (pathname === '/api/pricing/cities') return route.fulfill({ json: cities });
    if (pathname === cars) {
      state.vehicleReads++;
      if (state.failVehicleList) return fail(route, '车辆列表暂时不可用');
      return route.fulfill({ json: list(vehicles) });
    }
    if (pathname === history) {
      const plate = searchParams.get('plate');
      state.changeReads.push(plate);
      if (plate === vehicle.plateNo) await state.changes.promise;
      else if (state.changeReads.length === 2) return fail(route, '变更记录暂时不可用');
      return route.fulfill({
        json: [
          {
            action_type: 'EDIT',
            actor_id: 52,
            created_at: '2026-12-02T08:15:00+08:00',
            details: plate + ' 颜色已更新',
          },
        ],
      });
    }
    return route.fallback();
  });
}

// 在请求未返回时操作弹框，放行后再检查迟到响应。关闭时主动取消请求也有效。
async function hold(page, gate, path, start, pending) {
  let request;
  try {
    [request] = await Promise.all([page.waitForRequest((req) => new URL(req.url()).pathname === path), start()]);
    await pending();
  } finally {
    gate.resolve();
  }
  const response = await request.response();
  if (response) await response.finished();
  else assert.match(request.failure()?.errorText || '', /ERR_ABORTED/);
  await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
}

async function screenshots(page, shot, dialog, name) {
  const original = page.viewportSize();
  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 844 });
    await page.waitForFunction(
      ({ dialog, width }) => {
        const box = document.querySelector(dialog);
        if (!box || innerWidth !== width || document.documentElement.scrollWidth > width) return false;
        const rect = box.getBoundingClientRect();
        return rect.left >= 0 && rect.right <= width && box.scrollWidth <= box.clientWidth;
      },
      { dialog, width },
    );
    await shot(page, name + '-' + width);
  }
  await page.setViewportSize(original);
}

async function verifyPassengers(page, state, shot) {
  await page.waitForSelector('#directoryError');
  await page.click('#directoryRetry');
  const first = row(page, 'rider_sky');
  const second = row(page, 'rider_lake');
  await second.waitFor();
  assert.equal(state.passengerReads, 2);
  const dialog = page.locator('#personDialog');
  const avatar = page.locator('#passengerAvatar');
  let current;
  await hold(
    page,
    state.avatar,
    portraits + 'sky',
    () => button(first, '详情').click(),
    async () => {
      await dialog.filter({ hasText: '云间' }).waitFor();
      assert.match(await page.innerText('#avatarStatus'), /加载/);
      assert.equal(await page.getAttribute('#trips', 'href'), '/history.html?participant=802');
      await button(dialog, '关闭').click();
      await dialog.waitFor({ state: 'hidden' });
      await button(second, '详情').click();
      await dialog.filter({ hasText: '青湖' }).waitFor();
      await page.waitForSelector('#retryAvatar');
      assert.match(await page.innerText('#avatarStatus'), /失败/);
      assert.equal(await avatar.isVisible(), false);
      await page.click('#retryAvatar');
      await page.waitForFunction(() => document.getElementById('passengerAvatar').naturalWidth === 128);
      await avatar.waitFor();
      current = await avatar.getAttribute('src');
    },
  );
  assert.equal(state.lakeReads, 2);
  assert.ok(await avatar.isVisible());
  assert.equal(await page.isVisible('#retryAvatar'), false);
  assert.equal(await avatar.getAttribute('src'), current);
  assert.equal(await avatar.evaluate((img) => img.naturalWidth), 128);
  assert.equal(await page.getAttribute('#trips', 'href'), '/history.html?participant=801');
  assert.match(await dialog.innerText(), /青湖/);
  assert.doesNotMatch(await dialog.innerText(), /云间/);
  await screenshots(page, shot, '#personDialog[open]', 'directory-passenger');
  await button(dialog, '关闭').click();
  await screenshots(page, shot, '.data', 'directory-passenger-list');
}

async function verifyChanges(page, state, shot) {
  const dialog = page.locator('#changeDialog');
  const secondPlate = '陕A56218';
  const bound = row(page, secondPlate);
  await button(bound, '查看绑定').waitFor();
  assert.equal(await button(bound, '修改').count(), 0);
  assert.equal(await button(bound, '删除').count(), 0);
  await hold(
    page,
    state.changes,
    history,
    () => button(row(page, vehicle.plateNo), '变更记录').click(),
    async () => {
      await page.waitForSelector('#changeDialog[open] #changes[aria-busy=true]');
      await button(dialog, '关闭').click();
      await dialog.waitFor({ state: 'hidden' });
    },
  );
  assert.equal(await dialog.isVisible(), false, '迟到的变更记录重新打开了弹框');
  await button(row(page, secondPlate), '变更记录').click();
  await page.waitForSelector('#retryChanges');
  assert.match(await page.innerText('#changes'), /变更记录暂时不可用/);
  await page.click('#retryChanges');
  await page
    .locator('#changes')
    .filter({ hasText: secondPlate + ' 颜色已更新' })
    .waitFor();
  assert.equal(await page.isVisible('#retryChanges'), false);
  assert.deepEqual(state.changeReads, [vehicle.plateNo, secondPlate, secondPlate]);
  assert.doesNotMatch(await page.innerText('#changes'), /陕A81632/);
  await screenshots(page, shot, '#changeDialog[open]', 'directory-changes');
  await button(dialog, '关闭').click();
}

async function verifySave(page, state, shot) {
  await page.click('#addCar');
  const dialog = page.locator('#carDialog');
  const save = page.locator('#car [type=submit]');
  for (const [name, text] of Object.entries(newVehicle)) {
    const field = page.locator('#car [name=' + name + ']');
    if (['vehicleType', 'cityCode'].includes(name)) await field.selectOption(text);
    else await field.fill(text);
  }
  await hold(
    page,
    state.save,
    cars,
    () => save.click(),
    async () => {
      assert.ok(await page.isDisabled('#closeCar'));
      assert.ok(await save.isDisabled());
      assert.equal(await page.locator('#car input:enabled, #car select:enabled').count(), 0);
      await page.keyboard.press('Escape');
      assert.ok(await dialog.isVisible(), '提交中按 Esc 不应丢弃表单');
    },
  );
  await page.waitForSelector('#carDialog[open] #carError:not(:empty)');
  assert.match(await page.innerText('#carError'), /车辆保存暂时不可用/);
  await page.waitForSelector('#closeCar:enabled');
  for (const [key, value] of Object.entries(newVehicle)) {
    const field = page.locator('#car [name=' + key + ']');
    assert.ok(await field.isEnabled());
    assert.equal(await field.inputValue(), value);
  }
  assert.deepEqual(state.writes, [newVehicle]);
  await screenshots(page, shot, '#carDialog[open]', 'directory-vehicle');
  await save.click();
  await dialog.waitFor({ state: 'hidden' });
  await page.waitForSelector('#directoryError');
  assert.match(await page.innerText('#notice'), /车辆档案已保存/);
  assert.match(await page.innerText('#directoryError'), /车辆列表暂时不可用/);
  assert.deepEqual(state.writes, [newVehicle, newVehicle]);
  const reads = state.vehicleReads;
  state.failVehicleList = false;
  await page.click('#directoryRetry');
  await row(page, newVehicle.plateNo).filter({ hasText: newVehicle.color }).waitFor();
  assert.equal(state.vehicleReads, reads + 1);
  assert.equal(state.writes.length, 2, '重试列表请求时重复提交了新增车辆');
  assert.equal(await dialog.isVisible(), false);
  await screenshots(page, shot, '.data', 'directory-vehicle-list');
}

export async function verifyDirectoryFlow({ page, url, login, adminPassword, shot }) {
  const p = await page(url);
  const state = {
    avatar: Promise.withResolvers(),
    changes: Promise.withResolvers(),
    save: Promise.withResolvers(),
    passengerReads: 0,
    lakeReads: 0,
    vehicleReads: 0,
    optionReads: 0,
    changeReads: [],
    writes: [],
    unexpected: [],
  };
  try {
    await p.goto(url + '/login.html?next=passengers');
    await mockDirectory(p, state);
    await login(p, 'admin', adminPassword);
    await verifyPassengers(p, state, shot);
    await p.goto(url + '/vehicles.html');
    await p.waitForSelector('#retryVehicleOptions');
    assert.ok(await p.isDisabled('#addCar'));
    assert.equal(await p.isVisible('#filters'), false);
    await p.click('#retryVehicleOptions');
    await p.waitForSelector('#addCar:enabled');
    assert.equal(state.optionReads, 2);
    assert.equal(await p.locator('#car [name=cityCode] option').count(), 1);
    await verifyChanges(p, state, shot);
    await verifySave(p, state, shot);
    assert.deepEqual(state.unexpected, []);
    console.log('PASS 乘客详情头像隔离与重试、车辆记录关闭与重试、提交保护及保存后仅重读列表');
  } finally {
    state.avatar.resolve();
    state.changes.resolve();
    state.save.resolve();
    await p.close();
  }
}
