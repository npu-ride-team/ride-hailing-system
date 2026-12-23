import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'vite';
import { createRenderer, ref } from 'vue';
import { fileURLToPath } from 'node:url';

// 只在内存内挂载组合函数。拦截 Axios，测试不会请求地图服务或写入联调库。
test('乘客登录、路线报价、确认叫车、恢复、取消及待付账单', async t => {
  const server = await createServer({
    root: fileURLToPath(new URL('../', import.meta.url)),
    configFile: false, envFile: false,
    resolve: { alias: { '@rh/api': fileURLToPath(new URL('../../packages/api/src/index.ts', import.meta.url)) } },
    server: { middlewareMode: true, hmr: false, watch: null },
    optimizeDeps: { noDiscovery: true }, logLevel: 'error',
  });
  t.after(() => server.close());
  const { useBooking, tripInput, historyUrl, canPay, paymentHint } = await server.ssrLoadModule('/src/useBooking.ts');
  const { useMapTrip } = await server.ssrLoadModule('/src/useMapTrip.ts');
  const { http } = await server.ssrLoadModule('@rh/api');
  const storage = new Map();
  globalThis.localStorage = { getItem: () => null, setItem() {} };
  globalThis.sessionStorage = {
    setItem: (key, value) => storage.set(key, value),
    removeItem: key => storage.delete(key),
    getItem: key => storage.get(key),
  };
  let expiryTimer;
  globalThis.window = {
    addEventListener() {}, removeEventListener() {}, setInterval() {}, clearInterval() {},
    setTimeout(fn) { expiryTimer = fn; return 1; }, clearTimeout() { expiryTimer = undefined; },
  };
  const places = [
    { name: '测试起点', address: '西门', lng: '108.912', lat: '34.28' },
    { name: '测试终点', address: '北门', lng: '108.931', lat: '34.29' },
  ];
  const plan = { provider: 'AMAP', routeId: 'planned', distanceMeters: 3520, durationSeconds: 520,
    polyline: [[108.912, 34.28], [108.93, 34.28], [108.931, 34.29]] };
  const route = ref({ ...plan, routeId: 'initial' });
  const origin = ref(places[0]);
  const destination = ref(places[1]);
  for (const invalid of [{ provider: 'MOCK' }, { provider: undefined }, { distanceMeters: 0 },
    { durationSeconds: NaN }, { polyline: [[0, 0]] }]) {
    assert.throws(() => tripInput({ ...plan, ...invalid }, origin.value, destination.value), /高德/);
  }
  const user = { username: 'testPassenger', role: 'PASSENGER' };
  const calls = [];
  const orders = [];
  const auth = [];
  let dispatchStatus = 'PUSHED';
  let dispatchRelease;
  let losePlanResponse = false;
  let failOpenOrders = false;
  const detailCalls = () => calls.filter(c => c.url.endsWith('/detail'));
  http.defaults.adapter = async config => {
    const body = config.data && JSON.parse(config.data);
    if (!['/api/auth/login', '/api/address/search', '/api/route'].includes(config.url))
      auth.push(config.headers.Authorization);
    calls.push({ url: config.url, method: config.method, body, key: config.headers.get('Idempotency-Key') });
    const reply = data => ({ data, status: 200, config });
    switch (config.url) {
      case '/api/address/search': return reply({ code: '0', data: places });
      case '/api/route': return reply({ code: '0', data: plan });
      case '/api/route/planned':
        if (losePlanResponse) {
          losePlanResponse = false;
          throw Error('路线读取超时');
        }
        return reply({ code: '0', data: plan });
      case '/api/auth/login': return reply({ user, token: 'test-session' });
      case '/api/auth/me': return reply(user);
      case '/api/auth/logout': return reply(null);
      case '/api/places': return reply([]);
      case '/api/orders?open=true':
        if (failOpenOrders) throw Error('订单列表读取失败');
        return reply(structuredClone(orders.filter(o=>!['PAID','CANCELLED'].includes(o.status))));
      case '/api/orders/15': return reply(structuredClone(orders.find(o=>o.id===15)));
      case '/api/pricing/cities': return reply([{ name: '西安', code: 'XIAN' }]);
      case '/api/pricing/rules?cityCode=XIAN': return reply([{ vehicle_type: 'ECONOMY' }]);
      case '/api/orders/12': return reply(structuredClone(orders[0]));
      case '/api/orders/12/redispatch': return reply({ ...orders[0], dispatchStatus: 'PUSHED' });
      case '/api/order/12/detail':
        if (dispatchStatus === 'ERROR') throw Error('网络暂时不可用');
        if (dispatchStatus === 'DELAY') await new Promise(resolve => { dispatchRelease = resolve; });
        return reply({ code: '0', data: { orderId: '12', dispatchStatus, routeId: 'planned' } });
      case '/api/orders/12/cancel?expectedVersion=0':
        orders[0].status = 'CANCELLED';
        return reply(null);
      case '/api/order/quote':
        return reply({ code: '0', data: {
          quoteId: body.routeId === 'planned' ? 'fare-first' : 'fare-map', routeId: body.routeId, amountFen: 2035, expiresAt: '2099-01-01T00:00:00Z',
        } });
      case '/api/order/add':
        if (body.routeId === 'planned') {
          orders.push({ id: 12, status: 'WAITING', version: 0, origin_lng: 108.912, origin_lat: 34.28 });
          return reply({ code: '0', data: { orderId: '12', dispatchStatus: 'NO_DRIVER' } });
        }
        orders.push({ id: 14, status: 'ACCEPTED', driver_id: 99, version: 2 });
        return reply({ code: '0', data: { orderId: '14' } });
      case '/api/orders/14': return reply(structuredClone(orders.at(-1)));
      case '/api/point/track/14':
        return reply({ code: '0', data: { orderId: '14', points: [{ lng: 108.94, lat: 34.26 }] } });
      case '/api/orders/14/cancel?expectedVersion=2':
        orders.at(-1).status = 'PICKING_UP';
        orders.at(-1).version = 3;
        throw Object.assign(Error('HTTP 409'), {
          response: { status: 409, data: { message: '订单已更新，请刷新后再确认', code: 'CONFLICT' } },
        });
      case '/api/orders/14/cancel?expectedVersion=3':
        orders.at(-1).status = 'CANCELLED';
        return reply(null);
      default: throw Error('未预期的接口 ' + config.url);
    }
  };
  const renderer = createRenderer({ createComment: () => ({}), insert() {}, remove() {} });
  await t.test('定位门槛、迟到响应、地址搜索、重复选点和交换后的过期清理', async () => {
    let map;
    let location;
    const app = renderer.createApp({ setup() {
      map = useMapTrip(async () => location);
      return () => null;
    } });
    app.mount({});
    const good = { ok: true, lng: 108.92, lat: 34.26, accuracy: 200, timestamp: Date.now() };
    for (const result of [
      { ok: false, reason: 'denied' }, { ...good, accuracy: 201 }, { ...good, accuracy: undefined },
      { ...good, timestamp: Date.now() - 61_000 }, { ...good, lng: NaN }, { ...good, lat: 93 },
    ]) {
      location = result;
      await map.relocate();
      assert.equal(map.hasOrigin.value, false);
      assert.ok(map.locationHint.value);
      assert.equal(map.routeInfo.value, null);
    }
    let complete;
    location = new Promise(resolve => { complete = resolve; });
    const delayed = map.relocate();
    await map.openSearch(true);
    map.keyword.value = '地铁站';
    await map.search('西安');
    map.pick(map.results.value[0]);
    complete(good);
    await delayed;
    assert.equal(map.origin.value.lng, places[0].lng);
    await map.openSearch(false);
    map.pick({ ...places[0], name: '地铁站另一个名称' });
    assert.match(map.searchHint.value, /不同/);
    assert.equal(map.destination.value, null);
    map.pick(places[1]);
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(map.routeInfo.value.routeId, 'planned');
    location = good;
    await map.relocate();
    assert.equal(map.origin.value.locatedAt, good.timestamp);
    map.swapStops();
    assert.equal(map.destination.value.locatedAt, good.timestamp);
    expiryTimer();
    await new Promise(resolve => setImmediate(resolve));
    assert.equal(map.destination.value, null);
    assert.equal(map.routeInfo.value, null);
    assert.match(map.locationHint.value, /过期/);
    map.resetMap();
    assert.equal(map.hasOrigin.value, false);
    app.unmount();
    calls.length = 0;
  });
  function mount() {
    let flow;
    const app = renderer.createApp({
      setup() {
        flow = useBooking(route, origin, destination);
        return () => null;
      },
    });
    app.mount({});
    t.after(() => app.unmount());
    return flow;
  }

  const page = mount();
  await page.refresh();
  assert.equal(calls.length, 0, '未登录时不查订单或派单');
  await page.login(user.username, 'test-password');
  assert.equal(page.canBook.value, true, page.error.value);
  assert.throws(() => tripInput(route.value, origin.value, origin.value), /不同/);
  const pending = page.estimate();
  route.value = plan;
  await pending;
  assert.equal(page.quote.value, null, '路线变更后丢弃旧报价');
  await page.estimate();
  assert.deepEqual(calls.at(-1).body, { cityCode: 'XIAN', carType: 'ECONOMY', routeId: 'planned' });
  await Promise.all([page.orderAction('book'), page.orderAction('book')]);
  assert.deepEqual(calls.filter(c => c.url === '/api/order/add').map(c => c.body), [{
    quoteId: 'fare-first', routeId: 'planned', carType: 'ECONOMY',
    originAddress: '测试起点 · 西门', destAddress: '测试终点 · 北门',
  }]);
  assert.deepEqual(page.waitingPlan.value, plan);
  assert.match(page.dispatchHint.value, /暂无可用司机/);
  await page.orderAction('redispatch');
  assert.match(page.dispatchHint.value, /已发送/);
  assert.equal(detailCalls().length, 0, '已取得最新派单结果时无需立即重复请求详情');

  losePlanResponse = true;
  const restored = mount();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(restored.current.value.id, 12);
  assert.equal(restored.waitingPlan.value, null);
  await restored.refresh();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(restored.waitingPlan.value, plan);
  assert.equal(restored.canBook.value, false);
  assert.match(restored.dispatchHint.value, /已发送/);
  assert.equal(detailCalls().length, 2);
  assert.equal(detailCalls()[0].method, 'get');
  dispatchStatus = 'REASSIGNING';
  await restored.refresh();
  assert.match(restored.dispatchHint.value, /正在重新匹配/);
  dispatchStatus = 'FAILED';
  await restored.refresh();
  assert.match(restored.dispatchHint.value, /尚未匹配/);
  dispatchStatus = 'ERROR';
  await restored.refresh();
  assert.match(restored.dispatchHint.value, /暂不可用/);
  assert.equal(restored.syncError.value, '', '派单详情暂不可用时保留订单操作');
  dispatchStatus = 'DELAY';
  const pendingDispatch = restored.refresh();
  await new Promise(resolve => setImmediate(resolve));
  await restored.orderAction('cancel');
  dispatchStatus = 'PUSHED';
  dispatchRelease();
  await pendingDispatch;
  assert.equal(restored.current.value, null);
  assert.equal(restored.dispatchHint.value, '', '取消后的迟到响应不可覆盖终态');
  assert.equal(restored.waitingPlan.value, null);
  assert.equal(calls.filter(c => c.url === '/api/route/planned').length, 2, '弱网恢复后复用已有路线，不再重复请求');
  const detailCount = detailCalls().length;
  orders.push({ id: 13, status: 'PAYMENT_REQUESTED', amount: 16 });
  await restored.refresh();
  assert.equal(restored.unpaid.value[0].id, 13);
  assert.equal(historyUrl(13), '/history.html?orderId=13#detail');
  assert.equal(canPay(restored.unpaid.value[0]), false, '无最终账单不显示支付');
  const bill = { ...orders.at(-1), bill_id: 'ready' };
  assert.equal(canPay(bill), true);
  assert.match(paymentHint({ ...bill, payment_status: 'UNKNOWN' }), /勿重复/);
  assert.equal(canPay({ ...bill, payment_status: 'SUCCESS' }), false);

  const beforeNextRide = calls.length;
  route.value = { provider: 'AMAP', routeId: 'map-route', distanceMeters: 6123, durationSeconds: 615,
    polyline: [[108.964343, 34.22], [108.94, 34.26]] };
  origin.value = { name: '大雁塔', lng: '108.96434287', lat: '34.22' };
  destination.value = { name: '钟楼', lng: '108.94', lat: '34.26' };
  assert.equal(restored.quote.value, null);
  await restored.estimate();
  assert.deepEqual(calls.at(-1).body, { routeId: 'map-route', cityCode: 'XIAN', carType: 'ECONOMY' });
  assert.equal(restored.quote.value.amount, 20.35);
  origin.value.locatedAt = Date.now() - 61_000;
  origin.value.accuracy = 12;
  await restored.orderAction('book');
  assert.equal(calls.slice(beforeNextRide).find(c => c.url === '/api/order/add'), undefined);
  assert.match(restored.error.value, /过期/);
  origin.value.locatedAt = Date.now();
  await Promise.all([restored.orderAction('book'), restored.orderAction('book')]);
  assert.equal(calls.slice(beforeNextRide).filter(c => c.url === '/api/order/add').length, 1);
  assert.deepEqual(calls.slice(beforeNextRide).find(c => c.url === '/api/order/add'), {
    url: '/api/order/add', method: 'post', key: 'book-fare-map',
    body: { quoteId: 'fare-map', routeId: 'map-route', carType: 'ECONOMY', originAddress: '大雁塔', destAddress: '钟楼' },
  });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(restored.current.value.status, 'ACCEPTED');
  assert.equal(restored.track.value.points.length, 1);
  await restored.orderAction('cancel');
  assert.equal(restored.current.value.status, 'PICKING_UP');
  assert.match(restored.error.value, /订单已更新/);
  failOpenOrders = true;
  await restored.orderAction('cancel');
  assert.match(restored.syncError.value, /订单同步失败/);
  failOpenOrders = false;
  assert.equal(restored.current.value, null);
  assert.equal(restored.track.value, null);
  assert.equal(restored.cancelledByOther.value, null);
  orders.push({ id: 15, status: 'WAITING', version: 1 });
  await restored.refresh();
  assert.match(restored.dispatchHint.value, /缺少上车点坐标/);
  orders.at(-1).status = 'CANCELLED';
  await restored.refresh();
  assert.equal(restored.cancelledByOther.value, 15);
  assert.equal(detailCalls().length, detailCount, '缺失坐标的订单、已接单和终态均不查询派单详情');
  await restored.logout();
  assert.equal(storage.size, 0);
  assert.equal(restored.unpaid.value.length, 0);
  assert.ok(auth.every(header => header === 'Bearer test-session'));
  user.role = 'DRIVER';
  await restored.login('driver', 'test-password');
  assert.equal(restored.passenger.value, null);
  assert.match(restored.error.value, /乘客账号/);
});

