import { mount, flushPromises } from '@vue/test-utils';
import { expect, test, vi } from 'vitest';
import Driver from '../src/Driver.vue';
import WithdrawalList from '../src/components/WithdrawalList.vue';

const entry = (referenceId) => ({ referenceId, kind: 'INCOME', deltaFen: 200 });
const withdrawal = (id, status = 'PENDING') => ({ id, ownerId: 31, status, amountFen: 200 });
const button = (view, text) => view.findAll('button').find((b) => b.text() === text);

test('司机流水的日期与日汇总一致，翻页保留记录，切换类型或日期重置游标', async () => {
  const finance = vi.fn(async (path) => {
    if (path === '/wallet') return { balanceFen: 800 };
    if (path === '/withdrawals/page') return { items: [withdrawal('wd1')], nextCursor: '555:wd1' };
    if (path === '/withdrawals/page?cursor=555%3Awd1') return { items: [withdrawal('wd0')] };
    if (path.startsWith('/summary')) return { date: path.split('=')[1] || '2026-12-13', netIncomeFen: 400 };
    if (path === '/ledger/page?date=2026-12-13') {
      return { balanceChangeFen: 100, items: [entry('ref1')], nextCursor: '123:1' };
    }
    if (path === '/ledger/page?date=2026-12-13&cursor=123%3A1') {
      return { balanceChangeFen: 100, items: [entry('ref2')] };
    }
    if (path === '/ledger/page?date=2026-12-13&kind=INCOME') {
      return { balanceChangeFen: 100, items: [entry('new-filter')], nextCursor: '123:2' };
    }
    if (path === '/ledger/page?date=2026-12-12&kind=INCOME') return { balanceChangeFen: 0, items: [] };
    throw Error(path);
  });
  const view = mount(Driver, { props: { client: { finance } } });
  await flushPromises();
  expect(view.text()).toContain('当日净收入¥4.00');
  expect(view.text()).toContain('可提现余额¥8.00');
  expect(view.text()).toContain('可提现余额变动 ¥1.00');
  await button(view, '加载更多流水').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('ref1');
  expect(view.text()).toContain('ref2');
  expect(button(view, '加载更多流水')).toBeUndefined();
  await view.get('select').setValue('INCOME');
  await flushPromises();
  expect(view.text()).toContain('new-filter');
  expect(view.text()).not.toContain('ref2');
  await view.get('input[type=date]').setValue('2026-12-12');
  await flushPromises();
  expect(finance).toHaveBeenCalledWith('/summary?date=2026-12-12');
  expect(finance).toHaveBeenCalledWith('/ledger/page?date=2026-12-12&kind=INCOME');
  expect(view.text()).toContain('当日暂无符合条件的流水');
  await button(view, '加载更多提现').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('wd1');
  expect(view.text()).toContain('wd0');
});

test('管理员的超时提醒独立于筛选和单号查询，仅待审核申请允许操作', async () => {
  const alerts = { minutes: 30, pending: 1, processing: 1 };
  const finance = vi.fn(async (path) => {
    if (path === '/withdrawals/page?status=PENDING')
      return { alerts, items: [withdrawal('recent')], nextCursor: '123:recent' };
    if (path === '/withdrawals/page?status=PENDING&cursor=123%3Arecent')
      return { alerts, items: [withdrawal('earlier')] };
    if (path === '/withdrawals/page?status=PROCESSING&overdue=true')
      return { alerts, items: [withdrawal('late', 'PROCESSING')] };
    if (path === '/withdrawals/page?id=historical') return { alerts, items: [withdrawal('historical', 'REJECTED')] };
    if (path === '/withdrawals/page?status=PENDING&overdue=true') return { alerts, items: [withdrawal('old')] };
    throw Error(path);
  });
  const view = mount(WithdrawalList, { props: { client: { finance }, admin: true } });
  await flushPromises();
  await button(view, '加载更多提现').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('earlier');
  await button(view, '超时打款中 1').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('late');
  expect(button(view, '批准')).toBeUndefined();
  await view.get('input').setValue('historical');
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('已驳回');
  expect(button(view, '驳回')).toBeUndefined();
  await button(view, '超时待审核 1').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('old');
  expect(view.text()).not.toContain('historical');
  await button(view, '批准').trigger('click');
  expect(view.emitted('review')[0]).toEqual(['old', true]);
});
