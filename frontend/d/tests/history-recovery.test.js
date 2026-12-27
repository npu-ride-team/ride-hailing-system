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

async function historyPage(role = 'PASSENGER', first = page(initial), path = '/history.html') {
  const html = new DOMParser().parseFromString(read('history.html'), 'text/html');
  document.body.replaceChildren(...html.body.children);
  const dialog = id('historyDetail');
  dialog.showModal = () => (dialog.open = true);
  dialog.close = () => {
    dialog.open = false;
    dialog.dispatchEvent(new Event('close'));
  };
  const browser = new EventTarget();
  browser.location = new URL(path, 'http://localhost');
  const confirm = vi.fn().mockReturnValue(true);
  browser.confirm = confirm;
  const replaceState = vi.fn();
  browser.history = { replaceState };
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
  return { list, detail, cancel, today, dialog, confirm, replaceState, browser };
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

test('取消确认被拒绝时不提交、不锁定原因，重新提交再次确认后才写入', async () => {
  const { detail, cancel, confirm } = await historyPage('PASSENGER');
  id('historyList').querySelector('[data-order-id="104"]').click();
  await flushPromises();
  id('historyCancel').open = true;
  const reason = '行程安排变更';
  edit('historyReason', reason);
  confirm.mockReturnValueOnce(false).mockReturnValueOnce(true);
  cancel.mockResolvedValueOnce({ id: 104, version: 4, status: 'CANCELLED' });
  detail.mockRejectedValueOnce(Error('详情不可用'));
  await click('confirmHistoryCancel');
  expect(confirm).toHaveBeenCalledOnce();
  expect(confirm.mock.calls[0][0]).toBe('确认取消订单 #104？取消后无法恢复。');
  expect(cancel).not.toHaveBeenCalled();
  expect(id('historyReason').readOnly).toBe(false);
  expect(id('historyReason').value).toBe(reason);
  expect(id('confirmHistoryCancel').disabled).toBe(false);
  expect(id('confirmHistoryCancel').textContent).toBe('确认取消订单');
  expect(id('historyCancelError').textContent).toBe('');
  expect(id('historyCancel').open).toBe(true);
  expect(rows()).toEqual(initial);

  edit('historyReason', '改期后再叫车');
  await click('confirmHistoryCancel');
  expect(confirm).toHaveBeenCalledTimes(2);
  expect(confirm.mock.calls[1][0]).toBe('确认取消订单 #104？取消后无法恢复。');
  expect(cancel.mock.calls).toEqual([['/orders/104/cancel', { expectedVersion: 3, reason: '改期后再叫车' }]]);
  expect(rows()).toEqual(initial);
  expect(id('historyList').querySelector('[data-order-id="104"]').closest('section').dataset.state).toBe('CANCELLED');
});

test('缺少取消原因时不弹确认也不提交，连续提交取消只确认并写入一次', async () => {
  const { detail, cancel, confirm } = await historyPage('ADMIN');
  id('historyList').querySelector('[data-order-id="104"]').click();
  await flushPromises();
  id('historyCancel').open = true;
  edit('historyReason', '   ');
  id('historyCancelForm').requestSubmit();
  await flushPromises();
  expect(confirm).not.toHaveBeenCalled();
  expect(cancel).not.toHaveBeenCalled();
  expect(id('historyCancelError').textContent).toBe('请填写取消原因');

  edit('historyReason', '管理员核实后取消');
  const pending = Promise.withResolvers();
  cancel.mockReturnValueOnce(pending.promise);
  detail.mockRejectedValueOnce(Error('详情不可用'));
  id('historyCancelForm').requestSubmit();
  id('historyCancelForm').requestSubmit();
  await flushPromises();
  expect(confirm).toHaveBeenCalledOnce();
  expect(cancel).toHaveBeenCalledOnce();
  expect(id('confirmHistoryCancel').disabled).toBe(true);
  expect(id('confirmHistoryCancel').textContent).toBe('正在取消…');
  expect(id('historyReason').readOnly).toBe(true);
  pending.resolve({ id: 104, version: 4, status: 'CANCELLED' });
  await flushPromises();
  expect(cancel.mock.calls).toEqual([['/orders/104/cancel', { expectedVersion: 3, reason: '管理员核实后取消' }]]);
  expect(detail).toHaveBeenCalledTimes(2);
  expect(id('historyReason').readOnly).toBe(false);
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

test('带筛选时重置订单恢复全部状态并立即仅查询一次', async () => {
  const { list, replaceState } = await historyPage('PASSENGER');
  expect(list).toHaveBeenCalledTimes(1);
  expect(list.mock.calls[0][0]).toEqual({ status: 'ALL' });
  edit('historyStatus', 'ACTIVE');
  edit('historyOrderId', '104');
  edit('historyFrom', '2026-12-01');
  edit('historyTo', '2026-12-02');
  list.mockResolvedValueOnce(page(['104']));
  await click('historySearch');
  expect(list.mock.calls[1][0]).toEqual({
    status: 'ACTIVE',
    orderId: '104',
    from: '2026-12-01',
    to: '2026-12-02',
  });
  expect(rows()).toEqual(['104']);
  expect(id('historyScope').textContent).toContain('进行中');
  expect(id('orderTabs').querySelector('[data-filter=ACTIVE]').getAttribute('aria-pressed')).toBe('true');

  // 旧输入即使已不合法，重置仍应清空并查询全部，而不是停在编号校验提示。
  edit('historyOrderId', '0');
  edit('historyTo', '2026-11-01');
  list.mockResolvedValueOnce(page(initial));
  id('historyFilters').querySelector('button[type=reset]').click();
  expect(id('historyStatus').value).toBe('ALL');
  expect(id('historyOrderId').value).toBe('');
  expect(id('historyFrom').value).toBe('');
  expect(id('historyTo').value).toBe('');
  await flushPromises();
  expect(list).toHaveBeenCalledTimes(3);
  expect(list.mock.calls[2][0]).toEqual({ status: 'ALL' });
  expect(rows()).toEqual(initial);
  expect(id('historyScope').textContent).toContain('全部');
  expect(id('orderTabs').querySelector('[data-filter=ALL]').getAttribute('aria-pressed')).toBe('true');
  expect(id('clearOrders').hidden).toBe(true);
  expect(id('historyDraft').hidden).toBe(true);
  expect(replaceState).toHaveBeenCalledOnce();
  expect(replaceState.mock.calls[0]).toEqual([null, '', '/history.html']);
});

test('筛选为空时清除筛选恢复全部状态并立即重新查询', async () => {
  const { list, replaceState } = await historyPage('ADMIN');
  edit('historyStatus', 'CANCELLED');
  edit('historyPassenger', '测试乘客');
  edit('historyOrderId', '99');
  list.mockResolvedValueOnce(page([]));
  await click('historySearch');
  expect(list.mock.calls[1][0]).toEqual({ status: 'CANCELLED', passenger: '测试乘客', orderId: '99' });
  expect(rows()).toEqual([]);
  expect(id('orderEmpty').hidden).toBe(false);
  expect(id('clearOrders').hidden).toBe(false);

  edit('historyOrderId', '99x');
  list.mockResolvedValueOnce(page(initial));
  await click('clearOrders');
  expect(id('historyStatus').value).toBe('ALL');
  expect(id('historyPassenger').value).toBe('');
  expect(id('historyOrderId').value).toBe('');
  expect(list).toHaveBeenCalledTimes(3);
  expect(list.mock.calls[2][0]).toEqual({ status: 'ALL' });
  expect(rows()).toEqual(initial);
  expect(id('orderEmpty').hidden).toBe(true);
  expect(id('historyScope').textContent).toContain('全部');
  expect(replaceState).toHaveBeenCalledOnce();
});

test.each([
  ['/history.html?keep=1&status=ACTIVE&orderId=91&from=2026-12-01&detail=1&x=abc#detail', '/history.html?keep=1&x=abc'],
  ['/history.html?keep=2&status=ALL&day=2026-12-01#casePanel', '/history.html?keep=2#casePanel'],
])('重置只清理已知筛选参数与详情哈希（%s）', async (path, expected) => {
  const { list, replaceState } = await historyPage('PASSENGER', page(initial), path);
  list.mockResolvedValueOnce(page(initial));
  id('historyFilters').querySelector('button[type=reset]').click();
  await flushPromises();
  expect(replaceState).toHaveBeenCalledOnce();
  expect(replaceState.mock.calls[0]).toEqual([null, '', expected]);
  expect(id('historyStatus').value).toBe('ALL');
  expect(id('historyOrderId').value).toBe('');
  expect(list.mock.calls.at(-1)[0]).toEqual({ status: 'ALL' });
});

test('重置不沿用旧翻页游标和迟到响应', async () => {
  const { list } = await historyPage('ADMIN', page(initial, '103'));
  const old = Promise.withResolvers();
  list.mockReturnValueOnce(old.promise);
  await click('historyMore');
  expect(list.mock.calls[1][0]).toEqual({ status: 'ALL', beforeId: '103' });
  list.mockResolvedValueOnce(page(['101']));
  edit('historyStatus', 'CANCELLED');
  id('historyFilters').querySelector('button[type=reset]').click();
  await flushPromises();
  expect(list).toHaveBeenCalledTimes(3);
  expect(list.mock.calls[2][0]).toEqual({ status: 'ALL' });
  expect(rows()).toEqual(['101']);
  old.resolve(page(['99']));
  await flushPromises();
  expect(rows()).toEqual(['101']);
  expect(id('historyError').hidden).toBe(true);
});

test('历史图片默认不附起终点，勾选后才传起终点并清理旧预览', async () => {
  const created = [];
  const revoked = [];
  const create = vi.fn().mockImplementation((blob) => {
    const url = 'blob:card/' + created.length;
    created.push(url);
    return url;
  });
  const revoke = vi.fn().mockImplementation((url) => revoked.push(url));
  const oldCreate = URL.createObjectURL;
  const oldRevoke = URL.revokeObjectURL;
  URL.createObjectURL = create;
  URL.revokeObjectURL = revoke;
  try {
    const { browser } = await historyPage('PASSENGER');
    const card = {
      blob: { png: true },
      file: { name: '行间出行-行程记录.png' },
      fileName: '行间出行-行程记录.png',
      canShareFile: false,
    };
    const record = vi.fn().mockResolvedValue(card);
    browser.TripCard = { record, save: vi.fn() };
    id('historyList').querySelector('[data-order-id="104"]').click();
    await flushPromises();
    expect(id('historyShare').hidden).toBe(false);
    expect(record).not.toHaveBeenCalled();
    id('generateTripImage').click();
    await flushPromises();
    expect(record).toHaveBeenCalledOnce();
    expect(record.mock.calls[0][0].id).toBe('104');
    const first = record.mock.calls[0][1];
    expect(first.includeStops).toBe(false);
    expect(Object.keys(first).includes('originText')).toBe(false);
    expect(Object.keys(first).includes('destinationText')).toBe(false);
    expect(first.dateText).toBe('2026-12-01T08:00:00Z');
    expect(first.stateText).toBe('已接单');
    expect(create).toHaveBeenCalledOnce();
    expect(create.mock.calls[0][0]).toBe(card.blob);
    expect(id('tripImagePreview').hidden).toBe(false);
    expect(id('tripImage').src).toBe('blob:card/0');
    expect(id('saveTripImage').hidden).toBe(false);
    expect(id('shareTripImage').hidden).toBe(true);
    expect(id('generateTripImage').textContent).toBe('重新生成图片');
    expect(id('tripImageStatus').textContent).toBe('图片已生成，可预览、保存；仅含上方摘要中的信息。');
    id('saveTripImage').click();
    expect(browser.TripCard.save).toHaveBeenCalledOnce();
    expect(browser.TripCard.save.mock.calls[0][0]).toBe(card);
    expect(id('tripImageStatus').textContent).toBe('已开始保存图片');

    id('includeStops').checked = true;
    id('includeStops').dispatchEvent(new Event('change', { bubbles: true }));
    expect(revoke.mock.calls).toEqual([['blob:card/0']]);
    expect(id('tripImagePreview').hidden).toBe(true);
    expect(id('tripImage').getAttribute('src')).toBe(null);
    expect(id('saveTripImage').hidden).toBe(true);
    expect(id('shareTripImage').hidden).toBe(true);
    expect(id('generateTripImage').textContent).toBe('生成图片预览');
    expect(id('sharePreview').value).toContain('西安北站 → 钟楼');

    record.mockResolvedValueOnce({ ...card, blob: { png: 2 }, canShareFile: true });
    id('generateTripImage').click();
    await flushPromises();
    expect(record).toHaveBeenCalledTimes(2);
    const second = record.mock.calls[1][1];
    expect(second.includeStops).toBe(true);
    expect(second.originText).toBe('西安北站');
    expect(second.destinationText).toBe('钟楼');
    expect(id('tripImage').src).toBe('blob:card/1');
    expect(id('shareTripImage').hidden).toBe(false);
    id('historyDetail').close();
    expect(revoked.includes('blob:card/1')).toBe(true);
    expect(id('tripImagePreview').hidden).toBe(true);
    expect(id('tripImage').getAttribute('src')).toBe(null);
  } finally {
    URL.createObjectURL = oldCreate;
    URL.revokeObjectURL = oldRevoke;
  }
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

test.each([
  ['有账单且状态PENDING', true, 'PENDING', '支付处理中', '核对支付', '/finance.html?orderId=104'],
  ['有账单且状态UNKNOWN', true, 'UNKNOWN', '支付待核对', '核对支付', '/finance.html?orderId=104'],
  ['有账单且状态SUCCESS', true, 'SUCCESS', '支付同步中', '查看进度', '/passenger/track/104'],
  ['有账单且状态FAILED', true, 'FAILED', '待支付', '去支付', '/finance.html?orderId=104'],
  ['有账单且未返回支付状态', true, null, '待支付', '去支付', '/finance.html?orderId=104'],
  ['无账单且未返回支付状态', false, null, '等待结算', '查看进度', '/passenger/track/104'],
])('%s 时列表、详情、摘要与图片统一状态和下一步入口', async (scenario, hasBill, paymentStatus, state, action, href) => {
  const current = order('104');
  Object.assign(current, {
    status: 'PAYMENT_REQUESTED',
    billId: hasBill ? 'bill-104' : null,
    billAmount: hasBill ? 36 : null,
    actualKm: hasBill ? 12.5 : null,
    actualMinutes: hasBill ? 24 : null,
    paymentStatus,
    paidAmount: hasBill && paymentStatus === 'SUCCESS' ? 36 : null,
  });
  const { detail, browser } = await historyPage('PASSENGER', { items: [current, order('103')], nextBeforeId: null });
  detail.mockResolvedValue({ ...details('104'), order: current, canCancel: false });
  const record = vi.fn().mockRejectedValue(Error('图片暂不生成'));
  browser.TripCard = { record };
  const button = id('historyList').querySelector('[data-order-id="104"]');
  const row = button.closest('section');
  expect(row.querySelector('.order-state').textContent).toBe(state);
  const next = row.querySelector('.row-actions a');
  expect(next.textContent).toBe(action);
  expect(next.getAttribute('href')).toBe(href);

  button.click();
  await flushPromises();
  expect(id('detailStatus').textContent).toBe(state);
  expect(id('historyContinue').textContent).toBe(action);
  expect(id('historyContinue').getAttribute('href')).toBe(href);
  expect(id('historyContinue').hidden).toBe(false);
  expect(id('sharePreview').value.split('\n')[0]).toContain(state);
  id('generateTripImage').click();
  await flushPromises();
  expect(record).toHaveBeenCalledOnce();
  expect(record.mock.calls[0][1].stateText).toBe(state);
});
