import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8');
const id = (name) => document.getElementById(name);
let page;

async function setup({ previous = false, decode = () => {}, width = 160, height = 90 } = {}) {
  const html = new DOMParser().parseFromString(read('drivers-docs.html'), 'text/html');
  document.body.replaceChildren(...html.body.children);
  page = new EventTarget();
  sessionStorage.setItem('ride.token', 'test');
  const state = previous ? 'REJECTED' : 'DRAFT';
  const submit = vi.fn().mockRejectedValue(Error('响应中断'));
  const api = async (path, method) => {
    if (path === '/auth/me') return { role: 'DRIVER' };
    if (path === '/identity/options') return { cities: [{ code: 'XIAN', name: '西安' }], types: { ECONOMY: '经济型' } };
    if (path === '/driver/eligibility') return { reviewState: state };
    if (path !== '/driver/documents') throw Error(path);
    if (method === 'POST') return submit();
    if (submit.mock.calls.length) return { state: 'PENDING', applicationId: 'new' };
    return { state, photos: previous ? { identityFront: 'old' } : {} };
  };
  const ui = { api, identity: vi.fn(), token: 'test', notice: vi.fn() };
  const urls = { createObjectURL: (file) => 'blob:' + file.name, revokeObjectURL: vi.fn() };
  const fetch = async () => ({ ok: true, blob: async () => ({ name: 'old' }) });
  class Photo {
    naturalWidth = width;
    naturalHeight = height;
    decode() {
      return decode(this.src);
    }
  }
  class Reader {
    readAsDataURL() {
      this.result = 'data:image/jpeg;base64,/9j/';
      this.onload();
    }
  }
  const script = read('directory.js') + '\n' + read('drivers-docs.js');
  new Function('ui', 'window', 'URL', 'fetch', 'Image', 'FileReader', script)(ui, page, urls, fetch, Photo, Reader);
  await flushPromises();
  return { submit, revoke: urls.revokeObjectURL, box: id('identityFront').closest('.document-photo') };
}

async function choose(input = id('identityFront')) {
  const file = {
    type: 'image/jpeg',
    name: input.name,
    size: 3,
    slice: () => ({ arrayBuffer: async () => new Uint8Array([255, 216, 255]).buffer }),
  };
  Object.defineProperty(input, 'files', { value: [file], configurable: true });
  input.dispatchEvent(new Event('change', { bubbles: true }));
  await flushPromises();
}

afterEach(() => {
  page.dispatchEvent(new Event('pagehide'));
  document.body.replaceChildren();
  sessionStorage.removeItem('ride.token');
  vi.restoreAllMocks();
});

test('旧照片解码迟到时保留新选择，替换及离开页面时各释放一次链接', async () => {
  const old = Promise.withResolvers();
  const { box, revoke } = await setup({
    previous: true,
    decode: (url) => (url === 'blob:old' ? old.promise : undefined),
  });
  expect(box.dataset.state).toBe('loading');
  await choose();
  old.resolve();
  await flushPromises();
  expect(box.dataset.state).toBe('ready');
  expect(box.querySelector('img').src).toBe('blob:identityFront');
  expect(revoke.mock.calls).toEqual([['blob:old']]);
  page.dispatchEvent(new Event('pagehide'));
  expect(revoke.mock.calls).toEqual([['blob:old'], ['blob:identityFront']]);
});

test('在解码完成前清除照片，迟到结果不会恢复预览或计入进度', async () => {
  const pending = Promise.withResolvers();
  const { box, revoke } = await setup({ decode: () => pending.promise });
  await choose();
  expect(box.dataset.state).toBe('checking');
  box.querySelector('.clear-photo').click();
  pending.resolve();
  await flushPromises();
  expect(box.dataset.state).toBe('empty');
  expect(box.querySelector('img').hasAttribute('src')).toBe(false);
  expect(box.querySelector('a').hasAttribute('href')).toBe(false);
  expect(id('photoProgress').textContent).toMatch(/0\s*\/\s*6/);
  expect(revoke).toHaveBeenCalledOnce();
});

test.each([
  [63, 90],
  [160, 6001],
  [4000, 3501],
])('拒绝超出后端尺寸规则的 %i × %i 照片', async (width, height) => {
  const { box, revoke } = await setup({ width, height });
  await choose();
  expect(box.dataset.state).toBe('error');
  expect(box.querySelector('.photo-status').textContent).toContain('像素');
  expect(box.querySelector('img').hidden).toBe(true);
  expect(revoke).toHaveBeenCalledOnce();
});

test('提交响应中断后核对到审核中，禁止再次提交并回收本地预览', async () => {
  const { submit, revoke } = await setup();
  const form = id('application');
  vi.spyOn(form, 'reportValidity').mockReturnValue(true);
  for (const input of form.querySelectorAll('input[type=file]')) await choose(input);
  const send = () => form.dispatchEvent(new Event('submit', { cancelable: true }));
  send();
  await flushPromises();
  expect(id('checkApplication').hidden).toBe(false);
  id('checkApplication').click();
  await flushPromises();
  expect(id('reviewState').textContent).toBe('审核中');
  expect(id('submitApplication').hidden).toBe(true);
  expect(id('checkApplication').hidden).toBe(true);
  expect(revoke).toHaveBeenCalledTimes(6);
  send();
  await flushPromises();
  expect(submit).toHaveBeenCalledOnce();
});
