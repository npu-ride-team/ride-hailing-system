import assert from 'node:assert/strict';

// 由测试明确放行响应，确保换号和验证中状态的检查发生在请求尚未完成时。
async function reply(page, endpoint, action, response, pending) {
  const release = Promise.withResolvers();
  await page.route(
    endpoint,
    async (route) => {
      await release.promise;
      await route.fulfill(response);
    },
    { times: 1 },
  );
  try {
    const [request] = await Promise.all([page.waitForRequest(endpoint), action()]);
    await pending?.();
    release.resolve();
    const result = await request.response();
    assert.equal(result?.status(), response.status);
    await result.finished();
    // 迟到响应不应更新当前号码的界面，等浏览器处理完这一帧再断言。
    await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve))));
    return request;
  } finally {
    release.resolve();
  }
}

async function exercise(page, url, binding, shot) {
  const sendUrl = url + (binding ? '/api/identity/phone/send' : '/api/auth/sms/send');
  const verifyUrl = url + (binding ? '/api/identity/phone' : '/api/auth/sms/login');
  const phone = page.locator('#phone');
  const code = page.locator('#code');
  const send = page.locator('#sendCode');
  const status = page.locator('#smsStatus');
  const submit = page.locator('#phoneForm [type=submit]');
  const first = '10000001234';
  const second = '10000005678';
  const sent = { status: 200, json: binding ? { retrySeconds: 60 } : { retrySeconds: 60, expiresIn: 300 } };
  const unavailable = { status: 503, json: { message: '短信服务暂时不可用' } };
  const countdown = () =>
    page
      .locator('#sendCode:disabled')
      .filter({ hasText: /\d+\s*秒/ })
      .waitFor();
  async function sendTo(number, response, switchTo) {
    await phone.fill(number);
    const request = await reply(
      page,
      sendUrl,
      () => send.click(),
      response,
      async () => {
        assert.ok(await send.isDisabled());
        if (switchTo) {
          assert.ok(await phone.isEditable());
          await phone.fill(switchTo);
          assert.equal(await code.inputValue(), '');
        }
      },
    );
    assert.equal(request.method(), 'POST');
    assert.deepEqual(request.postDataJSON(), { phone: number });
  }

  await sendTo(first, sent, second);
  assert.equal(await phone.inputValue(), second);
  assert.ok(await send.isEnabled());
  assert.ok(!(await status.innerText()).includes(first.slice(-4)));
  await phone.fill(first);
  await countdown();
  await code.fill('012345');
  await phone.fill(second);
  assert.equal(await code.inputValue(), '');
  await sendTo(second, unavailable, first);
  await countdown();
  assert.ok(!(await status.innerText()).includes(unavailable.json.message));
  await phone.fill(second);
  assert.ok(await send.isEnabled());
  assert.ok(!(await status.innerText()).includes(unavailable.json.message));

  await sendTo(second, sent);
  await countdown();
  await status.filter({ hasText: second.slice(-4) }).waitFor();
  const name = binding ? 'phone-binding' : 'phone-login';
  await shot(page, name);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.waitForFunction(() => innerWidth === 390 && document.documentElement.scrollWidth <= innerWidth);
  await shot(page, name + '-mobile');

  await code.pressSequentially('0123456');
  assert.equal(await code.inputValue(), '012345');
  let submissions = 0;
  page.on('request', (request) => {
    if (request.url() === verifyUrl) submissions++;
  });
  async function verify(accept) {
    let type;
    if (binding) {
      page.once('dialog', (dialog) => {
        type = dialog.type();
        return accept ? dialog.accept() : dialog.dismiss();
      });
    }
    await submit.click();
    if (binding) assert.equal(type, 'confirm');
  }
  if (binding) {
    await verify(false);
    assert.equal(submissions, 0);
    assert.ok(await submit.isEnabled());
    assert.equal(await code.inputValue(), '012345');
  }
  for (const [index, value] of ['012345', '543210'].entries()) {
    if (index) await code.fill(value);
    const error = { status: 400, json: { message: '验证码不正确' } };
    const request = await reply(
      page,
      verifyUrl,
      () => verify(true),
      error,
      async () => {
        assert.equal(await phone.isEditable(), false);
        assert.equal(await code.isEditable(), false);
        assert.ok(await submit.isDisabled());
      },
    );
    assert.equal(request.method(), binding ? 'PUT' : 'POST');
    assert.deepEqual(request.postDataJSON(), { phone: second, code: value, ...(binding ? {} : { role: 'PASSENGER' }) });
    assert.equal(submissions, index + 1);
    await status.filter({ hasText: error.json.message }).waitFor();
    assert.equal(await phone.inputValue(), second);
    assert.equal(await code.inputValue(), value);
    assert.ok(await phone.isEditable());
    assert.ok(await code.isEditable());
    assert.ok(await submit.isEnabled());
    await countdown();
  }
  for (const number of [first, second]) {
    await phone.fill(number);
    await countdown();
    assert.equal(await code.inputValue(), '');
    assert.doesNotMatch(await status.innerText(), /验证码不正确/);
  }
}

export async function verifyPhoneFlow({ page, url, register, anonymous, shot }) {
  for (const binding of [false, true]) {
    const p = await page(url);
    try {
      // 单次模拟未命中或发生重复发送时一律拦截，禁止请求落到真实短信服务。
      await p.route(/\/api\/(?:auth\/sms|identity\/phone)(?:[/?]|$)/, (route) => route.abort());
      await p.goto(url);
      await anonymous(p);
      if (binding) {
        await register(p, 'phone_flow');
        await p.waitForSelector('#appHeader #logout');
        await p.goto(url + '/account.html#phoneForm');
      } else {
        await p.click('#switchPhone');
      }
      await p.waitForSelector('#phoneForm #phone');
      await exercise(p, url, binding, shot);
      console.log('PASS', binding ? '手机号绑定' : '短信登录', '换号、倒计时、迟到响应、验证失败与重试');
    } finally {
      await p.close();
    }
  }
}
