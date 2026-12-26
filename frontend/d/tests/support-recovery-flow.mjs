import assert from 'node:assert/strict';

const tickets = '/api/tang/tickets';
const subject = '没有关联订单时，怎样查看之前的客服回复？';
const question = subject + ' 咨询参考编号 ' + 'XA36'.repeat(24);
const answer = '打开人工客服，在我的客服工单中选择原咨询即可查看。也可以从消息中心的客服回复进入。';
const desk = (p) => p.locator('#tang-xiaotian #desk');
const button = (p, name) => desk(p).getByRole('button', { name, exact: true });
const ticket = (p) => desk(p).locator('.ticket').filter({ hasText: subject });
const message = (p, text) => desk(p).locator('.msg').filter({ hasText: text });

async function request(p, method, path, action, status = 200) {
  const [response] = await Promise.all([
    p.waitForResponse((r) => r.request().method() === method && new URL(r.url()).pathname === path),
    action(),
  ]);
  assert.equal(response.status(), status, method + ' ' + path);
  return response;
}

async function openDesk(p) {
  await p.bringToFront();
  await p.locator('#appHeader #logout').waitFor();
  await p.locator('#tang-xiaotian #orb').click();
  // 等待助手取得当前账号和订单范围，避免以游客身份打开客服。
  await p.locator('#tang-xiaotian #scope').waitFor();
  await p.locator('#tang-xiaotian #human').click();
  await desk(p).waitFor();
}

async function screenshots(p, shot, name, marker) {
  const original = p.viewportSize();
  for (const width of [1280, 390, 320]) {
    await p.setViewportSize({ width, height: 844 });
    await p.waitForFunction(
      (w) => {
        const host = document.getElementById('tang-xiaotian');
        if (innerWidth !== w || host?.hasAttribute('docked') !== w <= 740) return false;
        const panel = host.shadowRoot.querySelector('#panel');
        const box = panel.getBoundingClientRect();
        return (
          document.documentElement.scrollWidth <= innerWidth &&
          box.width > 0 &&
          box.left >= 0 &&
          box.right <= innerWidth &&
          box.top >= 0 &&
          box.bottom <= innerHeight &&
          [panel, ...panel.querySelectorAll('#desk, .ticket, .msg')].every((n) => n.scrollWidth <= n.clientWidth + 1)
        );
      },
      width,
      { timeout: 5000 },
    );
    await marker.scrollIntoViewIfNeeded();
    await shot(p, name + '-' + width);
  }
  await p.setViewportSize(original);
}

function verifyClosed(thread) {
  assert.equal(thread.state, 'CLOSED');
  assert.deepEqual(
    thread.messages.map(({ sender, content }) => [sender, content]),
    [
      ['PASSENGER', question],
      ['ADMIN', answer],
    ],
    '结单后应只有一次咨询和一次客服回复',
  );
}

async function replyAndCheck(admin, url, id, shot) {
  const path = tickets + '/' + id;
  const methods = [];
  let submissions = 0;
  let saved;
  await admin.route(url + path, async (route) => {
    const method = route.request().method();
    methods.push(method);
    if (method === 'GET') return route.fallback();
    if (++submissions > 1) return route.fulfill({ status: 409, json: { message: '本次服务已结束' } });
    // 真正写入隔离库，只将浏览器收到的成功响应替换为故障。
    const response = await route.fetch({ timeout: 10000, maxRedirects: 0 }).catch(() => null);
    if (!response) return route.fulfill({ status: 502, json: { message: '隔离客服接口未响应' } });
    if (!response.ok()) return route.fulfill({ response });
    saved = await response.json();
    return route.fulfill({ status: 503, json: { message: '暂时无法确认发送结果' } });
  });
  await ticket(admin).click();
  await message(admin, question).waitFor();
  const input = desk(admin).locator('textarea');
  const finish = button(admin, '回复并结单');
  const check = button(admin, '核对结果');
  await input.fill(answer);
  admin.once('dialog', (dialog) => dialog.accept());
  const failed = await request(admin, 'POST', path, () => finish.click(), 503);
  assert.equal(failed.request().postDataJSON().close, true);
  assert.equal(saved?.id, id, '必须先由隔离服务确认结单，才能模拟回包失败');
  await check.waitFor();
  assert.equal(await input.inputValue(), answer);
  assert.ok(await finish.isDisabled());
  assert.ok(await button(admin, '发送消息').isDisabled());
  await screenshots(admin, shot, 'support-recovery', check);
  const before = methods.length;
  const result = await request(admin, 'GET', path, () => check.click());
  verifyClosed(await result.json());
  await message(admin, answer).waitFor();
  await desk(admin).getByText('已结束', { exact: true }).waitFor();
  assert.ok(await input.isHidden());
  assert.ok(await check.isHidden());
  assert.equal(await message(admin, answer).count(), 1);
  assert.deepEqual(methods.slice(before), ['GET'], '核对结果只能重新读取工单');
  assert.equal(submissions, 1);
}

