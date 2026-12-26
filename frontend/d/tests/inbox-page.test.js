import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (file) => readFileSync(resolve('../../backend/src/main/resources/static', file), 'utf8');
const byId = (id) => document.getElementById(id);
const clickCategory = (category) => document.querySelector('[data-category=' + category + ']').click();
const row = (id, topic, category) => ({
  id,
  topic,
  category,
  content: '行程 #' + id,
  order_id: id,
  created_at: '2026-11-28T08:00:00Z',
});
const page = (...items) => ({ items, unread: items.length, matchedUnread: items.length, more: false });

function mailWindow() {
  const events = new EventTarget();
  new Function('window', read('ui.js').split('const ui =')[0])(events);
  return events;
}
async function open(api) {
  const events = mailWindow();
  document.body.innerHTML = read('inbox.html').split('<body>')[1].split('</body>')[0];
  const ui = { api, displayStop: (s) => s, date: (value) => new Date(value).toLocaleString() };
  const desk = new Function('ui', read('desk.js') + '\nreturn desk;')(ui);
  let ready;
  desk.start = (fn) => {
    ready = fn({ role: 'PASSENGER' });
  };
  new Function('desk', 'ui', 'window', read('inbox.js'))(desk, ui, events);
  await ready;
  return events;
}
afterEach(() => document.body.replaceChildren());

test('连续切换分类时，最后一次请求生效，迟到的错误不能覆盖新列表', async () => {
  let rejectOld;
  const api = vi
    .fn()
    .mockResolvedValueOnce(page())
    .mockImplementationOnce(
      () =>
        new Promise((_, reject) => {
          rejectOld = reject;
        }),
    )
    .mockResolvedValueOnce(page(row(9, '支付提醒', 'WALLET')));
  await open(api);
  clickCategory('ACCOUNT');
  clickCategory('WALLET');
  await flushPromises();
  rejectOld(Error('旧请求超时'));
  await flushPromises();
  expect(byId('mailError').hidden).toBe(true);
  expect(byId('letters').textContent).toContain('支付提醒');
  expect(byId('letters').getAttribute('aria-busy')).toBe('false');
});

test('跨页后只标记本次搜索范围，写入超时只补查不重复提交', async () => {
  const api = vi
    .fn()
    .mockResolvedValueOnce(page())
    .mockResolvedValueOnce({ ...page(row(20, '支付成功', 'WALLET')), more: true, matchedUnread: 2 })
    .mockResolvedValueOnce(page(row(8, '支付结果', 'WALLET')))
    .mockRejectedValueOnce(Error('请求超时'))
    .mockResolvedValueOnce(page());
  await open(api);
  byId('mailSearch').value = '支付';
  clickCategory('WALLET');
  await flushPromises();
  byId('more').click();
  await flushPromises();
  expect(byId('letters').children).toHaveLength(2);
  expect(api.mock.calls[2][0]).toContain('before=20');
  byId('readAll').click();
  byId('readAll').click();
  await flushPromises();
  const [url, method] = api.mock.calls[3];
  expect(method).toBe('POST');
  expect(url.split('?')[0]).toBe('/inbox/20/read');
  expect(Object.fromEntries(new URLSearchParams(url.split('?')[1]))).toEqual({
    q: '支付',
    category: 'WALLET',
    through: 'true',
  });
  expect(byId('mailErrorText').textContent).toContain('已读状态待核对');
  byId('retryMail').click();
  await flushPromises();
  expect(api.mock.calls.filter(([, m]) => m === 'POST')).toHaveLength(1);
  expect(byId('mailError').hidden).toBe(true);
  expect(byId('letters').children).toHaveLength(0);
});

test('到达新消息时仅提示，保留阅读位置及原列表', async () => {
  const events = await open(vi.fn().mockResolvedValue(page(row(7, '行程联系', 'TRIP'))));
  const original = byId('letters').firstChild;
  events.dispatchEvent(new CustomEvent('inbox-snapshot', { detail: { unread: 2, latestId: 8 } }));
  expect(byId('updateMail').hidden).toBe(false);
  expect(byId('letters').firstChild).toBe(original);
});

