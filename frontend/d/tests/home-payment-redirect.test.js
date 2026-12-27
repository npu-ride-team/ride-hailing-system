import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils';

const { http, toast } = vi.hoisted(() => ({
  http: { request: vi.fn(), get: vi.fn(), post: vi.fn(), delete: vi.fn() },
  toast: vi.fn(),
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
  useRouter: () => ({ replace: () => undefined }),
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

async function openHome(field) {
  const order = {
    id: 13,
    version: 2,
    status: 'PAYMENT_REQUESTED',
    amount: 16,
    bill_id: 'bill-13',
    payment_status: field === 'undefined' ? undefined : field,
    origin_name: '测试起点',
    destination_name: '测试终点',
  };
  http.request.mockImplementation(async ({ url }) => {
    if (url === '/api/auth/me') return { data: { id: 7, username: 'testPassenger', role: 'PASSENGER' } };
    if (url === '/api/orders?open=true') return { data: [order] };
    if (url === '/api/pricing/cities')
      return {
        data: [{ code: 'XIAN', name: '西安', carType: ['ECONOMY'], lng: 108.94, lat: 34.34 }],
      };
    if (url === '/api/places' || url === '/api/travel/reservations') return { data: [] };
    if (url.startsWith('/api/travel/area')) return { data: [] };
    if (url === '/api/travel/13/pin') return { data: { pin: '' } };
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
    await openHome(field);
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
