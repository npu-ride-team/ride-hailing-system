import test from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createRenderer, ref } from 'vue';
import { createServer } from 'vite';

const flush = () => new Promise((resolve) => setImmediate(resolve));
const renderer = createRenderer({ createComment: () => ({}), insert() {}, remove() {} });

// 用手动定时器推进轮询。所有请求都由内存适配器接管。
test('乘客弱网状态恢复', async (t) => {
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
  const { useBooking } = await vite.ssrLoadModule('/src/useBooking.ts');
  const { useLiveFare } = await vite.ssrLoadModule('/src/useLiveFare.ts');
  const { http } = await vite.ssrLoadModule('@rh/api');
  globalThis.document = Object.assign(new EventTarget(), { hidden: false });
  globalThis.localStorage = { getItem: () => null };
  globalThis.sessionStorage = { getItem: () => 'test-token' };
  const timers = new Map();
  globalThis.window = Object.assign(new EventTarget(), {
    setInterval(callback, ms) {
      timers.set(ms, callback);
      return ms;
    },
    clearInterval(ms) {
      timers.delete(ms);
    },
  });
  const pending = [];
  let orderId = 14;
  http.defaults.adapter = (config) => {
    const data = {
      '/api/auth/me': { role: 'PASSENGER', id: 1 },
      '/api/orders?open=true': [{ id: orderId, status: 'IN_PROGRESS', driver_id: 7 }],
      '/api/places': [],
      '/api/pricing/cities': [{ code: 'XIAN', carTypes: ['ECONOMY'] }],
    }[config.url];
    const reply = (data) => ({ data, config, status: 200 });
    if (data) return Promise.resolve(reply(data));
    return new Promise((resolve) => pending.push({ url: config.url, reply: (data) => resolve(reply(data)) }));
  };

  await t.test('慢轨迹跨过多轮订单刷新仍然显示，换单后丢弃旧司机轨迹', async () => {
    let booking;
    const app = renderer.createApp({
      setup() {
        booking = useBooking(ref(null), ref({}), ref(null));
        return () => null;
      },
    });
    app.mount({});
    await flush();
    for (let i = 0; i < 3; ++i) {
      timers.get(4000)();
      await flush();
    }
    assert.deepEqual(
      pending.map((x) => x.url),
      ['/api/point/track/14'],
    );
    const track = (id) => ({ code: '0', data: { orderId: String(id), points: [{ seq: id }] } });
    pending.shift().reply(track(14));
    await flush();
    assert.equal(booking.track.value.points[0].seq, 14);
    await booking.refresh();
    orderId = 15;
    await booking.refresh();
    await flush();
    assert.equal(booking.track.value, null);
    assert.deepEqual(
      pending.map((x) => x.url),
      ['/api/point/track/14', '/api/point/track/15'],
    );
    pending.pop().reply(track(15));
    await flush();
    pending.pop().reply(track(14));
    await flush();
    assert.equal(booking.track.value.points[0].seq, 15);
    app.unmount();
    assert.equal(timers.size, 0);
  });

  await t.test('计费请求不重叠，旧行程和已卸载页面的迟到结果失效', async () => {
    const id = ref(31);
    let fare;
    const app = renderer.createApp({
      setup() {
        fare = useLiveFare(() => id.value);
        return () => null;
      },
    });
    app.mount({});
    timers.get(5000)();
    window.dispatchEvent(new Event('online'));
    await flush();
    assert.deepEqual(
      pending.map((x) => x.url),
      ['/api/orders/31/meter'],
    );
    id.value = 32;
    await flush();
    assert.equal(pending.at(-1).url, '/api/orders/32/meter');
    pending.pop().reply({ amount: 16 });
    await flush();
    pending.pop().reply({ amount: 12 });
    await flush();
    assert.equal(fare.reading.value.amount, 16);
    document.hidden = true;
    timers.get(5000)();
    assert.equal(pending.length, 0);
    document.hidden = false;
    document.dispatchEvent(new Event('visibilitychange'));
    await flush();
    app.unmount();
    pending.pop().reply({ amount: 20 });
    await flush();
    assert.equal(fare.reading.value.amount, 16);
    assert.equal(timers.size, 0);
  });
});
