import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises, mount, RouterLinkStub } from '@vue/test-utils';
import OrderTrackPage from '../../passenger/src/views/OrderTrackPage.vue';

// 只替换网络与路由。页面、进度节点、真实 DriverCard 和轨迹回看均挂载真实组件。
const { get, post, toast } = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  toast: vi.fn(),
}));
vi.mock('@rh/api', async (original) => ({ ...(await original()), http: { get, post } }));
vi.mock('@rh/ui-mobile', async (original) => ({ ...(await original()), toast }));
vi.mock('@rh/map', () => ({ MapCanvas: () => null, amapConfigured: () => false }));
vi.mock('@rh/tokens', () => ({ displayStop: (value) => value ?? '' }));
vi.mock('vue-router', () => ({ useRoute: () => ({ params: { orderId: '42' } }) }));

const stepKeys = ['WAITING', 'ACCEPTED', 'PICKING_UP', 'ARRIVED', 'IN_PROGRESS', 'FINISHED', 'PAYMENT'];
const makeOrder = (changes = {}) => ({
  id: 42,
  version: 3,
  status: 'ACCEPTED',
  driver_id: null,
  amount: 20,
  origin_name: '测试起点',
  destination_name: '测试终点',
  origin_lng: 108.91,
  origin_lat: 34.28,
  dest_lng: 108.93,
  dest_lat: 34.29,
  ...changes,
});
const driverInfoOk = {
  order: { id: 42, driver_id: 31 },
  canChat: true,
  parties: [
    {
      id: 31,
      role: 'DRIVER',
      display_name: '王师傅',
      plate_no: '陕A12345',
      vehicle_info: '白色轿车',
    },
  ],
};
let wrapper;
let replace;

