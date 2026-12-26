import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8');
const id = (name) => document.getElementById(name);
const first = '10000000001';
const second = '10000000002';
const code = '123456';

function fill(name, value) {
  const input = id(name);
  input.value = value;
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

function phonePage(binding) {
  const html = read(binding ? 'account.html' : 'login.html');
  const page = new DOMParser().parseFromString(html, 'text/html');
  document.body.replaceChildren(...page.body.children);
  const form = id('phoneForm');
  form.hidden = false;
  if (binding) id('workspace').hidden = false;
  const requests = [];
  const api = vi.fn(() => {
    const request = Promise.withResolvers();
    requests.push(request);
    return request.promise;
  });
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
  const enter = vi.fn();
  const endSession = vi.fn();
  const setup = new Function('ui', read('phone.js') + '\nreturn setupPhone;')({ api, enter, endSession });
  setup(binding);
  fill('phone', first);
  return { api, requests, enter, endSession, confirm, form, send: id('sendCode'), status: id('smsStatus') };
}

beforeEach(() => {
  vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval'] });
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  sessionStorage.removeItem('ride.token');
  document.body.replaceChildren();
});

describe.each([
  { mode: '短信登录', binding: false, sendPath: '/auth/sms/send' },
  { mode: '手机换绑', binding: true, sendPath: '/identity/phone/send' },
])('$mode', ({ binding, sendPath }) => {
  test('手机号和验证码格式不对时只显示字段提示', () => {
    const { api, form, send } = phonePage(binding);
    fill('phone', '234');
    send.click();
    expect(id('phone').getAttribute('aria-invalid')).toBe('true');
    fill('phone', first);
    fill('code', '1a2345');
    form.requestSubmit();
    expect(id('code').getAttribute('aria-invalid')).toBe('true');
    expect(api).not.toHaveBeenCalled();
  });

  test('成功回包必须明确确认结果，缺少凭证或绑定标志时不跳转', async () => {
    const { requests, form, enter, endSession, status } = phonePage(binding);
    fill('code', code);
    form.requestSubmit();
    requests[0].resolve({});
    await flushPromises();
    expect(enter).not.toHaveBeenCalled();
    expect(endSession).not.toHaveBeenCalled();
    expect(sessionStorage.getItem('ride.token')).toBeNull();
    expect(status.textContent).not.toBe('');
    form.requestSubmit();
    requests[1].resolve(binding ? { changed: true } : { token: 'fixture' });
    await flushPromises();
    if (binding) expect(endSession).toHaveBeenCalledWith('phone');
    else {
      expect(enter).toHaveBeenCalledOnce();
      expect(sessionStorage.getItem('ride.token')).toBe('fixture');
    }
    expect(id('code').value).toBe('');
  });

  test('重发冷却与验证码有效期分开计时', async () => {
    const { requests, send, status } = phonePage(binding);
    send.click();
    requests[0].resolve({ retrySeconds: 60, expiresIn: 180 });
    await flushPromises();
    expect(status.textContent).toContain('3 分钟');
    vi.advanceTimersByTime(60000);
    expect(send.disabled).toBe(false);
    expect(status.textContent).toContain(first.slice(-4));
    vi.advanceTimersByTime(120000);
    expect(status.textContent).toContain('过期');
  });

  test('切换号码清除旧验证码和提示，各号码独立倒计时，重发期间不能重复发送', async () => {
    const { api, requests, send, status } = phonePage(binding);
    send.click();
    send.click();
    expect(api).toHaveBeenCalledOnce();
    expect(api).toHaveBeenCalledWith(sendPath, 'POST', { phone: first });
    requests[0].resolve({ retrySeconds: 60 });
    await flushPromises();
    const sent = status.textContent.trim();
    expect(sent).not.toBe('');
    fill('code', code);
    vi.advanceTimersByTime(20000);
    fill('phone', second);
    expect(id('code').value).toBe('');
    expect(status.textContent.trim()).not.toBe(sent);
    expect(send.disabled).toBe(false);
    send.click();
    expect(api).toHaveBeenLastCalledWith(sendPath, 'POST', { phone: second });
    requests[1].resolve({ retrySeconds: 60 });
    await flushPromises();

    fill('phone', first);
    expect(send.disabled).toBe(true);
    send.click();
    expect(api).toHaveBeenCalledTimes(2);
    vi.advanceTimersByTime(41000);
    expect(send.disabled).toBe(false);
    fill('phone', second);
    expect(send.disabled).toBe(true);
    vi.advanceTimersByTime(20000);
    expect(send.disabled).toBe(false);
    send.click();
    send.click();
    expect(api).toHaveBeenCalledTimes(3);
    requests[2].reject(Error('暂时无法发送'));
    await flushPromises();
    expect(send.disabled).toBe(false);
    expect(status.textContent.trim()).not.toBe('');
  });

  test.each(['成功', '失败'])('旧号码延迟返回%s时不修改新号码的提示、验证码和发送状态', async (result) => {
    const { requests, send, status } = phonePage(binding);
    send.click();
    fill('phone', second);
    fill('code', code);
    const message = status.textContent;
    if (result === '成功') requests[0].resolve({ retrySeconds: 60 });
    else requests[0].reject(Error('旧号码发送失败'));
    await flushPromises();
    expect(send.disabled).toBe(false);
    expect(status.textContent).toBe(message);
    expect(id('code').value).toBe(code);
    fill('phone', first);
    expect(send.disabled).toBe(result === '成功');
  });

  test('旧请求失败不会解锁正在发送的新号码', async () => {
    const { api, requests, send } = phonePage(binding);
    send.click();
    fill('phone', second);
    send.click();
    expect(api).toHaveBeenCalledTimes(2);
    requests[0].reject(Error('旧号码发送失败'));
    await flushPromises();
    expect(send.disabled).toBe(true);
    send.click();
    expect(api).toHaveBeenCalledTimes(2);
    requests[1].resolve({ retrySeconds: 60 });
    await flushPromises();
    expect(send.disabled).toBe(true);
  });

  test('提交时锁定输入、身份和按钮，失败后保留输入并允许重试', async () => {
    const { api, requests, form, status, confirm } = phonePage(binding);
    if (!binding) id('phoneRole').value = 'DRIVER';
    fill('code', code);
    form.requestSubmit();
    form.dispatchEvent(new Event('submit', { cancelable: true }));
    expect(api).toHaveBeenCalledOnce();
    expect(confirm).toHaveBeenCalledTimes(binding ? 1 : 0);
    const request = binding
      ? ['/identity/phone', 'PUT', { phone: first, code }]
      : ['/auth/sms/login', 'POST', { phone: first, code, role: 'DRIVER' }];
    expect(api).toHaveBeenCalledWith(...request);
    const controls = form.querySelectorAll('input, select, button');
    for (const control of controls) expect(control.matches(':disabled') || control.readOnly).toBe(true);
    requests[0].reject(Error('网络暂时不可用'));
    await flushPromises();
    expect(status.textContent.trim()).not.toBe('');
    expect(id('phone').value).toBe(first);
    expect(id('code').value).toBe(code);
    if (!binding) expect(id('phoneRole').value).toBe('DRIVER');
    for (const control of controls) expect(control.matches(':disabled') || !!control.readOnly).toBe(false);
    form.requestSubmit();
    expect(api).toHaveBeenCalledTimes(2);
    expect(api).toHaveBeenLastCalledWith(...request);
    requests[1].reject(Error('验证码已过期'));
    await flushPromises();
  });
});

test('短信登录身份不匹配时提示重新获取，切回号码不再提示旧码有效', async () => {
  const { requests, form, send, status } = phonePage(false);
  send.click();
  requests[0].resolve({ retrySeconds: 60 });
  await flushPromises();
  fill('code', code);
  form.requestSubmit();
  requests[1].reject(Object.assign(Error('手机号与所选身份不符'), { status: 403 }));
  await flushPromises();
  expect(id('code').value).toBe('');
  expect(status.textContent).toContain('重新获取');
  fill('phone', second);
  fill('phone', first);
  expect(send.disabled).toBe(true);
  expect(status.textContent).toContain('失效');
});

test('取消换绑确认时不提交，输入保持不变', () => {
  const { api, form, confirm } = phonePage(true);
  confirm.mockReturnValue(false);
  fill('code', code);
  form.requestSubmit();
  expect(confirm).toHaveBeenCalledOnce();
  expect(api).not.toHaveBeenCalled();
  expect(id('phone').value).toBe(first);
  expect(id('code').value).toBe(code);
  expect(form.querySelector('[type=submit]').disabled).toBe(false);
});
