const el = (id) => document.getElementById(id);
function node(name, text) {
  const element = document.createElement(name);
  if (text != null) element.textContent = text;
  return element;
}
function action(text, work) {
  const button = node('button', text);
  button.type = 'button';
  button.className = 'plain';
  button.onclick = async () => {
    button.disabled = true;
    try {
      await work();
    } catch (e) {
      ui.notice(e.message, true);
    } finally {
      button.disabled = false;
    }
  };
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
async function picture(path) {
  const response = await fetch('/api/identity/' + path, {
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
  const areas = Object.fromEntries(cities.map((c) => [c.code, c.name]));
  setOptions(form.elements.cityCode, areas);
  setOptions(form.elements.vehicleType, types);
  return { areas, types };
}
function addRow(...values) {
  const row = el('records').insertRow();
  for (const value of values) {
    const cell = row.insertCell();
    if (Array.isArray(value)) cell.append(...value);
    else cell.textContent = value ?? '—';
  }
}
function directoryPages(path, render) {
  let page = 1;
  let request = 0;
  let filters = new URLSearchParams();
  async function load(next = page) {
    const version = ++request;
    const query = new URLSearchParams(filters);
    query.set('page', next);
    const data = await ui.api(path + '?' + query);
    if (version !== request) return;
    if (!data.items.length && next > 1) return load(next - 1);
    page = next;
    el('records').replaceChildren();
    for (const item of data.items) render(item);
    const back = action('上一页', () => load(page - 1));
    const forward = action('下一页', () => load(page + 1));
    back.disabled = page <= 1;
    forward.disabled = data.total <= page * data.size;
    el('pages').replaceChildren(
      node('span', data.total ? '共 ' + data.total + ' 条　第 ' + page + ' 页' : '没有匹配的记录'),
      back,
      forward,
    );
  }
  const form = el('filters');
  form.append(
    action('重置', () => {
      form.reset();
      filters = new URLSearchParams();
      return load(1);
    }),
    action('刷新', () => load()),
  );
  el('filters').onsubmit = (event) => {
    event.preventDefault();
    filters = new URLSearchParams(new FormData(event.currentTarget));
    load(1).catch((e) => ui.notice(e.message, true));
  };
  return load;
}
