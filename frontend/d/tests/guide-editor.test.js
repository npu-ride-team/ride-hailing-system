import { afterEach, expect, test, vi } from 'vitest';
import { flushPromises } from '@vue/test-utils';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const read = (name) => readFileSync(resolve('../../backend/src/main/resources/static', name), 'utf8');
const id = (name) => document.getElementById(name);
const draft = { id: 1, title: '如何查看账单', category: '行程', content: '打开钱包', revision: 2, published: true };

function editor(api) {
  const ui = { api, notice: vi.fn(), displayStop: (value) => value };
  document.body.innerHTML = read('guides.html').split('<body>')[1].split('</body')[0];
  const desk = new Function('ui', read('desk.js') + '\nreturn desk;')(ui);
  const load = vi.fn();
  const factory = new Function(
    'ui',
    'desk',
    read('guide-editor.js').replace('export function', 'function') + '\nreturn guideEditor;',
  );
  const editor = factory(ui, desk)(load);
  const action = (item) => {
    const actions = editor.actions(item);
    id('articles').append(actions);
    return actions.querySelectorAll('button');
  };
  const [edit, toggle] = action(draft);
  const [, other] = action({ ...draft, id: 2 });
  edit.click();
  const content = id('edit').elements.content;
  content.value = '修改中的正文';
  return { load, content, toggle, other };
}
afterEach(() => {
  document.body.replaceChildren();
  vi.restoreAllMocks();
});

test('指南保存中禁止再次提交，版本冲突后保留草稿并恢复操作', async () => {
  let reject;
  const api = vi.fn(
    () =>
      new Promise((_, fail) => {
        reject = fail;
      }),
  );
  const { load, content, other } = editor(api);
  const form = id('edit');
  form.requestSubmit();
  form.dispatchEvent(new Event('submit', { cancelable: true }));
  expect(api).toHaveBeenCalledTimes(1);
  expect(api.mock.calls[0][2]).toMatchObject({ id: 1, revision: 2, content: '修改中的正文' });
  expect(id('add').disabled).toBe(true);
  expect(other.disabled).toBe(true);
  reject(Object.assign(Error('版本冲突'), { status: 409 }));
  await flushPromises();
  expect(content.value).toBe('修改中的正文');
  expect(content.disabled).toBe(false);
  expect(id('editor').hidden).toBe(false);
  expect(id('editorStatus').textContent).toContain('保留');
  expect(load).not.toHaveBeenCalled();
});

test('切换编辑时可保留草稿，同一篇不能同时下架，操作另一篇不关闭草稿', async () => {
  const api = vi.fn().mockResolvedValue({});
  const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
  const { content, toggle, other, load } = editor(api);
  id('add').click();
  expect(confirm).toHaveBeenCalledOnce();
  toggle.click();
  expect(api).not.toHaveBeenCalled();
  confirm.mockReturnValue(true);
  other.click();
  await flushPromises();
  expect(api).toHaveBeenCalledOnce();
  expect(api.mock.calls[0][2]).toMatchObject({ id: 2, published: false });
  expect(load).toHaveBeenCalledOnce();
  expect(content.value).toBe('修改中的正文');
  expect(id('editor').hidden).toBe(false);
});
