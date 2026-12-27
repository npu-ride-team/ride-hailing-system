import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'vite';
import { createPinia, setActivePinia } from 'pinia';
import { fileURLToPath } from 'node:url';

const flush = () => new Promise((resolve) => setImmediate(resolve));
const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));

test('司机取消订单和到达目的地的二次确认', async (t) => {
  const vite = await createServer({
    root: path('../'),
    mode: 'trip-demo',
    configFile: false,
    envFile: false,
    resolve: {
      alias: {
        '@rh/api': path('../../packages/api/src/index.ts'),
        '@rh/ui-mobile': path('../../packages/ui-mobile/src/toast.ts'),
      },
    },
    plugins: [
      {
        name: 'test-location',
        enforce: 'pre',
        resolveId(id) {
          if (id === '@rh/map') return '\0test-location';
        },
        load(id) {
          if (id === '\0test-location')
            return 'export const locate = async () => ({ok:true,lng:108.94,lat:34.34,accuracy:5,timestamp:Date.now()})';
        },
      },
    ],
    server: { middlewareMode: true, hmr: false, ws: false, watch: null },
    optimizeDeps: { noDiscovery: true },
    logLevel: 'error',
  });
  t.after(() => vite.close());
  const storage = new Map();
  globalThis.sessionStorage = {
    getItem: (name) => storage.get(name) ?? null,
    setItem: (name, value) => storage.set(name, value),
    removeItem: (name) => storage.delete(name),
  };
  globalThis.location = { hostname: '127.0.0.1' };
  let nextPoint;
  let promptReply = null;
  let confirmReply = false;
  const promptMessages = [];
  const confirmMessages = [];
  globalThis.window = {
    setTimeout(fn) {
      nextPoint = fn;
      return 1;
    },
    clearTimeout() {
      nextPoint = undefined;
    },
    prompt(message) {
      promptMessages.push(message);
      return promptReply;
    },
    confirm(message) {
      confirmMessages.push(message);
      return confirmReply;
    },
  };
  setActivePinia(createPinia());
  const { useWorkbench } = await vite.ssrLoadModule('/src/stores/workbench.ts');
  const { http } = await vite.ssrLoadModule('@rh/api');
  const store = useWorkbench();
  let order = { orderId: '70', status: 3, version: 7 };
  const uploads = [];
  const orderWrites = [];
  const cancelWrites = [];
  const writes = [];
  http.defaults.adapter = async (config) => {
    const reply = (data) => ({ data: { code: '0', data }, config, status: 200 });
    switch (config.url) {
      case '/api/work-status':
        return reply({ workStatus: order.status === 5 ? 'BUSY' : 'ONLINE', version: 1 });
      case '/api/order/current':
        return reply(order);
      case '/api/order/background':
        return reply([]);
      case '/api/dispatch/tasks/current':
        return reply(null);
      case '/api/bill/statistics':
        return reply({});
      case '/api/driver/eligibility':
        return { data: { eligible: true }, config, status: 200 };
      case '/api/point/upload':
        uploads.push(JSON.parse(config.data));
        writes.push('upload');
        return reply({ accepted: true });
      case '/api/order': {
        const body = JSON.parse(config.data);
        orderWrites.push(body);
        writes.push('order');
        if (body.action === 'ARRIVE_DEST') order = { ...order, status: 6, version: order.version + 1 };
        return reply({ status: order.status, version: order.version });
      }
      case '/api/orders/70/cancel':
        cancelWrites.push(JSON.parse(config.data));
        writes.push('cancel');
        return reply({});
      default:
        throw Error('未知请求 ' + config.url);
    }
  };

  await t.test('已出发接驾时原因必填，原生确认拒绝后不发取消请求', async () => {
    await store.refresh();
    await flush();
    promptReply = null;
    await store.cancelCurrent();
    assert.equal(promptMessages.length, 1);
    assert.equal(confirmMessages.length, 0);
    assert.equal(cancelWrites.length, 0);
    promptReply = '   ';
    await store.cancelCurrent();
    assert.equal(confirmMessages.length, 0);
    assert.equal(cancelWrites.length, 0);
    promptReply = '  乘客临时有急事  ';
    confirmReply = false;
    await store.cancelCurrent();
    assert.match(promptMessages.at(-1), /确认取消订单 #70/);
    assert.match(confirmMessages[0], /#70/);
    assert.match(confirmMessages[0], /取消后无法恢复/);
    assert.equal(writes.length, 0);
    assert.equal(store.actionPending, false);
    assert.equal(store.order.orderId, '70');
  });

  await t.test('确认取消后只提交一次，携带原始版本与原因', async () => {
    promptMessages.length = 0;
    confirmMessages.length = 0;
    writes.length = 0;
    promptReply = '  乘客临时有急事  ';
    confirmReply = true;
    await Promise.all([store.cancelCurrent(), store.cancelCurrent()]);
    assert.equal(confirmMessages.length, 1);
    assert.equal(cancelWrites.length, 1);
    assert.equal(cancelWrites[0].reason, '乘客临时有急事');
    assert.equal(cancelWrites[0].expectedVersion, 7);
    assert.equal(writes.join(','), 'cancel');
    assert.equal(store.actionPending, false);
  });

  await t.test('到达目的地确认拒绝时不定位不上报，确认后先报定位再带原版本送达', async () => {
    order = {
      orderId: '70',
      status: 5,
      version: 11,
      originLng: 108.94,
      originLat: 34.34,
      destLng: 108.96,
      destLat: 34.37,
    };
    await store.refresh();
    await flush();
    assert.equal(store.primaryAction.action, 'ARRIVE_DEST');
    confirmMessages.length = 0;
    writes.length = 0;
    confirmReply = false;
    await store.performAction('ARRIVE_DEST');
    assert.match(confirmMessages[0], /确认已到达目的地/);
    assert.match(confirmMessages[0], /#70/);
    assert.match(confirmMessages[0], /待结算/);
    assert.equal(writes.length, 0);
    assert.equal(uploads.length, 0);
    assert.equal(orderWrites.length, 0);
    assert.equal(store.actionPending, false);
    assert.equal(store.order.status, 5);

    confirmMessages.length = 0;
    writes.length = 0;
    confirmReply = true;
    await store.performAction('ARRIVE_DEST');
    await flush();
    assert.equal(confirmMessages.length, 1);
    assert.equal(writes.join(','), 'upload,order');
    assert.equal(uploads[0].orderId, '70');
    assert.equal(orderWrites[0].orderId, '70');
    assert.equal(orderWrites[0].action, 'ARRIVE_DEST');
    assert.equal(orderWrites[0].expectedVersion, 11);
    assert.equal(store.order.status, 6);
    assert.equal(store.actionPending, false);
  });
});
