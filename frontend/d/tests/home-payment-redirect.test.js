import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils';

const { http, toast, track } = vi.hoisted(() => ({
  http: { request: vi.fn(), get: vi.fn(), post: vi.fn(), delete: vi.fn() },
  toast: vi.fn(),
  track: vi.fn(),
}));
vi.mock('@rh/api', async (original) => ({ ...(await original()), http }));
vi.mock('@rh/ui-mobile', async (original) => ({ ...(await original()), toast }));
vi.mock('@rh/map', () => ({
  MapCanvas: () => null,
  locate: async () => ({ ok: false, reason: 'unavailable' }),
  amapConfigured: () => false,
}));
vi.mock('@rh/tokens', async (original) => ({ ...(await original()), displayStop: (value) => value ?? '' }));
vi.mock('vue-router', () => ({
  useRouter: () => ({ replace: track }),
  useRoute: () => ({ params: {} }),
}));

import HomePage from '../../passenger/src/views/HomePage.vue';

let wrapper;
let replace;

beforeEach(() => {
  vi.resetAllMocks();
  replace = vi.fn();
  vi.stubGlobal('location', { replace, reload: vi.fn(), origin: 'http://localhost', search: '', pathname: '/' });
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'setTimeout', 'clearTimeout'] });
  sessionStorage.setItem('ride.token', 'test-token');
});
afterEach(() => {
  if (wrapper) wrapper.unmount();
  wrapper = undefined;
  sessionStorage.clear();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

function bill(id, field = 'INIT') {
  return {
    id,
    version: 2,
    status: 'PAYMENT_REQUESTED',
    amount: 16,
    bill_id: 'bill-' + id,
    payment_status: field === 'undefined' ? undefined : field,
    origin_name: '测试起点',
    destination_name: '测试终点',
  };
}

async function openHome(orders) {
  http.request.mockImplementation(async ({ url }) => {
    if (url === '/api/auth/me') return { data: { id: 7, username: 'testPassenger', role: 'PASSENGER' } };
    if (url === '/api/orders?open=true') return { data: [...orders] };
    if (url === '/api/pricing/cities')
      return {
        data: [{ code: 'XIAN', name: '西安', carType: ['ECONOMY'], lng: 108.94, lat: 34.34 }],
      };
    if (url === '/api/places' || url === '/api/travel/reservations') return { data: [] };
    if (url.startsWith('/api/travel/area')) return { data: [] };
    if (url === '/api/travel/14/pin') return { data: { pin: '' } };
    if (url === '/api/orders/14') return { data: { id: 14, status: 'CANCELLED' } };
    throw Error('未预期的读取 ' + url);
  });
  wrapper = mount(HomePage, { global: { components: { RouterLink: RouterLinkStub } } });
  await flushPromises();
  await flushPromises();
  await flushPromises();
}

for (const [field, name, redirect] of [
  ['undefined', '未返回', true],
  ['INIT', 'INIT', true],
  ['FAILED', 'FAILED', true],
  ['PENDING', 'PENDING', false],
  ['UNKNOWN', 'UNKNOWN', false],
]) {
  test('首页待支付订单支付状态为' + name + (redirect ? '时自动跳转账单' : '时停留原页不自动跳转'), async () => {
    await openHome([bill(13, field)]);
    if (redirect) {
      expect(replace).toHaveBeenCalledOnce();
      expect(replace.mock.calls[0][0]).toBe('/finance.html?orderId=13');
      return;
    }
    expect(replace).not.toHaveBeenCalled();
    expect(wrapper.find('.ticket.row .pay-order').exists()).toBe(true);
    expect(wrapper.find('.ticket.row .pay-order').text()).toContain('查询结果');
  });
}

function trip(status) {
  return { ...bill(14), status, bill_id: null, payment_status: undefined };
}

test.each(['WAITING', 'ACCEPTED', 'PICKING_UP', 'IN_PROGRESS'])(
  '新订单处于%s时，旧账单仅保留手动入口',
  async (status) => {
    await openHome([trip(status), bill(13)]);
    expect(wrapper.get('#active-order').text()).toContain('#14');
    expect(wrapper.get('.pay-order').attributes('href')).toBe('/finance.html?orderId=13');
    expect(replace).not.toHaveBeenCalled();
    expect(track).not.toHaveBeenCalled();
  },
);

test('司机到达上车点时仅进入当前行程', async () => {
  await openHome([trip('ARRIVED'), bill(13)]);
  expect(track).toHaveBeenCalledExactlyOnceWith('/track/14');
  expect(replace).not.toHaveBeenCalled();
});

async function poll() {
  await vi.advanceTimersByTimeAsync(4000);
  await flushPromises();
}

test('轮询跨过结算和支付核对阶段时只跳转刚结束的订单一次', async () => {
  const orders = [bill(13), trip('IN_PROGRESS')];
  await openHome(orders);
  for (const next of [trip('FINISHED'), bill(14, 'UNKNOWN'), bill(14, 'PENDING')]) {
    orders[1] = next;
    await poll();
    expect(replace).not.toHaveBeenCalled();
  }
  orders[1] = bill(14, 'FAILED');
  await poll();
  await poll();
  expect(replace).toHaveBeenCalledExactlyOnceWith('/finance.html?orderId=14');
});

test('刷新时当前行程直接转待付，不读取上一轮的旧账单', async () => {
  const orders = [trip('IN_PROGRESS'), bill(13)];
  await openHome(orders);
  orders[0] = bill(14);
  window.dispatchEvent(new Event('focus'));
  await flushPromises();
  expect(replace).toHaveBeenCalledExactlyOnceWith('/finance.html?orderId=14');
});

test('行程取消后不跳到旧账单', async () => {
  const orders = [trip('WAITING'), bill(13)];
  await openHome(orders);
  orders.shift();
  await poll();
  expect(wrapper.find('#active-order').exists()).toBe(false);
  expect(replace).not.toHaveBeenCalled();
});

test('首次打开有多笔未结订单时保留选择，不代选账单', async () => {
  await openHome([bill(14), bill(13)]);
  expect(wrapper.findAll('.pay-order')).toHaveLength(2);
  expect(replace).not.toHaveBeenCalled();
});