test('司机 SSE 在离线时暂停，忽略迟到的票据、回调和近期重复事件', async t => {
  const server = await createServer({
    root: fileURLToPath(new URL('../', import.meta.url)),
    configFile: false, envFile: false, optimizeDeps: { noDiscovery: true },
    server: { middlewareMode: true, hmr: false, watch: null }, logLevel: 'error',
  });
  t.after(() => server.close());
  const { SseClient, http } = await server.ssrLoadModule('/../packages/api/src/index.ts');
  const requests = [], streams = [], received = [];
  http.defaults.adapter = async config => new Promise(resolve => {
    requests.push(ticket => resolve({ data:{ code:'0', data:{ ticket, expiresIn:30 } }, status:200, config }));
  });
  const listeners = new EventTarget();
  const online = { onLine:true };
  const mock = {
    navigator: online,
    window: Object.assign(listeners, { setInterval, clearInterval, setTimeout, clearTimeout }),
    EventSource: class {
      constructor(url) { this.url = url; streams.push(this); }
      addEventListener() {}
      close() { this.closed = true; }
    },
  };
  for (const [name,value] of Object.entries(mock)) {
    const original = Object.getOwnPropertyDescriptor(globalThis,name);
    Object.defineProperty(globalThis,name,{ value, configurable:true });
    t.after(() => original ? Object.defineProperty(globalThis,name,original) : delete globalThis[name]);
  }
  const tick = () => new Promise(resolve => setImmediate(resolve));
  const client = new SseClient('', { onEvent:e=>received.push(e.id) });
  const toggle = connected => {
    online.onLine = connected;
    listeners.dispatchEvent(new Event(connected?'online':'offline'));
  };
  try {
    const pending=client.start();
    await tick();
    toggle(false);
    requests[0]('expired');
    await pending;
    assert.equal(streams.length,0);
    toggle(true);
    toggle(true);
    await tick();
    assert.equal(requests.length,2);
    requests[1]('first');
    await tick();
    await streams[0].onopen();
    toggle(false);
    assert.equal(streams[0].closed,true);
    toggle(true);
    await tick();
    requests[2]('next');
    await tick();
    await streams[1].onopen();
    streams[0].onerror();
    streams[0].onmessage({ type:'ORDER_PUSH', lastEventId:'old' });
    assert.equal(client.currentState,'open');
    for(let i=0; i<201; i++) streams[1].onmessage({ type:'ORDER_PUSH',lastEventId:String(i) });
    streams[1].onmessage({ type:'ORDER_PUSH',lastEventId:'200' });
    assert.equal(received.length,201);
    client.close();
    toggle(false);
    toggle(true);
    await tick();
    assert.equal(requests.length,3);
    assert.equal(client.currentState,'closed');
  } finally { client.close(); }
});
