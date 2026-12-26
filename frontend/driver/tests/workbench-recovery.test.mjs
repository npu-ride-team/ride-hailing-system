import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'vite';
import { createPinia, setActivePinia } from 'pinia';
import { fileURLToPath } from 'node:url';

const flush = () => new Promise((resolve) => setImmediate(resolve));
const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));

test('司机工作台恢复和定位来源切换', async (t) => {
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
  globalThis.window = {
    setTimeout(fn) {
      nextPoint = fn;
      return 1;
    },
    clearTimeout() {
      nextPoint = undefined;
    },
  };
  setActivePinia(createPinia());
  const { useWorkbench } = await vite.ssrLoadModule('/src/stores/workbench.ts');
  const { usePosition } = await vite.ssrLoadModule('/src/stores/position.ts');
  const { http } = await vite.ssrLoadModule('@rh/api');
  const store = useWorkbench();
  const position = usePosition();
  const order = { orderId: '70', status: 5, destLng: 108.96, destLat: 34.37 };
  const uploads = [];
  let onTrip = true,
    conflict = false,
    background = 'delay',
    release,
    taskReads = 0;
  http.defaults.adapter = async (config) => {
    const reply = (data) => ({ data: { code: '0', data }, config, status: 200 });
    switch (config.url) {
      case '/api/work-status':
        return reply({ workStatus: onTrip ? 'BUSY' : 'ONLINE' });
      case '/api/order/current':
        return reply(onTrip ? order : null);
      case '/api/order/background':
        if (background === 'delay')
          await new Promise((resolve) => {
            release = resolve;
          });
        if (background === 'fail') throw Error('收款服务暂不可用');
        return reply([{ orderId: '50', status: 6 }]);
      case '/api/dispatch/tasks/current':
        ++taskReads;
        throw Error('派单服务暂不可用');
      case '/api/bill/statistics':
        return reply({});
      case '/api/driver/eligibility':
        return { data: { eligible: true }, config, status: 200 };
      case '/api/personal/orders/70/simulation':
        return reply(null);
      case '/api/route':
        return reply({ polyline: [] });
      case '/api/point/upload':
        uploads.push(JSON.parse(config.data));
        return reply(conflict ? { accepted: false, reason: 'SOURCE_IN_USE' } : { accepted: true });
      default:
        throw Error('未知请求 ' + config.url);
    }
  };
  await t.test('收款查询延迟或失败都能恢复在途行程，重新加载账单后恢复收款入口', async () => {
    await store.refresh();
    await flush();
    assert.equal(store.phase, 'TRIP');
    assert.equal(store.primaryAction.action, 'ARRIVE_DEST');
    assert.equal(taskReads, 0);
    background = 'fail';
    release();
    await flush();
    assert.ok(store.backgroundError);
    assert.equal(store.lastError, null);
    assert.equal(store.order.orderId, '70');
    assert.equal(await position.report('70', () => !store.lastError), true);
    assert.equal(position.tracking, true);
    background = 'ok';
    await store.refreshBackground();
    assert.equal(store.backgroundError, '');
    assert.equal(store.pendingCount, 1);
  });
  await t.test('普通上报不抢占，模拟首点接管，冲突时停止并等待显式接管', async () => {
    assert.equal(uploads[0].source, 'DEVICE');
    assert.equal(uploads[0].takeover, false);
    await position.startSimulation(order);
    await nextPoint();
    assert.equal(uploads.at(-1).source, 'SIMULATION');
    assert.equal(uploads.at(-1).takeover, true);
    assert.equal(uploads.at(-1).reporterId, uploads[0].reporterId);
    conflict = true;
    await nextPoint();
    assert.equal(uploads.at(-1).takeover, false);
    assert.equal(position.simulation.stage, 'paused');
    assert.equal(position.sourceBusy, true);
    assert.match(position.issue, /另一窗口/);
    conflict = false;
    position.resumeSimulation(true);
    await nextPoint();
    assert.equal(uploads.at(-1).takeover, true);
    assert.equal(position.sourceBusy, false);
    position.reset();
    conflict = true;
    assert.equal(await position.report('70', () => true), false);
    assert.equal(position.tracking, false);
    assert.equal(position.sourceBusy, true);
    conflict = false;
    assert.equal(await position.report('70', () => true, false, undefined, true), true);
    assert.equal(uploads.at(-1).source, 'DEVICE');
    assert.equal(uploads.at(-1).takeover, true);
    assert.equal(position.tracking, true);
  });
  await t.test('空闲派单读取失败单独显示，保留司机工作状态', async () => {
    onTrip = false;
    await store.refresh();
    await flush();
    assert.equal(taskReads, 1);
    assert.equal(store.phase, 'IDLE');
    assert.ok(store.taskError);
    assert.equal(store.lastError, null);
  });
});
