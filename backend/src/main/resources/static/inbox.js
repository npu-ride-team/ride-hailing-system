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
  // Detail expansion and direct targets share one single-message read flow, separate from manual actions.
  const openPending = new Map(),
    loadWaiters = [];
  let openWrites = 0,
    linkSeq = 0;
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
    li.dataset.mailId = String(item.id);
    badge.append(icon(kind));
    const target = window.rideMailTarget(user.role, item);
    const body = el('div', null, 'mail-body'),
      title = el('button', null, 'mail-topic'),
      summary = el('button', null, 'mail-content'),
      view = link(target.label, target.href),
      hint = el('button', '详情', 'mail-detail-hint'),
      detail = el('div', null, 'mail-detail'),
      fullTime = el('div', null, 'mail-detail-time'),
      links = el('div', null, 'mail-detail-links'),
      close = el('button', '收起', 'mail-detail-close');
    title.type = summary.type = hint.type = close.type = 'button';
    detail.id = 'mailDetail-' + String(item.id);
    detail.hidden = true;
    title.title = summary.title = '展开或收起消息详情';
    for (const control of [title, summary, hint]) {
      control.setAttribute('aria-expanded', 'false');
      control.setAttribute('aria-controls', detail.id);
    }
    view.className = 'mail-target';
    fullTime.append(
      el('span', '完整时间', 'mail-detail-label'),
      el('span', ui.date(item.created_at), 'mail-detail-value'),
    );
    detail.append(fullTime, links, close);
    let jumping = false;
    const ticket = /^客服(咨询|回复)$/.test(topic),
      key = String(item.id);
    function deliver() {
      // A direct target keeps the original removal rule: drop an expanded row already marked read before leaving.
      if (applied.unread && li.classList.contains('open') && !li.classList.contains('unread')) {
        jumping = true;
        setExpanded(false);
      }
      if (ticket) {
        const ticketNo = item.content.match(/工单\s*#(\d+)/)?.[1];
        const event = new CustomEvent('ride:open-ticket', {
          detail: { ticket: ticketNo, orderId: id },
          cancelable: true,
        });
        if (window.dispatchEvent(event)) ui.notice('客服正在加载，请稍后重试。', true);
      } else location.assign(target.href);
    }
    let expanded = false;
    function setExpanded(open) {
      expanded = open;
      li.classList.toggle('open', open);
      detail.hidden = !open;
      hint.hidden = open;
      for (const control of [title, summary, hint]) control.setAttribute('aria-expanded', String(open));
      if (open) {
        // Move the existing target link into the details so two duplicate links never show together.
        if (!links.children.length) links.append(el('span', '相关入口', 'mail-detail-label'), view);
      } else {
        links.replaceChildren();
        const check = li.querySelector('.mail-check');
        if (check) check.before(view);
        else detail.before(view);
        // Keep an expanded row that was marked read in the unread tab until it collapses.
        if (applied.unread && !li.classList.contains('unread')) {
          const reload = li.classList.contains('reload-later');
          void dropRow(li, !jumping, jumping, reload);
        }
      }
    }
    function toggle() {
      setExpanded(!expanded);
      if (expanded && li.classList.contains('unread')) ensureRead(key);
    }
    title.onclick = summary.onclick = toggle;
    hint.onclick = toggle;
    close.onclick = () => setExpanded(false);
    let linkLock = false;
    function onLink(e) {
      const modified = Boolean(
        e.ctrlKey ||
          e.metaKey ||
          e.shiftKey ||
          e.altKey ||
          (e.button !== undefined && e.button !== null && e.button !== 0),
      );
      if (!modified) e.preventDefault();
      if (modified) {
        if (li.classList.contains('unread')) ensureRead(key);
        return;
      }
      const token = ++linkSeq;
      if (!li.classList.contains('unread')) {
        if (linkLock) return;
        linkLock = true;
        deliver();
        queueMicrotask(() => (linkLock = false));
        return;
      }
      void (async () => {
        const go = await ensureRead(key);
        if (go && token === linkSeq) deliver();
      })();
    }
    view.onclick = onLink;
    view.append(icon('next'));
    title.append(highlight('strong', topic, q));
    summary.append(highlight('p', item.content, q));
    body.append(title, timestamp(item.created_at), hint);
    if (id && !filter.orderId && (Number.isSafeInteger(id) || typeof id === 'string') && orderNumber(String(id))) {
      const only = el('button', null, 'mail-order-filter');
      only.dataset.orderId = String(id);
      only.setAttribute('aria-label', '只看订单 #' + id + ' 的消息');
      only.append(highlight('span', '订单 #' + id, q), el('span', '只看本单'));
      only.onclick = () => byOrder(String(id));
      body.append(only);
    }
    body.append(summary);
    li.append(badge, body, view);
    if (!item.read_at) {
      li.classList.add('unread');
      const check = el('button', null, 'mail-check');
      check.title = '标为已读';
      check.setAttribute('aria-label', check.title);
      check.append(icon('read'));
      check.onclick = () => readManual(key);
      li.append(check);
    }
    li.append(detail);
    return li;
  }

  function sync() {
    const busy = loading || writing || openWrites > 0;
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
      b.disabled = writing || openWrites > 0;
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
        for (const done of loadWaiters.splice(0)) done();
      }
    }
  }
  function rowFor(key) {
    return list.querySelector('.mail-row[data-mail-id="' + key + '"]');
  }
  function waitForLoad() {
    return new Promise((resolve) => loadWaiters.push(resolve));
  }
  async function dropRow(li, forceFocus, quiet = false, reload = false) {
    const next =
      li.nextElementSibling?.querySelector('.mail-topic') || li.previousElementSibling?.querySelector('.mail-topic');
    li.remove();
    if (reload) await load();
    else if (!list.children.length && !more.hidden) await load(applied, true);
    empty();
    if (!quiet && (forceFocus || document.activeElement === document.body || !document.activeElement)) {
      const focus = (reload ? list.querySelector('.mail-topic') : next || list.querySelector('.mail-topic')) || unread;
      if (focus) queueMicrotask(() => focus.focus({ preventScroll: true }));
    }
    sync();
  }
  // If a list load is in flight when a single read succeeds, wait for it and update only the shown unread row.
  async function applyRead(key, manual = false) {
    while (loading) await waitForLoad();
    const li = rowFor(key);
    if (!li || !li.classList.contains('unread')) return;
    if (manual) {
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
        if (focus) queueMicrotask(() => focus.focus({ preventScroll: true }));
      }
      sync();
      return;
    }
    li.classList.remove('unread');
    li.querySelector('.mail-check')?.remove();
    matched = Math.max(0, matched - 1);
    total = Math.max(0, total - 1);
    if (applied.unread && !li.classList.contains('open')) await dropRow(li, false);
    else {
      empty();
      sync();
    }
  }
  // Opening again or clicking a target while the same message is pending reuses that in-flight read.
  function ensureRead(key, manual = false) {
    if (openPending.has(key)) return openPending.get(key);
    // A manual bulk write reconciles the whole list with load(); it never sends a parallel single read.
    if (writing) return Promise.resolve(true);
    const li = rowFor(key);
    if (!li || !li.classList.contains('unread') || !error.hidden || li.classList.contains('read-tried'))
      return Promise.resolve(true);
    openWrites++;
    sync();
    const task = (async () => {
      let go = true;
      try {
        const query = new URLSearchParams();
        query.set('through', 'false');
        const data = await ui.api('/inbox/' + key + '/read?' + query, 'POST');
        window.dispatchEvent(new Event('inbox-change'));
        if (data?.count === 1) await applyRead(key, manual);
        else {
          const current = rowFor(key);
          // A concurrently read message must not make an open detail vanish from the unread tab.
          if (
            !manual &&
            current &&
            current.classList.contains('open') &&
            current.classList.contains('unread') &&
            applied.unread
          ) {
            current.classList.add('reload-later');
            await applyRead(key);
          } else await load();
        }
      } catch (e) {
        if (e.name === 'AbortError') go = false;
        else {
          failure(e, () => load(), '已读状态待核对，重试将重新读取消息。');
          const current = rowFor(key);
          if (!manual && current) current.classList.add('read-tried');
        }
      } finally {
        openPending.delete(key);
        openWrites--;
        sync();
      }
      return go;
    })();
    openPending.set(key, task);
    return task;
  }
  function readManual(key) {
    if (writing || openWrites > 0 || loading || !error.hidden || isDirty()) return;
    void ensureRead(key, true);
  }
  // Only the manual bulk action lives here; single-message reads all use ensureRead()'s shared lock.
  async function mark(id) {
    if (writing || openWrites > 0 || loading || !error.hidden || isDirty()) return;
    writing = true;
    sync();
    const query = params(applied);
    query.set('through', 'true');
    try {
      await ui.api('/inbox/' + id + '/read?' + query, 'POST');
      window.dispatchEvent(new Event('inbox-change'));
      await load();
    } catch (e) {
      // 写入超时后仅查询，避免重发一次批量操作。
      failure(e, () => load(), '已读状态待核对，重试将重新读取消息。');
    } finally {
      writing = false;
      sync();
    }
  }
  function select(changes) {
    if (writing || openWrites > 0) return;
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
    if (total === undefined || loading || writing || openWrites > 0) return;
    if (detail.unread !== total || (!filtered(applied) && detail.latestId > (newest || 0))) update.hidden = false;
  });
  window.addEventListener('online', () => {
    if (!writing && !loading && openWrites === 0 && retry) retry();
  });
  await load();
});
