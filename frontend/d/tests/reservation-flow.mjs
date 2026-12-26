import assert from 'node:assert/strict';
import { planRoute } from './unified-amap.mjs';

const path = '/api/travel/reservations';
const minute = 60000;

async function screenshots(p, shot, state, selector) {
  const original = p.viewportSize();
  for (const width of [1280, 390, 320]) {
    await p.setViewportSize({ width, height: 844 });
    await p.locator(selector).scrollIntoViewIfNeeded();
    await p.evaluate(() => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))));
    await p.waitForFunction(
      ({ width, selector }) => {
        if (innerWidth !== width || document.documentElement.scrollWidth > width) return false;
        const box = document.querySelector(selector)?.getBoundingClientRect();
        if (!box?.width || box.left < 0 || box.right > width) return false;
        const panels = document.querySelectorAll('.passenger .plan, #schedule-options, #reservation-panel');
        return [...panels].every((n) => n.scrollWidth <= n.clientWidth + 1);
      },
      { width, selector },
      { timeout: 5000 },
    );
    await shot(p, 'reservation-' + state + '-' + width);
  }
  await p.setViewportSize(original);
}

function verifyRows(rows, quoteId, due, state) {
  assert.ok(Array.isArray(rows), '隔离服务必须返回真实的预约列表');
  assert.equal(rows.length, 1, '隔离账号只能有一条预约记录');
  const [row] = rows;
  assert.equal(row.quote_id, quoteId);
  assert.equal(row.due_ms, due);
  assert.equal(row.state, state);
  assert.match(row.destination_name, /大雁塔/);
}

// 只替换隔离库写入成功后的回包。保留原始响应，分别与单笔核对和刷新后的列表比对。
async function intercept(p, url) {
  const writes = [];
  const checks = [];
  const dialogs = [];
  p.on('dialog', async (dialog) => {
    if (dialog.type() !== 'confirm') return dialog.dismiss();
    dialogs.push(dialog.message());
    await dialog.accept();
  });
  await p.route(
    (u) =>
      u.origin === url && (u.pathname === path || u.pathname.startsWith(path + '/') || u.pathname === '/api/order/add'),
    async (route) => {
      const request = route.request();
      const { pathname, searchParams } = new URL(request.url());
      if (request.method() === 'GET') {
        if (searchParams.has('quoteId')) checks.push(searchParams.getAll('quoteId'));
        return route.fallback();
      }
      const duplicate = writes.some((w) => w.pathname === pathname);
      const write = { pathname };
      writes.push(write);
      if (pathname === '/api/order/add' || duplicate)
        return route.fulfill({ status: 409, json: { message: '不允许即时发单或重复操作' } });
      const saved = await route.fetch({ timeout: 10000, maxRedirects: 0 }).catch(() => null);
      if (!saved) return route.fulfill({ status: 502, json: { message: '隔离预约接口未响应' } });
      if (!saved.ok()) return route.fulfill({ response: saved });
      write.rows = await saved.json();
      return route.fulfill({ status: 503, json: { message: '暂时无法确认预约结果' } });
    },
  );
  return { writes, checks, dialogs };
}

