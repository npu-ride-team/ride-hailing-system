import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { afterEach, expect, test, vi } from 'vitest';

const template = readFileSync(resolve('../../backend/src/main/resources/static/finance.html'), 'utf8');
const get = (id) => document.getElementById(id);

afterEach(() => {
  history.replaceState(null, '', '/');
  document.body.replaceChildren();
  sessionStorage.clear();
  vi.unstubAllGlobals();
  vi.resetModules();
});

test('乘客支付丢失响应，刷新后只查账，手动重试复用原键，成功后不再付款', async () => {
  history.replaceState(null, '', '/finance.html?orderId=15');
  let network = true;
  let paid = false;
  const keys = [];
  const requestKey = vi.fn(() => 'attempt-' + (keys.length + 1));
  const api = async (path, method, data) => {
    if (!network) throw Error('断线');
    if (path === '/auth/me') return { id: 12, role: 'PASSENGER' };
    if (path === '/finance/wallet') return { balance: 20, default_channel: 'WECHAT' };
    if (path.startsWith('/finance/passenger-statement?'))
      return { items: [], total: 0, page: 1, size: 12, paid: 0, refunded: 0, net: 0, openCount: 0 };
    if (path.startsWith('/finance/ledger?')) return { items: [], total: 0, page: 1, size: 12 };
    if (path === '/finance/orders/15/checkout') {
      return {
        amount: 18,
        orderId: 15,
        status: paid ? 'SUCCESS' : 'UNPAID',
        canPay: !paid,
        distanceKm: 4,
        durationMinutes: 10,
        billId: 'sample',
      };
    }
    if (path === '/finance/orders/15/payments' && method === 'POST') {
      keys.push(data.requestKey);
      if (keys.length === 1) {
        network = false;
        throw Error('断线');
      }
      paid = true;
      return { order_id: 15, id: 'tx-15', status: 'SUCCESS', amount: 18 };
    }
    throw Error(path);
  };
  vi.stubGlobal('ui', {
    requestKey,
    api,
    token: 'test',
    mode: Promise.resolve(true),
    identity: vi.fn(),
    notice: vi.fn(),
    table: vi.fn(),
    money: String,
  });
  async function open() {
    document.documentElement.innerHTML = template;
    const scripts = ['wallet-book.js', 'finance.js']
      .map((name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8'))
      .join('\n');
    new Function(scripts)();
    await vi.waitFor(() => expect(get('paymentStatus').dataset.state).toBe('UNPAID'));
  }
  await open();
  get('paymentForm').requestSubmit();
  get('paymentForm').requestSubmit();
  await vi.waitFor(() => expect(get('paymentStatus').dataset.state).toBe('error'));
  expect(keys).toEqual(['attempt-1']);
  expect(sessionStorage.getItem('ride.finance.12.payment.15')).toBe('attempt-1');
  network = true;
  vi.resetModules();
  await open();
  expect(keys).toHaveLength(1);
  get('paymentForm').requestSubmit();
  await vi.waitFor(() => expect(get('paymentStatus').dataset.state).toBe('SUCCESS'));
  expect(keys).toEqual(['attempt-1', 'attempt-1']);
  expect(requestKey).toHaveBeenCalledTimes(1);
  expect(sessionStorage.getItem('ride.finance.12.payment.15')).toBeNull();
  expect(get('paymentForm').querySelector('[type=submit]').disabled).toBe(true);
});
