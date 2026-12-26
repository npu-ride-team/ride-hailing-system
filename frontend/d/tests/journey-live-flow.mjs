import assert from 'node:assert/strict';

const orderId = 78241;
const driver = 9201;
const base = '/api/journeys/' + orderId;
const meter = '/api/orders/' + orderId + '/meter';
const stamp = '2026-12-01T10:00:00+08:00';
const fail = (route, status = 503) => route.fulfill({ status, json: { message: '暂时无法读取，请稍后重试' } });

function details(passenger) {
  return {
    order: {
      id: orderId,
      passenger_id: passenger,
      driver_id: driver,
      status: 'IN_PROGRESS',
      quote_id: 'test-quote',
      city: '西安',
      origin_name: '钟楼',
      destination_name: '大雁塔',
      created_at: stamp,
      amount: 18.5,
      version: 5,
    },
    parties: [
      { id: passenger, role: 'PASSENGER', display_name: '小秦' },
      { id: driver, role: 'DRIVER', display_name: '测试司机', plate_no: '陕A63082', vehicle_type: 'ECONOMY' },
    ],
    events: [
      {
        action: 'start',
        actor_role: 'DRIVER',
        previous_state: 'ARRIVED',
        current_state: 'IN_PROGRESS',
        created_at: stamp,
      },
    ],
    canChat: true,
    canCancel: false,
    reviews: [],
    driverReviews: [],
    cases: [],
    cancellation: [],
  };
}

async function screenshots(p, shot) {
  for (const width of [1280, 390, 320]) {
    await p.setViewportSize({ width, height: 844 });
    // 等待助手在浮窗与移动端导航之间切换，再检查整个页面的实际宽度。
    await p.clock.runFor(250);
    await p.waitForFunction(
      (w) => innerWidth === w && document.getElementById('tang-xiaotian')?.hasAttribute('docked') === w <= 740,
      width,
      { polling: 50 },
    );
    const panels = p.locator('#meter, #chatPanel, #conversation, #conversation .message .prose');
    assert.ok(
      await panels.evaluateAll((nodes) => nodes.every((node) => node.scrollWidth <= node.clientWidth)),
      '计费或长消息横向溢出，页面宽度 ' + width,
    );
    await shot(p, 'journey-live-' + width);
  }
}

