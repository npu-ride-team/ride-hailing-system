import assert from 'node:assert/strict';

const path = '/api/inbox';
const stamp = '2026-12-01T10:00:00+08:00';
const unread = (rows) => rows.filter((row) => !row.read_at).length;

function messages() {
  return [
    [210, 12, 'TRIP', '行程联系', '请从东门上车，候车凭证编号 ' + 'XA36'.repeat(40)],
    [209, 123, 'WALLET', '支付成功', '相近订单已支付'],
    [208, null, 'NOTICE', '平台通知', '候车区有 12 个入口'],
    [207, 12, 'WALLET', '账单提醒', '本单账单已生成'],
    [206, 12, 'NOTICE', '客服回复', '工单 #88 已回复'],
    [205, 12, 'TRIP', '司机已到达', '司机正在上车点等候'],
    [204, 12, 'TRIP', '接驾中', '司机正在赶往上车点'],
    [203, 12, 'TRIP', '已接单', '司机已接单，请留意车辆信息'],
    [202, 51, 'TRIP', '行程结束', '上一单已结束'],
  ].map(([id, order_id, category, topic, content]) => ({ id, order_id, category, topic, content, created_at: stamp }));
}

async function mockInbox(p, url) {
  const rows = messages();
  const reads = [];
  const writes = [];
  const isInbox = (u) => u.origin === url && (u.pathname === path || u.pathname.startsWith(path + '/'));
  await p.route(isInbox, (route) => {
    const request = route.request();
    const { pathname, searchParams: params } = new URL(request.url());
    const orderId = params.get('orderId');
    const category = params.get('category');
    const q = params.get('q');
    const matches = (row) =>
      (!orderId || String(row.order_id) === orderId) &&
      (!category || category === 'ALL' || row.category === category) &&
      (!q || [row.topic, row.content, row.order_id].some((field) => String(field ?? '').includes(q)));
    if (request.method() === 'POST') {
      const id = Number(pathname.split('/').at(-2));
      const bulk = params.get('through') === 'true';
      const changed = rows.filter((row) => !row.read_at && (bulk ? row.id <= id && matches(row) : row.id === id));
      writes.push({ pathname, params, ids: changed.map((row) => row.id) });
      for (const row of changed) row.read_at = stamp;
      // 模拟已保存但回包失败，重试时只有读取列表才能确认实际状态。
      if (!bulk) return route.fulfill({ status: 503, json: { message: '服务暂时不可用' } });
      return route.fulfill({ json: { count: changed.length } });
    }
    const header = params.get('size') === '1';
    if (!header) reads.push(params);
    const size = header ? 1 : 3;
    const matched = rows.filter(matches);
    const page = matched.filter(
      (row) => row.id < Number(params.get('before') || Infinity) && (params.get('unread') !== 'true' || !row.read_at),
    );
    const result = {
      items: page.slice(0, size),
      more: page.length > size,
      unread: unread(rows),
      matchedUnread: unread(matched),
    };
    if (orderId) result.orderId = orderId;
    return route.fulfill({ json: result });
  });
  return { reads, writes };
}

function exact(params, category = 'ALL') {
  assert.deepEqual(params.getAll('orderId'), ['12']);
  assert.equal(params.has('q'), false);
  assert.equal(params.get('category') ?? 'ALL', category);
}

async function screenshots(p, shot) {
  for (const width of [1280, 390, 320]) {
    await p.setViewportSize({ width, height: 844 });
    await p.waitForFunction(
      (w) => innerWidth === w && document.getElementById('tang-xiaotian')?.hasAttribute('docked') === w <= 740,
      width,
    );
    // 助手移入导航后，窄屏布局可能还在过渡。持续溢出时必须在三秒内报错。
    await p.waitForFunction(() => document.documentElement.scrollWidth <= innerWidth, undefined, {
      timeout: 3000,
    });
    const overflow = await p
      .locator('html, #findMail, .mailbox, #tools, #mailScope, .mail-row, .mail-body, .mail-body p')
      .evaluateAll((nodes) =>
        nodes.filter((n) => n.scrollWidth > n.clientWidth).map((n) => n.id || n.className || n.tagName),
      );
    assert.deepEqual(overflow, [], '消息中心横向溢出，页面宽度 ' + width);
    await shot(p, 'inbox-order-' + width);
  }
}

