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
  const where = { assign: vi.fn(), replace: vi.fn(), reload: vi.fn() };
  events.where = where;
  events.notice = vi.fn();
  vi.stubGlobal('location', where);
  document.body.innerHTML = read('inbox.html').split('<body>')[1].split('</body>')[0];
  const ui = {
    api,
    displayStop: (s) => s,
    date: (value) => new Date(value).toLocaleString(),
    notice: events.notice,
  };
  const desk = new Function('ui', read('desk.js') + '\nreturn desk;')(ui);
  let ready;
  desk.start = (fn) => {
    ready = fn({ role: 'PASSENGER' });
  };
  new Function('desk', 'ui', 'window', read('inbox.js'))(desk, ui, events);
  await ready;
  return events;
}
afterEach(() => {
  document.body.replaceChildren();
  vi.unstubAllGlobals();
});
const rowOf = (id) => byId('letters').querySelector('.mail-row[data-mail-id="' + id + '"]');
const postsOf = (api) => api.mock.calls.filter(([, method]) => method === 'POST');
const callsOf = (api) => api.mock.calls.length;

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

const mailFirst = () => ({ ...row(81, '支付成功', 'WALLET'), order_id: 123, content: '订单 #123 已支付' });
const mailSecond = () => ({ ...row(58, '行程联系', 'TRIP'), order_id: 123, content: '司机已到达上车点' });
const twoMails = () => page(mailFirst(), mailSecond());

test('点开未读消息详情只为该条标已读一次，重复展开收起不再写，正文与唯一入口保留', async () => {
  let changes = 0;
  const api = vi.fn().mockResolvedValueOnce(twoMails()).mockResolvedValueOnce({ count: 1 });
  const events = await open(api);
  events.addEventListener('inbox-change', () => changes++);
  const li = rowOf(81);
  const title = li.querySelector('.mail-topic');
  expect(li.classList.contains('unread')).toBe(true);
  expect(byId('mailDetail-81').hidden).toBe(true);
  expect(li.querySelector('.mail-detail-hint').hidden).toBe(false);

  title.click();
  expect(li.classList.contains('open')).toBe(true);
  expect(byId('mailDetail-81').hidden).toBe(false);
  expect(title.getAttribute('aria-expanded')).toBe('true');
  await flushPromises();
  expect(api.mock.calls[1]).toEqual(['/inbox/81/read?through=false', 'POST']);
  expect(postsOf(api)).toHaveLength(1);
  expect(events.where.assign).not.toHaveBeenCalled();
  expect(changes).toBe(1);
  expect(li.classList.contains('unread')).toBe(false);
  expect(li.querySelector('.mail-check')).toBeNull();
  expect(byId('letters').children).toHaveLength(2);
  expect(rowOf(58).classList.contains('unread')).toBe(true);
  expect(byId('mailCount').textContent).toBe('1');
  expect(byId('scopeText').textContent).toContain('匹配未读 1 条');
  expect(byId('unreadMail').getAttribute('aria-label')).toBe('未读 1 条');
  // 正文只保留原有一份，详情内显示完整时间、相关入口与唯一目标链接。
  expect([...li.querySelectorAll('.mail-content p')].length).toBe(1);
  expect([...li.querySelectorAll('.mail-content')][0].textContent).toContain('订单 #123 已支付');
  expect(byId('mailDetail-81').textContent).toContain('完整时间');
  expect(byId('mailDetail-81').textContent).toContain('相关入口');
  const targets = [...li.querySelectorAll('a.mail-target')];
  expect(targets).toHaveLength(1);
  expect(targets[0].getAttribute('href')).toBe('/finance.html?orderId=123');
  expect(targets[0].closest('.mail-detail').id).toBe('mailDetail-81');
  expect(li.querySelector('.mail-detail-hint').hidden).toBe(true);

  // 再次点标题收起：链接回到原位置、详情隐藏，不写也不删行。
  title.click();
  expect(li.classList.contains('open')).toBe(false);
  expect(byId('mailDetail-81').hidden).toBe(true);
  expect(title.getAttribute('aria-expanded')).toBe('false');
  expect(li.querySelector('.mail-detail-hint').hidden).toBe(false);
  expect([...li.querySelectorAll('a.mail-target')]).toHaveLength(1);
  expect(li.querySelector('a.mail-target').closest('.mail-detail')).toBeNull();
  expect(li.classList.contains('unread')).toBe(false);
  expect(byId('letters').children).toHaveLength(2);
  await flushPromises();
  expect(callsOf(api)).toBe(2);
  expect(postsOf(api)).toHaveLength(1);

  // 已读后点正文或详情再展开、点收起都不再发 POST。
  li.querySelector('.mail-content').click();
  await flushPromises();
  expect(li.classList.contains('open')).toBe(true);
  li.querySelector('.mail-detail-close').click();
  await flushPromises();
  expect(li.classList.contains('open')).toBe(false);
  expect(callsOf(api)).toBe(2);

  // 第二条仍可独立点开，只写它自己的一次。
  api.mockResolvedValueOnce({ count: 1 });
  rowOf(58).querySelector('.mail-topic').click();
  await flushPromises();
  expect(callsOf(api)).toBe(3);
  expect(api.mock.calls[2]).toEqual(['/inbox/58/read?through=false', 'POST']);
  expect(rowOf(58).classList.contains('unread')).toBe(false);
  expect(rowOf(58).classList.contains('open')).toBe(true);
  expect(byId('mailCount').textContent).toBe('0');
  expect(postsOf(api).every(([url]) => url.includes('through=false'))).toBe(true);
  expect(postsOf(api).some(([url]) => url.includes('through=true'))).toBe(false);
  expect(byId('mailError').hidden).toBe(true);
});

