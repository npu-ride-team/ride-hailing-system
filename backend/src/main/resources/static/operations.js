desk.start(async (user) => {
  if (user.role !== 'ADMIN') return location.replace('/');
  const { byId, el, link, entry, pager, run } = desk;
  let alerts = 0,
    issues = 0,
    version = 0;
  async function runtime(seq) {
    const node = byId('runtime');
    try {
      const { api, cache, alerts } = await ui.api('/operations/health');
      if (seq !== version) return;
      const status = { UNKNOWN: '尚未访问', UP: '可用', OPEN: '已降级', HALF_OPEN: '恢复探测中' };
      byId('signal').textContent = alerts.length ? '有 ' + alerts.length + ' 项告警，展开查看' : '未触发告警';
      node.replaceChildren(
        el('p', alerts.join('。') || '当前未触发运行告警'),
        el(
          'p',
          '请求 ' +
            api.requests +
            ' 次　平均 ' +
            api.meanMs +
            ' ms　最长 ' +
            api.maxMs +
            ' ms　慢请求 ' +
            api.slow +
            ' 次　服务错误 ' +
            api.errors +
            ' 次　拒绝访问 ' +
            api.denied +
            ' 次',
        ),
        el(
          'p',
          'Redis ' +
            status[cache.status] +
            '　本次启动以来失败 ' +
            cache.failures +
            ' 次，跳过 ' +
            cache.skipped +
            ' 次，恢复 ' +
            cache.recoveries +
            ' 次',
          'muted',
        ),
      );
      if (api.latest)
        node.append(
          el(
            'p',
            '最近异常　' +
              ui.date(api.latest.at) +
              '　' +
              api.latest.durationMs +
              ' ms　HTTP ' +
              api.latest.status +
              '，请求编号 ' +
              api.latest.requestId,
            'muted',
          ),
        );
    } catch {
      if (seq === version) byId('signal').textContent = '指标不可用';
      if (seq === version) node.textContent = '暂时无法读取服务指标，请稍后刷新。';
    }
  }
  async function load() {
    const seq = ++version;
    void runtime(seq);
    let data;
    try {
      data = await ui.api('/operations?page=' + alerts + '&issuePage=' + issues);
    } catch (e) {
      if (seq !== version) return;
      byId('asOf').textContent = '更新失败，显示上次结果';
      throw e;
    }
    if (seq !== version) return;
    const s = data.stats;
    if ((alerts && !data.alerts.length) || (issues && !data.cases.length)) {
      if (!data.alerts.length) alerts = 0;
      if (!data.cases.length) issues = 0;
      return load();
    }
    byId('asOf').textContent = '每 30 秒更新　' + ui.date(data.asOf);
    const today = '/history.html?day=' + data.trend.at(-1).day;
    const metrics = byId('metrics');
    const old = Array.from(metrics.children, (n) => n.lastChild.textContent);
    metrics.replaceChildren();
    for (const [label, value, url] of [
      ['下单量', s.total, today],
      ['成交额', ui.money(s.gross), '/finance.html'],
      ['平台净收入', ui.money(s.platform_net), '/finance.html'],
      ['退款额', ui.money(s.refunded), '/finance.html'],
      ['取消单', s.cancelled, today + '&status=CANCELLED'],
      ['取消率', s.total ? ((100 * s.cancelled) / s.total).toFixed(1) + '%' : '—', today + '&status=CANCELLED'],
    ]) {
      const a = link(label, url);
      a.className = 'metric';
      a.append(el('strong', value, old[metrics.childElementCount] === String(value) ? '' : 'value-change'));
      metrics.append(a);
    }
    function rows(id, items) {
      byId(id).replaceChildren(
        ...items.map(([label, value, url]) => {
          const row = link(label, url);
          row.append(el('b', value + '　→', value ? 'active' : 'muted'));
          return row;
        }),
      );
    }
    rows('queue', [
      ['行程预警', s.warnings, '#warningList'],
      ['投诉与申诉等问题', s.issues, '#caseList'],
      ['司机待审核', s.reviews, '/admin/drivers/review?review=PENDING'],
      ['提现待审核', s.withdrawals, '/finance.html#withdrawalPanel'],
    ]);
    rows('supply', [
      ['在线司机', s.online, '/admin/dispatch/monitor'],
      ['其中空闲', s.online - s.busy, '/admin/dispatch/monitor'],
      ['等待接单', s.waiting, '/history.html?status=WAITING'],
      ['待支付', s.unpaid, '/history.html?status=PAYMENT_REQUESTED'],
    ]);
    const max = Math.max(1, ...data.trend.map((r) => r.paid));
    byId('trend').replaceChildren(
      ...data.trend.map((r) => {
        const col = el('div'),
          bar = el('i');
        bar.style.height = (80 * r.paid) / max + 'px';
        col.append(el('strong', ui.money(r.paid)), bar, el('span', r.day.slice(5)), el('small', r.payments + ' 笔'));
        return col;
      }),
    );
    const state = { WAITING: '无人接单', FINISHED: '尚未收款', PAYMENT_REQUESTED: '逾期未付' };
    for (const kind of ['alerts', 'issues']) {
      const target = byId(kind),
        rows = kind === 'alerts' ? data.alerts : data.cases;
      target.replaceChildren();
      for (const row of rows.slice(0, 15)) {
        const id = row.order_id || row.id;
        target.append(
          entry(
            '#' + id + '　' + (state[row.status] || desk.cases[row.category]),
            ui.date(row.updated_at || row.created_at) +
              '　' +
              (row.note || ui.displayStop(row.origin_name) + ' → ' + ui.displayStop(row.destination_name)),
            link('查看行程 →', '/journey.html?id=' + id),
          ),
        );
      }
      if (!rows.length) target.append(el('p', '当前没有待处理记录', 'muted'));
    }
    pager(byId('alertPager'), alerts, data.alerts.length > 15, (n) => {
      alerts = n;
      return load();
    });
    pager(byId('issuePager'), issues, data.cases.length > 15, (n) => {
      issues = n;
      return load();
    });
  }
  byId('refresh').onclick = () => run(load);
  analytics(async (scroll = true) => {
    await load();
    if (scroll && ['#caseList', '#warningList', '#health'].includes(location.hash))
      byId(location.hash.slice(1)).scrollIntoView({ block: 'start' });
  });
});
