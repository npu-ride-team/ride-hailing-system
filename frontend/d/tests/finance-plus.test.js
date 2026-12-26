import { flushPromises, mount } from '@vue/test-utils';
import { expect, test, vi } from 'vitest';
import FinanceDashboard from '../src/components/FinanceDashboard.vue';
import FinanceIncidents from '../src/components/FinanceIncidents.vue';
import WithdrawalProgress from '../src/components/WithdrawalProgress.vue';
import { csv, fareRows, financeRows, refundRate, reportDays, tripRows } from '../src/financeFiles.js';

// The actual SVG chart is exercised in browser-demo.mjs, outside jsdom.
vi.mock('../src/components/FinanceTrend.vue', () => ({ __esModule: true, default: () => null }));

function button(view, name) {
  return view.findAll('button').find((item) => item.text() === name);
}
const days = [
  { date: '2026-12-10', paymentCount: 1, refundCount: 0, incomeFen: 2000, refundedFen: 0 },
  { date: '2026-12-11', paymentCount: 0, refundCount: 1, incomeFen: 0, refundedFen: 300 },
];

test('管理报表按角色切换净收，跨日扣回、表头和导出列保持一致', async () => {
  const split = [
    { ...days[0], platformFen: 400, driverFen: 1600, platformRefundFen: 0, driverRefundFen: 0 },
    { ...days[1], platformFen: 0, driverFen: 0, platformRefundFen: 60, driverRefundFen: 240 },
  ];
  const client = { finance: vi.fn().mockResolvedValue(split) };
  const view = mount(FinanceDashboard, { props: { client, role: 'ADMIN' } });
  await flushPromises();
  expect(view.get('.stats').text()).toContain('¥3.40');
  expect(view.get('thead').text()).toContain('平台退回');
  await button(view, '司机净收').trigger('click');
  expect(view.get('.stats').text()).toContain('¥13.60');
  expect(view.get('thead').text()).toContain('司机扣回');
  await button(view, '乘客实付').trigger('click');
  expect(view.get('.stats').text()).toContain('¥17.00');
  expect(client.finance).toHaveBeenCalledTimes(1);
  const rows = financeRows(reportDays(split, 'driver'), 'driver');
  expect(rows[0].slice(3)).toEqual(['司机分账（元）', '司机扣回（元）', '司机净收（元）', '扣回占比']);
  expect(rows[2]).toEqual(['2026-12-11', 0, 1, 0, 2.4, -2.4, '—']);
  const own = mount(FinanceDashboard, { props: { client, role: 'DRIVER' } });
  await flushPromises();
  expect(own.get('.stats').text()).toContain('¥13.60');
  expect(own.find('.report-mode').exists()).toBe(false);
});

test('报表使用累计金额计算退款占比，零收入日不除零，查询变化后不允许导出旧报表', async () => {
  const finance = vi.fn().mockResolvedValue(days);
  const view = mount(FinanceDashboard, { props: { client: { finance } } });
  await flushPromises();
  expect(finance).toHaveBeenCalledWith('/reports/daily?days=7');
  expect(view.text()).toContain('15.00%');
  expect(view.text()).toContain('¥17.00');
  expect(refundRate(days[1])).toBe('—');
  expect(financeRows(days)[2]).toEqual(['2026-12-11', 0, 1, 0, 3, -3, '—']);
  await view.get('input').setValue('2026-12-12');
  expect(button(view, '导出 Excel')).toBeUndefined();
  await view.get('form').trigger('submit');
  expect(finance).toHaveBeenCalledWith('/reports/daily?days=7&end=2026-12-12');
  await flushPromises();
  finance.mockResolvedValueOnce(days.map((day) => ({ ...day, incomeFen: 2 ** 52 })));
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('金额超出精度范围');
  expect(button(view, '导出 Excel')).toBeUndefined();
});

test('账单拆出起步费中的附加费、保留负差额并转义 CSV 公式和换行', () => {
  const quote = { baseFen: 1000, timeFen: 200, distanceFen: 500, amountFen: 1700 };
  const bill = {
    baseFen: 1300,
    timeFen: 100,
    distanceFen: 200,
    amountFen: 1600,
    nightFen: 200,
    holidayFen: 100,
    measurementRef: ' =2+3',
    routeId: 'r,"1"\n',
  };
  const rows = fareRows({ quote, bill });
  expect(rows[1]).toEqual(['基础起步费', 10, 10, 0]);
  expect(rows[2]).toEqual(['夜间加价', 0, 2, 2]);
  expect(rows[3]).toEqual(['节假日加价', 0, 1, 1]);
  expect(rows.at(-1)).toEqual(['合计', 17, 16, -1]);
  const text = csv([...tripRows({ quote, bill }), ...rows]);
  expect(text).toContain("' =2+3");
  expect(text).toContain('"r,""1""\n"');
  expect(text).toContain('"合计",17,16,-1\r\n');
});

test('异常处理仅对通知开放重投，二次验证后刷新并清空密码', async () => {
  const clean = { records: [], differences: { count: 0, items: [] } };
  const incidents = {
    ...clean,
    records: [
      {
        orderId: 41,
        kind: 'PAYMENT',
        status: 'UNKNOWN',
        referenceId: 'pay-1',
        amountFen: 2000,
      },
      {
        orderId: 41,
        kind: 'REFUND_SUCCEEDED',
        status: 'DEAD',
        referenceId: 'event-2',
        amountFen: 300,
      },
    ],
  };
  const finance = vi
    .fn()
    .mockResolvedValueOnce(clean)
    .mockResolvedValueOnce(incidents)
    .mockResolvedValueOnce({ state: 'READY' })
    .mockResolvedValueOnce(clean);
  const view = mount(FinanceIncidents, { props: { client: { finance } } });
  await flushPromises();
  await view.get('input').setValue('41');
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(finance).toHaveBeenCalledWith('/incidents?orderId=41');
  expect(view.text()).toContain('结果待核实');
  expect(view.findAll('li button')).toHaveLength(1);
  await button(view, '重投通知').trigger('click');
  await view.get('input[type=password]').setValue('secret');
  await view.get('li form').trigger('submit');
  await flushPromises();
  expect(finance).toHaveBeenCalledWith('/outbox/event-2/replay', 'POST', {
    password: 'secret',
  });
  expect(view.find('input[type=password]').exists()).toBe(false);
  expect(view.text()).toContain('暂无待核实或失败记录');
});

test('司机主动查看审核轨迹，失败重查会清空之前的结果', async () => {
  const finance = vi
    .fn()
    .mockResolvedValueOnce([
      { source: 'ADMIN', toStatus: 'PROCESSING', createdAt: '2026-12-10T16:00:00Z' },
      { source: 'SAGA', toStatus: 'FAILED', createdAt: '2026-12-10T16:02:00Z' },
    ])
    .mockRejectedValueOnce(new Error('无权限'));
  const view = mount(WithdrawalProgress, { props: { client: { finance }, id: 'wd-1' } });
  expect(finance).not.toHaveBeenCalled();
  await button(view, '查看提现进度').trigger('click');
  await flushPromises();
  expect(finance).toHaveBeenCalledWith('/withdrawals/wd-1/timeline');
  expect(view.text()).toContain('财务审核　打款中');
  expect(view.text()).toContain('模拟渠道　打款失败，金额已退回');
  await button(view, '刷新进度').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('无权限');
  expect(view.text()).not.toContain('打款中');
});
