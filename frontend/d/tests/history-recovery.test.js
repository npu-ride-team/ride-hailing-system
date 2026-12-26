import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8');
const id = (name) => document.getElementById(name);
const rows = () => [...id('historyList').querySelectorAll('button[data-order-id]')].map((b) => b.dataset.orderId);
const page = (ids, nextBeforeId = null) => ({ items: ids.map((key) => order(key)), nextBeforeId });
const initial = ['104', '103'];

function order(key, version = 3) {
  return {
    id: key,
    createdAt: '2026-12-01T08:00:00Z',
    version,
    status: 'ACCEPTED',
    city: '西安',
    origin: '西安北站',
    destination: '钟楼',
    passenger: '测试乘客',
    driver: '测试司机',
    distanceKm: 12.5,
    amount: 28,
    quoteAmount: 28,
    billId: null,
    billAmount: null,
    actualKm: null,
    actualMinutes: null,
    paymentStatus: null,
    paidAmount: null,
    refundedAmount: null,
    plate: '陕A12345',
    vehicleType: 'STANDARD',
    vehicleInfo: '白色 测试车型',
    serviceType: 'STANDARD',
    pendingRefund: false,
  };
}

function details(key, version) {
  const row = order(key, version);
  return {
    order: row,
    events: [
      { action: 'CREATE', createdAt: row.createdAt },
      { action: 'accept', createdAt: '2026-12-01T08:01:00Z' },
    ],
    cancellation: null,
    canCancel: true,
  };
}

async function historyPage(role = 'PASSENGER', first = page(initial)) {
  const html = new DOMParser().parseFromString(read('history.html'), 'text/html');
  document.body.replaceChildren(...html.body.children);
  const dialog = id('historyDetail');
  dialog.showModal = () => (dialog.open = true);
  dialog.close = () => {
    dialog.open = false;
    dialog.dispatchEvent(new Event('close'));
  };
  const browser = new EventTarget();
  browser.location = new URL('http://localhost/history.html');
  const list = vi.fn().mockResolvedValue(first);
  const detail = vi.fn(async (key) => details(key));
  const cancel = vi.fn();
  const today = vi
    .fn()
    .mockResolvedValue({ acceptedCount: 1, income: 36, refunds: 0, netIncome: 36, onlineSeconds: 3600 });
  const api = async (path, method = 'GET', body) => {
    if (method === 'POST') return cancel(path, body);
    if (path === '/auth/me') return { id: 1, role };
    if (path === '/order-history/today') return today();
    const url = new URL(path, browser.location);
    if (url.pathname === '/order-history') return list(Object.fromEntries(url.searchParams));
    if (/^\/order-history\/\d+$/.test(path)) return detail(path.split('/').at(-1));
    throw Error('未预期的请求 ' + path);
  };
  const ui = {
    token: 'test',
    mode: Promise.resolve(true),
    identity: async () => (id('workspace').hidden = false),
    api,
    notice: vi.fn(),
    date: String,
    money: (value) => '¥' + Number(value).toFixed(2),
    displayStop: String,
  };
  new Function('ui', 'window', 'location', read('history.js'))(ui, browser, browser.location);
  await flushPromises();
  expect(rows()).toEqual(initial);
  return { list, detail, cancel, today, dialog };
}

function edit(name, value) {
  id(name).value = value;
  id(name).dispatchEvent(new Event('input', { bubbles: true }));
}

async function click(name) {
  id(name).click();
  await flushPromises();
}

afterEach(() => document.body.replaceChildren());

test.each(['PASSENGER', 'DRIVER', 'ADMIN'])('%s 查询失败保留旧行，重试只使用已提交的条件', async (role) => {
  const { list, today } = await historyPage(role);
  expect(today).toHaveBeenCalledTimes(role === 'DRIVER' ? 1 : 0);
  expect(id('historyPassenger').disabled).toBe(role !== 'ADMIN');
  list.mockRejectedValueOnce(Error('暂时不可用')).mockResolvedValueOnce(page(['92']));
  edit('historyOrderId', '92');
  await click('historySearch');
  expect(list.mock.calls[1][0]).toMatchObject({ orderId: '92' });
  expect(rows()).toEqual(initial);
  expect(id('historyError').hidden).toBe(false);
  expect(id('orderEmpty').hidden).toBe(true);
  edit('historyOrderId', '91');
  await click('historyRetry');
  expect(list.mock.calls[2]).toEqual(list.mock.calls[1]);
  expect(rows()).toEqual(['92']);
  expect(id('historyError').hidden).toBe(true);
});