test('未读筛选下点开的详情保持展开可继续阅读并立即减数，收起后才移出且不重发', async () => {
  const api = vi
    .fn()
    .mockResolvedValueOnce(twoMails())
    .mockResolvedValueOnce(twoMails())
    .mockResolvedValueOnce({ count: 1 });
  await open(api);
  byId('unreadMail').click();
  await flushPromises();
  expect(api.mock.calls[1][0]).toContain('unread=true');
  expect(byId('letters').children).toHaveLength(2);
  const li = rowOf(81);
  li.querySelector('.mail-topic').click();
  await flushPromises();
  expect(api.mock.calls[2]).toEqual(['/inbox/81/read?through=false', 'POST']);
  // 回包成功时该行仍处于展开中：保留在未读列表供继续阅读，只更新已读样式与计数。
  expect(rowOf(81)).toBe(li);
  expect(byId('letters').children).toHaveLength(2);
  expect(li.classList.contains('open')).toBe(true);
  expect(li.classList.contains('unread')).toBe(false);
  expect(byId('mailDetail-81').hidden).toBe(false);
  expect(li.textContent).toContain('订单 #123 已支付');
  expect([...li.querySelectorAll('.mail-content p')].length).toBe(1);
  expect(byId('mailCount').textContent).toBe('1');
  expect(byId('scopeText').textContent).toContain('匹配未读 1 条');
  // 收起后才从未读列表移出，不产生新的 POST 或额外加载。
  li.querySelector('.mail-detail-close').click();
  await flushPromises();
  expect(rowOf(81)).toBeNull();
  expect(byId('letters').children).toHaveLength(1);
  expect(rowOf(58).classList.contains('unread')).toBe(true);
  expect(byId('mailCount').textContent).toBe('1');
  expect(callsOf(api)).toBe(3);
  expect(postsOf(api)).toHaveLength(1);
});

test('未读筛选下回包前就收起，成功后按普通规则移出该行', async () => {
  const pending = Promise.withResolvers();
  const api = vi
    .fn()
    .mockResolvedValueOnce(twoMails())
    .mockResolvedValueOnce(twoMails())
    .mockReturnValueOnce(pending.promise);
  await open(api);
  byId('unreadMail').click();
  await flushPromises();
  const li = rowOf(81);
  li.querySelector('.mail-topic').click();
  li.querySelector('.mail-topic').click();
  await flushPromises();
  expect(api.mock.calls.filter(([, method]) => method === 'POST')).toHaveLength(1);
  expect(li.classList.contains('open')).toBe(false);
  expect(byId('letters').children).toHaveLength(2);
  pending.resolve({ count: 1 });
  await flushPromises();
  expect(rowOf(81)).toBeNull();
  expect(byId('letters').children).toHaveLength(1);
  expect(rowOf(58).classList.contains('unread')).toBe(true);
  expect(byId('mailCount').textContent).toBe('1');
  expect(postsOf(api)).toHaveLength(1);
});

