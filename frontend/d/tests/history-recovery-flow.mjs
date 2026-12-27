import assert from 'node:assert/strict';
import { answerDialog } from './ride-demo.mjs';

const path = '/api/order-history';
const id = '9816';
const previousId = '7312';
const cancel = '/api/orders/' + id + '/cancel';
const reason = '临时改签，乘车时间推迟，稍后重新叫车';
const createdAt = '2026-12-08T10:00:00+08:00';
const fail = (route) => route.fulfill({ status: 503, json: { message: '服务暂时不可用，请稍后重试。' } });

async function mockHistory(p, url, pending) {
  const searches = [];
  const details = [];
  const writes = [];
  const current = {
    id,
    createdAt,
    version: 0,
    status: 'WAITING',
    city: '西安',
    origin: '西安北站南广场网约车上车区，候车位编号 ' + 'XA36'.repeat(18),
    destination: '大雁塔北广场东侧停车区',
    passenger: '小秦',
    driver: null,
    serviceType: 'ECONOMY',
    distanceKm: 8.5,
    quoteAmount: 26.8,
    amount: 26.8,
  };
  const previous = {
    ...current,
    id: previousId,
    origin: '钟楼东侧',
    destination: '小寨地铁站',
    status: 'PAID',
    createdAt: '2026-12-07T09:00:00+08:00',
    driver: '测试司机',
    paidAmount: 26.8,
    paymentStatus: 'SUCCESS',
  };
  const events = [{ action: 'CREATE', createdAt }];
  let cancellation = null;
  let failedSearch = false;
  await p.route(
    (u) => u.origin === url && (u.pathname === path || u.pathname.startsWith(path + '/')),
    (route) => {
      const { pathname, searchParams } = new URL(route.request().url());
      if (pathname === path) {
        searches.push(Object.fromEntries(searchParams));
        const filter = searchParams.get('orderId');
        if (filter === id && !failedSearch) {
          failedSearch = true;
          return fail(route);
        }
        const items = [current, previous].filter((order) => !filter || order.id === filter);
        return route.fulfill({ json: { items, nextBeforeId: null } });
      }
      details.push(pathname);
      // 查询旧订单时故意返回另一个可取消订单，页面不能显示它或允许操作。
      return route.fulfill({ json: { order: current, events, cancellation, canCancel: !cancellation } });
    },
  );
  await p.route(
    (u) => u.origin === url && u.pathname.startsWith('/api/orders/'),
    async (route) => {
      const request = route.request();
      if (request.method() !== 'POST' || new URL(request.url()).pathname !== cancel) return route.abort();
      writes.push({ url: request.url(), ...request.postDataJSON() });
      if (writes.length === 1) {
        await pending.promise;
        // 首次取消没有生效。此时司机已接单，乘客仍可在核实新版本后取消。
        Object.assign(current, { status: 'ACCEPTED', version: 1, driver: '测试司机' });
        events.push({ action: 'accept', createdAt: '2026-12-08T10:01:00+08:00' });
        return fail(route);
      }
      cancellation = { actorRole: 'PASSENGER', priorStatus: current.status, reason: writes.at(-1).reason };
      Object.assign(current, { status: 'CANCELLED', version: 2 });
      events.push({ action: 'cancel', createdAt: '2026-12-08T10:02:00+08:00' });
      return route.fulfill({ json: { id: Number(id), status: current.status, version: current.version } });
    },
  );
  return { searches, details, writes };
}

async function screenshots(p, shot, detail) {
  const original = p.viewportSize();
  const name = detail ? 'history-cancel-' : 'history-search-';
  for (const width of [1280, 390, 320]) {
    await p.setViewportSize({ width, height: 844 });
    await p.waitForFunction(
      (w) =>
        innerWidth === w && !!document.querySelector('.history-tools [data-assistant-dock] #tang-xiaotian[docked]'),
      width,
    );
    if (detail) await p.locator('#historyCancelError').scrollIntoViewIfNeeded();
    // 导航和侧栏布局过渡期间可能短暂溢出。核对页面、列表和已打开的详情栏。
    await p.waitForFunction(
      () => {
        const panels = document.querySelectorAll(
          '#historyFilters, #historyList, #historyList section, #historyError, #historyDetail[open], #historyFacts',
        );
        return (
          document.documentElement.scrollWidth <= innerWidth &&
          [...panels].every((n) => n.scrollWidth <= n.clientWidth + 1)
        );
      },
      undefined,
      { timeout: 3000 },
    );
    await shot(p, name + width);
  }
  await p.setViewportSize(original);
}

