export function guideEditor(load) {
  const { byId, el, form, run } = desk;
  const panel = byId('editor');
  const edit = byId('edit');
  const add = byId('add');
  const status = byId('editorStatus');
  const pending = new Set();
  let current, original;
  let saving = false;

  const snapshot = () => new URLSearchParams(new FormData(edit)).toString();
  function canLeave() {
    return !saving && (panel.hidden || original === snapshot() || confirm('有未保存的修改，确认放弃这些修改？'));
  }

  function message(text, error = false) {
    status.classList.toggle('error', error);
    status.textContent = text;
  }

  function open(item) {
    if (pending.has(String(item?.id)) || !canLeave()) return;
    current = item;
    for (const name of ['category', 'title', 'content']) edit.elements[name].value = item?.[name] || '';
    for (const name of ['faq', 'published']) edit.elements[name].checked = !!item?.[name];
    original = snapshot();
    byId('editorTitle').textContent = item ? '编辑指南' : '新建指南';
    message('');
    panel.hidden = false;
    edit.elements.category.focus();
  }

  function close() {
    panel.hidden = true;
    current = original = undefined;
    edit.reset();
    message('');
    add.focus();
  }

  function syncActions() {
    for (const control of byId('articles').querySelectorAll('[data-guide-id]')) {
      control.disabled = saving || pending.has(control.dataset.guideId);
    }
  }

  function setSaving(value) {
    saving = value;
    add.disabled = value;
    edit.setAttribute('aria-busy', String(value));
    for (const control of edit.elements) control.disabled = value;
    syncActions();
  }

  add.hidden = false;
  add.onclick = () => open();
  byId('dismiss').onclick = () => {
    if (canLeave()) close();
  };
  form(edit, async (fields) => {
    if (saving || panel.hidden) return;
    setSaving(true);
    message('正在保存指南…');
    try {
      await ui.api('/guides', 'POST', {
        ...fields,
        id: current?.id,
        revision: current?.revision ?? 0,
        faq: !!fields.faq,
        published: !!fields.published,
      });
    } catch (error) {
      if (error.name === 'AbortError') return message('');
      message(
        error.status === 409
          ? '指南已被修改或删除。本次输入已保留，请先复制需要的内容，再查询最新指南。'
          : '本次输入已保留。' + error.message,
        true,
      );
      return;
    } finally {
      setSaving(false);
    }
    close();
    ui.notice('指南已保存');
    run(() => load(0));
  });

  async function change(item, label, apply) {
    const id = String(item.id);
    if (saving || pending.has(id)) return;
    if (current?.id === item.id) {
      message('请先保存或取消当前编辑，再' + label + '这篇指南。', true);
      edit.elements.category.focus();
      return;
    }
    if (!confirm('确认' + label + '《' + ui.displayStop(item.title) + '》？')) return;
    pending.add(id);
    syncActions();
    try {
      await apply();
      ui.notice('指南已' + label);
      await load(0);
    } finally {
      pending.delete(id);
      syncActions();
    }
  }

  function actions(item) {
    const group = el('div', null, 'actions');
    function action(label, apply) {
      const control = el('button', label, 'secondary');
      control.type = 'button';
      control.dataset.guideId = item.id;
      control.disabled = saving || pending.has(control.dataset.guideId);
      control.onclick = () => run(() => (apply ? change(item, label, apply) : open(item)));
      group.append(control);
    }
    action('编辑');
    action(item.published ? '下架' : '发布', () => ui.api('/guides', 'POST', { ...item, published: !item.published }));
    if (!item.published) action('删除', () => ui.api('/guides/' + item.id + '?revision=' + item.revision, 'DELETE'));
    return group;
  }

  return { actions };
}