export async function verifyInboxOrderFlow({ page, url, register, shot }) {
  const p = await page(url);
  try {
    await p.route('**/*', (route) =>
      new URL(route.request().url()).origin === url ? route.fallback() : route.abort(),
    );
    const { reads, writes } = await mockInbox(p, url);
    const mode = p.locator('#mailMode');
    const search = p.locator('#mailSearch');
    const letters = p.locator('#letters');
    const category = (name) => p.locator('#mailCategories [data-category=' + name + ']');
    const count = async (n) => assert.equal(await p.textContent('#mailCount'), String(n));
    // 页头独立查询 size=1，不计入搜索、翻页或已读后的补查。
    async function load(action) {
      await Promise.all([
        p.waitForResponse((response) => {
          const u = new URL(response.url());
          return u.pathname === path && u.searchParams.get('size') !== '1' && response.request().method() === 'GET';
        }),
        action(),
      ]);
      await p.locator('#letters[aria-busy=false]').waitFor({ state: 'attached' });
      return reads.at(-1);
    }
    await p.goto(url + '/login.html?next=account');
    await register(p, 'inbox_order_rider');
    await load(() => p.goto(url + '/inbox.html'));
    assert.equal(await mode.inputValue(), 'keyword');
    await search.fill('12');
    const keyword = await load(() => search.press('Enter'));
    assert.equal(keyword.get('q'), '12');
    assert.equal(keyword.has('orderId'), false);
    await count(8);
    assert.match(await letters.textContent(), /相近订单已支付/);
    assert.match(await letters.textContent(), /候车区有 12 个入口/);

    await load(() => category('TRIP').click());
    const shortcut = letters.locator('.mail-order-filter[data-order-id="12"]').first();
    exact(await load(() => shortcut.click()));
    assert.equal(await category('ALL').getAttribute('aria-pressed'), 'true');
    assert.equal(await mode.inputValue(), 'order');
    assert.equal(await search.inputValue(), '12');
    await count(6);
    assert.doesNotMatch(await letters.textContent(), /相近订单|候车区有/);
    assert.match(await letters.textContent(), /本单账单已生成/);

    const cleared = await load(() => p.click('#clearMailFilters'));
    assert.equal(cleared.has('orderId') || cleared.has('q'), false);
    assert.equal(await mode.inputValue(), 'keyword');
    assert.equal(await search.inputValue(), '');
    await count(9);
    await mode.selectOption('order');
    const before = reads.length;
    for (const value of ['12x', '0', '']) {
      await search.fill(value);
      await search.press('Enter');
      await p.locator('#mailValidation').waitFor();
      assert.ok(await p.isDisabled('#readAll'));
    }
    await p.evaluate(() => fetch('/api/ui/manifest').then((r) => r.json()));
    assert.equal(reads.length, before, '非法或空订单号不应扩大查询范围');
    assert.equal(writes.length, 0);
    await search.fill('12');
    exact(await load(() => search.press('Enter')));
    await p.locator('#mailValidation').waitFor({ state: 'hidden' });
    await screenshots(p, shot);

    exact(await load(() => category('TRIP').click()), 'TRIP');
    await count(4);
    const next = await load(() => p.click('#more'));
    exact(next, 'TRIP');
    assert.equal(next.get('before'), '204');
    assert.equal(await letters.locator('li.unread').count(), 4);
    await count(4);
    exact(await load(() => p.click('#readAll')), 'TRIP');
    assert.equal(writes.length, 1);
    assert.equal(writes[0].pathname, path + '/210/read');
    assert.equal(writes[0].params.get('through'), 'true');
    exact(writes[0].params, 'TRIP');
    assert.deepEqual(writes[0].ids, [210, 205, 204, 203]);
    await count(0);

    exact(await load(() => category('ALL').click()));
    await count(2);
    const bill = letters.locator('li').filter({ hasText: '本单账单已生成' });
    await bill.locator('.mail-check').click();
    await p.locator('#mailError').waitFor();
    assert.ok(await bill.locator('.mail-check').isDisabled());
    assert.equal(await letters.locator('.mail-check:enabled').count(), 0);
    assert.ok(await p.isDisabled('#readAll'));
    assert.equal(writes.length, 2);
    assert.equal(writes[1].pathname, path + '/207/read');
    assert.equal(writes[1].params.get('through'), 'false');
    exact(await load(() => p.click('#retryMail')));
    assert.equal(writes.length, 2, '重试不得再次提交已读');
    assert.ok(await p.isHidden('#mailError'));
    assert.ok(await bill.isVisible());
    assert.equal(await bill.locator('.mail-check').count(), 0);
    assert.equal(await letters.locator('.mail-check:enabled').count(), 1);
    await count(1);
    await load(() => p.click('#clearMailFilters'));
    await count(4);
    assert.equal(await letters.locator('li.unread').count(), 2);
    // 窄屏下输入框没有横向滚动条也可能截断提示，分别测量两种提示的实际字宽。
    for (const value of ['keyword', 'order']) {
      await mode.selectOption(value);
      const fits = await search.evaluate((input) => {
        const style = getComputedStyle(input, '::placeholder');
        const ctx = document.createElement('canvas').getContext('2d');
        ctx.font = style.fontSize + ' ' + style.fontFamily;
        return ctx.measureText(input.placeholder).width <= input.clientWidth;
      });
      assert.ok(fits, '320 像素下搜索提示被截断 ' + value);
      if (value === 'keyword') await shot(p, 'inbox-keyword-320');
    }
    console.log('PASS 消息完整订单号检索、按分类跨页标记、无效输入拦截及写入失败只读核对');
  } finally {
    await p.close();
  }
}
