desk.start(async (user) => {
  const { byId, el, link, run } = desk;
  const list = byId('letters'),
    more = byId('more'),
    status = byId('mailStatus');
  const all = byId('allMail'),
    unread = byId('unreadMail'),
    bulk = byId('readAll'),
    refresh = byId('refreshMail');
  let only = false,
    newest,
    cursor,
    busy = false;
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
  function row(item) {
    const { order_id: id, topic } = item;
    const kind = /提现|账单|支付|钱包|充值|退款|结算/.test(topic)
      ? 'wallet'
      : /资料|头像|账号|密码|手机/.test(topic)
        ? 'account'
        : id
          ? 'trip'
          : 'notice';
    const href = id
      ? '/journey.html?id=' + id
      : topic.includes('审核') && user.role === 'ADMIN'
        ? '/admin/drivers/review'
        : topic.includes('提现')
          ? '/finance.html'
          : user.role === 'DRIVER' && kind !== 'account'
            ? '/drivers-docs.html'
            : '/account.html';
    const li = el('li', null, 'mail-row'),
      badge = el('span', null, 'mail-icon ' + kind);
    badge.append(icon(kind));
    const body = el('div', null, 'mail-body'),
      view = link('查看', href);
    view.append(icon('next'));
    body.append(el('strong', topic), timestamp(item.created_at), el('p', item.content));
    li.append(badge, body, view);
    if (!item.read_at) {
      li.classList.add('unread');
      const check = el('button');
      check.title = '标为已读';
      check.setAttribute('aria-label', check.title);
      check.append(icon('read'));
      check.onclick = () =>
        perform(async () => {
          await mark(item.id, false);
          const next =
            li.nextElementSibling?.querySelector('button') || li.previousElementSibling?.querySelector('button');
          li.classList.add('done');
          if (only && !matchMedia('(prefers-reduced-motion: reduce)').matches) {
            await li.animate([{ height: li.offsetHeight + 'px' }, { height: '0', paddingBlock: '0', opacity: 0 }], {
              duration: 270,
              easing: 'ease-in',
              delay: 150,
            }).finished;
          }
          li.classList.remove('unread');
          if (only) li.remove();
          else check.remove();
          count(Number(byId('mailCount').textContent) - 1);
          if (!list.children.length && !more.hidden) await load(only, true);
          empty();
          if (document.activeElement === document.body)
            (only ? next || list.querySelector('button') || unread : view).focus({ preventScroll: true });
        });
      li.append(check);
    }
    return li;
  }
  function count(n) {
    byId('mailCount').textContent = Math.max(0, n);
    bulk.disabled = !newest || n <= 0;
  }
  function empty() {
    status.replaceChildren();
    if (!list.children.length && more.hidden) status.append(icon('empty'), only ? '没有未读消息' : '暂无消息');
  }
  async function mark(id, through) {
    await ui.api('/inbox/' + id + '/read?through=' + through, 'POST');
    window.dispatchEvent(new Event('inbox-change'));
  }
  async function load(filter = only, append = false) {
    const data = await ui.api('/inbox?unread=' + filter + (append ? '&before=' + cursor : ''));
    const rows = data.items.map(row);
    if (!append) {
      only = filter;
      all.setAttribute('aria-pressed', String(!only));
      unread.setAttribute('aria-pressed', String(only));
      list.replaceChildren();
      newest = data.items[0]?.id;
    }
    rows.forEach((node, i) => {
      node.style.animationDelay = Math.min(i, 6) * 26 + 'ms';
      list.append(node);
    });
    cursor = data.items.at(-1)?.id;
    more.hidden = !data.more;
    count(data.unread);
    empty();
  }
  function perform(action) {
    if (busy) return;
    busy = true;
    list.setAttribute('aria-busy', 'true');
    return run(action).finally(() => {
      busy = false;
      list.setAttribute('aria-busy', 'false');
    });
  }
  all.onclick = () => only && perform(() => load(false));
  unread.onclick = () => !only && perform(() => load(true));
  bulk.onclick = () =>
    perform(async () => {
      await mark(newest, true);
      await load();
    });
  more.onclick = () => perform(() => load(only, true));
  refresh.onclick = () =>
    perform(async () => {
      if (!matchMedia('(prefers-reduced-motion: reduce)').matches)
        refresh.firstChild.animate({ transform: ['rotate(0)', 'rotate(360deg)'] }, 450);
      await load();
    });
  bulk.prepend(icon('both'));
  refresh.append(icon('refresh'));
  window.addEventListener('online', () => perform(() => load()));
  await perform(() => load());
});
