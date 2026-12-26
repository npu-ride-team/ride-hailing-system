import { mount, flushPromises } from '@vue/test-utils';
import { afterEach, expect, test, vi } from 'vitest';
import FundsPortal from '../src/FundsPortal.vue';

vi.mock('../src/components/FinanceTrend.vue', () => ({ __esModule: true, default: () => null }));

async function open(path, responses) {
  history.replaceState({}, '', path);
  sessionStorage.setItem('ride.token', 'browser-test');
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url, opts) => {
      expect(opts.headers.Authorization).toBe('Bearer browser-test');
      return { ok: true, text: async () => JSON.stringify(responses[url]) };
    }),
  );
  const page = mount(FundsPortal);
  await flushPromises();
  return page;
}

afterEach(() => {
  vi.unstubAllGlobals();
  sessionStorage.clear();
  history.replaceState({}, '', '/');
});

test.each(['ADMIN', 'DRIVER'])('统一工作台使用 %s 身份的单体日报，不创建第二份令牌', async (role) => {
  const page = await open('/funds/', {
    '/api/auth/me': { role },
    '/api/finance/reports/daily?days=7': [
      { date: '2026-12-18', incomeFen: 1800, refundedFen: 300, paymentCount: 1, refundCount: 1 },
    ],
  });
  expect(page.text()).toContain('¥15.00');
  expect(page.text()).toContain('导出 Excel');
  expect(page.find('input[type=password]').exists()).toBe(false);
  expect(sessionStorage.getItem('ride.d.session')).toBeNull();
});

test('乘客按实际结算金额展示预估差异、支付凭证与退款', async () => {
  const quote = {
    id: 'q',
    amountFen: 1400,
    baseFen: 1000,
    timeFen: 0,
    distanceFen: 400,
    durationSeconds: 600,
    distanceMeters: 5000,
  };
  const bill = { ...quote, id: 'b', orderId: '2', amountFen: 1800, distanceFen: 800 };
  const page = await open('/funds/?orderId=2', {
    '/api/auth/me': { role: 'PASSENGER' },
    '/api/finance/orders/2/explanation': {
      order: {
        id: '2',
        origin: '学校',
        destination: '车站',
        createdAt: '2026-12-18T10:10:12+08:00',
      },
      quote,
      bill,
      change: { baseFen: 0, timeFen: 0, distanceFen: 400, amountFen: 400 },
    },
    '/api/finance/orders/2/checkout': {
      billId: 'b',
      paymentId: 'p',
      status: 'SUCCESS',
      refunded: 3,
      refundable: 15,
    },
    '/api/finance/orders/2/payments/p/receipt': {
      id: 'p',
      billId: 'b',
      orderId: '2',
      amountFen: 1800,
      status: 'SUCCESS',
      channel: 'WECHAT',
      paidAt: '2026-12-18T12:10:12+08:00',
    },
  });
  expect(page.text()).toContain('实际车费比预估多 ¥4.00');
  expect(page.text()).toContain('¥15.00');
  expect(page.text()).not.toContain('收入报表');
  await page
    .findAll('button')
    .find((b) => b.text() === '查看支付凭证')
    .trigger('click');
  await flushPromises();
  expect(page.text()).toContain('下载支付凭证 CSV');
  expect(page.text()).toContain('模拟微信');
});

test('在途退款保留在已付金额中，且不能当作已退', async () => {
  const bill = {
    id: 'bill7',
    amountFen: 1800,
    distanceMeters: 5200,
    durationSeconds: 900,
    baseFen: 1000,
    timeFen: 100,
    distanceFen: 800,
    adjustmentFen: -100,
  };
  const page = await open('/funds/?orderId=7', {
    '/api/auth/me': { role: 'DRIVER' },
    '/api/finance/orders/7/explanation': {
      order: { id: '7', origin: '学校', destination: '车站', createdAt: '2026-12-18T10:10:12+08:00' },
      quote: { ...bill, adjustmentFen: 0, amountFen: 1900 },
      bill,
      change: { amountFen: -100, baseFen: 0, timeFen: 0, distanceFen: 0, adjustmentFen: -100 },
    },
    '/api/finance/orders/7/checkout': {
      billId: 'bill7',
      status: 'SUCCESS',
      refundStatus: 'PENDING',
      refunded: 2,
      pendingRefund: 3,
      refundable: 13,
    },
  });
  expect(page.text()).toContain('退款处理中');
  expect(page.text()).toContain('账单更正');
  expect(page.text()).toContain('¥16.00');
  expect(page.text()).not.toContain('¥13.00');
  expect(page.text()).not.toContain('查看支付凭证');
});
