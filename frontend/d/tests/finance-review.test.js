import { mount, flushPromises } from '@vue/test-utils';
import { expect, test, vi } from 'vitest';
import Admin from '../src/Admin.vue';
import Driver from '../src/Driver.vue';

const history = {
  id: 3,
  operation: 'PAYMENT',
  referenceId: 'pay-1',
  actorId: null,
  source: 'CALLBACK',
  fromStatus: 'UNKNOWN',
  toStatus: 'SUCCESS',
  amountFen: 2000,
  createdAt: '2026-12-13T01:00:00Z',
};

const posting = {
  ownerId: 31,
  kind: 'INCOME',
  referenceId: 'pay-1',
  debitAccount: 'CLEARING',
  creditAccount: 'AVAILABLE',
  amountFen: 2000,
  createdAt: history.createdAt,
};

function button(view, name) {
  return view.findAll('button').find((item) => item.text() === name);
}

async function openReview(finance) {
  const client = { price: vi.fn().mockResolvedValue([]), finance };
  const view = mount(Admin, { props: { client } });
  await flushPromises();
  expect(finance).not.toHaveBeenCalled();
  await button(view, '资金核查').trigger('click');
  await flushPromises();
  return view;
}

test('司机区分可提现、冻结、其中提现以及打款失败返还', async () => {
  const data = {
    '/wallet': { balanceFen: 1100, totalFen: 2000, frozenFen: 900, withdrawalFrozenFen: 600 },
    '/summary': { date: '2026-12-12', incomeFen: 2000, refundedFen: 0, netIncomeFen: 2000 },
    '/ledger/page?date=2026-12-12': {
      balanceChangeFen: 700,
      items: [{ kind: 'WITHDRAW_RELEASE', referenceId: 'w1', deltaFen: 700 }],
    },
    '/withdrawals/page': {
      items: [
        { id: 'w1', amountFen: 700, status: 'FAILED' },
        { id: 'w2', amountFen: 600, status: 'PROCESSING' },
      ],
    },
  };
  const client = { finance: vi.fn(async (path) => data[path]) };
  const view = mount(Driver, { props: { client } });
  await flushPromises();
  expect(view.text()).toContain('可提现余额¥11.00');
  expect(view.text()).toContain('冻结金额¥9.00');
  expect(view.text()).toContain('其中提现中 ¥6.00');
  expect(view.text()).toContain('钱包总额¥20.00');
  expect(view.text()).toContain('¥7.00　打款失败，金额已退回');
  expect(view.text()).toContain('¥6.00　打款中');
  expect(view.text()).toContain('¥7.00　提现退回');
});

test('金额互相抵消的两笔差异都能定位到单据、借贷分录及操作来源', async () => {
  const difference = {
    kind: 'INCOME',
    ownerId: 31,
    issue: '流水金额不符',
    expectedFen: 2000,
  };
  const data = {
    '/audit': [history],
    '/reconciliation/items': [
      { ...difference, orderId: 41, referenceId: 'pay-1', actualFen: 2100, differenceFen: 100 },
      { ...difference, orderId: 42, referenceId: 'pay-2', actualFen: 1900, differenceFen: -100 },
    ],
    '/audit?referenceId=pay-1': [history],
    '/journal?referenceId=pay-1': [posting],
  };
  const finance = vi.fn(async (path) => data[path]);
  const view = await openReview(finance);
  await button(view, '核对单据与账本').trigger('click');
  await flushPromises();
  const rows = view.findAll('[aria-label="逐笔差异"] li');
  expect(rows).toHaveLength(2);
  expect(rows[0].text()).toContain('订单 41');
  expect(rows[0].text()).toContain('差额 +¥1.00');
  expect(rows[1].text()).toContain('差额 -¥1.00');
  await rows[0].get('button').trigger('click');
  await flushPromises();
  expect(view.get('input').element.value).toBe('pay-1');
  expect(finance).toHaveBeenCalledWith('/audit?referenceId=pay-1');
  expect(finance).toHaveBeenCalledWith('/journal?referenceId=pay-1');
  expect(view.text()).toContain('借方 清算账户　贷方 可用余额');
  expect(view.text()).toContain('渠道回调');
  expect(view.text()).toContain('结果待核实 → 成功');
});

test('从审计记录查分录，改查别的单号失败时清除旧结果', async () => {
  const finance = vi.fn(async (path) => {
    if (path === '/journal?referenceId=pay-1') return [posting];
    if (path.includes('pay-2')) throw new Error('当前身份无权操作');
    return [history];
  });
  const view = await openReview(finance);
  await button(view, '查看记录 pay-1').trigger('click');
  await flushPromises();
  expect(view.text()).toContain('行程收入');
  await view.get('input').setValue('pay-2');
  expect(view.text()).not.toContain('行程收入');
  await view.get('form').trigger('submit');
  await flushPromises();
  expect(view.text()).toContain('当前身份无权操作');
  expect(view.text()).not.toContain('渠道回调');
});
