import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import Passenger from '../src/Passenger.vue';
import Admin from '../src/Admin.vue';

const xian = { code: 'XIAN', name: '西安', enabled: true };
const other = { code: 'XA_21', name: '示范城市', enabled: true };
const fare = {
  id: 'current',
  amountFen: 1200,
  ruleVersion: 3,
  baseFen: 1200,
  distanceFen: 0,
  timeFen: 0,
  distanceMeters: 2000,
  durationSeconds: 120,
};
const button = (view, label) => view.findAll('button').find((item) => item.text() === label);
const firstPage = Array.from({ length: 20 }, (_, i) => ({ ...xian, code: 'C' + i }));
async function render(component, price) {
  const client = { price, finance: vi.fn(async () => ({})) };
  const view = mount(component, { props: { client } });
  await flushPromises();
  return view;
}
afterEach(() => vi.useRealTimers());

test('切换城市、车型或路线立即清空预估价，改回原值也不能恢复迟到的报价', async () => {
  const stale = Promise.withResolvers();
  const price = vi.fn().mockResolvedValueOnce([xian, other]).mockReturnValueOnce(stale.promise).mockResolvedValue(fare);
  const view = await render(Passenger, price);
  const form = view.get('form');
  const route = form.get('[name=routeId]');
  const vehicle = form.get('[name=vehicleType]');
  await route.setValue('A');
  await form.trigger('submit');
  await route.setValue('B');
  await route.setValue('A');
  await form.trigger('submit');
  await flushPromises();
  stale.resolve({ ...fare, id: 'stale' });
  await flushPromises();
  expect(view.text()).toContain('编号 current');
  expect(view.text()).not.toContain('stale');
  for (const [field, next] of [
    [vehicle, 'XL'],
    [form.get('select'), other.code],
    [route, 'C'],
  ]) {
    await field.setValue(next);
    expect(view.text()).not.toContain('编号 current');
    await form.trigger('submit');
    await flushPromises();
    expect(view.text()).toContain('编号 current');
  }
  view.unmount();
});

test('已过期响应不展示金额，切换车型后迟到的请求错误不会覆盖新报价', async () => {
  const stale = Promise.withResolvers();
  const price = vi
    .fn()
    .mockResolvedValueOnce([xian])
    .mockResolvedValueOnce({ ...fare, expiresAt: '2020-01-01T00:00:00Z' })
    .mockReturnValueOnce(stale.promise)
    .mockResolvedValueOnce(fare);
  const view = await render(Passenger, price);
  const form = view.get('form');
  await form.trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('报价已过期');
  expect(view.text()).not.toContain('编号 current');
  await form.trigger('submit');
  await form.get('[name=vehicleType]').setValue('XL');
  await form.trigger('submit');
  await flushPromises();
  stale.reject(new Error('旧请求失败'));
  await flushPromises();
  expect(view.text()).toContain('编号 current');
  expect(view.text()).not.toContain('旧请求失败');
  view.unmount();
});

test('按服务器截止时间倒计时，切回标签页校正过期，重新报价保留原订单的历史账单', async () => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
  const expiresAt = new Date(Date.now() + 2500).toISOString();
  const price = vi
    .fn()
    .mockResolvedValueOnce([xian])
    .mockResolvedValueOnce({ ...fare, expiresAt })
    .mockResolvedValueOnce({
      quote: { ...fare, id: 'q-booked', expiresAt },
      bill: { ...fare, id: 'b7', orderId: 7 },
      change: { amountFen: 0 },
    })
    .mockImplementation(async () => ({
      ...fare,
      id: 'next',
      expiresAt: new Date(Date.now() + 5000).toISOString(),
    }));
  const view = await render(Passenger, price);
  const form = view.get('form');
  await form.get('[name=routeId]').setValue('A');
  await form.trigger('submit');
  await flushPromises();
  expect(view.get('[role=timer]').text()).toContain('00:03');
  expect(view.get('[role=timer]').attributes('aria-label')).toBe('报价剩余 3 秒');
  await vi.advanceTimersByTimeAsync(500);
  expect(view.get('[role=timer]').text()).toContain('00:02');
  await view.setProps({ active: 'bill' });
  const bill = view.get('form[aria-label="查询行程账单"]');
  await bill.get('input').setValue('7');
  await bill.trigger('submit');
  await flushPromises();
  await view.setProps({ active: 'quote' });
  vi.setSystemTime(Date.now() + 2000);
  document.dispatchEvent(new Event('visibilitychange'));
  await flushPromises();
  expect(view.text()).toContain('报价已过期');
  expect(view.text()).not.toContain('编号 current');
  expect(button(view, '重新报价')).toBeDefined();
  await form.trigger('submit');
  await flushPromises();
  expect(price.mock.calls[1]).toEqual(price.mock.calls[3]);
  expect(view.text()).toContain('编号 next');
  expect(view.text()).toContain('q-booked');
  expect(view.get('[role=timer]').text()).toContain('00:05');
  await vi.advanceTimersByTimeAsync(5000);
  expect(view.text()).toContain('报价已过期');
  expect(view.text()).toContain('q-booked');
  view.unmount();
});

