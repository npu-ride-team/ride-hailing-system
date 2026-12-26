// 地图和经营明细仅在管理员打开对应视图时加载。
function analytics(loadToday) {
  const { byId: $, el, run } = desk;
  let active = '',
    timer,
    snapshot,
    amap,
    map,
    overlays = [],
    preferGrid = false,
    init,
    loading = false,
    mapError = false;
  const city = $('mapCity'),
    layer = $('mapLayer');
  const value = (c) => (layer.value === 'gap' ? c.waiting - c.idle : c[layer.value]);
  const zone = (c) =>
    !c.east && !c.north
      ? '中心区'
      : [
          c.east ? (c.east > 0 ? '东' : '西') + Math.abs(c.east) + ' km' : '',
          c.north ? (c.north > 0 ? '北' : '南') + Math.abs(c.north) + ' km' : '',
        ]
          .filter(Boolean)
          .join(' ');
  function center() {
    if (!map || !snapshot) return;
    const { area } = snapshot;
    const zoom = Math.min(14, Math.max(5, Math.floor(Math.log2(55000000 / area.radius))));
    map.setZoomAndCenter(zoom, [area.lng, area.lat]);
    if (overlays.length) map.setFitView(overlays, true, [60, 40, 60, 40], 14);
  }
  function draw() {
    if (!snapshot) return;
    const { cells, area, excludedOrders, excludedDrivers } = snapshot;
    const items = [...cells].sort((a, b) => value(b) - value(a) || b.waiting - a.waiting);
    const peak = items.reduce((m, c) => Math.max(m, Math.abs(value(c))), 1);
    const extent = items.reduce((m, c) => Math.max(m, Math.abs(c.east), Math.abs(c.north)), 2) + 1;
    const grid = $('geoGrid'),
      base = $('baseMap');
    const useMap = !!map && !preferGrid;
    grid.hidden = useMap;
    base.hidden = !useMap;
    $('switchMap').textContent = useMap ? '网格视图' : '高德地图';
    $('centerMap').hidden = !useMap;
    if (map && overlays.length) map.remove(overlays);
    overlays = [];
    grid.replaceChildren();
    const list = $('hotspots');
    list.replaceChildren();
    const total = (k) => cells.reduce((s, c) => s + c[k], 0);
    $('geoTotals').textContent = '等单 ' + total('waiting') + '　空闲 ' + total('idle') + '　服务中 ' + total('busy');
    $('regionHelp').textContent = '以' + area.name + '运营中心为原点，按' + layer.selectedOptions[0].text + '降序排列';
    $('mapLegend').textContent = layer.value === 'gap' ? '红色缺车　蓝绿色运力富余　灰色平衡' : '颜色越深，数量越多';
    $('geoNote').textContent =
      (mapError ? '高德底图暂不可用，已切换到相对位置网格。' : '') +
      '未计入 ' +
      excludedDrivers +
      ' 名定位缺失、过期、精度不足或超出范围的司机，' +
      excludedOrders +
      ' 个上车点无效或超出范围的订单。';
    if (!items.length) {
      list.append(el('p', '当前没有可展示的区域数据', 'muted'));
      grid.append(el('span', '暂无有效定位或等待订单'));
    }
    for (const c of items) {
      const n = value(c),
        color = !n
          ? '#738392'
          : n < 0 || layer.value === 'idle'
            ? '#00877b'
            : layer.value === 'busy'
              ? '#376fc1'
              : '#d7452c';
      const strength = 0.25 + (0.65 * Math.abs(n)) / peak;
      const desc = '等待 ' + c.waiting + '　空闲 ' + c.idle + '　服务中 ' + c.busy;
      const label = zone(c) + '　' + desc;
      const row = el('button', null, 'region');
      row.type = 'button';
      row.append(el('b', zone(c)), el('strong', (layer.value === 'gap' && n > 0 ? '+' : '') + n), el('small', desc));
      row.style.setProperty('--heat', color);
      list.append(row);
      const focus = () => {
        list.querySelector('.selected')?.classList.remove('selected');
        row.classList.add('selected');
        $('mapLegend').textContent = label;
      };
      if (useMap) {
        const x = 0.5 / (111.32 * Math.cos((area.lat * Math.PI) / 180)),
          y = 0.5 / 111.32;
        const tile = new amap.Polygon({
          path: [
            [-x, -y],
            [x, -y],
            [x, y],
            [-x, y],
          ].map(([dx, dy]) => [c.lng + dx, c.lat + dy]),
          fillColor: color,
          fillOpacity: strength,
          strokeWeight: 1,
          strokeColor: '#ffffff',
        });
        tile.on('click', () => {
          focus();
          list.scrollTop = row.offsetTop - list.offsetTop;
        });
        row.onclick = () => {
          focus();
          map.setZoomAndCenter(14, [c.lng, c.lat]);
        };
        overlays.push(tile);
      } else {
        const dot = el('button', n, 'grid-cell');
        dot.title = label;
        dot.setAttribute('aria-label', label);
        Object.assign(dot.style, {
          left: 50 + (43 * c.east) / extent + '%',
          top: 50 - (40 * c.north) / extent + '%',
          background: color,
          opacity: Math.max(0.62, strength),
          width: Math.min(52, (grid.clientWidth * 0.4) / extent) + 'px',
        });
        dot.onclick = () => {
          focus();
          list.scrollTop = row.offsetTop - list.offsetTop;
        };
        row.onclick = () => {
          focus();
          dot.focus({ preventScroll: true });
        };
        grid.append(dot);
      }
    }
    if (useMap && overlays.length) map.add(overlays);
  }
  async function startMap() {
    if (init) return init;
    init = (async () => {
      try {
        const loader = await import('/personal-map.js');
        amap = await loader.loadAmap();
        if (preferGrid || active !== 'map') return;
        $('baseMap').hidden = false;
        mapError = false;
        map = new amap.Map('baseMap', { zoom: 11, viewMode: '2D', resizeEnable: true });
        draw();
        center();
      } catch {
        preferGrid = true;
        mapError = true;
        draw();
      } finally {
        init = null;
      }
    })();
    return init;
  }
  function gridLegend() {
    $('geoGrid').setAttribute('aria-label', snapshot.area.name + '运营中心相对位置网格，北向上');
  }
  $('projection').onclick = () => {
    const on = document.body.classList.toggle('projecting');
    $('projection').textContent = on ? '退出投屏' : '投屏模式';
    map?.resize?.();
    draw();
  };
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
  };
  function board({ summary: s, feed, warnings }) {
    $('cityMetrics').replaceChildren(
      ...[
        ['今日下单', s.total],
        ['已匹配占比', s.total ? ((100 * s.matched) / s.total).toFixed(1) + '%' : '暂无'],
        ['今日订单已付金额', ui.money(s.paid)],
        ['今日订单待支付', s.unpaid],
      ].map(([title, v]) => {
        const box = el('article', title);
        box.append(el('strong', v));
        return box;
      }),
    );
    for (const [id, rows] of [
      ['cityFeed', feed],
      ['cityWarnings', warnings],
    ]) {
      const urgent = id === 'cityWarnings';
      $(id).replaceChildren(
        ...rows.map((o) => {
          const reason = {
            WAITING: '等待超过 5 分钟，核对运力',
            IN_PROGRESS: '3 分钟无轨迹，核对司机连接',
            PAYMENT_REQUESTED: '超过 30 分钟未支付，核对流水',
            FINISHED: '超过 30 分钟未结算，检查计价',
          }[o.status];
          return desk.link(
            '#' + o.id + '　' + (urgent ? reason : states[o.status]) + '　' + ui.date(o.updated_at),
            '/history.html?orderId=' + o.id + '#detail',
          );
        }),
      );
      if (!rows.length) $(id).textContent = urgent ? '暂无超时或断联预警' : '暂无订单';
    }
  }
  let seq = 0;
  async function refreshMap() {
    const ticket = ++seq;
    try {
      if (!city.options.length) {
        const cities = await ui.api('/pricing/cities');
        if (ticket !== seq) return;
        for (const a of cities
          .filter((a) => !a.archived && a.lng != null && a.lat != null)
          .sort((a, b) => Number(b.enabled) - Number(a.enabled)))
          city.add(new Option(a.name, a.code));
        if (cities.some((a) => a.code === 'XIAN' && a.enabled && !a.archived && a.lng != null)) city.value = 'XIAN';
      }
      if (!city.value) throw Error('请先在城市计价中配置运营范围');
      const data = await ui.api('/operations/supply?city=' + encodeURIComponent(city.value));
      const panel = await ui.api('/travel/board?city=' + encodeURIComponent(city.value));
      if (ticket !== seq) return;
      board(panel);
      const changed = snapshot?.area.code !== data.area.code;
      snapshot = data;
      $('liveTime').textContent = '每 10 秒更新　' + ui.date(data.asOf);
      draw();
      if (changed) {
        center();
        gridLegend();
      }
      if (!map && !preferGrid) void startMap();
    } catch (e) {
      if (ticket === seq)
        $('liveTime').textContent = '更新失败，' + e.message + (snapshot ? '。上次更新 ' + ui.date(snapshot.asOf) : '');
    }
  }
  city.onchange = () => {
    for (const id of ['cityFeed', 'cityWarnings', 'cityMetrics']) $(id).replaceChildren();
    snapshot = null;
    if (map) map.remove(overlays);
    overlays = [];
    for (const id of ['geoTotals', 'regionHelp', 'hotspots', 'geoGrid', 'mapLegend', 'geoNote'])
      $(id).replaceChildren();
    $('liveTime').textContent = '正在更新';
    refreshMap();
  };
  layer.onchange = draw;
  $('mapReload').onclick = refreshMap;
  $('centerMap').onclick = center;
  $('switchMap').onclick = () => {
    preferGrid = !!map && !preferGrid;
    if (!map) {
      preferGrid = false;
      void startMap();
    } else {
      draw();
      center();
    }
  };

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
      if (active === 'map') await refreshMap();
      if (active === 'today') await run(() => loadToday(false));
    } finally {
      loading = false;
    }
  }
  function route() {
    clearInterval(timer);
    ++seq;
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
      refreshMap();
      if (map) map.resize?.();
    }
    timer = setInterval(poll, active === 'map' ? 10000 : 30000);
  }
  addEventListener('hashchange', route);
  document.addEventListener('visibilitychange', poll);
  route();
}
