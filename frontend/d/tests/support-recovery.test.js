import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { mountDesk } from '../../../backend/src/main/resources/static/tang/support.js';

const base = '/tang/tickets';
const ticket = {
  id: 17,
  role: 'PASSENGER',
  orderId: '46',
  subject: '请核对车费',
  state: 'WAITING',
  updated: 1796097600000,
  rating: null,
};
const reply = '已说明计费明细';
const failure = () => Object.assign(Error('服务暂不可用'), { status: 503 });
function thread(state = 'WAITING', rating = null) {
  const messages = [{ id: 31, sender: 'PASSENGER', content: ticket.subject, sent: ticket.updated }];
  if (state !== 'WAITING') messages.push({ id: 32, sender: 'ADMIN', content: reply, sent: ticket.updated + 1000 });
  return { state, rating, messages };
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval'] });
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  document.body.replaceChildren();
});

function setup(role = 'PASSENGER') {
  const host = document.body.appendChild(document.createElement('div'));
  const root = host.attachShadow({ mode: 'open' });
  root.innerHTML = `
    <button id="orb"></button>
    <section id="panel">
      <p id="mode"></p><div id="scope"></div><div id="picker" hidden></div>
      <div id="body"></div><div id="desk" hidden></div><div id="hint" hidden></div>
      <footer><form id="chat"></form></footer>
    </section>`;
  const $ = (id) => root.getElementById(id);
  const desk = $('desk');
  const el = (tag, text, cls) =>
    Object.assign(document.createElement(tag), { textContent: text ?? '', className: cls || '' });
  const btn = (text, fn, cls) => Object.assign(el('button', text, cls), { type: 'button', onclick: fn });
  const hint = (text) => {
    $('hint').textContent = text || '';
    $('hint').hidden = !text;
  };
  const list = vi.fn().mockResolvedValue([ticket]);
  const read = vi.fn().mockResolvedValue(thread());
  const post = vi.fn().mockResolvedValue({ id: ticket.id });
  const api = (path, method = 'GET', body) => {
    if (method === 'POST') return post(path, body);
    if (path === base) return list();
    if (path === base + '/17' || path === base + '/18') return read();
    throw Error('未模拟的请求 ' + path);
  };
  const bubble = vi.fn();
  const support = mountDesk({
    $,
    api,
    el,
    btn,
    hint,
    live: true,
    panel: $('panel'),
    orb: $('orb'),
    bubble,
    pose: vi.fn(),
    myself: () => ({ role, id: '', lastQuestion: '' }),
  });
  const button = (label) =>
    [...desk.querySelectorAll('button')].find((b) => b.textContent === label && !b.closest('[hidden]'));
  const draft = (text) => {
    const input = desk.querySelector('textarea');
    input.value = text;
    input.dispatchEvent(new Event('input', { bubbles: true }));
    return input;
  };
  return { $, desk, support, button, draft, list, read, post, bubble };
}

test('后台提醒不重叠，进入会话后不再用先前的响应弹出提示或标记角标', async () => {
  const { $, support, list, bubble } = setup('ADMIN');
  const slow = Promise.withResolvers();
  list.mockReturnValueOnce(slow.promise);
  support.watch();
  await vi.advanceTimersByTimeAsync(45000);
  expect(list).toHaveBeenCalledOnce();
  support.chat(ticket);
  slow.resolve([ticket]);
  await flushPromises();
  expect(bubble).not.toHaveBeenCalled();
  expect($('orb').hasAttribute('data-alert')).toBe(false);
  support.back();
  await vi.advanceTimersByTimeAsync(20000);
  expect(list).toHaveBeenCalledTimes(2);
  expect(bubble).toHaveBeenCalledOnce();
  expect($('orb').hasAttribute('data-alert')).toBe(true);
});

test.each(['列表', '对话'])('%s轮询在途不重叠，切换视图后忽略迟到的失败', async (view) => {
  const { $, desk, support, list, read, button } = setup();
  const isList = view === '列表';
  const fetch = isList ? list : read;
  const slow = Promise.withResolvers();
  if (isList) support.home();
  else support.chat(ticket);
  await flushPromises();
  fetch.mockReturnValueOnce(slow.promise);
  await vi.advanceTimersByTimeAsync(15000);
  expect(fetch).toHaveBeenCalledTimes(2);
  expect(desk.textContent).toContain(ticket.subject);
  if (isList) desk.querySelector('.ticket').click();
  else button('返回工单').click();
  await flushPromises();
  slow.reject(failure());
  await flushPromises();
  expect(desk.querySelector(isList ? '.msg' : '.ticket').textContent).toContain(ticket.subject);
  expect(button('重新加载')).toBeUndefined();
  expect($('panel').textContent).not.toContain('服务暂不可用');
});

