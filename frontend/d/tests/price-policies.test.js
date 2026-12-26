import { mount, flushPromises } from '@vue/test-utils';
import { expect, test, vi } from 'vitest';
import PricePolicies from '../src/components/PricePolicies.vue';
import FareDetails from '../src/components/FareDetails.vue';

const rate = {
  cityCode: 'XIAN',
  vehicleType: 'STANDARD',
  baseFen: 1100,
  includedMeters: 3000,
  perKmFen: 200,
  perMinuteFen: 10,
};

test('试算显式使用北京时间，修改输入后清除旧结果', async () => {
  const price = vi.fn().mockResolvedValue({
    currentVersion: 1,
    current: { amountFen: 1500 },
    proposed: { amountFen: 2100 },
    supplements: { nightFen: 200, holidayFen: 300 },
    changeFen: 600,
  });
  const view = mount(PricePolicies, { props: { client: { price }, rate } });
  const [policy, trial] = view.findAll('form');
  await policy.findAll('input')[2].setValue(200);
  await policy.findAll('input')[3].setValue(300);
  await policy.findAll('input')[4].setValue('2027-01-01，2027-01-02');
  await trial.find('input[type="datetime-local"]').setValue('2027-01-01T22:00');
  await trial.trigger('submit');
  await flushPromises();
  expect(price).toHaveBeenCalledWith(
    '/policies/simulate',
    'POST',
    expect.objectContaining({
      at: '2027-01-01T14:00:00.000Z',
      distanceMeters: 5000,
      durationSeconds: 600,
      candidate: {
        rate,
        effectiveAt: null,
        schedule: {
          nightStart: 22,
          nightEnd: 6,
          nightFen: 200,
          holidayFen: 300,
          holidayDates: ['2027-01-01', '2027-01-02'],
        },
      },
    }),
  );
  expect(trial.find('.total:last-child').text()).toContain('6.00');
  await trial.find('input').setValue(8000);
  expect(trial.find('dl').exists()).toBe(false);
});

test('按草稿状态展示操作，审核后重新读取服务端状态', async () => {
  const draft = {
    id: 'test',
    state: 'DRAFT',
    createdBy: 7,
    createdAt: '2027-01-01T00:00:00Z',
    draft: { rate, schedule: { nightStart: 22, nightEnd: 6, nightFen: 200, holidayFen: 0, holidayDates: [] } },
  };
  const price = vi
    .fn()
    .mockResolvedValueOnce(draft)
    .mockResolvedValueOnce([draft])
    .mockResolvedValueOnce({})
    .mockResolvedValueOnce([{ ...draft, state: 'APPROVED' }]);
  const view = mount(PricePolicies, { props: { client: { price }, rate } });
  await view.find('form').trigger('submit');
  await flushPromises();
  expect(view.text()).not.toContain('发布方案');
  await view
    .findAll('button')
    .find((item) => item.text() === '审核通过')
    .trigger('click');
  await flushPromises();
  expect(price).toHaveBeenCalledWith('/policies/test/APPROVE', 'POST');
  expect(view.text()).toContain('发布方案');
  await view.setProps({ rate: { ...rate, vehicleType: 'LARGE' } });
  expect(view.find('li').exists()).toBe(false);
});

test('起步费扣除明列的附加费，避免重复展示', () => {
  const fare = { baseFen: 1600, nightFen: 200, holidayFen: 300, amountFen: 2100 };
  const view = mount(FareDetails, { props: { fare } });
  expect(view.find('dd').text()).toContain('11.00');
  expect(view.text()).toContain('夜间附加费');
  expect(view.text()).toContain('节假日附加费');
});