test('同一订单的消息按身份和实际业务选择入口', () => {
  const target = mailWindow().rideMailTarget;
  const bill = row(42, '支付成功', 'WALLET');
  expect(target('DRIVER', bill).href).toBe('/history.html?orderId=42#detail');
  expect(target('ADMIN', bill).href).toBe('/finance.html?orderId=42#orders');
  expect(target('PASSENGER', bill).href).toBe('/finance.html?orderId=42');
  expect(target('ADMIN', row(42, '售后待处理', 'TRIP')).href).toBe('/journey.html?id=42#casePanel');
  expect(target('PASSENGER', row(42, '预约已发单', 'TRIP')).href).toBe('/passenger/track/42');
  expect(target('DRIVER', { topic: '提现结果' }).href).toBe('/finance.html#withdrawalPanel');
});

// 消息编号与订单号刻意不同，分页和已读边界只使用消息编号。
const orderMail = (id) => ({ ...row(id, '支付成功', 'WALLET'), order_id: 123, content: '订单 #123 已支付' });
const orderPage = (...items) => ({ ...page(...items), orderId: '123' });
const query = (path) => Object.fromEntries(new URLSearchParams(path.split('?')[1]));
function selectOrder(value) {
  byId('mailMode').value = 'order';
  byId('mailMode').dispatchEvent(new Event('change', { bubbles: true }));
  byId('mailSearch').value = value;
  byId('mailSearch').dispatchEvent(new Event('input', { bubbles: true }));
}

test('相同数字从关键词切到完整订单号须重新搜索，分类、翻页和批量沿用精确范围', async () => {
  const first = orderMail(81);
  const api = vi
    .fn()
    .mockResolvedValueOnce(page(first))
    .mockResolvedValueOnce(page(first))
    .mockResolvedValueOnce(orderPage(first))
    .mockResolvedValueOnce({ ...orderPage(first), more: true, matchedUnread: 2 })
    .mockResolvedValueOnce({ ...orderPage(orderMail(58)), matchedUnread: 2 })
    .mockResolvedValueOnce({ count: 2 })
    .mockResolvedValueOnce(orderPage())
    .mockResolvedValueOnce(page());
  await open(api);
  expect(byId('mailMode').value).toBe('keyword');
  byId('mailSearch').value = '123';
  byId('findMail').requestSubmit();
  await flushPromises();
  expect(query(api.mock.lastCall[0])).toEqual({ unread: 'false', q: '123' });
  expect(byId('readAll').disabled).toBe(false);

  selectOrder('123');
  expect(byId('readAll').disabled).toBe(true);
  byId('readAll').click();
  expect(api).toHaveBeenCalledTimes(2);
  byId('findMail').requestSubmit();
  await flushPromises();
  expect(query(api.mock.lastCall[0])).toEqual({ unread: 'false', orderId: '123' });
  clickCategory('WALLET');
  await flushPromises();
  const filter = { category: 'WALLET', orderId: '123' };
  expect(query(api.mock.lastCall[0])).toEqual({ ...filter, unread: 'false' });
  byId('more').click();
  await flushPromises();
  expect(query(api.mock.lastCall[0])).toEqual({ ...filter, unread: 'false', before: '81' });
  expect(byId('letters').children).toHaveLength(2);
  byId('readAll').click();
  await flushPromises();
  const writes = api.mock.calls.filter(([, method]) => method === 'POST');
  expect(writes).toHaveLength(1);
  expect(writes[0][0].split('?')[0]).toBe('/inbox/81/read');
  expect(query(writes[0][0])).toEqual({ ...filter, through: 'true' });
  expect(query(api.mock.lastCall[0])).toEqual({ ...filter, unread: 'false' });
  byId('clearMailFilters').click();
  await flushPromises();
  expect(byId('mailMode').value).toBe('keyword');
  expect(byId('mailSearch').value).toBe('');
  expect(query(api.mock.lastCall[0])).toEqual({ unread: 'false' });
});

