import assert from 'node:assert/strict';

const personal = (url) => url.pathname === '/api/personal';

async function request(page, method, action, status = 200) {
  if (status === 503) {
    await page.route(
      personal,
      (route) =>
        route.request().method() === method
          ? route.fulfill({ status, json: { message: '个人中心暂时不可用' } })
          : route.fallback(),
      { times: 1 },
    );
  }
  const [response] = await Promise.all([
    page.waitForResponse((r) => r.request().method() === method && personal(new URL(r.url()))),
    action(),
  ]);
  assert.equal(response.status(), status);
  return response;
}

async function saveWithRetry(page, section, verifyDraft) {
  const basic = section === 'BASIC';
  const form = page.locator(basic ? '#personalForm' : '#preferenceForm');
  const note = page.locator(basic ? '#personalNote' : '#prefNote');
  const saved = basic ? '资料已保存' : '偏好已保存';
  const save = form.getByRole('button', { name: basic ? '保存资料' : '保存偏好', exact: true });
  const submit = () => save.click();
  const failed = await request(page, 'PUT', submit, 503);
  const draft = failed.request().postDataJSON();
  assert.equal(draft.section, section);
  const excluded = basic
    ? ['carType', 'wishes', 'voiceAlert', 'soundAlert', 'orderSort', 'routeMode']
    : ['nickname', 'signature', 'gender', 'birthday', 'homeCity'];
  assert.deepEqual(
    excluded.filter((key) => Object.hasOwn(draft, key)),
    [],
    section + ' 不应携带另一组字段',
  );
  await save.and(page.locator(':enabled')).waitFor();
  assert.ok(!(await note.innerText()).includes(saved));
  await verifyDraft();
  const retried = await request(page, 'PUT', submit);
  assert.deepEqual(retried.request().postDataJSON(), draft);
  await note.filter({ hasText: basic ? /^资料已保存$/ : /^偏好已保存$/ }).waitFor();
  await verifyDraft();
}

async function screenshots(page, name, shot) {
  await shot(page, name);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForSelector('.mobile-menu');
  await page.waitForFunction(() => innerWidth === 390 && document.documentElement.scrollWidth <= innerWidth);
  await shot(page, name + '-mobile');
}

async function editDuringSave(page, signature) {
  const release = Promise.withResolvers();
  const save = page.locator('#personalForm button[type=submit]');
  await page.route(
    personal,
    async (route) => {
      await release.promise;
      await route.continue();
    },
    { times: 1 },
  );
  await page.fill('#signature', '第一版');
  const pending = page.waitForRequest((r) => r.method() === 'PUT' && personal(new URL(r.url())));
  const submitted = page.waitForResponse((r) => r.request().method() === 'PUT' && personal(new URL(r.url())));
  try {
    await save.click();
    assert.deepEqual((await pending).postDataJSON(), { section: 'BASIC', signature: '第一版' });
    await page.waitForSelector('#personalForm button:disabled');
    await page.fill('#signature', '继续编辑');
  } finally {
    release.resolve();
  }
  assert.equal((await submitted).status(), 200);
  await page.waitForSelector('#personalForm button:enabled');
  assert.equal(await page.inputValue('#signature'), '继续编辑');
  assert.match(await page.innerText('#personalNote'), /未保存/);
  await page.fill('#signature', signature);
  await request(page, 'PUT', () => save.click());
  await page
    .locator('#personalNote')
    .filter({ hasText: /^资料已保存$/ })
    .waitFor();
}

export async function verifyPersonalPages(url, role, basic, preferences, shot) {
  const driver = role === 'driver';
  const account = url + '/account.html';
  await request(basic, 'GET', () => basic.goto(account + '#profileForm'), 503);
  const loaded = await request(basic, 'GET', () => basic.click('#personalRetry'));
  await basic.locator('#personalRetry').waitFor({ state: 'hidden' });
  await basic.waitForSelector('#personalForm #signature:enabled');
  await request(preferences, 'GET', () => preferences.goto(account + '#preferences'), 503);
  await preferences.waitForSelector('#prefRetry');
  const other = await request(preferences, 'GET', () =>
    preferences.evaluate(() => window.dispatchEvent(new Event('ride:reconnected'))),
  );
  await preferences.waitForSelector('#preferenceForm button:enabled');
  await preferences.waitForSelector('#preferenceForm #routeMode:enabled');
  assert.deepEqual((await other.json()).profile, (await loaded.json()).profile);

  const signature = driver ? '平安出车' : '长安常安';
  const alert = driver ? '#voiceAlert' : '#wishes input[value=安静乘车]';
  const option = driver ? '#orderSort' : '#preferredCar';
  const value = driver ? 'RECENT' : 'STANDARD';
  await basic.fill('#signature', signature);
  await basic.selectOption('#gender', '不公开');
  await preferences.check(alert);
  await preferences.selectOption(option, value);
  await preferences.selectOption('#routeMode', '13');
  const checkBasic = async () => {
    assert.equal(await basic.inputValue('#signature'), signature);
    assert.equal(await basic.inputValue('#gender'), '不公开');
  };
  const checkPreferences = async () => {
    assert.equal(await preferences.isChecked(alert), true);
    assert.equal(await preferences.inputValue(option), value);
    assert.equal(await preferences.inputValue('#routeMode'), '13');
  };
  // 两页先读到同一份旧资料。交换提交顺序，验证两个分区都不会被另一页的旧值覆盖。
  const tasks = [
    () => saveWithRetry(basic, 'BASIC', checkBasic),
    () => saveWithRetry(preferences, 'PREFERENCES', checkPreferences),
  ];
  for (const save of driver ? tasks.reverse() : tasks) await save();
  if (!driver) await editDuringSave(basic, signature);

  await basic.fill('#signature', '临时草稿');
  await preferences.selectOption('#routeMode', '12');
  for (const [page, id] of [
    [basic, 'personalNote'],
    [preferences, 'prefNote'],
  ]) {
    await page.waitForFunction((id) => {
      const text = document.getElementById(id).textContent.trim();
      return !text || (text.includes('未保存') && !text.includes('已保存'));
    }, id);
    const refreshed = await request(page, 'GET', () => page.reload());
    const { profile } = await refreshed.json();
    assert.equal(profile.signature, signature);
    assert.equal(profile.route_mode, '13');
    assert.equal(driver ? profile.order_sort : profile.car_type, value);
  }
  await basic.waitForSelector('#personalForm #signature:enabled');
  await preferences.waitForSelector('#preferenceForm button:enabled');
  await preferences.waitForSelector('#preferenceForm #routeMode:enabled');
  await checkBasic();
  await checkPreferences();
  await screenshots(basic, 'personal-flow-' + role, shot);
  await screenshots(preferences, 'preferences-flow-' + role, shot);
}
