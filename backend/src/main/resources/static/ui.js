// 订单、城市和钱包页面的共用显示逻辑。动态内容始终用文本节点写入。
const ui = (() => {
  // 从浏览器前进/后退缓存恢复时，其他页面可能已经换号。
  let cachedToken;
  window.addEventListener('pagehide', () => {
    cachedToken = sessionStorage.getItem('ride.token');
  });
  window.addEventListener('pageshow', (event) => {
    if (event.persisted && cachedToken !== sessionStorage.getItem('ride.token')) {
      location.replace(location.pathname);
    }
  });
  const get = (id) => document.getElementById(id);
  const roles = { PASSENGER: '乘客', DRIVER: '司机', ADMIN: '管理员' };
  const create = (tag, text) => {
    const element = document.createElement(tag);
    if (text !== undefined) element.textContent = text;
    return element;
  };
  const money = (value) => '¥' + Number(value).toFixed(2);
  const date = (value) =>
    new Date(value).toLocaleString('zh-CN', { timeZone: 'Asia/Shanghai', hour12: false });
  function identity(user) {
    const name = get('identity');
    const toggle = get('switchUser');
    get('access').hidden = Boolean(user);
    get('workspace').hidden = !user;
    name.textContent = user ? `${user.username} · ${roles[user.role]}` : '';
    name.dataset.initial = user?.username[0]?.toUpperCase() || '';
    if (toggle) {
      toggle.hidden = !user;
      toggle.onclick = () => {
        const open = get('access').hidden;
        get('workspace').hidden = open;
        get('access').hidden = !open;
        toggle.textContent = open ? '取消切换' : '切换账号';
        get('login').reset();
        if (open) get('username').focus();
      };
    }
  }
  function notice(message, error = false) {
    const host = get('notice');
    host.replaceChildren();
    host.classList.toggle('error', error);
    if (!message) return;
    const dismiss = create('button', '×');
    dismiss.className = 'plain';
    dismiss.setAttribute('aria-label', '关闭消息');
    dismiss.onclick = () => host.replaceChildren();
    host.append(create('span', message), dismiss);
  }
  function table(id, columns, rows, empty, raw) {
    const target = get(id);
    target.replaceChildren();
    if (!rows.length) {
      const note = create('p', empty);
      note.className = 'muted';
      target.append(note);
      return;
    }
    const wrap = create('div');
    wrap.className = 'data';
    const table = create('table');
    const head = table.createTHead().insertRow();
    for (const title of columns) head.append(create('th', title));
    const body = table.createTBody();
    for (const cells of rows) {
      const row = body.insertRow();
      for (const value of cells) row.insertCell().textContent = value;
    }
    wrap.append(table);
    target.append(wrap);
    if (raw) {
      const details = create('details');
      details.append(create('summary', '查看原始记录'), create('pre', JSON.stringify(raw, null, 2)));
      target.append(details);
    }
  }
  function ticket(quote) {
    get('fare').textContent = quote ? money(quote.amount) : '¥ —';
    get('trip').textContent = quote
      ? `${quote.distance_km} 公里 · 约 ${quote.duration_minutes} 分钟`
      : '';
    get('expires').textContent = quote
      ? '有效至 ' +
        new Date(quote.expires_at).toLocaleTimeString('zh-CN', {
          timeZone: 'Asia/Shanghai',
          hour12: false,
        })
      : '尚未报价';
  }
  return { identity, notice, table, ticket, money, date };
})();
