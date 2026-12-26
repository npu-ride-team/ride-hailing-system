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