export async function verifyHistoryRecoveryFlow({ page, url, register, shot }) {
  const p = await page(url);
  const pending = Promise.withResolvers();
  try {
    await p.route('**/*', (route) =>
      new URL(route.request().url()).origin === url ? route.fallback() : route.abort(),
    );
    const { searches, details, writes } = await mockHistory(p, url, pending);
    await p.goto(url + '/login.html?next=account');
    await register(p, 'history_rider');
    await p.goto(url + '/history.html');
    const row = (orderId) => p.locator('#historyList [data-order-id="' + orderId + '"]');
    const number = p.locator('#historyOrderId');
    const list = p.locator('#historyList');
    const facts = p.locator('#historyFacts');
    const confirm = p.locator('#confirmHistoryCancel');
    const input = p.locator('#historyReason');
    const cancelDialog = /^确认取消订单 #\d+？取消后无法恢复。$/;
    const flush = () => p.evaluate(() => fetch('/api/ui/manifest').then((r) => r.json()));
    await row(previousId).waitFor();
    await row(previousId).click();
    await p.locator('#detailStatus', { hasText: '订单编号不一致' }).waitFor();
    assert.equal(await facts.textContent(), '');
    assert.ok(await p.isHidden('#historyCancel'));
    await p.click('#historyDetail form[method=dialog] button');
    await p.locator('#historyDetail').waitFor({ state: 'hidden' });
    assert.ok(await row(previousId).isVisible());

    await number.fill(id);
    await p.fill('#historyFrom', '2026-12-01');
    await p.click('#historySearch');
    await p.locator('#historyError').waitFor();
    await p.locator('#historyRetry').waitFor();
    assert.equal(searches.at(-1).orderId, id);
    assert.equal(searches.at(-1).from, '2026-12-01');
    assert.ok(await row(previousId).isVisible());
    assert.match(await list.textContent(), /钟楼东侧/);
    assert.ok(await p.isHidden('#orderEmpty'));
    await screenshots(p, shot, false);
    await p.click('#historyRetry');
    await p.locator('#historyError').waitFor({ state: 'hidden' });
    await row(previousId).waitFor({ state: 'detached' });
    assert.equal(searches.length, 3);
    assert.deepEqual(searches[2], searches[1], '重试应采用失败查询的原条件');
    await number.fill('9816x');
    await p.click('#historyRefresh');
    await flush();
    assert.equal(searches.length, 3, '非法订单编号不应触发刷新请求');
    assert.ok(await row(id).isVisible());
    await number.fill(id);

    await row(id).click();
    await p.locator('#detailStatus', { hasText: '等待接单' }).waitFor();
    await p.click('#historyCancel summary');
    await input.fill(reason);
    await Promise.all([
      p.waitForRequest((request) => new URL(request.url()).pathname === cancel),
      answerDialog(p, cancelDialog, true),
      confirm.click(),
    ]);
    assert.ok(await confirm.isDisabled());
    const submit = () => p.locator('#historyCancelForm').evaluate((form) => form.requestSubmit());
    await submit();
    pending.resolve();
    await p.locator('#historyCancelError', { hasText: '刷新' }).waitFor();
    assert.ok(await confirm.isDisabled());
    assert.equal(await input.inputValue(), reason);
    await submit();
    await flush();
    assert.deepEqual(writes, [{ url: url + cancel, expectedVersion: 0, reason }]);
    await screenshots(p, shot, true);
    await p.click('#reloadDetail');
    await p.locator('#detailStatus', { hasText: '已接单' }).waitFor();
    assert.deepEqual(details, [path + '/' + previousId, path + '/' + id, path + '/' + id]);
    assert.equal(writes.length, 1, '刷新详情不得重发取消请求');
    assert.ok(await p.locator('#historyCancel[open]').isVisible());
    assert.equal(await input.inputValue(), reason);
    assert.ok(await confirm.isEnabled());
    await Promise.all([answerDialog(p, cancelDialog, true), confirm.click()]);
    await p.locator('#detailStatus', { hasText: '已取消' }).waitFor();
    await p.locator('#historyList [data-state=CANCELLED]', { hasText: '未收费' }).waitFor();
    assert.equal(writes.length, 2);
    assert.deepEqual(writes[1], { url: url + cancel, expectedVersion: 1, reason });
    assert.match(await facts.textContent(), /未收费/);
    assert.ok((await facts.textContent()).includes(reason));
    assert.ok(await p.isHidden('#historyCancel'));
    console.log('PASS 订单查询失败保留列表、错单拦截、取消失联后只读核对与新版本确认');
  } finally {
    pending.resolve();
    await p.close();
  }
}
