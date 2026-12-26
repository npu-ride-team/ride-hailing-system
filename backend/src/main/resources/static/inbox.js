desk.start(async (user) => {
  const { byId, el, link } = desk;
  const list = byId('letters'),
    more = byId('more'),
    status = byId('mailStatus');
  const all = byId('allMail'),
    unread = byId('unreadMail'),
    bulk = byId('readAll'),
    refresh = byId('refreshMail');
  const input = byId('mailSearch'),
    mode = byId('mailMode'),
    validation = byId('mailValidation'),
    exact = byId('exactMail'),
    error = byId('mailError'),
    update = byId('updateMail');
  const categories = byId('mailCategories').querySelectorAll('button');
  const labels = { ALL: '全部', TRIP: '行程', WALLET: '资金', ACCOUNT: '账号', NOTICE: '通知' };
  let applied = { unread: false, category: 'ALL', q: '' },
    requested = applied;
  let revision = 0,
    loading = false,
    writing = false,
    retry,
    newest,
    cursor,
    total,
    matched = 0;
  const filtered = (f) => Boolean(f.orderId || f.q || f.category !== 'ALL');
  // 按十进制字符串处理订单号，避免大于安全整数的编号被四舍五入。
  function orderNumber(value) {
    const id = value.replace(/^0+/, '');
    return /^[1-9]\d{0,18}$/.test(id) && (id.length < 19 || id <= '9223372036854775807') ? id : '';
  }
  function isDirty() {
    return mode.value === 'order'
      ? !applied.orderId || orderNumber(input.value.trim()) !== applied.orderId
      : Boolean(applied.orderId) || input.value.trim() !== applied.q;
  }
  function edit() {
    const order = mode.value === 'order';
    input.placeholder = order ? '输入完整订单号' : '文字或单号片段';
    input.inputMode = order ? 'numeric' : 'search';
    validation.hidden = true;
    input.removeAttribute('aria-invalid');
    sync();
  }
  function byOrder(id, category = 'ALL') {
    mode.value = 'order';
    input.value = id;
    edit();
    select({ category });
  }
  const paths = {
    wallet: 'M20 8V6H5a2 2 0 0 1 0-4h13v4M3 4v15q0 2 2 2h15v-5M21 10h-5a3 3 0 0 0 0 6h5zM16 13h.2',
    account: 'M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0M4 21a8 7 0 0 1 16 0',
    trip: 'M7 6a2 2 0 1 1-4 0 2 2 0 1 1 4 0M21 18a2 2 0 1 1-4 0 2 2 0 1 1 4 0M7 6h10a3 3 0 0 1 0 6H7a3 3 0 0 0 0 6h10',
    notice: 'M5 17h14l-2-4V9a5 5 0 0 0-10 0v4zM10 20q2 2 4 0M12 4V2',
    read: 'M3 12l5 5L20 5',
    both: 'M2 12l5 5L18 6M12 16l2 2 8-9',
    refresh: 'M20 5v6h-6M20 10a8 8 0 1 0-1 7',
    next: 'M9 6l6 6-6 6',
    empty: 'M3 8l9 6 9-6M3 6h18v13H3z',
    search: 'M16 16l5 5M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0',
    all: 'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
  };
  function icon(name) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    const path = document.createElementNS(svg.namespaceURI, 'path');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    path.setAttribute('d', paths[name]);
    svg.append(path);
    return svg;
  }
  const day = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Shanghai' });
  const clock = new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  });
  function timestamp(raw) {
    const date = new Date(raw);
    if (!Number.isFinite(+date)) return el('time', ui.date(raw));
    const d = day.format(date);
    const label = d === day.format(Date.now()) ? '今天' : d === day.format(Date.now() - 86400000) ? '昨天' : d;
    return Object.assign(el('time', label + ' ' + clock.format(date)), {
      title: ui.date(raw),
      dateTime: date.toISOString(),
    });
  }
  function highlight(tag, raw, q) {
    const node = el(tag),
      text = ui.displayStop(raw);
    if (!q) node.textContent = text;
    else
      text.split(q).forEach((part, i) => {
        if (i) node.append(el('mark', q));
        node.append(part);
      });
    return node;
  }
  function row(item, filter) {
    const { q } = filter;
    const { order_id: id, topic } = item;
    const kind = (item.category || 'NOTICE').toLowerCase();
    const li = el('li', null, 'mail-row'),
      badge = el('span', null, 'mail-icon mail-' + kind);
    badge.append(icon(kind));
    const target = window.rideMailTarget(user.role, item);
    const body = el('div', null, 'mail-body'),
      view = link(target.label, target.href);
    if (/^客服(咨询|回复)$/.test(topic)) {
      view.onclick = (e) => {
        e.preventDefault();
        const ticket = item.content.match(/工单\s*#(\d+)/)?.[1];
        const event = new CustomEvent('ride:open-ticket', { detail: { ticket, orderId: id }, cancelable: true });
        if (window.dispatchEvent(event)) ui.notice('客服正在加载，请稍后重试。', true);
      };
    }
    view.append(icon('next'));
    body.append(highlight('strong', topic, q), timestamp(item.created_at));
    if (id && !filter.orderId && (Number.isSafeInteger(id) || typeof id === 'string') && orderNumber(String(id))) {
      const only = el('button', null, 'mail-order-filter');
      only.dataset.orderId = String(id);
      only.setAttribute('aria-label', '只看订单 #' + id + ' 的消息');
      only.append(highlight('span', '订单 #' + id, q), el('span', '只看本单'));
      only.onclick = () => byOrder(String(id));
      body.append(only);
    }
    body.append(highlight('p', item.content, q));
    li.append(badge, body, view);
    if (!item.read_at) {
      li.classList.add('unread');
      const check = el('button', null, 'mail-check');
      check.title = '标为已读';
      check.setAttribute('aria-label', check.title);
      check.append(icon('read'));
      check.onclick = () => mark(item.id, li);
      li.append(check);
    }
    return li;
  }

  function sync() {
    const busy = loading || writing;
    list.setAttribute('aria-busy', String(busy));
    const dirty = isDirty();
    bulk.disabled = busy || !newest || matched === 0 || dirty || !error.hidden;
    bulk.lastChild.textContent = filtered(applied) ? '标记结果已读' : '全部已读';
    bulk.title = dirty
      ? '请先搜索，再标记结果'
      : filtered(applied)
        ? '将所有符合当前筛选的消息标为已读'
        : '将所有消息标为已读';
    byId('mailCount').textContent = matched > 99 ? '99+' : String(matched);
    unread.setAttribute('aria-label', '未读 ' + matched + ' 条');
    all.setAttribute('aria-pressed', String(!applied.unread));
    unread.setAttribute('aria-pressed', String(applied.unread));
    categories.forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.category === applied.category)));
    byId('mailScope').hidden = !filtered(applied) && !dirty;
    exact.hidden = dirty || !orderNumber(applied.q);
    exact.disabled = busy || dirty;
    const scope = [
      applied.category === 'ALL' ? '' : labels[applied.category],
      applied.orderId ? '订单 #' + applied.orderId : applied.q ? '关键词“' + applied.q + '”' : '',
    ].filter(Boolean);
    byId('scopeText').textContent = dirty
      ? loading
        ? '正在更新消息…'
        : '筛选条件已修改，请搜索后再标记已读。'
      : [...scope, '匹配未读 ' + matched + ' 条'].join('　');
    for (const b of list.querySelectorAll('.mail-check')) b.disabled = busy || !error.hidden || dirty;
    for (const b of list.querySelectorAll('.mail-order-filter')) b.disabled = busy;
    more.disabled = busy || !error.hidden || dirty;
    for (const b of [refresh, byId('retryMail'), update]) b.disabled = busy;
    for (const b of [...categories, all, unread, byId('clearMailFilters'), byId('findMail').querySelector('button')])
      b.disabled = writing;
  }
  function empty() {
    status.replaceChildren();
    if (list.children.length || !more.hidden || !error.hidden) return;
    const title = filtered(applied) ? '没有符合条件的消息' : applied.unread ? '没有未读消息' : '暂无消息';
    status.append(icon('empty'), el('strong', title));
    if (filtered(applied))
      status.append(
        el('span', applied.orderId ? '请核对订单号，或清除筛选后再试。' : '换个关键词，或清除筛选后再试。'),
      );
  }
  function failure(e, action, info) {
    if (e.name === 'AbortError') return;
    retry = action;
    byId('mailErrorText').textContent = info + ' ' + e.message;
    error.hidden = false;
    status.replaceChildren();
  }
  function params(f) {
    const p = new URLSearchParams();
    if (f.category !== 'ALL') p.set('category', f.category);
    if (f.q) p.set('q', f.q);
    if (f.orderId) p.set('orderId', f.orderId);
    return p;
  }
  async function load(filter = applied, append = false) {
    const turn = ++revision;
    requested = filter;
    const query = params(filter);
    query.set('unread', filter.unread);
    if (append) query.set('before', cursor);
    loading = true;
    sync();
    if (!list.children.length) status.textContent = '正在读取消息…';
    try {
      const data = await ui.api('/inbox?' + query);
      if (turn !== revision) return;
      // 旧版本服务会忽略未知参数。只有服务端确认了筛选范围，才能提供批量操作。
      if (
        filter.orderId &&
        (data.orderId !== filter.orderId || data.items.some((item) => String(item.order_id) !== filter.orderId))
      )
        throw Error('暂时无法确认订单号，请稍后重试。');
      const rows = data.items.map((item) => row(item, filter));
      if (!append) {
        applied = filter;
        list.replaceChildren();
        newest = data.items[0]?.id;
        update.hidden = true;
      }
      rows.forEach((node, i) => {
        node.style.animationDelay = Math.min(i, 6) * 26 + 'ms';
        list.append(node);
      });
      cursor = data.items.at(-1)?.id;
      more.hidden = !data.more;
      total = data.unread;
      matched = data.matchedUnread ?? total;
      error.hidden = true;
      retry = null;
      empty();
    } catch (e) {
      if (turn !== revision) return;
      requested = applied;
      failure(e, () => load(filter, append), list.children.length ? '更新失败，已保留原列表。' : '未能加载消息。');
    } finally {
      if (turn === revision) {
        loading = false;
        sync();
      }
    }
  }
  async function mark(id, li) {
    if (writing || loading || !error.hidden || isDirty()) return;
    writing = true;
    sync();
    const query = li ? new URLSearchParams() : params(applied);
    query.set('through', String(!li));
    try {
      const data = await ui.api('/inbox/' + id + '/read?' + query, 'POST');
      window.dispatchEvent(new Event('inbox-change'));
      if (!li || data.count !== 1) {
        await load();
        return;
      }
      const next =
        li.nextElementSibling?.querySelector('.mail-check') || li.previousElementSibling?.querySelector('.mail-check');
      li.classList.remove('unread');
      if (applied.unread) li.remove();
      else li.querySelector('.mail-check').remove();
      matched = Math.max(0, matched - 1);
      total = Math.max(0, total - 1);
      if (!list.children.length && !more.hidden) await load(applied, true);
      empty();
      if (document.activeElement === document.body) {
        const focus = applied.unread ? next || list.querySelector('.mail-check') || unread : li.querySelector('a');
        queueMicrotask(() => focus.focus({ preventScroll: true }));
      }
    } catch (e) {
      // 写入超时后仅查询，避免重发一次批量操作。
      failure(e, () => load(), '已读状态待核对，重试将重新读取消息。');
    } finally {
      writing = false;
      sync();
    }
  }
  function select(changes) {
    if (writing) return;
    const value = input.value.trim();
    const order = mode.value === 'order';
    const orderId = order ? orderNumber(value) : '';
    if (order && !orderId) {
      validation.textContent = '请输入完整的数字订单号，例如 123。';
      validation.hidden = false;
      input.setAttribute('aria-invalid', 'true');
      input.focus();
      sync();
      return;
    }
    if (order) input.value = orderId;
    edit();
    return load({ ...requested, ...changes, q: order ? '' : value, orderId });
  }
  all.onclick = () => select({ unread: false });
  unread.onclick = () => select({ unread: true });
  categories.forEach((b) => {
    b.prepend(icon(b.dataset.category.toLowerCase()));
    b.onclick = () => select({ category: b.dataset.category });
  });
  byId('findMail').prepend(icon('search'));
  byId('findMail').onsubmit = (e) => {
    e.preventDefault();
    select({});
  };
  input.oninput = mode.onchange = edit;
  input.addEventListener('search', () => {
    if (!input.value && requested.q && mode.value === 'keyword') select({});
  });
  exact.onclick = () => byOrder(orderNumber(applied.q), applied.category);
  byId('clearMailFilters').onclick = () => {
    mode.value = 'keyword';
    input.value = '';
    select({ category: 'ALL' });
  };
  byId('retryMail').onclick = () => retry?.();
  bulk.onclick = () => mark(newest);
  more.onclick = () => load(applied, true);
  refresh.onclick = update.onclick = () => select({});
  bulk.prepend(icon('both'));
  refresh.append(icon('refresh'));
  // 先提示新消息，避免在阅读多页历史时直接替换列表、跳回顶部。
  window.addEventListener('inbox-snapshot', ({ detail }) => {
    if (total === undefined || loading || writing) return;
    if (detail.unread !== total || (!filtered(applied) && detail.latestId > (newest || 0))) update.hidden = false;
  });
  window.addEventListener('online', () => {
    if (!writing && !loading && retry) retry();
  });
  await load();
});
