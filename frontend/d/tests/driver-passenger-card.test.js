import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import PassengerCard from '../../driver/src/components/PassengerCard.vue';

const { get } = vi.hoisted(() => ({
  get: vi.fn(),
}));
vi.mock('@rh/api', async (original) => ({ ...(await original()), http: { get } }));
vi.mock('../../driver/src/stores/session', () => ({ integrated: true }));

const success = ({ orderId = 42, passengerId = 31, partyId = 31, name = '小张', canChat = true } = {}) => ({
  data: {
    canChat,
    order: { id: orderId, passenger_id: passengerId },
    parties: [{ id: partyId, role: 'PASSENGER', display_name: name }],
  },
});
let wrapper;

beforeEach(() => {
  vi.resetAllMocks();
  wrapper = undefined;
});
afterEach(() => wrapper?.unmount());

test('成功显示公开称呼与有效偏好，联系乘客直达会话面板并保留行程详情', async () => {
  get.mockResolvedValueOnce(success());
  wrapper = mount(PassengerCard, { props: { orderId: 42, status: 3, wishes: '请平稳驾驶' } });
  await flushPromises();
  expect(get).toHaveBeenCalledOnce();
  expect(get.mock.calls.map(([path]) => path)).toEqual(['/api/journeys/42']);
  expect(wrapper.get('#passenger-card').attributes('data-state')).toBe('ready');
  expect(wrapper.text()).toContain('小张');
  expect(wrapper.text()).toContain('请平稳驾驶');
  expect(wrapper.get('#passenger-contact').text()).toBe('联系乘客');
  expect(wrapper.get('#passenger-contact').attributes('href')).toBe('/journey.html?id=42#chatPanel');
  expect(wrapper.get('#passenger-detail').text()).toBe('行程详情');
  expect(wrapper.get('#passenger-detail').attributes('href')).toBe('/journey.html?id=42');
});

test('订单乘客与PASSENGER参与人不一致时不显示姓名或联系，只保留行程详情', async () => {
  get.mockResolvedValueOnce(success({ partyId: 99, name: '别的人' }));
  wrapper = mount(PassengerCard, { props: { orderId: 42, status: 3, wishes: '请平稳驾驶' } });
  await flushPromises();
  expect(wrapper.get('#passenger-card').attributes('data-state')).toBe('failed');
  expect(wrapper.text()).not.toContain('别的人');
  expect(wrapper.text()).not.toContain('小张');
  expect(wrapper.text()).toContain('乘客资料暂不可用');
  expect(wrapper.find('#passenger-contact').exists()).toBe(false);
  expect(wrapper.find('.contact').exists()).toBe(false);
  expect(wrapper.get('#passenger-detail').attributes('href')).toBe('/journey.html?id=42');
  expect(get.mock.calls.map(([path]) => path)).toEqual(['/api/journeys/42']);
});

test('换单后迟到的旧单响应被丢弃，联系与详情都指向当前单', async () => {
  const old = Promise.withResolvers();
  get
    .mockReturnValueOnce(old.promise)
    .mockResolvedValueOnce(success({ orderId: 43, passengerId: 44, partyId: 44, name: '小李' }));
  wrapper = mount(PassengerCard, { props: { orderId: 42, status: 3, wishes: '' } });
  await flushPromises();
  await wrapper.setProps({ orderId: 43, status: 3, wishes: '' });
  await flushPromises();
  expect(get.mock.calls.map(([path]) => path)).toEqual(['/api/journeys/42', '/api/journeys/43']);
  expect(wrapper.text()).toContain('小李');
  expect(wrapper.get('#passenger-contact').attributes('href')).toBe('/journey.html?id=43#chatPanel');
  old.resolve(success());
  await flushPromises();
  expect(wrapper.text()).toContain('小李');
  expect(wrapper.text()).not.toContain('小张');
  expect(wrapper.get('#passenger-contact').attributes('href')).toBe('/journey.html?id=43#chatPanel');
  expect(wrapper.get('#passenger-detail').attributes('href')).toBe('/journey.html?id=43');
});

test('订单结束立即清掉称呼偏好与联系入口，不再请求且保留行程详情', async () => {
  get.mockResolvedValueOnce(success());
  wrapper = mount(PassengerCard, { props: { orderId: 42, status: 3, wishes: '请平稳驾驶' } });
  await flushPromises();
  expect(wrapper.find('#passenger-contact').exists()).toBe(true);
  expect(wrapper.text()).toContain('小张');
  await wrapper.setProps({ orderId: 42, status: 6, wishes: '请平稳驾驶' });
  await flushPromises();
  expect(get).toHaveBeenCalledOnce();
  expect(wrapper.get('#passenger-card').attributes('data-state')).toBe('idle');
  expect(wrapper.text()).not.toContain('小张');
  expect(wrapper.text()).not.toContain('请平稳驾驶');
  expect(wrapper.text()).toContain('当前不在可查看乘客资料的阶段');
  expect(wrapper.find('#passenger-contact').exists()).toBe(false);
  expect(wrapper.get('#passenger-detail').attributes('href')).toBe('/journey.html?id=42');
});

test('读取失败降级保留行程详情，重试可恢复联系与称呼', async () => {
  get.mockRejectedValueOnce(new Error('网络暂不可用')).mockResolvedValueOnce(success());
  wrapper = mount(PassengerCard, { props: { orderId: 42, status: 3, wishes: '' } });
  await flushPromises();
  expect(wrapper.get('#passenger-card').attributes('data-state')).toBe('failed');
  expect(wrapper.text()).toContain('乘客资料暂不可用');
  expect(wrapper.find('#passenger-contact').exists()).toBe(false);
  expect(wrapper.get('#passenger-detail').attributes('href')).toBe('/journey.html?id=42');
  await wrapper.get('.retry').trigger('click');
  await flushPromises();
  expect(get).toHaveBeenCalledTimes(2);
  expect(wrapper.get('#passenger-card').attributes('data-state')).toBe('ready');
  expect(wrapper.text()).toContain('小张');
  expect(wrapper.get('#passenger-contact').attributes('href')).toBe('/journey.html?id=42#chatPanel');
});

test('服务端拒绝联系但允许查看公开称呼时只显示不可联系和行程详情', async () => {
  get.mockResolvedValueOnce(success({ canChat: false }));
  wrapper = mount(PassengerCard, { props: { orderId: 42, status: 3, wishes: '' } });
  await flushPromises();
  expect(wrapper.text()).toContain('小张');
  expect(wrapper.text()).toContain('当前暂不可联系');
  expect(wrapper.find('#passenger-contact').exists()).toBe(false);
  expect(wrapper.get('#passenger-detail').attributes('href')).toBe('/journey.html?id=42');
});
