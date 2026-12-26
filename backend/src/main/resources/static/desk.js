// 静态操作页共用小组件。只通过 textContent 显示用户输入。
const desk = (() => {
  const byId = (id) => document.getElementById(id);
  const el = (tag, text, cls) => {
    const node = document.createElement(tag);
    if (text != null) node.textContent = text;
    if (cls) node.className = cls;
    return node;
  };
  const link = (text, href) => Object.assign(el('a', text), { href });
  async function run(action, button) {
    if (button?.disabled) return;
    if (button) button.disabled = true;
    try {
      return await action();
    } catch (e) {
      if (e.name !== 'AbortError') {
        ui.notice(e.message, true);
        byId('notice').scrollIntoView({ block: 'nearest' });
      }
    } finally {
      if (button) button.disabled = false;
    }
  }
  function button(label, action, cls = 'secondary') {
    const b = el('button', label, cls);
    b.type = 'button';
    b.onclick = () => run(action, b);
    return b;
  }
  function form(node, action) {
    node.onsubmit = (e) => {
      e.preventDefault();
      run(() => action(Object.fromEntries(new FormData(node))), node.querySelector('button:not([type=button])'));
    };
  }
  function entry(title, description, ...controls) {
    const row = el('div', null, 'entry'),
      content = el('div'),
      actions = el('div', null, 'actions');
    content.append(el('strong', title), el('p', description, 'muted'));
    actions.append(...controls);
    row.append(content, actions);
    return row;
  }
  function pager(node, page, more, go) {
    node.replaceChildren();
    if (page > 0) node.append(button('上一页', () => go(page - 1)));
    if (page > 0 || more) node.append(el('span', '第 ' + (page + 1) + ' 页', 'muted'));
    if (more) node.append(button('下一页', () => go(page + 1)));
  }
  function start(action) {
    if (!ui.token) return;
    run(async () => {
      const user = await ui.api('/auth/me');
      await ui.identity(user);
      await action(user);
    });
  }
  const cases = { BILL: '账单申诉', INCIDENT: '在途异常', COMPLAINT: '服务投诉', APPEAL: '申诉' };
  return { byId, el, link, run, button, form, entry, pager, start, cases };
})();
