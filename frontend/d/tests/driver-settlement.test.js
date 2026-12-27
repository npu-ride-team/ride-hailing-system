import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { ApiError } from '@rh/api';
import DriverSettlement from '../../driver/src/features/c-workbench/DriverSettlement.vue';

const { get, post, refresh, toast } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  refresh: vi.fn(),
  toast: vi.fn(),
}));
vi.mock('@rh/api', async (original) => ({ ...(await original()), http: { get, post } }));
vi.mock('@rh/ui-mobile', () => ({ toast }));
vi.mock('../../driver/src/stores/workbench', () => ({ useWorkbench: () => ({ refreshBackground: refresh }) }));

const order = { orderId: '42', status: 6, version: 3, originAddress: '西安北站', destAddress: '钟楼' };
const base = '/api/orders/42';
const details = (changes = {}) => ({
  data: {
    id: 42,
    version: 3,
    status: 'FINISHED',
    quote_id: 'quote',
    bill_id: 'bill',
    amount: 28.5,
    actual_km: 10,
    actual_minutes: 12.5,
    ...changes,
  },
});
const historic = () => details({ bill_id: null, actual_km: null, actual_minutes: null });
const failure = (httpStatus = 503) =>
  new ApiError({ code: httpStatus ? 'INTERNAL_ERROR' : 'NETWORK_ERROR', message: '暂不可用', httpStatus });
const check = '[data-settlement-check]';
const fare = '[data-actual-fare]';
let wrapper;

beforeEach(() => {
  vi.resetAllMocks();
  wrapper = mount(DriverSettlement, { props: { order } });
});
afterEach(() => wrapper.unmount());

async function click(selector = 'button.open') {
  await wrapper.get(selector).trigger('click');
  await flushPromises();
}

test.each([503, 0])('历史账单恢复异常（%i）后仅查询，同单真实账单返回前不能再次写入', async (status) => {
  get.mockResolvedValueOnce(historic()).mockRejectedValueOnce(failure()).mockResolvedValueOnce(details());
  await click();
  expect(wrapper.text()).toContain('按原行程恢复账单');
  const slow = Promise.withResolvers();
  post.mockReturnValueOnce(slow.promise);
  const button = wrapper.get('button.open');
  await Promise.all([button.trigger('click'), button.trigger('click')]);
  expect(button.element.disabled).toBe(true);
  slow.reject(failure(status));
  await flushPromises();
  expect(get).toHaveBeenCalledOnce();
  expect(wrapper.find(fare).exists()).toBe(false);
  await click(check);
  expect(wrapper.get(check).element.disabled).toBe(false);
  await click(check);
  expect(get.mock.calls.map(([path]) => path)).toEqual([base, base, base]);
  expect(post.mock.calls.map(([path]) => path)).toEqual([base + '/meter/recover']);
  expect(wrapper.get(fare).text()).toBe('¥28.50');
});

test('恢复成功但读取失败时只重读最终账单，不用恢复接口读数收款', async () => {
  get.mockResolvedValueOnce(historic()).mockRejectedValueOnce(failure()).mockResolvedValueOnce(details());
  post.mockResolvedValueOnce({ data: { amount: 44, distanceKm: 16, durationMinutes: 15 } });
  await click();
  await click();
  expect(wrapper.find(fare).exists()).toBe(false);
  await click(check);
  expect(wrapper.get(fare).text()).toBe('¥28.50');
  expect(post).toHaveBeenCalledOnce();
});

test.each([503, 0])('发起收款异常（%i）后不能重放，只读核对已发起的收款', async (status) => {
  get.mockResolvedValueOnce(details()).mockResolvedValueOnce(details({ status: 'PAYMENT_REQUESTED' }));
  await click();
  const slow = Promise.withResolvers();
  post.mockReturnValueOnce(slow.promise);
  const form = wrapper.get('form');
  await Promise.all([form.trigger('submit'), form.trigger('submit')]);
  expect(wrapper.get('button[type=submit]').element.disabled).toBe(true);
  slow.reject(failure(status));
  await flushPromises();
  expect(toast).not.toHaveBeenCalled();
  expect(wrapper.find('form').exists()).toBe(false);
  expect(get).toHaveBeenCalledOnce();
  await click(check);
  expect(get.mock.calls.map(([path]) => path)).toEqual([base, base]);
  expect(post.mock.calls.map(([path]) => path)).toEqual([base + '/request-payment']);
  expect(wrapper.find('form').exists()).toBe(false);
  expect(wrapper.get('[role=status]').text()).toContain('等待乘客支付');
  expect(refresh).toHaveBeenCalledOnce();
});