test.each(['historyRefresh', 'historySearch'])('%s 校验编号和起止日期，保留合法长整型编号的精度', async (action) => {
  const { list } = await historyPage('ADMIN');
  for (const [key, from, to] of [
    ['0', '', ''],
    ['9223372036854775808', '', ''],
    ['', '2026-12-02', '2026-12-01'],
    ['', '0999-12-31', ''],
    ['', '', '9999-01-01'],
  ]) {
    edit('historyOrderId', key);
    edit('historyFrom', from);
    edit('historyTo', to);
    await click(action);
    expect(list, [key, from, to].join(' ')).toHaveBeenCalledTimes(1);
    expect(rows()).toEqual(initial);
  }
  const orderId = '9223372036854775807';
  list.mockResolvedValueOnce(page([orderId]));
  edit('historyOrderId', orderId);
  edit('historyFrom', '2026-12-01');
  edit('historyTo', '2026-12-01');
  await click(action);
  expect(list.mock.calls[1][0]).toMatchObject({ orderId, from: '2026-12-01', to: '2026-12-01' });
  expect(rows()).toEqual([orderId]);
});

test.each(['成功', '失败'])('旧查询迟到%s时不能覆盖新结果', async (outcome) => {
  const { list } = await historyPage();
  const old = Promise.withResolvers();
  list.mockReturnValueOnce(old.promise).mockResolvedValueOnce(page(['102']));
  edit('historyOrderId', '101');
  await click('historySearch');
  edit('historyOrderId', '102');
  await click('historySearch');
  expect(rows()).toEqual(['102']);
  if (outcome === '成功') old.resolve(page(['101']));
  else old.reject(Error('旧查询失败'));
  await flushPromises();
  expect(rows()).toEqual(['102']);
  expect(id('historyError').hidden).toBe(true);
  expect(id('historyList').getAttribute('aria-busy')).toBe('false');
});

test('翻页失败重试同一游标，合并重叠行后可以继续翻页', async () => {
  const { list } = await historyPage('DRIVER', page(initial, '103'));
  list
    .mockRejectedValueOnce(Error('翻页失败'))
    .mockResolvedValueOnce(page(['103', '102'], '102'))
    .mockResolvedValueOnce(page(['101']));
  await click('historyMore');
  expect(list.mock.calls[1][0].beforeId).toBe('103');
  expect(rows()).toEqual(initial);
  expect(id('historyError').hidden).toBe(false);
  await click('historyRetry');
  expect(list.mock.calls[2]).toEqual(list.mock.calls[1]);
  expect(rows()).toEqual(['104', '103', '102']);
  expect(id('historyError').hidden).toBe(true);
  await click('historyMore');
  expect(list.mock.calls[3][0].beforeId).toBe('102');
  expect(rows()).toEqual(['104', '103', '102', '101']);
  expect(id('historyMore').hidden).toBe(true);
});

test.each([
  ['PASSENGER', '服务不可用', { status: 503 }],
  ['DRIVER', '请求超时，请先核对操作结果，勿重复提交。', { transport: true }],
  ['ADMIN', '当前状态不能取消订单', { status: 409 }],
])('%s 取消请求异常（%s）后只允许刷新核对，原因只保留在同一订单', async (role, message, failure) => {
  const { detail, cancel, dialog } = await historyPage(role);
  const pending = Promise.withResolvers();
  cancel.mockReturnValueOnce(pending.promise);
  id('historyList').querySelector('[data-order-id="104"]').click();
  await flushPromises();
  expect(id('historyCancel').hidden).toBe(false);
  id('historyCancel').open = true;
  const reason = '行程安排变更';
  edit('historyReason', reason);
  await click('confirmHistoryCancel');
  expect(id('confirmHistoryCancel').disabled).toBe(true);
  id('historyCancelForm').requestSubmit();
  pending.reject(Object.assign(Error(message), failure));
  await flushPromises();
  expect(id('confirmHistoryCancel').disabled).toBe(true);
  expect(id('historyCancelError').textContent).toContain('刷新');
  id('historyCancelForm').requestSubmit();
  await flushPromises();
  expect(cancel.mock.calls).toEqual([['/orders/104/cancel', { expectedVersion: 3, reason }]]);
  expect(detail.mock.calls).toEqual([['104']]);

  detail.mockResolvedValueOnce(details('104', 4));
  await click('reloadDetail');
  expect(detail.mock.calls).toEqual([['104'], ['104']]);
  expect(id('historyReason').value).toBe(reason);
  expect(id('confirmHistoryCancel').disabled).toBe(false);
  expect(id('historyCancelError').textContent).toBe('');
  expect(cancel).toHaveBeenCalledTimes(1);
  dialog.close();
  id('historyList').querySelector('[data-order-id="103"]').click();
  await flushPromises();
  expect(detail).toHaveBeenLastCalledWith('103');
  expect(id('historyCancel').hidden).toBe(false);
  expect(id('historyReason').value).toBe('');
});