test('未读筛选下回包为并发已读 count=0 时展开行不闪退，收起后才完整重读', async () => {
  const api = vi
    .fn()
    .mockResolvedValueOnce(twoMails())
    .mockResolvedValueOnce(twoMails())
    .mockResolvedValueOnce({ count: 0 })
    .mockResolvedValueOnce(page(row(58, '行程联系', 'TRIP')));
  await open(api);
  byId('unreadMail').click();
  await flushPromises();
  const li = rowOf(81);
  li.querySelector('.mail-content').click();
  await flushPromises();
  expect(api.mock.calls[2]).toEqual(['/inbox/81/read?through=false', 'POST']);
  expect(callsOf(api)).toBe(3);
  expect(rowOf(81)).toBe(li);
  expect(li.classList.contains('open')).toBe(true);
  expect(li.classList.contains('unread')).toBe(false);
  expect(li.classList.contains('reload-later')).toBe(true);
  expect(byId('mailDetail-81').hidden).toBe(false);
  expect(byId('mailCount').textContent).toBe('1');
  li.querySelector('.mail-detail-close').click();
  await flushPromises();
  expect(rowOf(81)).toBeNull();
  expect(callsOf(api)).toBe(4);
  expect(api.mock.calls[3][0]).toContain('unread=true');
  expect(api.mock.calls[3][0]).not.toContain('before=');
  expect(byId('letters').children).toHaveLength(1);
  expect(rowOf(58).classList.contains('unread')).toBe(true);
  expect(byId('mailCount').textContent).toBe('1');
  expect(postsOf(api)).toHaveLength(1);
});

test('未读消息点目标链接双击只写一次并在回包后只直达一次，已读后再点不再写', async () => {
  const pending = Promise.withResolvers();
  const api = vi.fn().mockResolvedValueOnce(twoMails()).mockReturnValueOnce(pending.promise);
  const events = await open(api);
  const li = rowOf(81);
  const target = li.querySelector('a.mail-target');
  target.click();
  target.click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(postsOf(api)[0]).toEqual(['/inbox/81/read?through=false', 'POST']);
  expect(events.where.assign).not.toHaveBeenCalled();
  pending.resolve({ count: 1 });
  await flushPromises();
  expect(events.where.assign).toHaveBeenCalledOnce();
  expect(events.where.assign.mock.calls[0][0]).toBe('/finance.html?orderId=123');
  expect(postsOf(api)).toHaveLength(1);
  expect(li.classList.contains('unread')).toBe(false);
  // 已读后再点同一目标只直达，不再 POST。
  target.click();
  await flushPromises();
  expect(events.where.assign).toHaveBeenCalledTimes(2);
  expect(postsOf(api)).toHaveLength(1);
  expect(callsOf(api)).toBe(2);
});

test('客服消息展开只标已读一次，点查看工单派发原事件且不重复写入', async () => {
  const ticketMail = {
    ...row(206, '客服回复', 'NOTICE'),
    order_id: 123,
    content: '工单 #88 已回复：请查看处理结果',
  };
  const api = vi.fn().mockResolvedValueOnce(page(ticketMail)).mockResolvedValueOnce({ count: 1 });
  const events = await open(api);
  const tickets = [];
  events.addEventListener('ride:open-ticket', (event) => {
    tickets.push(event.detail);
    event.preventDefault();
  });
  const li = rowOf(206);
  li.querySelector('.mail-topic').click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(postsOf(api)[0]).toEqual(['/inbox/206/read?through=false', 'POST']);
  expect(tickets).toHaveLength(0);
  expect(events.where.assign).not.toHaveBeenCalled();
  expect(li.classList.contains('open')).toBe(true);
  expect(li.classList.contains('unread')).toBe(false);
  const target = li.querySelector('a.mail-target');
  expect(target.getAttribute('href')).toBe('/inbox.html');
  target.click();
  await flushPromises();
  expect(tickets).toEqual([{ ticket: '88', orderId: 123 }]);
  expect(postsOf(api)).toHaveLength(1);
  expect(events.where.assign).not.toHaveBeenCalled();
});