test.each(['列表', '对话'])('%s首次读取失败可原地重新加载', async (view) => {
  const { desk, support, list, read, button, post } = setup();
  const isList = view === '列表';
  const fetch = isList ? list : read;
  fetch.mockRejectedValueOnce(failure());
  if (isList) support.home();
  else support.chat(ticket);
  await flushPromises();
  button('重新加载').click();
  await flushPromises();
  expect(fetch).toHaveBeenCalledTimes(2);
  expect(desk.querySelector(isList ? '.ticket' : '.msg').textContent).toContain(ticket.subject);
  expect(button('重新加载')).toBeUndefined();
  expect(post).not.toHaveBeenCalled();
});

test('空白咨询不提交，新建咨询在途只读，结果不明时核对列表且不重复建单', async () => {
  const { support, button, list, post, draft } = setup();
  list.mockResolvedValueOnce([]).mockResolvedValueOnce([{ ...ticket, orderId: null }]);
  support.home();
  await flushPromises();
  button('＋ 新建咨询').click();
  draft('  \n　');
  button('确认提交').click();
  await flushPromises();
  expect(post).not.toHaveBeenCalled();
  const pending = Promise.withResolvers();
  post.mockReturnValueOnce(pending.promise);
  const input = draft(ticket.subject);
  const submit = button('确认提交');
  submit.click();
  expect(submit.disabled).toBe(true);
  expect(input.readOnly).toBe(true);
  submit.click();
  pending.reject(failure());
  await flushPromises();
  expect(input.value).toBe(ticket.subject);
  expect(post.mock.calls).toEqual([[base, { orderId: null, text: ticket.subject }]]);
  expect(submit.disabled).toBe(true);
  submit.click();
  expect(list).toHaveBeenCalledOnce();
  button('核对结果').click();
  await flushPromises();
  expect(list).toHaveBeenCalledTimes(2);
  expect(post).toHaveBeenCalledOnce();
});

test('客服消息与结单拦截空白，发送期间互斥，503 后先核对已送达的消息', async () => {
  const { support, desk, button, read, post, draft } = setup('ADMIN');
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  support.chat(ticket);
  await flushPromises();
  draft('  \n　');
  button('发送消息').click();
  button('回复并结单').click();
  await flushPromises();
  expect(post).not.toHaveBeenCalled();
  const pending = Promise.withResolvers();
  post.mockReturnValueOnce(pending.promise);
  const input = draft(reply);
  const send = button('发送消息');
  const close = button('回复并结单');
  send.click();
  expect(input.readOnly).toBe(true);
  expect(send.disabled && close.disabled).toBe(true);
  send.click();
  close.click();
  pending.reject(failure());
  await flushPromises();
  expect(input.value).toBe(reply);
  expect(send.disabled && close.disabled).toBe(true);
  send.click();
  close.click();
  expect(read).toHaveBeenCalledOnce();
  read.mockResolvedValueOnce(thread('REPLIED'));
  button('核对结果').click();
  await flushPromises();
  expect(read).toHaveBeenCalledTimes(2);
  expect(desk.querySelector('.msg.me').textContent).toContain(reply);
  expect(post.mock.calls).toEqual([[base + '/17', { text: reply, close: false }]]);
});

test('客服取消确认保留回复，结单成功但刷新失败时只重新读取对话', async () => {
  const { support, desk, button, read, post, draft } = setup('ADMIN');
  vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValue(true);
  support.chat(ticket);
  await flushPromises();
  const input = draft(reply);
  const close = button('回复并结单');
  close.click();
  expect(input.value).toBe(reply);
  expect(post).not.toHaveBeenCalled();
  read.mockRejectedValueOnce(failure()).mockResolvedValueOnce(thread('CLOSED'));
  close.click();
  close.click();
  await flushPromises();
  expect(post.mock.calls).toEqual([[base + '/17', { text: reply, close: true }]]);
  button('重新加载').click();
  await flushPromises();
  expect(desk.textContent).toContain('已结束');
  expect(button('回复并结单')).toBeUndefined();
  expect(button('5 星')).toBeUndefined();
  expect(post).toHaveBeenCalledOnce();
  expect(read).toHaveBeenCalledTimes(3);
});

test('仅结单后可评分，刷新失败时不能二次评分，重试后显示已保存星级', async () => {
  const { support, desk, button, read, post } = setup();
  support.chat(ticket);
  await flushPromises();
  expect(button('5 星')).toBeUndefined();
  read
    .mockResolvedValueOnce(thread('CLOSED'))
    .mockRejectedValueOnce(failure())
    .mockResolvedValueOnce(thread('CLOSED', 5));
  await vi.advanceTimersByTimeAsync(3500);
  const pending = Promise.withResolvers();
  post.mockReturnValueOnce(pending.promise);
  const five = button('5 星');
  const four = button('4 星');
  five.click();
  expect(five.disabled && four.disabled).toBe(true);
  four.click();
  pending.resolve({ id: ticket.id });
  await flushPromises();
  button('4 星')?.click();
  expect(post.mock.calls).toEqual([[base + '/17', { rating: 5 }]]);
  button('重新加载').click();
  await flushPromises();
  expect(desk.textContent).toContain('服务评价 5 星');
  expect(button('5 星')).toBeUndefined();
  expect(post).toHaveBeenCalledOnce();
  expect(read).toHaveBeenCalledTimes(4);
});

