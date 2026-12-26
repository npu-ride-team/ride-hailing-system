import { beforeEach, expect, test, vi } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import App from '../src/App.vue';
import Driver from '../src/Driver.vue';
import Passenger from '../src/Passenger.vue';
import Admin from '../src/Admin.vue';
import PaymentPanel from '../src/components/PaymentPanel.vue';
import RefundPanel from '../src/components/RefundPanel.vue';
import { createClient, parseFen, orderPath } from '../src/api.js';

beforeEach(() => {
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

test('金额转换以分为单位并拒绝隐式舍入、负数和非法订单号', () => {
  expect(parseFen('0.29')).toBe(29);
  expect(parseFen('17')).toBe(1700);
  for (const invalid of ['-1', '1.001', '', '1e3']) expect(() => parseFen(invalid)).toThrow();
  expect(() => orderPath('../orders')).toThrow();
});

test('相同标签页刷新后复用键，按用户与业务隔离，新操作使用新键', () => {
  const a = createClient('ticket', 'PASSENGER:1');
  const b = createClient('ticket2', 'PASSENGER:2');
  const key = a.requestKey('/orders/9/payments');
  expect(createClient('ticket', 'PASSENGER:1').requestKey('/orders/9/payments')).toBe(key);
  expect(b.requestKey('/orders/9/payments')).not.toBe(key);
  a.newIntent('/orders/9/payments');
  expect(a.requestKey('/orders/9/payments')).not.toBe(key);
});

test('同源代理保留身份，拒绝响应时显示服务端原因', async () => {
  const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({ message: '订单无权限' }), { status: 403 }));
  vi.stubGlobal('fetch', fetchMock);
  await expect(createClient('ticket', 'owner').finance('/orders/1/payments')).rejects.toThrow('订单无权限');
  expect(fetchMock).toHaveBeenCalledWith(
    '/payment/api/finance/orders/1/payments',
    expect.objectContaining({
      headers: expect.objectContaining({ Authorization: 'Bearer ticket' }),
    }),
  );
});

test('模拟断网后重试原支付；成功前界面没有成功凭证', async () => {
  const client = createClient('x', 'PASSENGER:3');
  client.finance = vi
    .fn()
    .mockResolvedValueOnce([])
    .mockRejectedValueOnce(new Error('网络中断'))
    .mockResolvedValueOnce([])
    .mockResolvedValue({ id: 'p42', status: 'SUCCESS', amountFen: 2000 });
  const view = mount(PaymentPanel, { props: { client, orderId: '1' } });
  await flushPromises();
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('网络中断');
  expect(view.text()).not.toContain('p42');
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('p42');
  expect(client.finance.mock.calls[1][2]).toEqual(client.finance.mock.calls[3][2]);
  expect(client.finance.mock.calls[2][0]).toBe(
    '/orders/1/payment-attempts?requestKey=' + client.finance.mock.calls[1][2].requestKey,
  );
});

test('退款明确区分申请与成功，清除验证密码', async () => {
  const client = createClient('x', 'ADMIN:1');
  client.finance = vi.fn(async (path) =>
    path.endsWith('refund-quota')
      ? { paidFen: 2000, refundedFen: 0, processingFen: 0, remainingFen: 2000 }
      : { id: 'r01', amountFen: 300, status: 'PROCESSING' },
  );
  const view = mount(RefundPanel, { props: { client, orderId: 7 } });
  const inputs = view.findAll('input');
  await inputs[0].setValue('3.00');
  await inputs[1].setValue('差额返还');
  await inputs[2].setValue('dummy');
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(client.finance).toHaveBeenCalledWith(
    '/orders/7/refunds',
    'POST',
    expect.objectContaining({ amountFen: 300, requestKey: expect.any(String) }),
  );
  expect(inputs[2].element.value).toBe('');
  expect(view.text()).toContain('处理中');
});

test('乘客从当前城市请求报价，显示规则版本、费用分项与总价', async () => {
  const fare = {
    id: 'q7',
    ruleVersion: 2,
    baseFen: 1000,
    distanceFen: 400,
    timeFen: 100,
    amountFen: 1500,
    durationSeconds: 600,
    distanceMeters: 5000,
  };
  const client = {
    price: vi
      .fn()
      .mockResolvedValueOnce([{ code: 'XIAN', name: '西安', enabled: true }])
      .mockResolvedValueOnce(fare),
    finance: vi.fn().mockResolvedValue({ defaultChannel: 'ALIPAY' }),
  };
  const view = mount(Passenger, { props: { client } });
  await flushPromises();
  await view.get('input[name=routeId]').setValue('route-1');
  await view.findAll('form')[0].trigger('submit');
  await flushPromises();
  expect(client.price).toHaveBeenCalledWith('/quotes', 'POST', {
    cityCode: 'XIAN',
    routeId: 'route-1',
    vehicleType: 'STANDARD',
  });
  expect(view.text()).toContain('15.00');
  expect(view.text()).toContain('规则版本 2');
});