async function checkCreation(rider, url, shot) {
  const text = '上一笔咨询已结束，怎样查阅历史记录？';
  const methods = [];
  await rider.route(url + tickets, async (route) => {
    const method = route.request().method();
    methods.push(method);
    if (method !== 'POST') return route.fallback();
    const response = await route.fetch({ maxRedirects: 0 });
    if (!response.ok()) return route.fulfill({ response });
    return route.fulfill({ status: 503, json: { message: '创建回执中断' } });
  });
  await button(rider, '返回工单').click();
  await ticket(rider).waitFor();
  await button(rider, '＋ 新建咨询').click();
  const input = desk(rider).locator('textarea');
  await input.fill(text);
  await request(rider, 'POST', tickets, () => button(rider, '确认提交').click(), 503);
  const check = button(rider, '核对结果');
  await check.waitFor();
  assert.ok(await button(rider, '确认提交').isDisabled());
  assert.equal(await input.inputValue(), text);
  const before = methods.length;
  const result = await request(rider, 'GET', tickets, () => check.click());
  assert.equal((await result.json()).filter((item) => item.subject === text).length, 1);
  await desk(rider).locator('.ticket').filter({ hasText: text }).waitFor();
  assert.deepEqual(methods.slice(before), ['GET']);
  await button(rider, '已送达，清除草稿').click();
  await desk(rider).locator('.ticket').nth(1).waitFor();
  await desk(rider).locator('[data-filter=WAITING]').click();
  assert.equal(await desk(rider).locator('.ticket').count(), 1);
  assert.ok((await desk(rider).locator('.ticket').innerText()).includes(text));
  assert.equal(methods.filter((method) => method === 'POST').length, 1);
  await shot(rider, 'support-waiting');
}

async function checkChangedOrder(p, url) {
  // 仅替换读取的订单样例。新建界面停在核对关联编号这一步，不提交虚构订单。
  const example = { id: '71', origin: '西安北站', destination: '钟楼', status: 'PAID' };
  const release = Promise.withResolvers();
  const detail = url + '/api/order-history/72';
  await p.route(url + '/api/order-history?limit=20', (route) => route.fulfill({ json: { items: [example] } }));
  await p.route(detail, async (route) => {
    await release.promise;
    return route.fulfill({ json: { order: { ...example, id: '72' } } });
  });
  await p.goto(url + '/inbox.html?orderId=71');
  const root = p.locator('#tang-xiaotian');
  await root.locator('#orb').click();
  await root.locator('#scope').filter({ hasText: '#71' }).waitFor();
  try {
    await Promise.all([p.waitForRequest(detail), p.evaluate(() => history.replaceState(null, '', '?orderId=72'))]);
    assert.ok(await root.locator('#human').isDisabled());
    await root.locator('#reset').click();
  } finally {
    release.resolve();
  }
  await root.locator('#human').click();
  await button(p, '＋ 新建咨询').click();
  await desk(p).getByText('关联订单 #72', { exact: true }).waitFor();
  assert.ok(!(await desk(p).innerText()).includes('#71'));
  console.log('PASS 切换订单期间重置对话后重新核对关联编号');
}

export async function verifySupportRecoveryFlow({ page, url, register, login, adminPassword, shot }) {
  const rider = await page(url);
  const admin = await page(url);
  try {
    for (const p of [rider, admin]) {
      await p.route('**/*', (route) =>
        new URL(route.request().url()).origin === url ? route.fallback() : route.abort(),
      );
    }
    const entry = url + '/login.html?next=inbox';
    await rider.goto(entry);
    await register(rider, 'support_rider');
    await openDesk(rider);
    await button(rider, '＋ 新建咨询').click();
    await desk(rider)
      .getByText(/未关联订单/)
      .waitFor();
    await desk(rider).locator('textarea').fill(question);
    const created = await request(rider, 'POST', tickets, () => button(rider, '确认提交').click());
    assert.equal(created.request().postDataJSON().orderId, null);
    const { id } = await created.json();
    assert.ok(Number.isSafeInteger(id) && id > 0);
    await message(rider, question).waitFor();
    await rider.locator('#tang-xiaotian #close').click();

    await admin.goto(entry);
    await login(admin, 'admin', adminPassword);
    await openDesk(admin);
    await replyAndCheck(admin, url, id, shot);

    await rider.bringToFront();
    await rider.reload();
    await openDesk(rider);
    await ticket(rider).click();
    await message(rider, answer).waitFor();
    const path = tickets + '/' + id;
    const rating = await request(rider, 'POST', path, () => button(rider, '5 星').click());
    assert.equal(rating.request().postDataJSON().rating, 5);
    const rated = desk(rider).getByText('服务评价 5 星', { exact: true });
    await rated.waitFor();
    await screenshots(rider, shot, 'support-rated', rated);

    // 从列表重新进入，确认评价和两条消息都由服务端返回。
    const list = await request(rider, 'GET', tickets, () => button(rider, '返回工单').click());
    const items = await list.json();
    assert.equal(items.length, 1);
    assert.equal(items[0].id, id);
    // 服务端启用 NON_NULL 时，无关联订单的工单省略 orderId。
    assert.equal(items[0].orderId ?? null, null);
    assert.equal(items[0].state, 'CLOSED');
    assert.equal(items[0].rating, 5);
    const view = await request(rider, 'GET', path, () => ticket(rider).click());
    const thread = await view.json();
    verifyClosed(thread);
    assert.equal(thread.rating, 5);
    await rated.waitFor();
    assert.equal(await button(rider, '5 星').count(), 0);
    await checkCreation(rider, url, shot);
    await checkChangedOrder(rider, url);
    console.log('PASS 无订单咨询、新建与结单回包失败后只读核对、单次写入、评价回查和状态筛选');
  } finally {
    await Promise.all([rider.close(), admin.close()]);
  }
}