export async function verifyReservationFlow({ page, url, register, shot }) {
  assert.ok(process.argv.includes('--map-contract'), '预约回归使用本机隔离地图契约');
  const p = await page(url);
  try {
    await p.route('**/*', (route) =>
      new URL(route.request().url()).origin === url ? route.fallback() : route.abort(),
    );
    const { writes, checks, dialogs } = await intercept(p, url);
    // 与三端回归相同，仅提供不可作为上车点的模拟粗定位，行程两端由搜索选择。
    await p.context().setGeolocation({ longitude: 87.61, latitude: 43.82, accuracy: 500000 });
    await p.context().grantPermissions(['geolocation'], { origin: url });
    await p.goto(url + '/login.html?next=account');
    await register(p, 'reservation_rider');
    await p.goto(url + '/passenger/');
    await p.locator('#fare-vehicle:enabled').waitFor();
    const { quote } = await planRoute(p, shot);
    const { quoteId } = quote;
    assert.ok(quoteId);
    const cancelPath = path + '/' + encodeURIComponent(quoteId) + '/cancel';
    const check = p.locator('#check-reservation');
    const panel = p.locator('#reservation-panel');
    const book = p.locator('#book-trip');
    const cancel = p.locator('#cancel-reservation');

    await p.click('#schedule-options summary');
    const time = p.locator('#reservation-time');
    const shortcut = p.locator('#schedule-options').getByRole('button', { name: '10 分钟后', exact: true });
    await time.fill('2021-01-01T10:00');
    await p.locator('#schedule-error', { hasText: '1 分钟' }).waitFor();
    assert.ok(await book.isDisabled());
    await p.getByRole('button', { name: '改为立即叫车' }).click();
    await p.locator('#book-trip:enabled', { hasText: '确认叫车' }).waitFor();
    assert.equal(writes.length, 0);
    await p.click('#schedule-options summary');
    await shortcut.click();
    const due = Date.parse((await time.inputValue()) + '+08:00');
    const delay = due - Date.now();
    assert.ok(delay > 8 * minute && delay <= 11 * minute, '预约时间应为北京时间约 10 分钟后');
    await screenshots(p, shot, 'time', '#schedule-options');

    async function save(control, pathname, state, count) {
      const [failed] = await Promise.all([
        p.waitForResponse((r) => r.request().method() === 'POST' && new URL(r.url()).pathname === pathname),
        control.click(),
      ]);
      assert.equal(failed.status(), 503, '预约写入成功后应模拟回包失联');
      assert.equal(dialogs.length, count, '预约与撤销都应先确认');
      assert.equal(writes.length, count);
      verifyRows(writes.at(-1).rows, quoteId, due, state);
      if (state === 'PENDING') {
        assert.equal(failed.request().postDataJSON().quoteId, quoteId);
        assert.equal(new URL(failed.url()).searchParams.get('due'), String(due));
      }
      await check.waitFor();
      assert.match(await check.textContent(), /核对.*结果/);
      assert.equal(
        await p.locator('#book-trip:visible:enabled, #cancel-reservation:visible:enabled').count(),
        0,
        '结果未确认时不能再次预约、立即叫车或撤销',
      );
      assert.equal(checks.length, count - 1);
      await shot(p, 'reservation-check-' + count);
      const [response] = await Promise.all([
        p.waitForResponse((r) => {
          const u = new URL(r.url());
          return r.request().method() === 'GET' && u.pathname === path && u.searchParams.get('quoteId') === quoteId;
        }),
        check.click(),
      ]);
      assert.equal(response.status(), 200);
      verifyRows(await response.json(), quoteId, due, state);
      await check.waitFor({ state: 'hidden' });
      await panel.filter({ hasText: state === 'PENDING' ? '待发单' : '已取消' }).waitFor();
      assert.equal(writes.length, count, '核对结果只能读取预约');
      assert.equal(checks.length, count);
      assert.deepEqual(checks.at(-1), [quoteId]);
      assert.equal(await p.locator('#book-trip:visible:enabled').count(), 0, '预约报价不能直接复用来叫车');
    }

    await save(book, path, 'PENDING', 1);
    await p.locator('#cancel-reservation:enabled').waitFor();
    await screenshots(p, shot, 'pending', '#reservation-panel');
    await save(cancel, cancelPath, 'CANCELLED', 2);
    assert.ok(await cancel.isHidden());

    const [list] = await Promise.all([
      p.waitForResponse((r) => {
        const u = new URL(r.url());
        return r.request().method() === 'GET' && u.pathname === path && !u.searchParams.has('quoteId');
      }),
      p.reload(),
    ]);
    assert.equal(list.status(), 200);
    verifyRows(await list.json(), quoteId, due, 'CANCELLED');
    await panel.filter({ hasText: '已取消' }).waitFor();
    assert.ok(await cancel.isHidden());
    await screenshots(p, shot, 'cancelled', '#reservation-panel');
    assert.deepEqual(
      writes.map((write) => write.pathname),
      [path, cancelPath],
    );
    assert.deepEqual(checks, [[quoteId], [quoteId]]);
    console.log('PASS 北京时间预约、创建和撤销回包失联后单笔只读核对、刷新状态与防重复发单');
  } finally {
    await p.close();
  }
}
