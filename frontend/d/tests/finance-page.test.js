import { afterEach, expect, test, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

// 一体化入口使用 Spring 静态财务页。此处只替换网络和公共表格，使用真实模板、表单与交互。
const html = readFileSync(resolve('../../backend/src/main/resources/static/finance.html'), 'utf8');
const scripts = ['finance-admin.js', 'earnings.js', 'wallet-book.js', 'finance.js']
  .map((name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8'))
  .join('\n');
const get = (id) => document.getElementById(id);

function table(id, columns, rows) {
  const body = document.createElement('tbody');
  get(id).replaceChildren(body);
  for (const cells of rows) {
    const row = body.insertRow();
    for (const cell of cells) row.insertCell().textContent = cell;
  }
}

async function open(role, handler) {
  history.replaceState(null, '', '/finance.html');
  document.documentElement.innerHTML = html;
  vi.stubGlobal('scrollTo', vi.fn());
  const dialog = get('moneyDialog');
  dialog.showModal = () => {
    dialog.open = true;
  };
  dialog.close = () => {
    dialog.open = false;
    dialog.onclose?.();
  };
  const api = vi.fn(async (path, method, data) => {
    if (path === '/auth/me') return { role };
    if (path === '/finance/summary') return { income: 18, refunded: 0 };
    if (path.startsWith('/finance/ledger?')) return { items: [], total: 0, page: 1, size: 12 };
    if (path.startsWith('/finance/splits?')) return { items: [], total: 0, page: 1, size: 6 };
    if (path === '/finance/overview') {
      const today = { paid: 18, refunded: 3, platform_net: 3, driver_net: 12, payment_count: 1, refund_count: 1 };
      return {
        today,
        total: today,
        daily: [{ ...today, date: '2026-12-20' }],
        cities: [],
        orders: [],
        pending: { payments: { total: 0 }, refunds: { total: 1 }, withdrawals: { total: 1 } },
      };
    }
    return handler(path, method, data);
  });
  const notice = vi.fn();
  vi.stubGlobal('ui', {
    api,
    notice,
    requestKey: () => 'req',
    token: 'test',
    mode: Promise.resolve(true),
    identity: vi.fn(),
    date: (s) => String(s),
    table,
    money: (n) => '¥' + Number(n).toFixed(2),
  });
  // 按财务页的加载顺序共享同一页面作用域。
  new Function(scripts)();
  await vi.waitFor(() => expect(get('balance').children.length).toBeGreaterThan(0));
  if (role === 'DRIVER') await vi.waitFor(() => expect(get('withdrawalPages').textContent).toContain('共'));
  return { api, notice };
}

afterEach(() => {
  document.body.replaceChildren();
  vi.unstubAllGlobals();
  vi.resetModules();
});

test('管理员在待处理对账行核对退款，提现驳回要求填写意见', async () => {
  const { api } = await open('ADMIN', (path) => {
    if (path.startsWith('/finance/reconciliation?')) {
      return {
        page: 1,
        total: 1,
        size: 12,
        items: [
          {
            kind: 'REFUND',
            ref_id: 'refund-5',
            order_id: 5,
            status: 'PENDING',
            amount: 3,
            issue: '退款待处理',
            note: '请核对冻结',
          },
        ],
      };
    }
    if (path.startsWith('/finance/withdrawals?')) {
      return {
        page: 1,
        total: 1,
        size: 12,
        items: [
          {
            id: 'withdrawal-1',
            status: 'PENDING',
            owner_id: 15,
            amount: 18,
            expected_at: '预计时间',
          },
        ],
      };
    }
    throw Error(path);
  });
  expect(get('ledgerPanel').hidden).toBe(true);
  expect(get('balance').textContent).toContain('平台净收入¥3.00');
  expect(get('balance').textContent).toContain('司机净收入¥12.00');
  expect(get('taskCount').textContent).toBe('2');
  expect(get('moneyAdmin').querySelector('input[type=password]')).toBeNull();
  for (const [id, source, expected, tab] of [
    ['reviewForm', 'withdrawalList', 'withdrawal-1', 'withdrawalPanel'],
    ['refundReview', 'reconcileRows', 'refund-5', 'reconciliation'],
  ]) {
    get('moneyNav')
      .querySelector('[href="#' + tab + '"]')
      .click();
    await vi.waitFor(() => expect(get(source).querySelector('button')).toBeTruthy());
    get(source).querySelector('button').click();
    const form = get(id);
    expect(get('moneyDialog').open).toBe(true);
    expect(form.elements.id.readOnly).toBe(true);
    expect(form.elements.id.value).toBe(expected);
    expect(form.elements.approved.value).toBe('');
    form.elements.approved.value = '拒绝';
    form.elements.approved.dispatchEvent(new Event('change'));
    expect(form.elements.reason.required).toBe(true);
    get('closeMoney').click();
    expect(get(id)).toBeNull();
  }
  expect(get('reconcileRows').textContent).toContain('退款待处理');
  expect(api.mock.calls.some(([url]) => url.includes('withdrawals?status=PENDING'))).toBe(true);
});

test('司机页预留待退款余额，能翻页查看驳回时间与原因', async () => {
  await open('DRIVER', (path) => {
    if (path === '/finance/wallet')
      return {
        balance: 18,
        withdrawable: 15,
        pending_refunds: 3,
        withdrawal_hold: 0,
        today_income: 18,
        today_refunds: 0,
        today_net: 18,
      };
    if (path.startsWith('/finance/reports/daily?'))
      return [{ date: '2026-12-20', paymentCount: 1, driverFen: 1800, driverRefundFen: 0 }];
    if (path === '/finance/payout-account') return { accountLabel: '教学账户' };
    if (path.startsWith('/finance/withdrawals?')) {
      const page = Number(new URL(path, location.origin).searchParams.get('page'));
      return {
        page,
        total: 13,
        size: 12,
        items: [
          {
            id: 'W' + page,
            status: 'REJECTED',
            owner_id: 15,
            amount: 2,
            reviewed_at: '2026-12-20',
            reason: '复核原因' + page,
          },
        ],
      };
    }
    throw Error(path);
  });
  expect(get('balance').textContent).toContain('可提现余额¥15.00');
  expect(get('earnSummary').textContent).toContain('¥18.00');
  get('cashAll').click();
  expect(get('withdrawForm').elements.amount.value).toBe('15.00');
  expect(get('reconciliation').hidden).toBe(true);
  expect(get('withdrawalList').textContent).toContain('复核原因1');
  get('withdrawalPages').querySelector('button:last-child').click();
  await vi.waitFor(() => expect(get('withdrawalList').textContent).toContain('复核原因2'));
});
