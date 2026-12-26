// 地图和经营明细仅在管理员打开对应视图时加载。
function analytics(loadToday) {
  const { byId: $, el, run } = desk;
  let active = '',
    timer,
    loading = false;
  const supplyMap = setupSupplyMap();
  const city = $('mapCity');
  const reload = $('mapReload');
  const states = {
    WAITING: '等待接单',
    ACCEPTED: '已接单',
    PICKING_UP: '接驾中',
    ARRIVED: '司机已到',
    IN_PROGRESS: '行程中',
    FINISHED: '待结算',
    PAYMENT_REQUESTED: '待支付',
    PAID: '已支付',
    CANCELLED: '已取消',
    REFUNDED: '已退款',
  };
  const warningsByState = {
    WAITING: '等待至少 5 分钟，核对运力',
    IN_PROGRESS: '至少 3 分钟无新轨迹，请核对',
    PAYMENT_REQUESTED: '待支付至少 30 分钟',
    FINISHED: '待结算至少 30 分钟',
  };

  function board({ summary: s, feed, warnings }) {
    const metrics = [
      ['今日下单', s.total],
      ['已匹配占比', s.total ? ((100 * s.matched) / s.total).toFixed(1) + '%' : '暂无'],
      ['今日订单已付金额', ui.money(s.paid)],
      ['今日订单待支付', s.unpaid],
    ].map(([title, value]) => {
      const box = el('div', title);
      box.append(el('strong', value));
      return box;
    });
    const entries = (rows, urgent) =>
      rows.map((order) => {
        const text = (urgent ? warningsByState : states)[order.status] || '请查看订单详情';
        const link = desk.link('', '/history.html?orderId=' + encodeURIComponent(order.id) + '#detail');
        link.append(el('b', '#' + order.id), el('span', text), el('time', ui.date(order.updated_at)));
        return link;
      });
    const alerts = entries(warnings, true);
    const latest = entries(feed, false);
    $('cityMetrics').replaceChildren(...metrics);
    $('cityFeed').replaceChildren(...(latest.length ? latest : ['暂无订单']));
    $('cityWarnings').replaceChildren(...(alerts.length ? alerts : ['暂无超时或轨迹预警']));
    $('warningCount').textContent = '查看 ' + alerts.length + ' 条预警 ↓';
    $('warningCount').hidden = !alerts.length;
  }
  $('warningCount').onclick = () => {
    $('warningTitle').focus({ preventScroll: true });
    $('warningTitle').scrollIntoView({ block: 'center' });
  };

  // 每个城市、每次进入页面拥有独立的请求集合。慢接口不阻塞另一块数据更新。
  let pending = new Set();
  let supplyTime, boardTime;
  function status(id, text, error = false) {
    const node = $(id);
    node.textContent = text;
    node.classList.toggle('stale', error);
  }
  function failed(id, title, last, message) {
    if (last && id === 'boardStatus') $('warningCount').textContent = '查看上次预警 ↓';
    if (!last && id === 'liveTime') $('geoGrid').replaceChildren(el('span', '暂无可用的供需数据，请刷新重试'));
    if (!last && id === 'boardStatus') {
      $('cityFeed').textContent = '订单动态暂不可用';
      $('cityWarnings').textContent = '预警暂不可用，请刷新重试';
    }
    status(id, title + '更新失败，' + (last ? '显示上次数据 ' + last : message), true);
  }
  function resetCity() {
    pending = new Set();
    supplyTime = boardTime = null;
    supplyMap.reset();
    for (const id of ['cityFeed', 'cityWarnings', 'cityMetrics']) $(id).replaceChildren();
    $('warningCount').hidden = true;
    $('warningCount').textContent = '';
    status('liveTime', '正在加载区域供需…');
    status('boardStatus', '正在加载订单…');
  }

  async function readSection(batch, path, show, onError) {
    if (batch.has(path)) return;
    batch.add(path);
    reload.disabled = true;
    try {
      const result = await ui.api(path);
      if (batch === pending) show(result);
    } catch (error) {
      if (batch === pending) onError(error.message);
    } finally {
      batch.delete(path);
      if (batch === pending) reload.disabled = batch.size > 0;
    }
  }
  function refreshMap() {
    const batch = pending;
    if (!city.options.length) {
      const unavailable = (message) => {
        failed('liveTime', '供需', null, message);
        failed('boardStatus', '订单', null, message);
      };
      return readSection(
        batch,
        '/pricing/cities',
        (cities) => {
          const available = cities
            .filter((a) => !a.archived && a.lng != null && a.lat != null)
            .sort((a, b) => Number(b.enabled) - Number(a.enabled));
          if (!available.length) return unavailable('请先在城市计价中配置运营范围');
          for (const a of available) city.add(new Option(a.name, a.code));
          if (available.some((a) => a.code === 'XIAN' && a.enabled)) city.value = 'XIAN';
          refreshMap();
        },
        unavailable,
      );
    }
    const code = city.value;
    const query = '?city=' + encodeURIComponent(code);
    readSection(
      batch,
      '/operations/supply' + query,
      (data) => {
        if (
          data?.area?.code !== code ||
          !Array.isArray(data.cells) ||
          !data.cells.every(
            (c) =>
              c &&
              [c.east, c.north].every(Number.isInteger) &&
              [c.idle, c.waiting, c.busy].every((n) => Number.isInteger(n) && n >= 0),
          ) ||
          !data.asOf ||
          !Number.isFinite(new Date(data.asOf).getTime())
        )
          throw Error('区域数据异常，请刷新重试');
        supplyMap.update(data);
        supplyTime = ui.date(data.asOf);
        status('liveTime', '供需每 10 秒更新　' + supplyTime);
      },
      (message) => failed('liveTime', '供需', supplyTime, message),
    );
    readSection(
      batch,
      '/travel/board' + query,
      (data) => {
        if (
          !data?.summary ||
          ![data.summary.total, data.summary.matched, data.summary.paid, data.summary.unpaid].every(
            (n) => n != null && Number.isFinite(Number(n)),
          ) ||
          !Array.isArray(data.feed) ||
          !Array.isArray(data.warnings)
        )
          throw Error('订单数据异常，请刷新重试');
        board(data);
        boardTime = ui.date(Date.now());
        status('boardStatus', '订单更新于 ' + boardTime);
      },
      (message) => failed('boardStatus', '订单', boardTime, message),
    );
  }
  city.onchange = () => {
    resetCity();
    refreshMap();
  };
  reload.onclick = refreshMap;

  const form = $('reportFilters'),
    f = form.elements;
  const tiers = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型', UNKNOWN: '未记录' };
  const labels = {
    placed: '下单量',
    completed: '完单量',
    completion: '完单率',
    cancelled: '取消单',
    cancelRate: '取消率',
    payments: '支付笔数',
    gross: '成交额',
    average: '客单价',
    refunds: '退款笔数',
    refunded: '退款额',
    net: '实收',
    platform_net: '平台净收入',
    driver_net: '司机净收入',
  };
  const currency = ['gross', 'refunded', 'platform_net', 'driver_net', 'net', 'average'];
  const keys = [
    'placed',
    'completed',
    'cancelled',
    'payments',
    'refunds',
    'gross',
    'refunded',
    'platform_net',
    'driver_net',
  ];
  const blank = () => Object.fromEntries(keys.map((k) => [k, 0]));
  const add = (a, b) => keys.forEach((k) => (a[k] += b[k]));
  const rate = (n, d) => (d ? ((100 * n) / d).toFixed(1) + '%' : '—');
  function display(r, k, exporting = false) {
    if (k === 'completion') return rate(r.completed, r.placed);
    if (k === 'cancelRate') return rate(r.cancelled, r.placed);
    if (k === 'average' && !r.payments) return '—';
    const n = k === 'net' ? r.gross - r.refunded : k === 'average' ? Math.round(r.gross / r.payments) : r[k];
    return currency.includes(k) ? (exporting ? (n / 100).toFixed(2) : ui.money(n / 100)) : n;
  }
  const shift = (date, n) => new Date(Date.parse(date) + 86400000 * n).toISOString().slice(0, 10);
  let report,
    csv = [],
    reportSeq = 0;
  function render() {
    if (!report) return;
    const groups = { day: new Map(), city: new Map(), tier: new Map() },
      all = blank();
    for (let d = report.from; d <= report.to; d = shift(d, 1)) groups.day.set(d, blank());
    for (const r of report.rows) {
      if ((f.city.value && r.city !== f.city.value) || (f.tier.value && r.tier !== f.tier.value)) continue;
      const dim = { day: shift(report.from, r.day_index), city: r.city, tier: tiers[r.tier] || r.tier };
      const item = { ...r };
      for (const k of keys) item[k] = currency.includes(k) ? Math.round(Number(r[k]) * 100) : Number(r[k]);
      add(all, item);
      for (const [key, name] of Object.entries(dim)) {
        if (!groups[key].has(name)) groups[key].set(name, blank());
        add(groups[key].get(name), item);
      }
    }
    $('businessKpis').replaceChildren(
      ...['placed', 'completion', 'cancelRate', 'gross', 'refunded', 'net', 'platform_net', 'driver_net'].map((k) => {
        const card = el('div', labels[k]);
        card.append(el('strong', display(all, k)));
        return card;
      }),
    );
    const metric = $('chartMode').value,
      peak = Math.max(1, ...Array.from(groups.day.values(), (r) => Math.abs(r[metric])));
    $('dailyBars').replaceChildren(
      ...Array.from(groups.day, ([date, r]) => {
        const bar = el('div'),
          h = el('i');
        h.style.height = (Math.abs(r[metric]) * 95) / peak + 'px';
        if (r[metric] < 0) h.className = 'negative';
        bar.append(el('b', display(r, metric)), h, el('small', date.slice(5)));
        return bar;
      }),
    );
    const scroller = $('dailyBars').parentElement;
    scroller.scrollLeft = scroller.scrollWidth;
    const group = $('groupMode').value;
    const head = [{ day: '日期', city: '城市', tier: '车型' }[group], ...Object.values(labels)];
    const rows = [...groups[group], ['合计', all]];
    const table = $('businessTable');
    table.replaceChildren();
    const header = table.createTHead().insertRow();
    for (const title of head) header.append(el('th', title));
    const body = table.createTBody();
    csv = [['开始日期', '结束日期', '城市筛选', '车型筛选', ...head]];
    for (const [name, r] of rows) {
      const tr = body.insertRow();
      tr.append(el('th', name));
      for (const k of Object.keys(labels)) tr.append(el('td', display(r, k)));
      csv.push([
        report.from,
        report.to,
        f.city.value || '全部',
        tiers[f.tier.value] || '全部',
        name,
        ...Object.keys(labels).map((k) => display(r, k, true)),
      ]);
    }
  }
  function invalidate() {
    ++reportSeq;
    $('exportReport').disabled = true;
    $('reportTime').textContent = '日期已修改，请查询后查看新结果';
    report = null;
    for (const id of ['dailyBars', 'businessTable', 'businessKpis']) $(id).replaceChildren();
  }
  async function query() {
    const ticket = ++reportSeq;
    $('exportReport').disabled = true;
    $('reportTime').textContent = '正在查询';
    try {
      const range = f.from.value && f.to.value ? '?from=' + f.from.value + '&to=' + f.to.value : '';
      const data = await ui.api('/operations/business' + range);
      if (ticket !== reportSeq) return;
      report = data;
      for (const k of ['from', 'to']) {
        f[k].value = data[k];
        f[k].max = data.today;
      }
      for (const k of ['city', 'tier']) {
        const select = f[k],
          last = select.value;
        select.length = 1;
        for (const name of new Set(data.rows.map((r) => r[k])))
          select.add(new Option(k === 'tier' ? tiers[name] || name : name, name));
        if ([...select.options].some((o) => o.value === last)) select.value = last;
      }
      render();
      $('reportTime').textContent = '更新于 ' + ui.date(data.asOf) + (data.rows.length ? '' : '，本期暂无业务记录');
      $('exportReport').disabled = false;
    } catch (e) {
      if (ticket === reportSeq) $('reportTime').textContent = '查询失败，' + e.message;
    }
  }
  f.from.oninput = f.to.oninput = invalidate;
  f.city.onchange = f.tier.onchange = $('chartMode').onchange = $('groupMode').onchange = render;
  form.onsubmit = (e) => {
    e.preventDefault();
    query();
  };
  for (const btn of $('reportRanges').querySelectorAll('button'))
    btn.onclick = () => {
      const today = f.to.max;
      if (!today) return;
      invalidate();
      f.to.value = today;
      f.from.value = shift(today, 1 - Number(btn.dataset.days));
      query();
    };
  $('exportReport').onclick = () => {
    const quote = (text) => {
      let v = String(text);
      if (/^\s*[=+@-]/.test(v) && !/^-[0-9]+(\.[0-9]+)?$/.test(v)) v = "'" + v;
      return '"' + v.replaceAll('"', '""') + '"';
    };
    const content = csv.map((row) => row.map(quote).join(',')).join('\r\n');
    const url = URL.createObjectURL(new Blob(['\uFEFF', content], { type: 'text/csv;charset=utf-8' }));
    const a = desk.link('下载', url);
    a.download = '经营分析_' + report.from + '_' + report.to + '.csv';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 2000);
  };
  async function poll() {
    if (document.hidden || loading) return;
    loading = true;
    try {
      if (active === 'map') refreshMap();
      if (active === 'today') await run(() => loadToday(false));
    } finally {
      loading = false;
    }
  }
  function route() {
    clearInterval(timer);
    pending = new Set();
    active = ['#map', '#report'].includes(location.hash) ? location.hash.slice(1) : 'today';
    for (const id of ['today', 'map', 'report']) $(id).hidden = active !== id;
    for (const a of document.querySelectorAll('.ops-nav a')) {
      if (a.hash === '#' + active) a.setAttribute('aria-current', 'page');
      else a.removeAttribute('aria-current');
    }
    if (active !== 'map') {
      document.body.classList.remove('projecting');
      $('projection').textContent = '投屏模式';
    }
    if (location.hash === '#health') $('health').open = true;
    if (active === 'report') {
      if (!report) query();
      return;
    }
    if (active === 'today') run(loadToday);
    else {
      if (!city.options.length) resetCity();
      refreshMap();
      supplyMap.resize();
    }
    timer = setInterval(poll, active === 'map' ? 10000 : 30000);
  }
  addEventListener('hashchange', route);
  document.addEventListener('visibilitychange', poll);
  route();
}