test.each(['', '0', '-1', '1.2', '1e3', '9223372036854775808'])('非法完整订单号“%s”不发送请求', async (value) => {
  const api = vi.fn().mockResolvedValue(page(orderMail(81)));
  await open(api);
  selectOrder(value);
  byId('findMail').requestSubmit();
  await flushPromises();
  expect(byId('mailValidation').hidden).toBe(false);
  expect(byId('mailValidation').textContent.trim()).not.toBe('');
  expect(byId('readAll').disabled).toBe(true);
  expect(api).toHaveBeenCalledOnce();
});

test('只看本单按关联订单过滤，不误用消息编号或写入已读', async () => {
  const api = vi
    .fn()
    .mockResolvedValueOnce(page(orderMail(81)))
    .mockResolvedValueOnce(orderPage(orderMail(81)));
  await open(api);
  byId('letters').querySelector('.mail-order-filter').click();
  await flushPromises();
  expect(byId('mailMode').value).toBe('order');
  expect(byId('mailSearch').value).toBe('123');
  expect(query(api.mock.lastCall[0])).toEqual({ unread: 'false', orderId: '123' });
  expect(api.mock.calls.some(([, method]) => method === 'POST')).toBe(false);
});

test('数字关键词转完整订单号时保留原分类，服务端混入其他订单则不允许标记', async () => {
  const api = vi
    .fn()
    .mockResolvedValueOnce(page())
    .mockResolvedValueOnce(page(orderMail(81)))
    .mockResolvedValueOnce(orderPage({ ...orderMail(81), order_id: 1234 }));
  await open(api);
  byId('mailSearch').value = '123';
  clickCategory('WALLET');
  await flushPromises();
  expect(byId('exactMail').hidden).toBe(false);
  byId('exactMail').click();
  await flushPromises();
  expect(query(api.mock.lastCall[0])).toEqual({ category: 'WALLET', orderId: '123', unread: 'false' });
  expect(byId('mailError').hidden).toBe(false);
  expect(byId('readAll').disabled).toBe(true);
});

test.each([undefined, '1234'])('精确查询返回的订单号为 %s 时阻止扩大批量已读范围', async (echo) => {
  const api = vi
    .fn()
    .mockResolvedValueOnce(page(orderMail(81)))
    .mockResolvedValueOnce({
      ...page(orderMail(81)),
      ...(echo === undefined ? {} : { orderId: echo }),
    });
  await open(api);
  selectOrder('123');
  byId('findMail').requestSubmit();
  await flushPromises();
  expect(byId('mailError').hidden).toBe(false);
  expect(byId('readAll').disabled).toBe(true);
  byId('readAll').click();
  expect(api).toHaveBeenCalledTimes(2);
});

test('单条已读结果不明时停用所有已读操作和翻页，重试只读，核对成功后恢复', async () => {
  const api = vi
    .fn()
    .mockResolvedValueOnce({ ...page(orderMail(81), orderMail(58)), more: true })
    .mockRejectedValueOnce(Object.assign(Error('请求超时'), { transport: true }))
    .mockRejectedValueOnce(Error('加载失败'))
    .mockResolvedValueOnce({ ...page(orderMail(58)), more: true });
  await open(api);
  const checks = () => [...byId('letters').querySelectorAll('.mail-check')];
  checks()[0].click();
  await flushPromises();
  expect(api.mock.calls[1][0]).toBe('/inbox/81/read?through=false');
  expect(byId('mailErrorText').textContent).toContain('已读状态待核对');
  for (const count of [2, 3]) {
    expect(checks()).toHaveLength(2);
    for (const control of [...checks(), byId('readAll'), byId('more')]) {
      expect(control.disabled).toBe(true);
      control.click();
    }
    expect(api).toHaveBeenCalledTimes(count);
    byId('retryMail').click();
    await flushPromises();
  }
  expect(api.mock.calls.map(([, method = 'GET']) => method)).toEqual(['GET', 'POST', 'GET', 'GET']);
  expect(api.mock.calls.slice(2).every(([path]) => path === api.mock.calls[0][0])).toBe(true);
  expect(byId('mailError').hidden).toBe(true);
  expect(checks()).toHaveLength(1);
  for (const control of [...checks(), byId('readAll'), byId('more')]) expect(control.disabled).toBe(false);
});
