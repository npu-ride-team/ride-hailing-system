import { expect, test, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import FareComparison from '../src/components/FareComparison.vue';
import Passenger from '../src/Passenger.vue';

const quote = {
  id: 'q-booked',
  distanceMeters: 5000,
  durationSeconds: 600,
  baseFen: 1000,
  distanceFen: 400,
  timeFen: 100,
  amountFen: 1500,
};
const explanation = {
  quote,
  bill: {
    id: 'b43',
    orderId: 43,
    cityCode: 'XIAN',
    vehicleType: 'STANDARD',
    ruleVersion: 1,
    measurementRef: 'measure-43',
    distanceMeters: 7000,
    durationSeconds: 1200,
    baseFen: 1000,
    distanceFen: 800,
    timeFen: 200,
    amountFen: 2000,
  },
  change: { baseFen: 0, distanceFen: 400, timeFen: 100, amountFen: 500 },
};

test('乘客按订单查询关联报价，逐项核对五元差额及其计价依据', async () => {
  const client = {
    price: vi.fn(async (path) => (path === '/cities' ? [] : explanation)),
    finance: vi.fn(async () => ({})),
  };
  const view = mount(Passenger, { props: { client, orderId: '43', active: 'bill' } });
  await flushPromises();
  await view.get('form[aria-label="查询行程账单"]').trigger('submit');
  await flushPromises();
  expect(client.price).toHaveBeenCalledWith('/orders/43/fare-explanation');
  const comparison = view.getComponent(FareComparison);
  expect(comparison.get('h3').text()).toBe('实际车费比预估多 ¥5.00');
  expect(comparison.text()).toContain('实际行程 7 公里，20 分钟');
  expect(comparison.findAll('tbody tr')[1].text()).toContain('+¥4.00');
  expect(comparison.findAll('tbody tr')[2].text()).toContain('+¥1.00');
  expect(comparison.get('details').text()).toContain('q-booked');
});

test('车费减少或持平时准确显示差额的方向', async () => {
  const cheaper = {
    ...explanation,
    bill: quote,
    quote: explanation.bill,
    change: { baseFen: 0, distanceFen: -400, timeFen: -100, amountFen: -500 },
  };
  const view = mount(FareComparison, { props: { explanation: cheaper } });
  expect(view.get('h3').text()).toBe('实际车费比预估少 ¥5.00');
  await view.setProps({
    explanation: {
      quote,
      bill: quote,
      change: { baseFen: 0, distanceFen: 0, timeFen: 0, amountFen: 0 },
    },
  });
  expect(view.get('h3').text()).toBe('实际车费与预估相同');
});
