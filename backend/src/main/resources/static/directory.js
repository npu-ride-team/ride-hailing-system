const el = (id) => document.getElementById(id);
function node(name, text) {
  const element = document.createElement(name);
  if (text != null) element.textContent = text;
  return element;
}
function plainButton(text, work) {
  const button = node('button', text);
  button.type = 'button';
  button.className = 'plain';
  button.onclick = work;
  return button;
}
function action(text, work) {
  const button = plainButton(text, async () => {
    button.disabled = true;
    try {
      await work();
    } catch (e) {
      ui.notice(e.message, true);
    } finally {
      button.disabled = false;
    }
  });
  return button;
}
async function openDirectory(role, setup) {
  if (!ui.token) return;
  try {
    const user = await ui.api('/auth/me');
    if (user.role !== role) return location.replace('/');
    await ui.identity(user);
    if (el('reviewLink') && !(await ui.mode)) el('reviewLink').href = '/orders.html';
    await setup();
  } catch (e) {
    if (e.name !== 'AbortError') ui.notice(e.message, true);
  }
}
async function picture(path, signal) {
  const response = await fetch('/api/identity/' + path, {
    signal,
    headers: { Authorization: 'Bearer ' + ui.token },
    cache: 'no-store',
  });
  if (!response.ok) throw Error('图片加载失败');
  return URL.createObjectURL(await response.blob());
}
function setOptions(input, values) {
  for (const [value, text] of Object.entries(values)) input.add(new Option(text, value));
}
async function vehicleOptions(form) {
  const { cities, types } = await ui.api('/identity/options');
  if (!Array.isArray(cities) || !types || typeof types !== 'object' || Array.isArray(types))
    throw Error('城市或车型数据不完整。');
  const areas = Object.fromEntries(cities.map((c) => [c.code, c.name]));
  setOptions(form.elements.cityCode, areas);
  setOptions(form.elements.vehicleType, types);
  return { areas, types };
}
function addRow(...values) {
  const body = el('records');
  const headers = body.closest('table').tHead.rows[0].cells;
  const row = body.insertRow();
  for (const value of values) {
    const cell = row.insertCell();
    cell.dataset.label = headers[cell.cellIndex].textContent;
    if (Array.isArray(value)) cell.append(...value);
    else cell.textContent = value ?? '—';
  }
}
function directoryPages(path, render) {
  const form = el('filters');
  const records = el('records');
  const table = records.closest('.data');
  const pages = el('pages');
  const result = node('div');
  result.id = 'directoryStatus';
  result.setAttribute('role', 'status');
  const pending = node('p', '筛选条件已修改，点击“查询”应用。');
  pending.id = 'directoryPending';
  pending.hidden = true;
  form.after(pending, result);
  const back = plainButton('上一页', () => load(page - 1));
  const forward = plainButton('下一页', () => load(page + 1));
  const count = node('span');
  count.setAttribute('role', 'status');
  pages.replaceChildren(count, back, forward);
  let page = 1;
  let last = 1;
  let request = 0;
  let filters = '';
  function criteria() {
    const params = new URLSearchParams();
    for (const [name, value] of new FormData(form)) {
      if (value.trim()) params.set(name, value.trim());
    }
    return params.toString();
  }
  const refresh = plainButton('刷新', () => load());
  function updateFilters() {
    const dirty = criteria() !== filters;
    pending.hidden = !dirty;
    back.disabled = dirty || page <= 1;
    forward.disabled = dirty || page >= last;
    refresh.disabled = dirty || table.getAttribute('aria-busy') === 'true';
  }
  // 翻页、重试和写入后的自动刷新只读取已应用的条件。
  async function load(next = page) {
    const version = ++request;
    page = next;
    const query = new URLSearchParams(filters);
    query.set('page', next);
    records.replaceChildren();
    table.hidden = pages.hidden = true;
    table.setAttribute('aria-busy', 'true');
    result.hidden = false;
    result.textContent = '正在加载第 ' + next + ' 页…';
    updateFilters();
    try {
      const data = await ui.api(path + '?' + query);
      if (version !== request) return;
      const { items, size, total } = data || {};
      if (
        !Array.isArray(items) ||
        !Number.isSafeInteger(size) ||
        size < 1 ||
        !Number.isSafeInteger(total) ||
        total < 0 ||
        data.page !== next
      )
        throw Error('分页数据不完整，请重试。');
      last = Math.max(1, Math.ceil(total / size));
      if (next > last) return load(last);
      if ((!items.length && total > 0) || items.length > size || items.length > total)
        throw Error('记录已变动，请重试。');
      if (!items.length) {
        result.textContent = filters ? '没有匹配的记录，请调整条件或重置筛选。' : '暂无记录';
      } else {
        for (const item of items) render(item);
        count.textContent = '共 ' + total + ' 条　第 ' + page + ' / ' + last + ' 页';
        table.hidden = pages.hidden = false;
        table.scrollTop = 0;
        result.hidden = true;
        result.replaceChildren();
      }
      return true;
    } catch (e) {
      if (version !== request || e.name === 'AbortError') return;
      records.replaceChildren();
      const error = node('span', '第 ' + next + ' 页加载失败。' + e.message);
      error.id = 'directoryError';
      const retry = action('重试', () => load(next));
      retry.id = 'directoryRetry';
      retry.className = 'secondary';
      result.replaceChildren(error, retry);
      return false;
    } finally {
      if (version === request) {
        table.setAttribute('aria-busy', 'false');
        updateFilters();
      }
    }
  }
  form.append(
    plainButton('重置', () => {
      form.reset();
      filters = criteria();
      return load(1);
    }),
    refresh,
  );
  form.oninput = form.onchange = updateFilters;
  form.onsubmit = (event) => {
    event.preventDefault();
    filters = criteria();
    void load(1);
  };
  return load;
}