test('已读写入失败时保持未读与计数，详情继续展开可读，重试只读取不重写', async () => {
  let changes = 0;
  const api = vi
    .fn()
    .mockResolvedValueOnce(page(mailFirst()))
    .mockRejectedValueOnce(Error('请求超时'))
    .mockResolvedValueOnce(page(mailFirst()));
  const events = await open(api);
  events.addEventListener('inbox-change', () => changes++);
  const li = rowOf(81);
  li.querySelector('.mail-topic').click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(changes).toBe(0);
  expect(li.classList.contains('unread')).toBe(true);
  expect(li.classList.contains('open')).toBe(true);
  expect(li.classList.contains('read-tried')).toBe(true);
  expect(li.querySelector('.mail-check')).not.toBeNull();
  expect(byId('mailDetail-81').hidden).toBe(false);
  expect(li.textContent).toContain('订单 #123 已支付');
  expect(byId('mailCount').textContent).toBe('1');
  expect(byId('mailError').hidden).toBe(false);
  expect(byId('mailErrorText').textContent).toContain('已读状态待核对，重试将重新读取消息。');
  // 收起再展开不重写，详情仍可看。
  li.querySelector('.mail-detail-close').click();
  li.querySelector('.mail-topic').click();
  expect(li.classList.contains('open')).toBe(true);
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(callsOf(api)).toBe(2);
  // 重试只查询列表。
  byId('retryMail').click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(callsOf(api)).toBe(3);
  expect(api.mock.calls[2][0]).toContain('/inbox?');
  expect(byId('mailError').hidden).toBe(true);
  expect(rowOf(81).classList.contains('unread')).toBe(true);
  expect(byId('mailCount').textContent).toBe('1');
});

test('只看本单仍只切筛选，不展开详情也不写已读', async () => {
  const api = vi.fn().mockResolvedValueOnce(page(mailFirst())).mockResolvedValueOnce(orderPage(mailFirst()));
  const events = await open(api);
  const li = rowOf(81);
  li.querySelector('.mail-order-filter').click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(0);
  expect(callsOf(api)).toBe(2);
  expect(byId('mailMode').value).toBe('order');
  expect(byId('mailSearch').value).toBe('123');
  expect(rowOf(81).classList.contains('open')).toBe(false);
  expect(byId('mailDetail-81').hidden).toBe(true);
  expect(rowOf(81).classList.contains('unread')).toBe(true);
  expect(rowOf(81).querySelector('.mail-check')).not.toBeNull();
  expect(events.where.assign).not.toHaveBeenCalled();
});

test('先手动点勾再立即展开同一条详情只提交一次单条写入', async () => {
  const pending = Promise.withResolvers();
  const api = vi.fn().mockResolvedValueOnce(page(mailFirst())).mockReturnValueOnce(pending.promise);
  const events = await open(api);
  const li = rowOf(81);
  li.querySelector('.mail-check').click();
  li.querySelector('.mail-topic').click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(postsOf(api)[0]).toEqual(['/inbox/81/read?through=false', 'POST']);
  expect(li.classList.contains('open')).toBe(true);
  expect(byId('mailDetail-81').hidden).toBe(false);
  pending.resolve({ count: 1 });
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);
  expect(li.classList.contains('unread')).toBe(false);
  expect(li.classList.contains('open')).toBe(true);
  expect(byId('mailDetail-81').hidden).toBe(false);
  expect(li.querySelector('.mail-check')).toBeNull();
  expect(byId('mailCount').textContent).toBe('0');
  expect(events.where.assign).not.toHaveBeenCalled();
});

test('未读账单回包前点客服工单，原跳转过期且仅写入一次', async () => {
  const pending = Promise.withResolvers();
  const bill = { ...row(81, '支付成功', 'WALLET'), order_id: 123, content: '订单 #123 已支付' };
  const reply = {
    ...row(206, '客服回复', 'NOTICE'),
    order_id: 123,
    content: '工单 #88 已回复：请查看处理结果',
    read_at: '2026-12-27T08:00:00Z',
  };
  const api = vi
    .fn()
    .mockResolvedValueOnce({ ...page(bill, reply), unread: 1, matchedUnread: 1 })
    .mockReturnValueOnce(pending.promise);
  const events = await open(api);
  const tickets = [];
  events.addEventListener('ride:open-ticket', (event) => {
    tickets.push(event.detail);
    event.preventDefault();
  });
  rowOf(81).querySelector('a.mail-target').click();
  await flushPromises();
  expect(postsOf(api)).toHaveLength(1);

  rowOf(206).querySelector('a.mail-target').click();
  pending.resolve({ count: 1 });
  await flushPromises();
  expect(tickets).toEqual([{ ticket: '88', orderId: 123 }]);
  expect(events.where.assign).not.toHaveBeenCalled();
  expect(rowOf(81).classList.contains('unread')).toBe(false);
  expect(rowOf(81).querySelector('.mail-check')).toBeNull();
  expect(byId('mailCount').textContent).toBe('0');
  expect(postsOf(api)).toEqual([['/inbox/81/read?through=false', 'POST']]);
  expect(callsOf(api)).toBe(2);
});
