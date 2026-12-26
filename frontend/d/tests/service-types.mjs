import assert from 'node:assert/strict';

const button = (root, name) => root.getByRole('button', { name, exact: true });
const prices = { ECONOMY: 10, STANDARD: 16, PREMIUM: 39 };

// 仅由 --team 的一次性数据库调用，保留原西安经济型的价格供后续结算验证。
export async function configureServices(admin, url, shot) {
  await admin.goto(url + '/pricing.html');
  await admin.click('#newCity');
  for (const [field, value] of Object.entries({ code: 'HZTEST', name: '杭州', lng: '120.15', lat: '30.27' }))
    await admin.fill('#city [name=' + field + ']', value);
  await admin.selectOption('#city [name=enabled]', 'true');
  for (const [type, base] of Object.entries(prices)) {
    const row = admin.locator('#citySetup [data-vehicle-type=' + type + ']');
    await row.locator('select').selectOption(type === 'PREMIUM' ? 'disabled' : 'enabled');
    for (const [name, value] of Object.entries({ baseAmount: base, includedKm: 3, perKm: 2, perMinute: 0 })) {
      await row.locator('[name=' + name + ']').fill(String(value));
    }
  }
  await shot(admin, 'service-create-city');
  await admin.click('#city button:not([type])');
  const city = (code) => admin.locator('#cities [data-city=' + code + ']');
  const service = (code, type) => city(code).locator('tr[data-vehicle-type=' + type + ']');
  const status = (row, text) => row.locator('.service-state').filter({ hasText: text }).waitFor();
  const hz = service('HZTEST', 'PREMIUM');
  await status(hz, '已停用');
  for (const [op, expected] of [
    ['开通', '已开通'],
    ['停用', '已停用'],
  ]) {
    admin.once('dialog', (dialog) => dialog.accept());
    await button(hz, op).click();
    await status(hz, expected);
    await status(service('HZTEST', 'ECONOMY'), '已开通');
    await status(service('HZTEST', 'STANDARD'), '已开通');
  }
  for (const type of ['STANDARD', 'PREMIUM']) {
    const row = service('XIAN', type);
    await button(row, '配置价格').click();
    await admin.waitForFunction((t) => document.querySelector('#rule [name=vehicleType]').value === t, type);
    await admin.fill('#rule [name=baseAmount]', String(prices[type]));
    assert.ok(await admin.isChecked('#publishEnabled'));
    admin.once('dialog', (dialog) => dialog.accept());
    await button(admin.locator('#rule'), '发布新版本').click();
    await status(row, '已开通');
    await admin.locator('#notice').filter({ hasText: '价格已发布' }).waitFor();
  }
  await admin.click('#closePrices');
  await status(service('XIAN', 'ECONOMY'), '已开通');
  await city('XIAN').scrollIntoViewIfNeeded();
  await shot(admin, 'service-city-prices');
  console.log('PASS 新增城市原子保存三档价格、单独停启、为既有城市增加两档价格');
}

export async function optIntoEconomy(driver, xian, shot) {
  await driver.waitForSelector('#also-ECONOMY:enabled');
  await xian.waitFor();
  assert.equal(await xian.isDisabled(), true);
  assert.equal(await driver.isChecked('#also-ECONOMY'), false);
  assert.equal(await driver.isDisabled('#also-STANDARD'), true);
  await shot(driver, 'service-driver-disabled');
  const [saved] = await Promise.all([
    driver.waitForResponse(
      (r) => r.url().endsWith('/api/driver/additional-services') && r.request().method() === 'PUT',
    ),
    driver.check('#also-ECONOMY'),
  ]);
  assert.ok(saved.ok());
  await driver.reload();
  await driver.waitForSelector('#also-ECONOMY:checked');
  await driver.waitForSelector('.city-list__item button:enabled');
  assert.equal(await xian.isEnabled(), true);
  await shot(driver, 'service-driver-opt-in');
  console.log('PASS 舒适型默认不能接经济型，司机自愿勾选后可选西安，刷新保留偏好');
}

export async function compareFares(rider, shot, economy) {
  const row = (type) => rider.locator('#fare-comparison [data-car-type=' + type + ']');
  await row('ECONOMY').waitFor({ state: 'attached' });
  assert.equal(await rider.locator('#fare-comparison label').count(), 3);
  const select = async (type) => {
    await rider.locator('#fare-comparison label:has(input[data-car-type=' + type + '])').click();
    assert.equal(await row(type).isChecked(), true);
    const price = '¥' + (economy.amountFen / 100 + prices[type] - prices.ECONOMY).toFixed(2);
    await rider.locator('#book-trip:enabled').filter({ hasText: price }).waitFor();
  };
  await select('STANDARD');
  await select('PREMIUM');
  await select('ECONOMY');
  await shot(rider, 'service-passenger-fares');
  console.log('PASS 乘客同线路三档比价与切换，切回经济型确认叫车');
}