test('切换工单保留各自草稿，旧消息失败只在原会话要求核对', async () => {
  const { support, desk, button, draft, post } = setup();
  const pending = Promise.withResolvers();
  post.mockReturnValueOnce(pending.promise);
  support.chat(ticket);
  await flushPromises();
  draft('上一张工单的补充');
  button('发送消息').click();
  const other = { ...ticket, id: 18 };
  support.chat(other);
  await flushPromises();
  expect(desk.querySelector('textarea').value).toBe('');
  const input = draft('本张工单的草稿');
  pending.reject(failure());
  await flushPromises();
  expect(button('核对结果')).toBeUndefined();
  expect(input.value).toBe('本张工单的草稿');
  support.chat(ticket);
  await flushPromises();
  button('核对结果').click();
  await flushPromises();
  expect(desk.querySelector('textarea').value).toBe('上一张工单的补充');
  expect(button('发送消息').disabled).toBe(true);
  button('未送达，继续编辑').click();
  expect(button('发送消息').disabled).toBe(false);
  support.chat(other);
  await flushPromises();
  expect(desk.querySelector('textarea').value).toBe('本张工单的草稿');
  expect(post).toHaveBeenCalledOnce();
});

test('发送前开始的轮询迟到后补查最新会话，旧结果不覆盖已提交状态', async () => {
  const { support, desk, read, button, draft, post } = setup('ADMIN');
  support.chat(ticket);
  await flushPromises();
  const slow = Promise.withResolvers();
  read.mockReturnValueOnce(slow.promise).mockResolvedValueOnce(thread('REPLIED'));
  await vi.advanceTimersByTimeAsync(3010);
  draft(reply);
  button('发送消息').click();
  await flushPromises();
  expect(read).toHaveBeenCalledTimes(2);
  slow.resolve(thread());
  await flushPromises();
  expect(read).toHaveBeenCalledTimes(3);
  expect(desk.querySelector('.msg.me').textContent).toContain(reply);
  expect(button('发送消息').disabled).toBe(false);
  expect(post).toHaveBeenCalledOnce();
});

test('失联后核对失败不能解锁重发，手动重新读取后允许清除已送达草稿', async () => {
  const { support, desk, read, button, draft, post } = setup('ADMIN');
  support.chat(ticket);
  await flushPromises();
  post.mockResolvedValueOnce({ id: 999 });
  draft(reply);
  button('发送消息').click();
  await flushPromises();
  read.mockRejectedValueOnce(failure()).mockResolvedValueOnce(thread('REPLIED'));
  button('核对结果').click();
  await flushPromises();
  expect(button('发送消息').disabled).toBe(true);
  button('重新加载').click();
  await flushPromises();
  button('已送达，清除草稿').click();
  expect(desk.querySelector('textarea').value).toBe('');
  expect(post).toHaveBeenCalledOnce();
});

test('权限失效时移除旧会话内容且不继续轮询', async () => {
  const { support, desk, read, draft, button } = setup();
  support.chat(ticket);
  await flushPromises();
  draft('测试草稿');
  read.mockRejectedValueOnce(Object.assign(Error('无权限'), { status: 404 }));
  await vi.advanceTimersByTimeAsync(10000);
  expect(desk.querySelector('.msg')).toBeNull();
  expect(desk.querySelector('textarea')).toBeNull();
  expect(read).toHaveBeenCalledTimes(2);
  expect(button('返回工单')).toBeDefined();
});

test.each([403, 404])('回复被拒绝 %s 时立即清除会话和草稿', async (status) => {
  const { support, desk, post, draft, button, read } = setup('ADMIN');
  support.chat(ticket);
  await flushPromises();
  draft('不应继续显示的草稿');
  post.mockRejectedValueOnce(Object.assign(Error('无权限'), { status }));
  button('发送消息').click();
  await flushPromises();
  expect(desk.querySelector('.msg, textarea, a')).toBeNull();
  expect(button('核对结果')).toBeUndefined();
  expect(button('返回工单')).toBeDefined();
  await vi.advanceTimersByTimeAsync(10000);
  expect(read).toHaveBeenCalledOnce();
  support.chat(ticket);
  await flushPromises();
  expect(desk.querySelector('textarea').value).toBe('');
});