export async function verifyJourneyLiveFlow({ page, url, register, shot }) {
  const p = await page(url);
  const firstChat = Promise.withResolvers();
  const slowMeter = Promise.withResolvers();
  const slowSend = Promise.withResolvers();
  const rows = [];
  const add = (content, sender = driver) => rows.push({ id: rows.length + 1, sender, content, created_at: stamp });
  const reads = [];
  const writes = [];
  let meterReads = 0;
  let chatFailure = false;
  let endedAt = null;
  const visible = (selector, hasText) => p.locator(selector, { hasText }).waitFor();
  const tick = () => p.clock.runFor(5100);
  try {
    await p.route('**/*', (route) =>
      new URL(route.request().url()).origin === url ? route.fallback() : route.abort(),
    );
    await p.goto(url + '/login.html?next=account');
    await register(p, 'journey_rider');
    const user = await p.evaluate(() => ui.api('/auth/me'));
    assert.equal(user.role, 'PASSENGER');

    // 只推进浏览器的时钟，让故障和重试精确跨越轮询边界。
    await p.clock.install();
    await p.clock.pauseAt(new Date(Date.now() + 10000));
    const trip = details(user.id);
    trip.order.status = 'ARRIVED';
    trip.canCancel = true;
    let checks = 0;
    await p.route(url + '/api/pricing/vehicles', (route) => fail(route));
    await p.route(url + base, (route) => route.fulfill({ json: trip }));
    await p.route(url + '/api/orders/' + orderId, (route) =>
      route.fulfill({ json: { ...trip.order, status: ++checks === 1 ? 'ARRIVED' : 'IN_PROGRESS' } }),
    );
    await p.route(url + meter, async (route) => {
      const n = ++meterReads;
      if (n === 3) {
        await slowMeter.promise;
        return fail(route, 403);
      }
      if (n === 5) return fail(route);
      const amount = endedAt ? 16.8 : n === 1 ? 12.34 : n === 2 ? 13.67 : 15.2;
      return route.fulfill({ json: { startedAt: stamp, endedAt, amount, distanceKm: 3.6, durationMinutes: 8 } });
    });
    await p.route(
      (u) => u.origin === url && u.pathname === base + '/chat',
      async (route) => {
        const request = route.request();
        if (request.method() === 'POST') {
          writes.push(request.postDataJSON().content);
          if (writes.length > 1) return fail(route);
          await slowSend.promise;
          add(writes[0], user.id);
          return route.fulfill({ json: { sent: true } });
        }
        const after = Number(new URL(request.url()).searchParams.get('after'));
        reads.push(after);
        if (reads.length === 1) {
          await firstChat.promise;
          return fail(route);
        }
        if (chatFailure) return fail(route);
        return route.fulfill({ json: rows.filter((row) => row.id > after) });
      },
    );

    // 首次聊天挂起时，计费必须已经完成两次读取。
    await p.goto(url + '/journey.html?id=' + orderId);
    await visible('#title', '已到上车点');
    await visible('#links', '上车前免费取消');
    await p.locator('#meter[aria-busy=false]').waitFor({ state: 'attached' });
    assert.equal(meterReads, 0);
    await tick();
    await visible('#meterReading', '12.34');
    await visible('#links', '查看订单');
    assert.match(await p.locator('#summary pre').textContent(), /行程中/);
    await tick();
    await visible('#meterReading', '13.67');
    assert.deepEqual(reads, [0]);
    firstChat.resolve();
    await visible('#chatStatus', '消息加载失败');
    await p.click('#chatRetry');
    await visible('#chatEmpty', '暂无消息');
    assert.deepEqual(reads, [0, 0]);

    // 反向挂起计费。新消息不能中断用户阅读旧消息。
    for (const text of ['您好', '我在东门', '请走右侧通道', '好的', '请注意来车', '入口编号 ' + 'XA36'.repeat(45)])
      add(text);
    await tick();
    await visible('#conversation .message .prose', '入口编号');
    const log = p.locator('#conversation');
    await log.evaluate((node) => (node.scrollTop = 0));
    add('前方还有一个路口');
    await tick();
    await visible('#conversation .message .prose', '前方还有一个路口');
    await visible('#chatLatest');
    assert.equal(await log.evaluate((node) => node.scrollTop), 0);
    await p.click('#chatLatest');
    await p.locator('#chatLatest').waitFor({ state: 'hidden' });
    assert.equal(meterReads, 3);
    slowMeter.resolve();
    await visible('#meterRetry');
    await visible('#meterStatus', '已暂停自动更新');
    assert.equal(await p.locator('#meterReading').textContent(), '', '无权读取时应清除上次读数');
    await visible('#chatPanel');
    add('请系好安全带');
    await tick();
    await visible('#conversation .message .prose', '请系好安全带');
    assert.equal(meterReads, 3, '计费无权限后应暂停自动读取');

    const input = p.locator('#chat input[name=content]');
    const send = p.locator('#chat button[type=submit]');
    const sent = '已经系好，谢谢';
    const draft = '麻烦在南门停车';
    await input.fill(sent);
    await Promise.all([
      p.waitForRequest((r) => r.method() === 'POST' && new URL(r.url()).pathname === base + '/chat'),
      send.click(),
    ]);
    assert.ok(await send.isDisabled());
    await input.fill(draft);
    await p.locator('#chatPanel #chat').evaluate((form) => form.requestSubmit());
    chatFailure = true;
    slowSend.resolve();
    await visible('#sendStatus', '消息已发送');
    await visible('#chatStatus', '消息加载失败');
    assert.equal(await input.inputValue(), draft);
    assert.equal(await log.locator('.message').count(), rows.length - 1);
    assert.deepEqual(writes, [sent]);
    chatFailure = false;
    await p.click('#chatRetry');
    await visible('#conversation .message.mine .prose', sent);
    assert.deepEqual(reads.slice(-2), [rows.length - 1, rows.length - 1]);
    assert.equal(await log.locator('.message').count(), rows.length);
    assert.deepEqual(writes, [sent], '补读失败后只能重读，不应再次发送');

    await send.click();
    await visible('#sendStatus', '发送结果尚未确认');
    assert.equal(await input.inputValue(), draft);
    assert.ok(await send.isEnabled());
    await p.click('#meterRetry');
    await visible('#meterReading', '15.20');
    await tick();
    await visible('#meterStatus', '上次成功读取');
    await visible('#meterReading', '15.20');
    await screenshots(p, shot);

    await p.fill('#report textarea', '途中遇到车辆故障');
    p.once('dialog', (dialog) => dialog.dismiss());
    await p.click('#refresh');
    assert.equal(await input.inputValue(), draft);
    endedAt = '2026-12-01T10:08:00+08:00';
    await tick();
    await visible('#meter', '计费已结束');
    await visible('#meterReading', '16.80');
    await visible('#chatClosed', '行程联系已关闭');
    await p.locator('#chatPanel').waitFor({ state: 'hidden' });
    assert.equal(await p.locator('#workspace').getAttribute('data-status'), 'FINISHED');
    assert.equal(await input.inputValue(), '');
    assert.equal(await log.locator('.message').count(), 0);
    assert.equal(checks, 2);
    assert.equal(await p.locator('#summary details, #report option[value=INCIDENT]').count(), 0);
    assert.equal(await p.locator('#report select').inputValue(), '');
    assert.equal(await p.locator('#report textarea').inputValue(), '途中遇到车辆故障');
    // 等待结束那一轮中已派发的并发请求抵达，之后不允许新请求。
    const flush = () => p.evaluate(() => fetch('/api/ui/manifest').then((r) => r.json()));
    await flush();
    const stopped = [meterReads, reads.length];
    await p.clock.runFor(11000);
    await flush();
    assert.deepEqual([meterReads, reads.length], stopped, '结束后不应再轮询计费或消息');
    assert.deepEqual(writes, [sent, draft]);
    console.log('PASS 行程计费与联系独立刷新、原位重试、草稿保留及行程结束后停止轮询');
  } finally {
    firstChat.resolve();
    slowMeter.resolve();
    slowSend.resolve();
    await p.close();
  }
}
