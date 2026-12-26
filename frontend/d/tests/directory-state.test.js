import { afterEach, describe, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8');
const id = (name) => document.getElementById(name);
const current = () => id('records').textContent;
const result = (page, total, ...items) => ({ page, total, items, size: 2 });

function directory(name) {
  const page = new DOMParser().parseFromString(read(name + '.html'), 'text/html');
  document.body.replaceChildren(...page.body.children);
  const requests = [];
  const api = vi.fn((path) => {
    const request = Promise.withResolvers();
    requests.push({ ...request, path });
    return request.promise;
  });
  const setup = new Function(
    'ui',
    read('directory.js') + '\nreturn path => directoryPages(path, item => addRow(item));',
  );
  const load = setup({ api })('/admin/' + name);
  const form = id('filters');
  const edit = (text) => {
    form.elements.keyword.value = text;
    form.elements.keyword.dispatchEvent(new Event('input', { bubbles: true }));
  };
  return {
    load,
    form,
    requests,
    edit,
    submit: (text) => {
      edit(text);
      form.requestSubmit();
    },
    button: (text) => [...document.querySelectorAll('button')].find((b) => b.textContent === text),
  };
}

afterEach(() => document.body.replaceChildren());

describe.each(['passengers', 'vehicles'])('%s 目录管理', (name) => {
  test('乱序完成的旧查询不能替换新结果或显示过时错误', async () => {
    const { load, requests, submit } = directory(name);
    const initial = load();
    submit('旧关键词');
    submit(' 当前  ');
    expect(requests[2].path).toBe('/admin/' + name + '?keyword=' + encodeURIComponent('当前') + '&page=1');
    requests[1].reject(Error('已过时'));
    await flushPromises();
    expect(id('directoryStatus').textContent).toContain('正在加载');
    requests[2].resolve(result(1, 1, '当前'));
    await flushPromises();
    requests[0].resolve(result(1, 1, '历史'));
    await initial;
    expect(current()).toBe('当前');
    expect(id('directoryError')).toBeNull();
    expect(id('records').closest('.data').getAttribute('aria-busy')).toBe('false');
  });

  test('翻页失败时移除原操作，重试保持页码和已应用条件，未提交的输入仍保留', async () => {
    const { submit, edit, requests, button, form } = directory(name);
    submit('甲');
    requests[0].resolve(result(1, 3, '第一条', '第二条'));
    await flushPromises();
    button('下一页').click();
    edit('乙');
    requests[1].reject(Error('服务繁忙'));
    await flushPromises();
    expect(current()).toBe('');
    expect(id('pages').hidden).toBe(true);
    expect(id('directoryPending').hidden).toBe(false);
    expect(id('directoryError').textContent).toContain('服务繁忙');
    id('directoryRetry').click();
    expect(requests[2].path).toBe(requests[1].path);
    expect(requests[2].path).toContain('page=2');
    requests[2].resolve(result(2, 3, '第三条'));
    await flushPromises();
    expect(current()).toBe('第三条');
    expect(form.elements.keyword.value).toBe('乙');
    expect(button('上一页').disabled).toBe(true);
    expect(button('刷新').disabled).toBe(true);
    edit('甲');
    expect(button('上一页').disabled).toBe(false);
    expect(button('下一页').disabled).toBe(true);
    button('上一页').click();
    requests[3].resolve(result(1, 3, '甲', '乙'));
    await flushPromises();
    expect(button('上一页').disabled).toBe(true);
    expect(button('下一页').disabled).toBe(false);
  });

  test('总数变少直接回到最后一页，空结果可重置', async () => {
    const { load, submit, requests, button } = directory(name);
    const pending = load(8);
    requests[0].resolve(result(8, 4));
    await flushPromises();
    expect(requests[1].path).toBe('/admin/' + name + '?page=2');
    requests[1].resolve(result(2, 4, '末页'));
    expect(await pending).toBe(true);
    expect(current()).toBe('末页');
    submit('无匹配');
    requests[2].resolve(result(1, 0));
    await flushPromises();
    expect(id('directoryStatus').textContent).toContain('没有匹配');
    expect(current()).toBe('');
    button('重置').click();
    expect(requests[3].path).toBe('/admin/' + name + '?page=1');
    requests[3].resolve(result(1, 0));
    await flushPromises();
    expect(id('directoryStatus').textContent).toBe('暂无记录');
  });

  test('不完整的分页响应允许重试，不展示错误数据', async () => {
    const { load, requests } = directory(name);
    const pending = load();
    requests[0].resolve({ items: ['无效'], total: 1 });
    expect(await pending).toBe(false);
    expect(current()).toBe('');
    expect(id('directoryRetry')).toBeTruthy();
  });
});