test('订单不符、过期版本和缺失计量不显示应收金额，重新读取可恢复', async () => {
  const broken = [
    { data: null },
    details({ id: 43 }),
    details({ version: 2 }),
    details({ actual_km: null }),
    details({ actual_minutes: -1 }),
    details({ bill_id: '  ' }),
    details({ amount: 2.001 }),
    details({ amount: 0 }),
    details({ amount: NaN }),
    details({ payment_status: 'PENDING' }),
    details({ bill_id: null, quote_id: null }),
  ];
  for (const response of broken) {
    get.mockResolvedValueOnce(response);
    await click();
    expect(wrapper.find(fare).exists()).toBe(false);
    expect(wrapper.find('form').exists()).toBe(false);
    expect(wrapper.get(check).element.disabled).toBe(false);
  }
  get.mockResolvedValueOnce(details({ actual_km: 0, actual_minutes: 0 }));
  await click(check);
  expect(wrapper.get(fare).text()).toBe('¥28.50');
  expect(post).not.toHaveBeenCalled();
});

test('收款回执不符需核对，新账单由司机再次确认，列表刷新失败不影响已发起结果', async () => {
  get.mockResolvedValueOnce(details()).mockResolvedValueOnce(details({ amount: 26 }));
  post
    .mockResolvedValueOnce(details({ id: 99, status: 'PAYMENT_REQUESTED' }))
    .mockResolvedValueOnce(details({ status: 'PAYMENT_REQUESTED', amount: 26 }));
  refresh.mockRejectedValueOnce(failure());
  await click();
  await wrapper.get('form').trigger('submit');
  await flushPromises();
  expect(toast).not.toHaveBeenCalled();
  await click(check);
  expect(wrapper.get(fare).text()).toBe('¥26.00');
  expect(post).toHaveBeenCalledOnce();
  await wrapper.get('form').trigger('submit');
  await flushPromises();
  expect(toast).toHaveBeenCalledOnce();
  expect(wrapper.find('form').exists()).toBe(false);
  expect(wrapper.get(check).element.disabled).toBe(false);
  get.mockResolvedValueOnce(details({ status: 'PAID' }));
  await click(check);
  expect(wrapper.get('[role=status]').text()).toContain('已支付');
  get.mockResolvedValueOnce(details());
  await click(check);
  expect(wrapper.find('form').exists()).toBe(false);
  expect(post).toHaveBeenCalledTimes(2);
});

test('旧单恢复请求成功时已换单，不能继续拉取旧单或覆盖当前提示', async () => {
  get.mockResolvedValueOnce(historic()).mockResolvedValueOnce(details({ id: 43, amount: 26 }));
  const slow = Promise.withResolvers();
  post.mockReturnValueOnce(slow.promise);
  await click();
  await wrapper.get('button.open').trigger('click');
  await wrapper.setProps({ order: { ...order, orderId: '43' } });
  await click();
  slow.resolve({ data: { amount: 32 } });
  await flushPromises();
  expect(get.mock.calls.map(([path]) => path)).toEqual([base, '/api/orders/43']);
  expect(wrapper.get(fare).text()).toBe('¥26.00');
});

test('换单后迟到响应不能覆盖当前账单，同单版本变化后必须重新读取', async () => {
  const old = Promise.withResolvers();
  get.mockReturnValueOnce(old.promise).mockResolvedValueOnce(details({ id: 43, amount: 30 }));
  await wrapper.get('button.open').trigger('click');
  await wrapper.setProps({ order: { ...order, orderId: '43' } });
  await click();
  old.resolve(details());
  await flushPromises();
  expect(wrapper.get(fare).text()).toBe('¥30.00');
  await wrapper.setProps({ order: { ...order, orderId: '43', version: 4 } });
  expect(wrapper.find('form').exists()).toBe(false);
  expect(wrapper.get(check).element.disabled).toBe(false);
});
