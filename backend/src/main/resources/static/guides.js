import { onboarding } from './guide-walk.js';
import { lessonsFor } from './guide-library.js';

desk.start(async (user) => {
  const { byId, el, button, form, pager, run } = desk;
  const admin = user.role === 'ADMIN';
  const edit = byId('edit'),
    query = byId('query'),
    category = query.elements.category;
  const handbook = lessonsFor(user.role);
  const topics = [...new Set(handbook.map((item) => item.category))];
  category.append(...topics.map((c) => new Option(c, c)));
  const reset = byId('resetGuide');
  let current,
    page = 0,
    request = 0;
  onboarding(user, byId('firstSteps'));
  byId('handbook').querySelector('h2').textContent = ui.roles[user.role] + '操作手册';
  const chips = ['', ...topics].map((name) => {
    const chip = button(name || '全部', () => {
      category.value = name;
      return load(0);
    });
    byId('topics').append(chip);
    return chip;
  });
  reset.onclick = () => {
    category.value = '';
    query.elements.q.value = '';
    query.elements.faq.value = 'false';
    run(() => load(0));
  };
  function editor(item) {
    current = item;
    for (const name of ['category', 'title', 'content']) edit.elements[name].value = item?.[name] || '';
    for (const name of ['faq', 'published']) edit.elements[name].checked = !!item?.[name];
    byId('editor').hidden = false;
    edit.elements.category.focus();
  }
  async function save(item) {
    await ui.api('/guides', 'POST', item);
    byId('editor').hidden = true;
    ui.notice('指南已保存');
    await load(0);
  }
  if (admin) {
    byId('add').hidden = false;
    byId('add').onclick = () => editor();
    byId('dismiss').onclick = () => (byId('editor').hidden = true);
    form(edit, (f) =>
      save({ ...f, id: current?.id, revision: current?.revision || 0, faq: !!f.faq, published: !!f.published }),
    );
  }
  async function load(n) {
    const version = ++request;
    const filters = new URLSearchParams(new FormData(query));
    filters.set('q', filters.get('q').trim());
    const keyword = filters.get('q').toLowerCase();
    const selected = filters.get('category') || '';
    const faq = filters.get('faq') === 'true';
    const matches = handbook.filter(
      (item) =>
        (!selected || item.category === selected) &&
        (!faq || item.faq) &&
        (item.category + item.title + item.content).toLowerCase().includes(keyword),
    );
    const lessons = byId('lessons');
    lessons.replaceChildren();
    for (const item of matches) {
      const row = el('details');
      const heading = el('summary', item.title);
      heading.prepend(el('span', item.category, 'category-label'));
      row.append(heading, el('p', item.content, 'prose'));
      if (item.href) row.append(desk.link('前往操作 →', item.href));
      lessons.append(row);
    }
    byId('handbook').hidden = !matches.length;
    reset.hidden = !keyword && !selected && !faq;
    chips.forEach((chip, i) => chip.setAttribute('aria-pressed', String((topics[i - 1] || '') === selected)));
    byId('resultNote').textContent = '正在查询平台指南…';
    let result;
    try {
      result = await ui.api('/guides?' + filters + '&page=' + n);
    } catch (error) {
      if (version !== request) return;
      byId('community').hidden = true;
      byId('resultNote').textContent = '平台指南加载失败，可先查阅操作手册或重新查询。';
      throw error;
    }
    if (version !== request) return;
    page = n;
    const categories = [...new Set([...topics, ...result.categories])];
    category.replaceChildren(new Option('全部分类', ''), ...categories.map((c) => new Option(c, c)));
    category.value = categories.includes(selected) ? selected : '';
    byId('guideCategories').replaceChildren(...categories.map((c) => new Option(c, c)));
    byId('community').hidden = !result.items.length && !page;
    byId('resultNote').textContent =
      !matches.length && !result.items.length ? '没找到相关指南。试试缩短关键词，或清除筛选。' : '';
    const list = byId('articles');
    list.replaceChildren();
    for (const item of result.items) {
      const row = el('details');
      row.append(
        el(
          'summary',
          (item.faq ? '常见问题　' : '') +
            item.category +
            '　' +
            item.title +
            (admin && !item.published ? '（未发布）' : ''),
        ),
        el('p', item.content, 'prose'),
        el('small', ui.date(item.updated_at), 'muted'),
      );
      if (admin) {
        const actions = el('div', null, 'actions');
        actions.append(
          button('编辑', () => editor(item)),
          button(item.published ? '下架' : '发布', () => save({ ...item, published: !item.published })),
        );
        if (!item.published)
          actions.append(
            button('删除', async () => {
              if (!confirm('删除《' + item.title + '》？')) return;
              await ui.api('/guides/' + item.id + '?revision=' + item.revision, 'DELETE');
              await load(0);
            }),
          );
        row.append(actions);
      }
      list.append(row);
    }
    if (!result.items.length && page) list.append(el('p', '没有更多指南', 'muted'));
    pager(byId('pages'), page, result.more, load);
  }
  form(query, () => load(0));
  query.onchange = (e) => {
    if (e.target.tagName === 'SELECT') run(() => load(0));
  };
  query.elements.q.onsearch = () => {
    if (!query.elements.q.value) run(() => load(0));
  };
  await load(0);
});
