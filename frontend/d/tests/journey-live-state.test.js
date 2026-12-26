import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (file) => readFileSync(resolve('../../backend/src/main/resources/static', file), 'utf8');
const byId = (id) => document.getElementById(id);
const input = () => byId('chat').elements.content;
const button = () => byId('chat').querySelector('button[type=submit]');
const failure = (status) => Object.assign(Error('暂时无法读取'), { status });
const reading = (amount, endedAt = null) => ({ amount, distanceKm: 3.2, durationMinutes: 12, endedAt });
const message = (id) => ({ id, sender: id === 1 ? 8 : 7, content: '消息' + id, created_at: '2026-12-01T11:30:00Z' });
let controller;

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval'] });
  const page = new DOMParser().parseFromString(read('journey.html'), 'text/html');
  document.body.replaceChildren(page.getElementById('workspace'));
  byId('workspace').hidden = false;
});

afterEach(() => {
  controller?.dispose?.();
  controller?.close?.();
  controller = undefined;
  vi.useRealTimers();
  vi.restoreAllMocks();
  document.body.replaceChildren();
});

function setup() {
  const chat = vi.fn().mockResolvedValue([]);
  const post = vi.fn().mockResolvedValue({ sent: true });
  const meter = vi.fn().mockResolvedValue(reading(17));
  const order = vi.fn().mockResolvedValue({ status: 'IN_PROGRESS' });
  const api = (path, method = 'GET', body) => {
    if (path === '/journeys/42/chat' && method === 'POST') return post(body);
    if (path.startsWith('/journeys/42/chat?after=')) return chat(Number(path.split('=')[1]));
    if (path === '/orders/42/meter') return meter();
    if (path === '/orders/42') return order();
    throw Error('未模拟的请求 ' + path);
  };
  const desk = {
    byId,
    el: (tag, text, cls) =>
      Object.assign(document.createElement(tag), { textContent: text ?? '', className: cls || '' }),
  };
  const ui = { api, date: String, money: (n) => '¥' + n.toFixed(2) };
  const createJourneyChat = new Function('desk', 'ui', read('journey-chat.js') + '\nreturn createJourneyChat;')(
    desk,
    ui,
  );
  const context = { id: '42', user: { id: 7, role: 'PASSENGER' } };
  const onClosed = vi.fn();
  return {
    chat,
    post,
    meter,
    order,
    onClosed,
    start(status = 'IN_PROGRESS') {
      const startJourneyLive = new Function(
        'desk',
        'ui',
        'createJourneyChat',
        read('journey-live.js') + '\nreturn startJourneyLive;',
      )(desk, ui, createJourneyChat);
      controller = startJourneyLive({ ...context, canChat: true, order: { status, quote_id: 'test' } });
    },
    contact() {
      controller = createJourneyChat({ ...context, onClosed });
    },
  };
}

function draft(text) {
  input().value = text;
  input().dispatchEvent(new Event('input', { bubbles: true }));
}

test('聊天请求挂起不阻塞计费首读和下一次轮询，403 只关闭聊天', async () => {
  const { chat, meter, order, start } = setup();
  const slow = Promise.withResolvers();
  chat.mockReturnValueOnce(slow.promise);
  meter.mockResolvedValueOnce(reading(11));
  start();
  await flushPromises();
  expect(byId('meterReading').textContent).toContain('¥11.00');
  await vi.advanceTimersByTimeAsync(5000);
  expect(byId('meterReading').textContent).toContain('¥17.00');
  expect(chat).toHaveBeenCalledOnce();
  slow.reject(failure(403));
  await flushPromises();
  expect(byId('chatPanel').hidden).toBe(true);
  await vi.advanceTimersByTimeAsync(5000);
  expect(chat).toHaveBeenCalledOnce();
  expect(meter).toHaveBeenCalledTimes(3);
  expect(order).not.toHaveBeenCalled();
});

test('计费无权限仅暂停计费自动刷新，仍能联系并手动恢复计费', async () => {
  const { chat, meter, start } = setup();
  meter.mockRejectedValueOnce(failure(403));
  start();
  await vi.advanceTimersByTimeAsync(10000);
  expect(meter).toHaveBeenCalledOnce();
  expect(chat.mock.calls.length).toBeGreaterThan(1);
  expect(byId('chatPanel').hidden).toBe(false);
  expect(byId('meterRetry').hidden).toBe(false);
  byId('meterRetry').click();
  await flushPromises();
  expect(byId('meterReading').textContent).toContain('¥17.00');
});

test('接驾阶段确认上车后启动计费，后续轮询不再重复读取订单状态', async () => {
  const { order, meter, start } = setup();
  const status = document.createElement('span');
  status.className = 'j-status';
  status.textContent = '已接单';
  byId('title').append(status);
  order.mockResolvedValueOnce({ status: 'ACCEPTED' });
  start('ACCEPTED');
  await flushPromises();
  expect(meter).not.toHaveBeenCalled();
  await vi.advanceTimersByTimeAsync(10000);
  expect(order).toHaveBeenCalledTimes(2);
  expect(meter).toHaveBeenCalled();
  expect(status.textContent).toBe('行程中');
  expect(byId('meterReading').textContent).toContain('¥17.00');
});