test('乘客可翻至第 21 个城市，按编码重新搜索并按选中城市报价', async () => {
  const price = vi
    .fn()
    .mockResolvedValueOnce(firstPage)
    .mockResolvedValueOnce([other])
    .mockResolvedValueOnce([other])
    .mockResolvedValueOnce(fare);
  const view = await render(Passenger, price);
  await button(view, '下一页城市').trigger('click');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/cities?page=1&size=20&sort=code');
  expect(view.get('form select').element.value).toBe(other.code);
  await view.get('input[type=search]').setValue('xa_21');
  await button(view, '搜索城市').trigger('click');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/cities?page=0&size=20&sort=code&q=xa_21');
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/quotes', 'POST', expect.objectContaining({ cityCode: other.code }));
  view.unmount();
});

test('管理端城市搜索重置页码并保留筛选，撤回与普通版本可跨页比较，改车型即清空', async () => {
  const rate = { id: 'v1', ruleVersion: 1, baseFen: 1000, includedMeters: 3000, perKmFen: 200, perMinuteFen: 10 };
  const recent = {
    rate: { ...rate, id: 'v11', ruleVersion: 11, baseFen: 1200 },
    state: 'WITHDRAWN',
    schedule: { nightFen: 250, nightStart: 21, nightEnd: 6, holidayDates: ['2027-01-01'] },
  };
  const price = vi
    .fn()
    .mockResolvedValueOnce(firstPage)
    .mockResolvedValueOnce([other])
    .mockResolvedValueOnce(firstPage)
    .mockResolvedValueOnce([other])
    .mockResolvedValueOnce({ items: [recent], hasMore: true })
    .mockResolvedValueOnce({ items: [{ rate, state: 'PUBLISHED' }], hasMore: false });
  const view = await render(Admin, price);
  await button(view, '下一页').trigger('click');
  await flushPromises();
  await view.get('input[type=search]').setValue('城市');
  await button(view, '搜索城市').trigger('click');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/cities?page=0&size=20&sort=code&q=' + encodeURIComponent('城市'));
  await button(view, '下一页').trigger('click');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/cities?page=1&size=20&sort=code&q=' + encodeURIComponent('城市'));
  await view.get('li button').trigger('click');
  await button(view, '查询历史版本').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('版本 11　已撤回');
  await button(view, '设为基准').trigger('click');
  await button(view, '下一页版本').trigger('click');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/policies/versions?cityCode=XA_21&vehicleType=STANDARD&page=1');
  await button(view, '对比版本 1').trigger('click');
  const table = view.get('table[aria-label=价格版本对比]');
  expect(table.text()).toContain('-¥2.00');
  expect(table.text()).toContain('-¥2.50');
  expect(table.text()).toContain('21时至6时');
  expect(table.text()).toContain('2027-01-01');
  await view.findAll('form')[1].findAll('input')[1].setValue('XL');
  expect(view.find('table[aria-label=价格版本对比]').exists()).toBe(false);
  view.unmount();
});