test('刷新后原城市不可用，清除报价并等待乘客重新选城', async () => {
  const shanghai = { code: 'SH', name: '上海', enabled: true };
  const client = {
    price: vi
      .fn()
      .mockResolvedValueOnce([{ code: 'XIAN', name: '西安', enabled: true }, shanghai])
      .mockResolvedValueOnce({ amountFen: 1500, ruleVersion: 1 })
      .mockResolvedValue([shanghai]),
    finance: vi.fn().mockResolvedValue({}),
  };
  const view = mount(Passenger, { props: { client } });
  await flushPromises();
  const form = view.get('form');
  expect(form.get('select').element.value).toBe('XIAN');
  await form.trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('15.00');
  await form.get('button.secondary').trigger('click');
  await flushPromises();
  expect(view.text()).not.toContain('15.00');
  expect(form.get('select').element.value).toBe('');
  expect(form.get('button').element.disabled).toBe(true);
  expect(view.text()).toContain('请重新选择服务城市');
});

test('司机只看到自己的钱包，未绑定账户时无法提交提现', async () => {
  const data = {
    '/wallet': { balanceFen: 1700 },
    '/summary': {
      date: '2026-12-12',
      incomeFen: 2000,
      refundedFen: 300,
      netIncomeFen: 1700,
    },
    '/ledger/page?date=2026-12-12': { items: [], balanceChangeFen: 0 },
    '/withdrawals/page': { items: [] },
  };
  const client = { finance: vi.fn(async (url) => data[url]) };
  const view = mount(Driver, { props: { client } });
  await flushPromises();
  expect(view.text()).toContain('17.00');
  expect(view.text()).toContain('暂无提现');
  expect(view.findAll('button').find((b) => b.text() === '提交提现').element.disabled).toBe(true);
});

test('运营管理页停城要求确认，取消后不会发起修改', async () => {
  vi.stubGlobal('confirm', () => false);
  const client = { price: vi.fn().mockResolvedValue([]), finance: vi.fn() };
  const view = mount(Admin, { props: { client } });
  await flushPromises();
  const form = view.get('form');
  await form.findAll('input')[0].setValue('XIAN');
  await form.findAll('input')[1].setValue('西安');
  await form.get('select').setValue('false');
  await form.trigger('submit');
  await flushPromises();
  expect(client.price.mock.calls.every(([, method]) => method !== 'POST')).toBe(true);
});

test('核验期间禁止重复停城，刷新后可重试且占用错误保留开通状态', async () => {
  const xian = { code: 'XIAN', name: '西安', enabled: true, status: 'ENABLED' };
  const price = vi
    .fn()
    .mockResolvedValueOnce([{ ...xian, enabled: false, status: 'CHECKING' }])
    .mockResolvedValueOnce([xian])
    .mockRejectedValueOnce(new Error('城市仍有订单、司机或车辆占用'))
    .mockResolvedValueOnce([xian]);
  vi.stubGlobal('confirm', () => true);
  const view = mount(Admin, { props: { client: { price } } });
  await flushPromises();
  const form = view.get('form');
  expect(view.get('li').text()).toContain('停用核验中');
  await view.get('li button').trigger('click');
  expect(form.text()).toContain('停用核验中');
  expect(form.get('button').element.disabled).toBe(true);
  await form.trigger('submit');
  expect(price).toHaveBeenCalledTimes(1);
  await view
    .findAll('button')
    .find((b) => b.text() === '刷新城市')
    .trigger('click');
  await flushPromises();
  expect(form.get('select').element.value).toBe('true');
  await form.get('select').setValue('false');
  await form.trigger('submit');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/cities', 'POST', {
    code: 'XIAN',
    name: '西安',
    enabled: false,
  });
  expect(view.text()).toContain('城市仍有订单、司机或车辆占用');
  expect(form.get('select').element.value).toBe('true');
});

test('访问令牌失效时不渲染资金数据，并清除失效的缓存会话', async () => {
  sessionStorage.setItem('ride.d.session', 'expired');
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ message: '令牌已过期' }), {
        status: 401,
      }),
    ),
  );
  const view = mount(App);
  await flushPromises();
  expect(view.text()).toContain('令牌已过期');
  expect(view.text()).not.toContain('可提现余额');
  expect(sessionStorage.getItem('ride.d.session')).toBeNull();
});