test('发送与读取重叠时保留下一条草稿，按新游标补读一次并去重', async () => {
  const { chat, post, contact } = setup();
  const pending = Promise.withResolvers();
  const sending = Promise.withResolvers();
  chat.mockReturnValueOnce(pending.promise).mockResolvedValueOnce([message(1), message(2)]);
  post.mockReturnValueOnce(sending.promise);
  contact();
  controller.refresh();
  draft('消息2');
  byId('chat').requestSubmit();
  expect(button().disabled).toBe(true);
  expect(input().disabled).toBe(false);
  draft('下一条草稿');
  byId('chat').requestSubmit();
  sending.resolve({ sent: true });
  await flushPromises();
  expect(post.mock.calls).toEqual([[{ content: '消息2' }]]);
  expect(chat).toHaveBeenCalledOnce();
  pending.resolve([message(1)]);
  await flushPromises();
  expect(chat.mock.calls).toEqual([[0], [1]]);
  expect(input().value).toBe('下一条草稿');
  expect([...byId('conversation').querySelectorAll('.message p')].map((n) => n.textContent)).toEqual([
    '消息1',
    '消息2',
  ]);
});

test('发送已确认但补读失败时只重试读取，不重复发送', async () => {
  const { chat, post, contact } = setup();
  chat.mockRejectedValueOnce(failure(503)).mockResolvedValueOnce([message(2)]);
  contact();
  draft('消息2');
  byId('chat').requestSubmit();
  await flushPromises();
  expect(byId('sendStatus').textContent).toContain('消息已发送');
  expect(byId('chatStatus').textContent).toContain('消息加载失败');
  expect(byId('chatRetry').hidden).toBe(false);
  byId('chatRetry').click();
  await flushPromises();
  expect(byId('conversation').textContent).toContain('消息2');
  expect(post).toHaveBeenCalledOnce();
});

test('向上翻看记录时不自动跳到底部，主动查看最新消息后恢复跟随', async () => {
  const { chat, contact } = setup();
  contact();
  await controller.refresh();
  expect(byId('chatEmpty').hidden).toBe(false);
  chat.mockResolvedValueOnce([message(1)]).mockResolvedValueOnce([message(2)]);
  await controller.refresh();
  const log = byId('conversation');
  Object.defineProperties(log, { scrollHeight: { value: 400 }, clientHeight: { value: 100 } });
  log.scrollTop = 20;
  await controller.refresh();
  expect(byId('chatEmpty').hidden).toBe(true);
  expect(log.scrollTop).toBe(20);
  expect(byId('chatLatest').hidden).toBe(false);
  byId('chatLatest').click();
  expect(log.scrollTop).toBeGreaterThanOrEqual(300);
  expect(byId('chatLatest').hidden).toBe(true);
});

test('关闭聊天后忽略迟到的收发响应，不再补读或恢复消息', async () => {
  const { chat, post, contact, onClosed } = setup();
  const pending = Promise.withResolvers();
  const sending = Promise.withResolvers();
  chat.mockReturnValueOnce(pending.promise);
  post.mockReturnValueOnce(sending.promise);
  contact();
  controller.refresh();
  draft('消息2');
  byId('chat').requestSubmit();
  controller.close();
  pending.resolve([message(1)]);
  sending.resolve({ sent: true });
  await flushPromises();
  expect(byId('conversation').textContent).toBe('');
  expect(input().disabled && button().disabled).toBe(true);
  expect(chat).toHaveBeenCalledOnce();
  expect(onClosed).not.toHaveBeenCalled();
});

test('计费失败保留旧读数，重试得到结束时间后关闭联系并停止轮询', async () => {
  const { meter, chat, start } = setup();
  meter
    .mockResolvedValueOnce(reading(14))
    .mockRejectedValueOnce(failure(503))
    .mockResolvedValueOnce(reading(19, '2026-12-01T11:50:00Z'));
  start();
  await flushPromises();
  const first = byId('meterReading').textContent;
  expect(first).toContain('¥14.00');
  await vi.advanceTimersByTimeAsync(5000);
  expect(byId('meterReading').textContent).toBe(first);
  expect(byId('meterStatus').textContent).not.toBe('');
  expect(byId('meterRetry').hidden).toBe(false);
  byId('meterRetry').click();
  await flushPromises();
  expect(byId('meter').textContent).toContain('计费已结束');
  expect(byId('meterReading').textContent).toContain('¥19.00');
  expect(byId('chatClosed').textContent).toContain('行程联系已关闭');
  expect(byId('chatClosed').hidden).toBe(false);
  expect(byId('chatPanel').hidden).toBe(true);
  const reads = chat.mock.calls.length;
  await vi.advanceTimersByTimeAsync(15000);
  expect(meter).toHaveBeenCalledTimes(3);
  expect(chat).toHaveBeenCalledTimes(reads);
});

test('隐藏页面暂停两侧请求，可见时立即恢复，释放后不处理迟到读数和可见事件', async () => {
  const { meter, chat, start } = setup();
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
  start();
  await flushPromises();
  hidden.mockReturnValue(true);
  document.dispatchEvent(new Event('visibilitychange'));
  await vi.advanceTimersByTimeAsync(15000);
  expect(meter).toHaveBeenCalledOnce();
  expect(chat).toHaveBeenCalledOnce();
  const pending = Promise.withResolvers();
  meter.mockReturnValueOnce(pending.promise);
  hidden.mockReturnValue(false);
  document.dispatchEvent(new Event('visibilitychange'));
  await flushPromises();
  expect(meter).toHaveBeenCalledTimes(2);
  expect(chat).toHaveBeenCalledTimes(2);
  controller.dispose();
  expect(vi.getTimerCount()).toBe(0);
  pending.resolve(reading(55));
  document.dispatchEvent(new Event('visibilitychange'));
  await vi.advanceTimersByTimeAsync(10000);
  expect(byId('meterReading').textContent).not.toContain('¥55.00');
  expect(meter).toHaveBeenCalledTimes(2);
  expect(chat).toHaveBeenCalledTimes(2);
});