test('取消回包丢失后刷新发现订单已取消，收起取消入口并同步原列表', async () => {
  const { detail, cancel } = await historyPage();
  id('historyList').querySelector('[data-order-id="104"]').click();
  await flushPromises();
  id('historyCancel').open = true;
  cancel.mockRejectedValueOnce(Error('网络已断开，请在恢复后核对操作结果。'));
  await click('confirmHistoryCancel');
  expect(id('confirmHistoryCancel').disabled).toBe(true);

  const result = details('104', 4);
  result.order.status = 'CANCELLED';
  result.canCancel = false;
  result.cancellation = { actorRole: 'PASSENGER', priorStatus: 'ACCEPTED', reason: '' };
  result.events.push({ action: 'cancel', createdAt: '2026-12-01T08:02:00Z' });
  detail.mockResolvedValueOnce(result);
  await click('reloadDetail');
  expect(id('detailStatus').textContent).toContain('已取消');
  expect(id('historyCancel').hidden).toBe(true);
  expect(id('historyList').querySelector('[data-order-id="104"]').closest('section').dataset.state).toBe('CANCELLED');
  expect(cancel).toHaveBeenCalledTimes(1);
});

test('取消已确认后，慢查询不能将订单放回进行中列表', async () => {
  const { list, detail, cancel } = await historyPage();
  edit('historyStatus', 'ACTIVE');
  await click('historySearch');
  const pending = Promise.withResolvers();
  list.mockReturnValueOnce(pending.promise);
  await click('historyRefresh');
  id('historyList').querySelector('[data-order-id="104"]').click();
  await flushPromises();
  id('historyCancel').open = true;
  cancel.mockResolvedValueOnce({ id: 104, version: 4, status: 'CANCELLED' });
  detail.mockRejectedValueOnce(Error('详情不可用'));
  await click('confirmHistoryCancel');
  expect(id('detailStatus').textContent).toContain('已取消');
  expect(id('historyCancel').hidden).toBe(true);
  pending.resolve(page(initial));
  await flushPromises();
  expect(rows()).toEqual(['103']);
  expect(id('historyInfo').textContent).toContain('1 条');
});

test('正在取消时关闭并重开同一单不能绕过提交锁，换单后不显示旧错误', async () => {
  const { cancel, dialog } = await historyPage();
  const pending = Promise.withResolvers();
  cancel.mockReturnValueOnce(pending.promise);
  const open = async (key) => {
    id('historyList')
      .querySelector('[data-order-id="' + key + '"]')
      .click();
    await flushPromises();
  };
  await open('104');
  id('historyCancel').open = true;
  edit('historyReason', '更改时间');
  await click('confirmHistoryCancel');
  dialog.close();
  await open('104');
  expect(id('reloadDetail').disabled).toBe(true);
  id('historyCancelForm').requestSubmit();
  dialog.close();
  await open('103');
  pending.reject(Error('旧请求错误'));
  await flushPromises();
  expect(cancel).toHaveBeenCalledTimes(1);
  expect(id('historyCancelError').textContent).toBe('');
  expect(id('historyReason').value).toBe('');
  expect(id('confirmHistoryCancel').disabled).toBe(false);
});

test('翻页游标停滞不追加内容或触发自动重试', async () => {
  const { list } = await historyPage('ADMIN', page(initial, '103'));
  list.mockResolvedValueOnce(page(['103'], '103'));
  await click('historyMore');
  expect(id('historyMore').hidden).toBe(true);
  expect(id('historyError').hidden).toBe(false);
  expect(rows()).toEqual(initial);
  expect(list).toHaveBeenCalledTimes(2);
});

test('司机今日统计独立重试，更新失败时保留上次数据和新订单结果', async () => {
  const { today, list } = await historyPage('DRIVER');
  const previous = id('historyStats').textContent;
  today.mockRejectedValueOnce(Error('统计不可用'));
  list.mockResolvedValueOnce(page(['91']));
  edit('historyOrderId', '91');
  await click('historySearch');
  expect(id('historyStats').textContent).toBe(previous);
  expect(id('statsInfo').textContent).toContain('上次结果');
  expect(id('statsRetry').hidden).toBe(false);
  await click('statsRetry');
  expect(id('statsRetry').hidden).toBe(true);
  expect(today).toHaveBeenCalledTimes(3);
  expect(list).toHaveBeenCalledTimes(2);
  expect(rows()).toEqual(['91']);
});
