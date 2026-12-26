import test from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const base = 'travel/reservations';
const due = '2027-03-01T00:05';
const dueMs = Date.parse(due + ':00+08:00');
const booking = {
  quoteId: '39aa70c4-e215-4291-b537-f843ae2c7414',
  carType: 'ECONOMY',
  routeId: 'route-17',
  originAddress: '西安北站',
  destAddress: '钟楼',
  usePin: true,
};
const pending = {
  quote_id: booking.quoteId,
  due_ms: dueMs,
  origin_name: booking.originAddress,
  destination_name: booking.destAddress,
  city_code: 'XIAN',
  vehicle: booking.carType,
  route_id: booking.routeId,
  ceiling_amount: 25,
  use_pin: true,
  state: 'PENDING',
  order_id: null,
};
const cancelled = { ...pending, state: 'CANCELLED' };
const createPath = base + '?due=' + dueMs;
const cancelPath = base + '/' + booking.quoteId + '/cancel';
const checkPath = base + '?quoteId=' + booking.quoteId;
const flush = () => new Promise((resolve) => setImmediate(resolve));

test('乘客预约发单与结果核对', async (t) => {
  const vite = await createServer({
    root: fileURLToPath(new URL('../', import.meta.url)),
    configFile: false,
    envFile: false,
    resolve: { alias: { '@rh/api': fileURLToPath(new URL('../../packages/api/src/index.ts', import.meta.url)) } },
    server: { middlewareMode: true, hmr: false, ws: false, watch: null },
    optimizeDeps: { noDiscovery: true },
    logLevel: 'error',
  });
  t.after(() => vite.close());
  const { useReservations } = await vite.ssrLoadModule('/src/useReservations.ts');
  const { ApiError } = await vite.ssrLoadModule('@rh/api');
  const failure = () => new ApiError({ code: 'INTERNAL_ERROR', httpStatus: 503, message: '服务暂不可用' });

  // 固定在北京时间月底深夜，浏览器所在时区与发单时区不同。
  const tz = process.env.TZ;
  const originalConfirm = globalThis.confirm;
  t.after(() => {
    if (tz === undefined) delete process.env.TZ;
    else process.env.TZ = tz;
    if (originalConfirm === undefined) delete globalThis.confirm;
    else globalThis.confirm = originalConfirm;
  });
  process.env.TZ = 'UTC';
  t.mock.timers.enable({ apis: ['Date'], now: Date.parse('2027-02-28T23:45:30+08:00') });

  function setup(...responses) {
    const calls = [];
    const confirmations = [];
    const request = async (path, body) => {
      calls.push({ path, body });
      const next = responses.shift();
      if (next instanceof Error) throw next;
      assert.ok(next, '未预期的请求 ' + path);
      return next;
    };
    const flow = useReservations(request);
    flow.due.value = due;
    const confirm = (accepted) => {
      globalThis.confirm = (message) => {
        confirmations.push(message);
        return accepted;
      };
    };
    confirm(true);
    return { ...flow, calls, confirmations, confirm };
  }

  await t.test('非法日期、距发单不足一分钟或超过 24 小时都不能提交', async () => {
    const flow = setup();
    for (const value of ['无效时间', '2027-02-29T00:05', '2027-02-28T23:46', '2027-03-01T23:46']) {
      flow.due.value = value;
      await flow.createReservation(booking);
      assert.ok(flow.reservationError.value, value);
      assert.equal(flow.reservationBusy.value, false);
      assert.equal(flow.calls.length, 0, value);
    }
    assert.equal(flow.confirmations.length, 0);
  });

  await t.test('放弃创建或取消时不写入，所选时间与原有预约保留', async () => {
    const flow = setup([pending]);
    flow.confirm(false);
    await flow.createReservation(booking);
    assert.equal(flow.due.value, due);
    await flow.scheduleList();
    await flow.cancelReservation(booking.quoteId);
    assert.equal(flow.confirmations.length, 2);
    assert.deepEqual(flow.calls, [{ path: base, body: undefined }]);
    assert.deepEqual(flow.reservations.value, [pending]);
  });

  await t.test('按北京时间创建并取消，连续点击只确认和提交一次', async () => {
    const create = Promise.withResolvers();
    const cancel = Promise.withResolvers();
    const flow = setup(create.promise, cancel.promise);
    const send = flow.createReservation(booking);
    const duplicate = flow.createReservation(booking);
    await flush();
    assert.equal(flow.reservationBusy.value, true);
    assert.deepEqual(flow.calls, [{ path: createPath, body: booking }]);
    assert.equal(flow.confirmations.length, 1);
    create.resolve([pending]);
    await Promise.all([send, duplicate]);
    assert.equal(flow.due.value, '');
    assert.deepEqual(flow.reservations.value, [pending]);
    const first = flow.cancelReservation(booking.quoteId);
    const second = flow.cancelReservation(booking.quoteId);
    await flush();
    assert.equal(flow.reservationBusy.value, true);
    assert.equal(flow.confirmations.length, 2);
    assert.deepEqual(flow.calls.slice(1), [{ path: cancelPath, body: {} }]);
    cancel.resolve([cancelled]);
    await Promise.all([first, second]);
    assert.deepEqual(flow.reservations.value, [cancelled]);
    assert.equal(flow.reservationBusy.value, false);
    assert.equal(flow.calls.length, 2);
  });

  await t.test('查询失败保留上次列表，重新读取后清除错误', async () => {
    const flow = setup([pending], failure(), [cancelled]);
    await flow.scheduleList();
    await flow.scheduleList();
    assert.deepEqual(flow.reservations.value, [pending]);
    assert.ok(flow.reservationError.value);
    await flow.scheduleList();
    assert.deepEqual(flow.reservations.value, [cancelled]);
    assert.ok(!flow.reservationError.value);
    assert.deepEqual(flow.calls, Array(3).fill({ path: base, body: undefined }));
  });

  await t.test('列表刷新请求合并，迟到的旧列表不能恢复已取消的预约', async () => {
    const slow = Promise.withResolvers();
    const flow = setup([pending], slow.promise, [cancelled]);
    await flow.scheduleList();
    const first = flow.scheduleList();
    const second = flow.scheduleList();
    await flush();
    assert.equal(flow.calls.length, 2);
    await flow.cancelReservation(booking.quoteId);
    assert.deepEqual(flow.calls[2], { path: cancelPath, body: {} });
    assert.deepEqual(flow.reservations.value, [cancelled]);
    slow.resolve([pending]);
    await Promise.all([first, second]);
    assert.deepEqual(flow.reservations.value, [cancelled]);
  });

  for (const action of ['创建', '取消']) {
    await t.test(action + '返回 503 后暂停写入，核对失败可再次按报价编号只读查询', async () => {
      const cancel = action === '取消';
      const result = cancel ? cancelled : pending;
      const unrelated = { ...result, quote_id: 'other-quote' };
      const flow = setup(cancel ? [pending] : [], failure(), failure(), [unrelated], [result]);
      await flow.scheduleList();
      if (cancel) await flow.cancelReservation(booking.quoteId);
      else await flow.createReservation(booking);
      assert.ok(flow.reservationCheck.value);
      assert.equal(flow.reservationBusy.value, false);
      await flow.createReservation(booking);
      await flow.cancelReservation(booking.quoteId);
      assert.equal(flow.confirmations.length, 1);
      assert.equal(flow.calls.length, 2);
      assert.equal(flow.calls[1].path, cancel ? cancelPath : createPath);
      await flow.checkReservation();
      assert.ok(flow.reservationCheck.value);
      assert.deepEqual(flow.reservations.value, cancel ? [pending] : []);
      // 旧服务可能忽略 quoteId 参数，不能把其他预约当作本次操作的结果。
      await flow.checkReservation();
      assert.ok(flow.reservationCheck.value);
      assert.deepEqual(flow.reservations.value, cancel ? [pending] : []);
      await flow.checkReservation();
      assert.ok(!flow.reservationCheck.value);
      assert.deepEqual(flow.reservations.value, [result]);
      assert.deepEqual(flow.calls.slice(2), Array(3).fill({ path: checkPath, body: undefined }));
    });
  }

  await t.test('切换账号后旧列表无法覆盖新账号的预约', async () => {
    const old = Promise.withResolvers();
    const current = { ...pending, quote_id: 'new-quote' };
    const flow = setup([pending], old.promise, [current]);
    await flow.scheduleList();
    const late = flow.scheduleList();
    flow.resetReservations();
    assert.deepEqual(flow.reservations.value, []);
    assert.equal(flow.due.value, '');
    assert.ok(!flow.reservationError.value);
    assert.ok(!flow.reservationCheck.value);
    await flow.scheduleList();
    old.resolve([cancelled]);
    await late;
    assert.deepEqual(flow.reservations.value, [current]);
  });

  await t.test('创建没有成功回执且暂未查到记录时，只能核对或返回列表，不重放原请求', async () => {
    const flow = setup([], [], failure(), [pending]);
    await flow.createReservation(booking);
    assert.ok(flow.reservationCheck.value);
    await flow.scheduleList();
    await flow.checkReservation();
    assert.equal(flow.noMatch.value, true);
    assert.equal(flow.due.value, due);
    await flow.createReservation(booking);
    await flow.returnToReservations();
    assert.ok(flow.reservationCheck.value);
    await flow.returnToReservations();
    assert.equal(flow.noMatch.value, false);
    assert.equal(flow.due.value, '');
    assert.deepEqual(flow.reservations.value, [pending]);
    await flow.createReservation(booking);
    assert.deepEqual(
      flow.calls.map((call) => call.path),
      [createPath, checkPath, base, base],
    );
  });

  await t.test('取消与发单同时发生时按实际订单核对，不把冲突当成已取消', async () => {
    const sent = { ...pending, state: 'SENT', order_id: 108 };
    const conflict = new ApiError({ code: 'CONFLICT', httpStatus: 409, message: '预约已处理' });
    const flow = setup([pending], conflict, [sent]);
    await flow.scheduleList();
    await flow.cancelReservation(booking.quoteId);
    assert.ok(flow.reservationCheck.value);
    await flow.checkReservation();
    assert.deepEqual(flow.reservations.value, [sent]);
    assert.ok(!flow.reservationCheck.value);
    await flow.cancelReservation(booking.quoteId);
    assert.deepEqual(
      flow.calls.map((call) => call.path),
      [base, cancelPath, checkPath],
    );
  });

  await t.test('提交时间被拒绝后可以改时间，确认对话框停留过久也不能发出过期请求', async () => {
    const invalid = new ApiError({ code: 'INVALID', httpStatus: 400, message: '请选择有效发单时间' });
    const flow = setup(invalid);
    await flow.createReservation(booking);
    assert.equal(flow.reservationError.value, invalid.message);
    assert.equal(flow.due.value, due);
    assert.ok(!flow.reservationCheck.value);
    flow.due.value = '2027-02-28T23:47';
    globalThis.confirm = () => {
      t.mock.timers.tick(31000);
      return true;
    };
    try {
      await flow.createReservation(booking);
      assert.match(flow.reservationError.value, /1 分钟/);
      assert.equal(flow.calls.length, 1);
    } finally {
      t.mock.timers.setTime(Date.parse('2027-02-28T23:45:30+08:00'));
    }
  });

  await t.test('切换账号后旧写入迟到报错，不能锁定新账号或提前结束新请求', async () => {
    const old = Promise.withResolvers();
    const current = Promise.withResolvers();
    const flow = setup(old.promise, current.promise);
    const late = flow.createReservation(booking);
    flow.resetReservations();
    assert.equal(flow.reservationBusy.value, false);
    flow.due.value = due;
    const send = flow.createReservation({ ...booking, quoteId: 'new-quote' });
    assert.equal(flow.calls.length, 2);
    old.reject(failure());
    await late;
    assert.equal(flow.reservationBusy.value, true);
    assert.ok(!flow.reservationError.value);
    assert.ok(!flow.reservationCheck.value);
    assert.equal(flow.due.value, due);
    const row = { ...pending, quote_id: 'new-quote' };
    current.resolve([row]);
    await send;
    assert.equal(flow.reservationBusy.value, false);
    assert.deepEqual(flow.reservations.value, [row]);
  });
});
