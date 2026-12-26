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
      if (seq === version) node.textContent = '暂时无法读取服务指标，请稍后刷新。';
    }
  }
  async function load() {
    const seq = ++version;
    void runtime(seq);
    const data = await ui.api('/operations?page=' + alerts + '&issuePage=' + issues);
    if (seq !== version) return;
    const s = data.stats;
    byId('asOf').textContent = '北京时间　' + ui.date(Date.now());
    const previous = new Map(
      Array.from(byId('metrics').children, (box) => [box.firstChild.textContent, box.lastChild.textContent]),
    );
    byId('metrics').replaceChildren();
    for (const [name, value] of [
      ['下单量', s.total],
      ['成交额', ui.money(s.gross)],
      ['平台净收入', ui.money(s.platform_net)],
      ['在线司机', s.online],
      ['取消单', s.cancelled],
      ['取消率', (s.total ? (s.cancelled * 100) / s.total : 0).toFixed(1) + '%'],
    ]) {
      const box = el('div', name, 'metric');
      box.append(el('strong', value, previous.get(name) === String(value) ? '' : 'value-change'));
      byId('metrics').append(box);
    }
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
  setInterval(() => {
    if (!document.hidden) run(load);
  }, 30000);
  await load();
});
