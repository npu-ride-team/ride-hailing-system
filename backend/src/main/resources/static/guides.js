import { onboarding } from './guide-walk.js';
import { lessonsFor } from './guide-library.js';
import { guideEditor } from './guide-editor.js';

desk.start(async (user) => {
  const { byId, el, button, form, pager, run } = desk;
  const query = byId('query');
  const category = query.elements.category;
  const handbook = lessonsFor(user.role);
  const topics = [...new Set(handbook.map((item) => item.category))];
  const reset = byId('resetGuide');
  const retry = byId('retryGuides');
  const note = byId('resultNote');
  const community = byId('community');
  const editor = user.role === 'ADMIN' ? guideEditor(load) : null;
  let version = 0,
    displayed,
    failed,
    lessonQuery;
  onboarding(user, byId('firstSteps'));
  byId('handbook').querySelector('h2').textContent = ui.roles[user.role] + '操作手册';
  category.append(...topics.map((c) => new Option(c, c)));
  const chips = ['', ...topics].map((name) => {
    const chip = button(name || '全部', () => {
      category.value = name;
      return load(0);
    });
    byId('topics').append(chip);
    return chip;
  });

  function filters() {
    const params = new URLSearchParams(new FormData(query));
    params.set('q', params.get('q').trim());
    return params;
  }

  function matches(item, keyword) {
    return [item.title, item.content, item.category].some((field) => field.toLowerCase().includes(keyword));
  }

  // 只创建文本节点，不把搜索词和指南内容拼入 HTML。
  function marked(text, keyword) {
    const fragment = document.createDocumentFragment();
    const value = ui.displayStop(text);
    if (!keyword) {
      fragment.append(value);
      return fragment;
    }
    const escaped = keyword.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const parts = value.split(new RegExp('(' + escaped + ')', 'giu'));
    parts.forEach((part, i) => fragment.append(i % 2 ? el('mark', part) : part));
    return fragment;
  }

  function article(item, keyword, platform) {
    const row = el('details');
    const heading = el('summary');
    const tag = el('span', null, 'category-label');
    tag.append(marked(item.category, keyword));
    const title = el('span', null, 'guide-title');
    title.append(marked(item.title, keyword));
    heading.append(tag, title);
    if (platform && item.faq) heading.append(el('span', '常见问题', 'guide-badge'));
    if (platform && editor && !item.published) heading.append(el('span', '未发布', 'guide-badge draft'));
    const content = el('p', null, 'prose');
    content.append(marked(item.content, keyword));
    row.append(heading, content);
    if (keyword && !matches({ ...item, content: '' }, keyword)) {
      const index = item.content.toLowerCase().indexOf(keyword);
      if (index >= 0) {
        const preview = el('span', null, 'guide-preview');
        const start = Math.max(0, index - 24);
        const end = index + keyword.length + 42;
        preview.append(
          start ? '…' : '',
          marked(item.content.slice(start, end), keyword),
          end < item.content.length ? '…' : '',
        );
        title.append(preview);
      }
    }
    if (platform) {
      row.append(el('small', '更新于 ' + ui.date(item.updated_at), 'muted'));
      if (editor) row.append(editor.actions(item));
    } else if (item.href) {
      row.append(desk.link('前往操作 →', item.href));
    }
    return row;
  }

  function showLessons(keyword, selected, faq, key) {
    if (lessonQuery === key) return byId('lessons').childElementCount;
    lessonQuery = key;
    const items = handbook.filter(
      (item) => (!selected || item.category === selected) && (!faq || item.faq) && matches(item, keyword),
    );
    byId('handbook').hidden = !items.length;
    byId('lessonCount').textContent = items.length + ' 条';
    byId('lessons').replaceChildren(...items.map((item) => article(item, keyword, false)));
    return items.length;
  }

  async function load(page = 0, params = filters()) {
    const turn = ++version;
    const key = params.toString();
    const keyword = params.get('q').toLowerCase();
    const selected = params.get('category');
    const faq = params.get('faq') === 'true';
    const filtered = Boolean(keyword || selected || faq);
    reset.hidden = !filtered;
    chips.forEach((chip, i) => chip.setAttribute('aria-pressed', String((topics[i - 1] || '') === selected)));
    const count = showLessons(keyword, selected, faq, key);
    // 只在同一条件下保留上一页。切换条件时不展示无关结果。
    if (displayed !== key) community.hidden = true;
    failed = null;
    retry.hidden = true;
    note.textContent = '正在查询平台指南…';
    community.setAttribute('aria-busy', 'true');
    try {
      const result = await ui.api('/guides?' + key + '&page=' + page);
      if (turn !== version) return;
      if (page && !result.items.length) return load(Math.max(0, Math.ceil(result.total / 10) - 1), params);
      const categories = [...new Set([...topics, ...result.categories])];
      byId('guideCategories').replaceChildren(...categories.map((c) => new Option(c, c)));
      if (selected && !categories.includes(selected)) categories.push(selected);
      category.replaceChildren(new Option('全部分类', ''), ...categories.map((c) => new Option(c, c)));
      category.value = selected;
      const rows = result.items.map((item) => article(item, keyword, true));
      byId('articles').replaceChildren(...rows);
      byId('articleCount').textContent = result.total + ' 条';
      community.hidden = !rows.length;
      displayed = key;
      note.textContent = !count && !rows.length ? '没找到相关指南。试试缩短关键词，或清除筛选。' : '';
      pager(byId('pages'), page, result.more, (n) => load(filters().toString() === key ? n : 0));
    } catch (error) {
      if (turn !== version || error.name === 'AbortError') return;
      failed = { page, params };
      retry.hidden = false;
      note.textContent = !community.hidden
        ? '平台指南更新失败，已保留上次结果。'
        : count
          ? '平台指南加载失败，仍可查阅操作手册。'
          : '暂时无法加载平台指南，请重试。';
    } finally {
      if (turn === version) community.setAttribute('aria-busy', 'false');
    }
  }

  reset.onclick = () => {
    query.reset();
    category.value = '';
    run(() => load(0));
  };
  retry.onclick = () =>
    run(() =>
      failed && failed.params.toString() === filters().toString() ? load(failed.page, failed.params) : load(0),
    );
  window.addEventListener('online', () => {
    if (failed && failed.params.toString() === filters().toString()) retry.click();
  });
  form(query, () => load(0));
  query.onchange = (e) => {
    if (e.target.tagName === 'SELECT') run(() => load(0));
  };
  query.elements.q.onsearch = () => {
    if (!query.elements.q.value) run(() => load(0));
  };
  await load(0);
});