beforeEach(() => {
  vi.resetAllMocks();
  replace = vi.fn();
  vi.stubGlobal('location', { replace });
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

async function openOrder({ order, points = [], tripInfo = null, allowCancel = false }) {
  let current = order;
  get.mockImplementation(async (path) => {
    if (path === '/api/orders/42') return { data: { ...current } };
    if (path === '/api/point/track/42') {
      return { data: { code: '0', data: { orderId: '42', points, totalPoints: points.length, sampled: false } } };
    }
    if (path === '/api/journeys/42') {
      if (tripInfo instanceof Error) throw tripInfo;
      return { data: tripInfo };
    }
    throw Error('未预期的读取 ' + path);
  });
  post.mockImplementation(async (path) => {
    if (allowCancel && path === '/api/orders/42/cancel?expectedVersion=3') {
      current = { ...current, status: 'CANCELLED', version: 4 };
      return { data: null };
    }
    throw Error('未预期的写入 ' + path);
  });
  wrapper = mount(OrderTrackPage, { global: { components: { RouterLink: RouterLinkStub } } });
  await flushPromises();
  await flushPromises();
  return { current: () => current };
}

const hasClass = (element, name) => (element.attributes('class') || '').split(/\s+/).includes(name);
const checkIcons = (element) => element.findAll('svg').length;

test('PAID 最后一个支付节点已完成并带勾，之前的节点不再处于当前态', async () => {
  await openOrder({
    order: makeOrder({ status: 'PAID', driver_id: null, bill_id: 'bill-1', payment_status: 'SUCCESS' }),
  });
  expect(wrapper.get('#track-status').text()).toBe('已支付');
  const steps = wrapper.findAll('ol.steps li');
  expect(steps.map((step) => step.attributes('data-step'))).toEqual(stepKeys);
  expect(steps.every((step) => hasClass(step, 'done'))).toBe(true);
  expect(steps.some((step) => hasClass(step, 'current'))).toBe(false);
  const payment = steps.at(-1);
  expect(hasClass(payment, 'payment')).toBe(true);
  expect(hasClass(payment, 'done')).toBe(true);
  expect(payment.get('.step-label').text()).toBe('已支付');
  expect(checkIcons(payment)).toBeGreaterThan(0);
  expect(wrapper.find('a.pay-order').exists()).toBe(false);
  expect(wrapper.find('.cancel-order').exists()).toBe(false);
});

for (const scenario of [
  {
    status: 'PAYMENT_REQUESTED',
    payment_status: 'PENDING',
    label: '支付核对中',
    title: '支付待核对，请勿重复付款',
    payText: '查询支付结果',
  },
  {
    status: 'PAYMENT_REQUESTED',
    payment_status: 'UNKNOWN',
    label: '支付核对中',
    title: '支付待核对，请勿重复付款',
    payText: '查询支付结果',
  },
  {
    status: 'PAYMENT_REQUESTED',
    payment_status: 'SUCCESS',
    label: '支付同步中',
    title: '已付款，正在同步订单',
    payText: null,
  },
  { status: 'PAYMENT_REQUESTED', payment_status: 'INIT', label: '待支付', title: '待支付', payText: '核对账单并支付' },
]) {
  test('待支付节点为 ' + scenario.payment_status + ' 时显示' + scenario.label + '且勾选不落到支付节点', async () => {
    await openOrder({
      order: makeOrder({
        status: scenario.status,
        payment_status: scenario.payment_status,
        driver_id: null,
        bill_id: 'bill-1',
      }),
    });
    expect(wrapper.get('#track-status').text()).toBe(scenario.title);
    const steps = wrapper.findAll('ol.steps li');
    expect(steps.length).toBe(7);
    expect(steps.slice(0, 6).every((step) => hasClass(step, 'done') && !hasClass(step, 'current'))).toBe(true);
    const payment = steps.at(-1);
    expect(payment.attributes('data-step')).toBe('PAYMENT');
    expect(payment.get('.step-label').text()).toBe(scenario.label);
    expect(hasClass(payment, 'payment')).toBe(true);
    expect(hasClass(payment, 'current')).toBe(true);
    expect(hasClass(payment, 'done')).toBe(false);
    expect(payment.attributes('aria-current')).toBe('step');
    expect(checkIcons(payment)).toBe(0);
    expect(steps.every((step, i) => i === 6 || !hasClass(step, 'current'))).toBe(true);
    const pay = wrapper.find('a.pay-order');
    if (scenario.payText) {
      expect(pay.exists()).toBe(true);
      expect(pay.text()).toBe(scenario.payText);
      expect(pay.attributes('href')).toBe('/finance.html?orderId=42');
    } else {
      expect(pay.exists()).toBe(false);
    }
  });
}

for (const [field, name, redirect] of [
  ['undefined', '未返回', true],
  ['INIT', 'INIT', true],
  ['FAILED', 'FAILED', true],
  ['PENDING', 'PENDING', false],
  ['UNKNOWN', 'UNKNOWN', false],
]) {
  test('待支付订单支付状态为' + name + (redirect ? '时自动跳转账单' : '时停留进度页核对'), async () => {
    await openOrder({
      order: makeOrder({
        status: 'PAYMENT_REQUESTED',
        payment_status: field === 'undefined' ? undefined : field,
        driver_id: null,
        bill_id: 'bill-1',
      }),
    });
    if (redirect) {
      expect(replace).toHaveBeenCalledOnce();
      expect(replace.mock.calls[0][0]).toBe('/finance.html?orderId=42');
      return;
    }
    expect(replace).not.toHaveBeenCalled();
    expect(wrapper.get('#track-status').text()).toBe('支付待核对，请勿重复付款');
    const pay = wrapper.find('a.pay-order');
    expect(pay.exists()).toBe(true);
    expect(pay.text()).toBe('查询支付结果');
    expect(pay.attributes('href')).toBe('/finance.html?orderId=42');
  });
}

test('取消确认被拒绝时零 POST，允许后才按当前版本提交一次并隐藏步骤', async () => {
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
  await openOrder({ order: makeOrder({ driver_id: null, status: 'ACCEPTED', version: 3 }), allowCancel: true });
  const cancelButton = () => wrapper.findAll('button').find((button) => button.text().includes('取消订单'));
  expect(cancelButton()).toBeDefined();
  await cancelButton().trigger('click');
  await flushPromises();
  expect(confirm).toHaveBeenCalledOnce();
  expect(confirm.mock.calls[0][0]).toContain('确认取消订单 #42');
  expect(post).not.toHaveBeenCalled();
  expect(get.mock.calls.map(([path]) => path)).toEqual(['/api/orders/42']);
  expect(wrapper.get('#track-status').text()).toBe('司机已接单');
  expect(wrapper.find('ol.steps').exists()).toBe(true);

  confirm.mockReturnValue(true);
  await cancelButton().trigger('click');
  await flushPromises();
  await flushPromises();
  expect(confirm).toHaveBeenCalledTimes(2);
  expect(post).toHaveBeenCalledOnce();
  expect(post.mock.calls[0][0]).toBe('/api/orders/42/cancel?expectedVersion=3');
  expect(post.mock.calls[0][1]).toEqual({});
  expect(toast).toHaveBeenCalledOnce();
  expect(wrapper.get('#track-status').text()).toBe('行程已取消');
  expect(wrapper.find('ol.steps').exists()).toBe(false);
  expect(cancelButton()).toBeUndefined();
  expect(get.mock.calls.map(([path]) => path)).toEqual(['/api/orders/42', '/api/orders/42']);
});

test('轨迹回看默认折叠，拖动后点最新或收起回看都恢复到最新轨迹点', async () => {
  await openOrder({
    order: makeOrder({ status: 'ACCEPTED', driver_id: 31, driver_display: '快照司机', plate_no: '快照车牌' }),
    tripInfo: { ...driverInfoOk, canChat: false },
    points: [
      { lng: 108.91, lat: 34.28, collectedAt: Date.parse('2027-01-01T00:00:01Z') },
      { lng: 108.915, lat: 34.282, collectedAt: Date.parse('2027-01-01T00:00:02Z') },
      { lng: 108.92, lat: 34.285, collectedAt: Date.parse('2027-01-01T00:00:03Z') },
    ],
  });
  const details = () => wrapper.get('details#track-replay');
  expect(details().exists()).toBe(true);
  expect(details().element.open).toBe(false);
  expect(details().get('summary').text()).toContain('轨迹回看');
  const count = () => wrapper.get('.replay-count').text();
  expect(count()).toBe('3/3');
  const slider = () => wrapper.get('#track-position');
  expect(String(slider().element.value)).toBe('2');

  await slider().setValue('1');
  await flushPromises();
  expect(count()).toBe('2/3');
  await wrapper.get('button.replay-latest').trigger('click');
  await flushPromises();
  expect(count()).toBe('3/3');

  await slider().setValue('0');
  await flushPromises();
  expect(count()).toBe('1/3');
  // 收起回看：toggle 事件到达且面板已不是展开态，位置必须回到最新点。
  details().element.open = false;
  await details().trigger('toggle');
  await flushPromises();
  expect(count()).toBe('3/3');
  expect(String(slider().element.value)).toBe('2');
  // 再次展开后依旧停在最新点，不会恢复收起前拖到的旧位置。
  details().element.open = true;
  await details().trigger('toggle');
  await flushPromises();
  expect(count()).toBe('3/3');
});

test('行程中真实司机资料卡以接口司机资料显示车牌并给出正确联系与详情地址', async () => {
  await openOrder({
    order: makeOrder({
      status: 'ACCEPTED',
      driver_id: 31,
      driver_display: '快照司机',
      plate_no: '快照车牌',
      vehicle_info: '快照车型',
    }),
    tripInfo: { ...driverInfoOk, canChat: true },
    points: [{ lng: 108.91, lat: 34.28, collectedAt: Date.parse('2027-01-01T00:00:01Z') }],
  });
  const card = wrapper.get('section.driver-card');
  expect(card.exists()).toBe(true);
  expect(card.get('.plate-no').text()).toBe('陕A12345');
  expect(card.get('.driver-name').text()).toBe('王师傅');
  expect(card.get('.vehicle-info').text()).toContain('白色轿车');
  const contact = card.get('.contact-driver');
  expect(contact.exists()).toBe(true);
  expect(contact.text()).toBe('联系司机');
  expect(contact.attributes('href')).toBe('/journey.html?id=42#chatPanel');
  const detail = card.get('.driver-detail');
  expect(detail.text()).toBe('查看行程详情');
  expect(detail.attributes('href')).toBe('/journey.html?id=42');
  const driverCalls = get.mock.calls.filter(([path]) => path === '/api/journeys/42');
  expect(driverCalls).toHaveLength(1);
  expect(driverCalls[0][1].headers.Authorization).toBe('Bearer test-token');
  expect(wrapper.get('#track-status').text()).toBe('司机已接单');
});

test('行程已结束时真实司机资料卡仍显示司机快照但不给出联系入口', async () => {
  await openOrder({
    order: makeOrder({ status: 'FINISHED', driver_id: 31, driver_display: '快照司机', plate_no: '快照车牌' }),
    tripInfo: { ...driverInfoOk, canChat: true },
    points: [],
  });
  const card = wrapper.get('section.driver-card');
  expect(card.exists()).toBe(true);
  expect(card.get('.plate-no').text()).toBe('陕A12345');
  expect(card.get('.driver-name').text()).toBe('王师傅');
  expect(card.find('.contact-driver').exists()).toBe(false);
  expect(card.get('.driver-note').text()).toContain('联系入口已关闭');
  const detail = card.get('.driver-detail');
  expect(detail.exists()).toBe(true);
  expect(detail.attributes('href')).toBe('/journey.html?id=42');
  expect(wrapper.get('#track-status').text()).toBe('等待结算');
});
