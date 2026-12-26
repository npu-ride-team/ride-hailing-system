// 资金管理按业务入口组织。编号从选中的记录取得，只有正在处理的操作才生成密码框。
const financeAdmin = (() => {
  const views = ['overview', 'orders', 'withdrawalPanel', 'reconciliation', 'rates', 'tasks'];
  const cars = { ECONOMY: '经济型', STANDARD: '标准型', PREMIUM: '舒适型' };
  const yuan = ui.money;
  const percent = (rate) => Number(rate) + '%';
  const paths = {
    refresh: 'M20 7v5h-5M4 17v-5h5M20 12a8 8 0 0 0-14-5M4 12a8 8 0 0 0 14 5',
    report: 'M5 3h14v18H5zM9 16v-4m3 4V8m3 8v-6',
    plus: 'M12 5v14M5 12h14',
    payment: 'M3 5h18v14H3zM3 10h18M7 15h3',
    refund: 'M9 5 3 11l6 6M3 11h12a5 5 0 0 1 5 5v3',
    driver: 'M3 16v-4l2-6h14l2 6v4m-18 0h18M3 12h18M6 16v3m12-3v3M6 14h2m8 0h2',
    wallet: 'M20 8H5a2 2 0 0 1 0-4h13v4M3 6v12a2 2 0 0 0 2 2h15V8M21 12h-6v4h6z',
    check: 'M10 3a7 7 0 1 0 .01 0M15 15l6 6M7 10l2 2 4-4',
    next: 'm9 6 6 6-6 6',
    trend: 'M3 17 10 10l4 4 7-9M14 5h7v7',
  };
  function icon(name) {
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    const path = document.createElementNS(svg.namespaceURI, 'path');
    path.setAttribute('d', paths[name]);
    svg.append(path);
    return svg;
  }
  const el = (tag, text, cls) => {
    const n = node(tag, text);
    if (cls) n.className = cls;
    return n;
  };
  const link = (text, href) => Object.assign(el('a', text), { href });
  const orderLink = (id) => '/finance.html?orderId=' + id + '#orders';
  const shortDate = (value) =>
    value
      ? ui
          .date(value)
          .replace(/^\d{4}[/-]/, '')
          .replace(/:\d\d$/, '')
      : '—';
  const empty = (target, text) => target.replaceChildren(el('p', text, 'money-empty'));
  const state = (text, warn) => el('span', text, 'money-state' + (warn ? ' pending' : ''));
  const fmt = (value) => Number(value).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  const rowBtn = (label, fn) => Object.assign(action(label, fn), { className: 'finance-row-action money-button' });
  const tip = (text) => el('p', text, 'muted');
  const now = () => new Date().toLocaleTimeString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
  let revision = 0,
    dashboard,
    page = 1,
    driverNumber = 1,
    driverTicket = 0;
  let taskKind,
    current,
    selected,
    modalBusy = false;
  const read = (path) => api('/finance/' + path);

  function mount(integrated) {
    const root = $('moneyAdmin');
    root.querySelector('h1').after($('financeAssistant'));
    document.querySelector('.wallet').hidden = true;
    document.querySelector('.columns').hidden = true;
    $('metricSlot').append($('balance'));
    $('adminQuery').id = 'queryForm';
    $('adminFunds').id = 'orderFunds';
    root.append($('withdrawalPanel'), $('reconciliation'));
    views.forEach((key) => ($(key).hidden = true));
    $('withdrawalPanel').querySelector('h2').textContent = '提现审核';
    $('withdrawalPanel').querySelector('p').textContent = '申请后先冻结余额。审核通过后模拟到账，驳回后解冻。';
    for (const id of ['withdrawalFilter', 'reconcileFilter']) {
      const form = $(id),
        clear = el('button', '重置筛选');
      clear.type = 'button';
      clear.className = 'secondary';
      clear.onclick = () => {
        form.reset();
        if (id === 'withdrawalFilter') form.elements.status.value = 'PENDING';
        form.requestSubmit();
      };
      form.append(clear);
    }
    $('moneyReport').hidden = !integrated;
    $('moneyReport').after(link('经营分析 →', '/operations.html#report'));
    for (const [key, name] of Object.entries({ moneyRefresh: 'refresh', moneyReport: 'report', openTopup: 'plus' }))
      $(key).prepend(icon(name));
    $('openTopup').onclick = topup;
    $('moneyRefresh').onclick = (e) => run(refresh, e.currentTarget);
    $('closeMoney').onclick = () => $('moneyDialog').close();
    $('moneyDialog').oncancel = (e) => {
      if (modalBusy) e.preventDefault();
    };
    $('moneyDialog').onclose = () => {
      if (!$('moneyDialog').open) $('dialogBody').replaceChildren();
    };
    $('queryForm').onsubmit = (event) => {
      event.preventDefault();
      navigate(orderLink($('queryForm').elements.orderId.value));
    };
    $('allOrders').onclick = () => navigate('/finance.html#orders');
    $('rateCity').onchange = () => {
      $('rateRows').replaceChildren();
      run(refresh);
    };
    $('moneyNav').onclick = (e) => {
      const tab = e.target.closest('a');
      if (tab && !e.ctrlKey && !e.metaKey && !e.shiftKey) {
        e.preventDefault();
        navigate('/finance.html' + tab.hash);
      }
    };
    for (const group of ['period', 'dimension'])
      $(group).onclick = (e) => {
        if (e.target.tagName !== 'BUTTON' || !dashboard) return;
        for (const btn of $(group).children) btn.setAttribute('aria-pressed', String(btn === e.target));
        if (group === 'period') metrics();
        else chart();
      };
    window.addEventListener('popstate', route);
    window.addEventListener('hashchange', () => {
      if (location.href !== lastRoute) route();
    });
    root.hidden = false;
    document.title = '资金管理 - 行间';
  }
  let lastRoute = '';
  function route() {
    if ($('moneyDialog').open && !modalBusy) $('moneyDialog').close();
    page = 1;
    ui.notice('');
    window.scrollTo(0, 0);
    run(refresh);
  }
  function navigate(to) {
    history.pushState(null, '', to);
    route();
  }
  async function refresh() {
    const version = ++revision;
    lastRoute = location.href;
    const hash = location.hash.slice(1);
    const id = new URLSearchParams(location.search).get('orderId');
    selected = /^[1-9]\d{0,18}$/.test(id) ? id : null;
    taskKind = hash === 'refunds' ? 'REFUND' : hash === 'payments' ? 'PAYMENT' : null;
    current = taskKind ? 'tasks' : views.includes(hash) && hash !== 'tasks' ? hash : selected ? 'orders' : 'overview';
    for (const item of views) $(item).hidden = item !== current;
    for (const a of $('moneyNav').children) {
      if (a.hash === '#' + (taskKind ? 'reconciliation' : current)) a.setAttribute('aria-current', 'page');
      else a.removeAttribute('aria-current');
    }
    $('asOf').textContent = '正在更新…';
    try {
      if (current === 'orders') await orders(version);
      if (current === 'withdrawalPanel') await withdrawals();
      if (current === 'reconciliation') await reconcile();
      if (current === 'rates') await rates(version);
      if (current === 'tasks') await tasks(version);
      if (current === 'overview') {
        const data = await read('overview');
        if (version !== revision) return;
        dashboard = data;
        metrics();
        chart();
        queues(data.pending);
        splitRows('recentOrders', data.orders);
      }
      if (version === revision) $('asOf').textContent = '北京时间 ' + now() + ' 更新';
    } catch (error) {
      if (version !== revision) return;
      $('asOf').textContent = '更新失败，请刷新重试';
      throw error;
    }
  }
  function metrics() {
    const key = $('period').querySelector('[aria-pressed=true]').dataset.period;
    const d = dashboard[key];
    $('balance').replaceChildren();
    for (const [name, value, help, glyph] of [
      ['乘客实付', d.paid, d.payment_count + ' 笔成功支付', 'payment'],
      ['已退款', d.refunded, d.refund_count + ' 笔退款已到账', 'refund'],
      ['司机净收入', d.driver_net, '司机分成减退款扣回', 'driver'],
      ['平台净收入', d.platform_net, '服务费减平台退款', 'trend'],
    ]) {
      const box = el('div'),
        title = el('dt', name);
      title.prepend(icon(glyph));
      box.append(title, el('dd', '¥' + fmt(value)), el('small', help));
      $('balance').append(box);
    }
  }
  function chart() {
    const plot = $('trend');
    const cities = $('dimension').lastElementChild.getAttribute('aria-pressed') === 'true';
    $('chartTitle').textContent = cities ? '各城市累计平台净收入' : '近 7 天平台净收入';
    plot.replaceChildren();
    if (cities) {
      const rows = dashboard.cities;
      if (!rows.length) return empty(plot, '暂无城市收款记录');
      const max = Math.max(0.01, ...rows.map((x) => Math.abs(x.platform_net)));
      for (const item of rows) {
        const line = el('div', undefined, 'city-income'),
          bar = el('div'),
          fill = el('i');
        fill.style.width = (Math.abs(item.platform_net) / max) * 100 + '%';
        fill.classList.toggle('negative', item.platform_net < 0);
        bar.append(fill);
        line.append(el('span', item.city), bar, el('b', yuan(item.platform_net)));
        plot.append(line);
      }
      return;
    }
    const days = dashboard.daily;
    const top = Math.max(0, ...days.map((d) => d.platform_net));
    const low = Math.min(0, ...days.map((d) => d.platform_net));
    const range = top - low || 1;
    const bars = el('div', undefined, 'money-bars');
    bars.style.setProperty('--base', (Math.abs(low) / range) * 100 + '%');
    for (const d of days) {
      const cell = el('div'),
        sign = d.platform_net < 0;
      const bar = el('i', undefined, sign ? 'negative' : '');
      bar.style.height = (Math.abs(d.platform_net) / range) * 100 + '%';
      const number = el(
        'b',
        d.platform_net === 0
          ? '0'
          : Math.abs(d.platform_net) >= 10000
            ? (d.platform_net / 10000).toFixed(1) + '万'
            : fmt(d.platform_net),
      );
      const day = el('span', d.date.slice(5).replace('-', '/'));
      const hover = d.date + '　平台净收 ' + yuan(d.platform_net) + '　司机净收 ' + yuan(d.driver_net);
      cell.title = hover;
      cell.setAttribute('aria-label', hover);
      bar.append(number);
      cell.append(bar, day);
      bars.append(cell);
    }
    plot.append(bars);
    if (!top && !low) plot.append(el('div', '近 7 天平台净收入均为零', 'trend-zero'));
  }
  function queues(pending) {
    $('inboxTasks').replaceChildren();
    let total = 0;
    for (const [key, hash, title, why, glyph] of [
      ['withdrawals', 'withdrawalPanel', '提现待审核', '确认司机的提现申请', 'wallet'],
      ['payments', 'payments', '支付待核对', '核实乘客是否已付款', 'check'],
      ['refunds', 'refunds', '退款处理中', '查看原因并重试或驳回', 'refund'],
    ]) {
      const a = link(undefined, '#' + hash);
      const count = pending[key].total;
      const text = el('span', title);
      text.append(el('small', why));
      total += count;
      a.append(icon(glyph), text, el('b', count + ' 笔', count ? 'waiting' : ''), icon('next'));
      a.onclick = (e) => {
        if (e.ctrlKey || e.metaKey) return;
        e.preventDefault();
        if (key === 'withdrawals') {
          $('withdrawalFilter').reset();
          $('withdrawalFilter').elements.status.value = 'PENDING';
          filters.withdrawals = { status: 'PENDING' };
          pageNumber.withdrawals = 1;
        }
        navigate('/finance.html#' + hash);
      };
      $('inboxTasks').append(a);
    }
    $('taskCount').textContent = total;
  }
  // 订单总额、分账与退款净额分开展示，旧单不套用本日费率。
  function table(id, titles, items, cells, message) {
    if (!items.length) return empty($(id), message);
    ui.table(
      id,
      titles,
      items.map(() => titles.map(() => '')),
    );
    $(id)
      .querySelectorAll('tbody tr')
      .forEach((tr, i) => {
        cells(items[i]).forEach((value, j) => tr.cells[j].append(value ?? '—'));
      });
  }
  function splitRows(id, items, own = false) {
    const driver = ['订单', '乘客实付', '平台服务费', '司机分成', '退款扣回', '净收入'];
    const admin = ['订单', '城市 / 车型', '乘客实付', '已退款', '平台比例', '司机净收入', '平台净收入', '操作'];
    table(
      id,
      own ? driver : admin,
      items,
      (r) => {
        const order = el('div');
        order.append(
          link('#' + r.order_id, own ? '/history.html?orderId=' + r.order_id + '#detail' : orderLink(r.order_id)),
          el('small', shortDate(r.paid_at)),
        );
        const net = el('b', yuan(own ? r.driver_net : r.platform_net), 'money-value');
        if (own) {
          const fee = el('div', yuan(r.platform_amount));
          fee.append(el('small', percent(r.platform_rate)));
          return [order, yuan(r.amount), fee, yuan(r.driver_amount), yuan(r.driver_refund), net];
        }
        const refund = el('div', yuan(r.refunded));
        if (r.pending_refund > 0) refund.append(el('small', '处理中 ' + yuan(r.pending_refund)));
        return [
          order,
          r.city + '　' + (cars[r.vehicle_type] || '历史订单'),
          yuan(r.amount),
          refund,
          percent(r.platform_rate),
          yuan(r.driver_net),
          net,
          link('查账与退款', orderLink(r.order_id)),
        ];
      },
      own
        ? '还没有已收款的行程，收款后可在这里核对每单分成。'
        : '暂无成功支付的订单。乘客支付后，这里将列出每笔车费的去向。',
    );
  }
  async function driverPage(n = driverNumber) {
    const ticket = ++driverTicket;
    const data = await read('splits?size=6&page=' + n);
    if (ticket !== driverTicket) return;
    driverNumber = n;
    splitRows('driverSplitRows', data.items, true);
    pager('driverSplitPages', data, driverPage);
  }
  async function changePage(n) {
    page = n;
    await refresh();
  }
  async function orders(version) {
    const id = selected,
      box = $('orderFunds');
    $('queryForm').elements.orderId.value = id || '';
    $('allOrders').hidden = !id;
    $('allSplits').hidden = Boolean(id);
    box.replaceChildren();
    if (!id) {
      const data = await read('splits?size=12&page=' + page);
      if (version !== revision) return;
      splitRows('splitRows', data.items);
      pager('splitPages', data, changePage);
      return;
    }
    const url = 'orders/' + id;
    const [payments, refunds, parts] = await Promise.all([
      read(url + '/payments'),
      read(url + '/refunds'),
      read('splits?orderId=' + id),
    ]);
    if (version !== revision) return;
    const head = el('div', undefined, 'section-title order-line');
    head.append(link('订单 #' + id + ' ↗', '/history.html?orderId=' + id + '#detail'));
    if (!payments.length) {
      box.append(head, tip('暂无支付记录，暂时不能退款。'));
      return;
    }
    const bill = await read(url + '/checkout');
    if (version !== revision) return;
    const split = parts.items[0];
    const status = bill.status === 'SUCCESS' ? '已支付' : labels[bill.status] || '未支付';
    head.append(state(status, bill.status !== 'SUCCESS'), el('b', '账单 ' + yuan(bill.amount)));
    const open = payments.find((p) => p.status === 'UNKNOWN');
    if (open)
      head.append(
        Object.assign(
          action('核对支付', () => review('PAYMENT', open)),
          { id: 'handlePayment' },
        ),
      );
    if (bill.status === 'SUCCESS') {
      head.append(el('span', '已退 ' + yuan(bill.refunded)), el('span', '可退 ' + yuan(bill.refundable)));
      if (bill.pendingRefund > 0) head.append(state('处理中 ' + yuan(bill.pendingRefund), true));
      if (bill.refundable > 0)
        head.append(
          Object.assign(
            action('发起退款', () => refund(bill, split)),
            { id: 'startRefund' },
          ),
        );
    }
    box.append(head);
    if (split) {
      const data = el('div');
      data.id = 'distribution';
      box.append(
        el(
          'h3',
          split.city + '　' + (cars[split.vehicle_type] || '历史订单') + '　平台服务费 ' + percent(split.platform_rate),
        ),
        data,
      );
      table(
        data.id,
        ['收款方', '原始分账', '退款扣回', '当前净收入'],
        [
          [
            '司机 ' + (split.driver_name || '#' + split.driver_id),
            split.driver_amount,
            split.driver_refund,
            split.driver_net,
          ],
          ['平台', split.platform_amount, split.platform_refund, split.platform_net],
        ],
        ([name, amount, back, net]) => [name, yuan(amount), yuan(back), el('b', yuan(net), 'money-value')],
      );
    }
    for (const [name, values, isPay] of [
      ['支付记录', payments, true],
      ['退款记录', refunds, false],
    ]) {
      box.append(el('h3', name));
      if (!values.length) {
        box.append(tip('暂无退款'));
        continue;
      }
      for (const v of values) {
        const row = el('div', undefined, 'record-line');
        const text = el('div', isPay ? labels[v.channel] || v.channel : v.reason);
        text.append(el('small', ui.date(v.created_at) + '　' + (isPay ? '支付' : '退款') + '编号 ' + v.id));
        if (!isPay)
          text.append(el('small', '责任方 ' + (labels[v.responsibility] || '待认定') + (v.note ? '　' + v.note : '')));
        row.append(
          text,
          el('b', yuan(v.amount)),
          state(v.status === 'PENDING' ? '处理中' : labels[v.status], v.status !== 'SUCCESS'),
        );
        if (!isPay && v.status === 'PENDING') row.append(rowBtn('核对退款', () => review('REFUND', v)));
        box.append(row);
      }
    }
  }
  function withdrawalRows(items) {
    table(
      'withdrawalList',
      ['司机', '模拟收款账户', '提现金额', '状态', '申请时间', '审核信息', '操作'],
      items,
      (w) => {
        const info = el('div', w.status === 'PENDING' ? '预计 ' + shortDate(w.expected_at) : shortDate(w.reviewed_at));
        if (w.reason) info.append(el('small', w.reason));
        return [
          '#' + w.owner_id,
          w.account_label,
          el('b', yuan(w.amount)),
          state(labels[w.status], w.status !== 'PAID'),
          shortDate(w.created_at),
          info,
          w.status === 'PENDING'
            ? rowBtn('审核', () => review('WITHDRAWAL', w))
            : rowBtn('详情', () => showRecord('提现详情', w)),
        ];
      },
      '暂无符合条件的提现记录。可切换处理状态查看已审核的申请。',
    );
  }
  function reconciliationRows(items) {
    const kinds = {
      PAYMENT: '支付',
      REFUND: '退款',
      ORDER: '订单',
      WITHDRAWAL: '提现',
      WALLET: '钱包',
      LEDGER: '流水',
    };
    table(
      'reconcileRows',
      ['业务', '订单 / 用户', '金额', '状态', '对账结果', '创建时间', '操作'],
      items,
      (r) => {
        const actions = el('div');
        const pending =
          (r.kind === 'PAYMENT' && r.status === 'UNKNOWN') ||
          (['WITHDRAWAL', 'REFUND'].includes(r.kind) && r.status === 'PENDING');
        if (pending) actions.append(rowBtn(r.kind === 'WITHDRAWAL' ? '审核' : '核对', () => review(r.kind, r)));
        actions.append(rowBtn('详情', () => showRecord(kinds[r.kind] + '对账详情', r)));
        const label =
          r.kind === 'WALLET'
            ? '余额'
            : r.kind === 'ORDER'
              ? '已支付'
              : r.status === 'PENDING' && r.kind !== 'WITHDRAWAL'
                ? '处理中'
                : labels[r.status] || r.status;
        return [
          kinds[r.kind],
          r.order_id ? link('订单 #' + r.order_id, orderLink(r.order_id)) : '用户 #' + r.owner_id,
          yuan(r.amount),
          label,
          state(r.issue || '一致', Boolean(r.issue)),
          shortDate(r.created_at),
          actions,
        ];
      },
      '当前范围内没有待处理项或账务差异。可切换到全部记录逐笔核对。',
    );
  }
  async function tasks(version) {
    const payment = taskKind === 'PAYMENT';
    $('taskTitle').textContent = payment ? '支付待核对' : '退款处理中';
    $('taskHelp').textContent = payment
      ? '核实支付结果后再确认，核对期间乘客无需重复付款。'
      : '司机余额不足时，退款暂缓。可在余额恢复后重试，或填写原因驳回。';
    const data = await read('tasks?size=12&kind=' + taskKind + '&page=' + page);
    if (version !== revision) return;
    if (!data.items.length && page > 1) return changePage(page - 1);
    table(
      'taskRows',
      ['订单', '金额', payment ? '支付方式' : '申请人', payment ? '核对进度' : '退款原因', '提交时间', '操作'],
      data.items,
      (r) => [
        link('#' + r.order_id, orderLink(r.order_id)),
        yuan(r.amount),
        payment ? labels[r.channel] : r.name,
        r.note || '—',
        shortDate(r.created_at),
        payment && r.status !== 'UNKNOWN'
          ? '确认中'
          : rowBtn(payment ? '核对支付' : '处理退款', () => review(payment ? 'PAYMENT' : 'REFUND', r)),
      ],
      payment ? '暂无需要核对的支付。' : '暂无处理中的退款。',
    );
    pager('taskPages', data, changePage);
  }
  async function rates(version) {
    const [cities, prices] = await Promise.all([api('/pricing/cities'), read('rates')]);
    if (version !== revision) return;
    const select = $('rateCity'),
      before = select.value;
    const list = cities.filter((c) => !c.archived).sort((a, b) => Number(b.enabled) - Number(a.enabled));
    select.replaceChildren(...list.map((c) => new Option(c.name + '　' + c.code, c.code)));
    if (!list.length) return empty($('rateRows'), '请先到城市计价添加城市。');
    const city = list.find((c) => c.code === before) || list[0];
    select.value = city.code;
    const items = prices.filter((r) => r.cityCode === city.code);
    table(
      'rateRows',
      ['车型', '平台比例', '司机比例', '实付 100 元时平台收取', '司机入账', '操作'],
      items,
      (r) => {
        const name = el('div', cars[r.vehicleType]);
        name.append(el('small', city.enabled && city.carTypes.includes(r.vehicleType) ? '已开通' : '暂未开通'));
        const platform = el('b', percent(r.platformRate));
        if (!r.configured) platform.append(el('small', '默认'));
        return [
          name,
          platform,
          percent((100 - r.platformRate).toFixed(2)),
          yuan(r.platformRate),
          yuan(100 - r.platformRate),
          rowBtn('调整比例', () => editRate(city, r)),
        ];
      },
      '暂时没有可设置的车型',
    );
    $('rateRows')
      .querySelectorAll('tbody tr')
      .forEach((tr, i) => (tr.dataset.tier = items[i].vehicleType));
  }
  function dialog(title, description) {
    const body = $('dialogBody');
    body.replaceChildren();
    $('dialogError').textContent = '';
    $('dialogTitle').textContent = title;
    if (description) body.append(el('p', description, 'dialog-summary'));
    $('moneyDialog').showModal();
    return body;
  }
  function showRecord(title, r) {
    const body = dialog(title);
    const list = el('dl');
    for (const [name, value] of [
      ['编号', r.ref_id || r.id],
      ['订单', r.order_id && '#' + r.order_id],
      ['用户', r.owner_id && '#' + r.owner_id],
      ['金额', yuan(r.amount)],
      ['模拟收款账户', r.account_label],
      ['创建时间', r.created_at && ui.date(r.created_at)],
      ['核对次数', r.attempts],
      ['最近核对', r.last_checked && ui.date(r.last_checked)],
      ['审核时间', r.reviewed_at && ui.date(r.reviewed_at)],
      ['核对结果', r.issue],
      ['说明', r.reason || r.note],
    ])
      if (value != null && value !== '') list.append(el('dt', name), el('dd', value));
    body.append(list);
    if (r.order_id) body.append(link('查看订单资金明细 →', orderLink(r.order_id)));
  }
  function field(f, name, text, props = {}, options) {
    const label = el('label', text);
    const input = el(options ? 'select' : 'input');
    Object.assign(input, { name, required: true, autocomplete: 'off' }, props);
    if (options) for (const [key, value] of options) input.append(new Option(value, key));
    label.append(input);
    f.append(label);
    return input;
  }
  const amountInput = { type: 'number', min: '0.01', max: '9999999.99', step: '0.01', placeholder: '0.00' };
  function openForm(id, title, description) {
    const body = dialog(title, description);
    const f = el('form');
    f.id = id;
    f.autocomplete = 'off';
    body.append(f);
    return f;
  }
  // 只保存未确认的请求键。超时后可原样重试，换账号、换订单不复用。
  function submit(f, label, save, keyed = false) {
    const password = field(f, 'password', '管理员登录密码', {
      type: 'password',
      autocomplete: 'new-password',
      maxLength: 72,
      placeholder: '输入密码验证本次操作',
    });
    const buttons = el('div', undefined, 'dialog-actions');
    const cancel = el('button', '取消', 'secondary'),
      confirm = el('button', label);
    cancel.type = 'button';
    cancel.onclick = () => $('moneyDialog').close();
    confirm.type = 'submit';
    buttons.append(cancel, confirm);
    f.append(buttons);
    f.querySelector('input:not([readonly]):not([type=hidden]),select')?.focus();
    f.onsubmit = async (e) => {
      e.preventDefault();
      if (modalBusy) return;
      const d = Object.fromEntries(new FormData(f));
      const storage = ['ride.finance', user.id, f.id, d.orderId || d.ownerId].join('.');
      if (keyed) {
        d.requestKey = sessionStorage.getItem(storage) || requestKey();
        sessionStorage.setItem(storage, d.requestKey);
      }
      if ('amount' in d) d.amount = Number(d.amount);
      if ('approved' in d) d.approved = d.approved === '同意';
      modalBusy = true;
      const controls = [...f.elements].filter((x) => !x.disabled);
      controls.forEach((x) => (x.disabled = true));
      $('closeMoney').disabled = true;
      $('dialogError').textContent = '';
      let message;
      try {
        message = await save(d);
        if (keyed) sessionStorage.removeItem(storage);
      } catch (err) {
        if (err.name !== 'AbortError') $('dialogError').textContent = err.message;
        return;
      } finally {
        password.value = '';
        modalBusy = false;
        controls.forEach((x) => (x.disabled = false));
        $('closeMoney').disabled = false;
      }
      $('moneyDialog').close();
      ui.notice(message);
      window.scrollTo(0, 0);
      try {
        await refresh();
      } catch (err) {
        ui.notice(message + '　列表更新失败，请刷新查看。', true);
      }
    };
    return confirm;
  }
  function editRate(city, r) {
    const f = openForm(
      'rateForm',
      '调整平台分成',
      city.name + '　' + cars[r.vehicleType] + '　当前平台比例 ' + percent(r.platformRate),
    );
    const input = field(f, 'platformRate', '平台服务费比例（%）', {
      ...amountInput,
      min: '0',
      max: '100',
      value: r.platformRate,
    });
    const help = tip();
    f.append(help);
    input.oninput = () => {
      const value = input.valueAsNumber;
      help.textContent = input.validity.valid
        ? '新订单实付 100 元，平台收取 ' + yuan(value) + '，司机入账 ' + yuan(100 - value) + '。已有订单保持原比例。'
        : '请输入 0 至 100 之间的数字，最多保留两位小数。';
    };
    input.oninput();
    submit(f, '保存新比例', async (d) => {
      const res = await api('/finance/rates', 'PUT', {
        ...d,
        platformRate: Number(d.platformRate),
        cityCode: city.code,
        vehicleType: r.vehicleType,
      });
      return city.name + cars[r.vehicleType] + '新订单的平台服务费已调整为 ' + percent(res.platformRate);
    });
  }
  function topup() {
    const f = openForm('topupForm', '模拟充值', '为测试账户增加钱包余额。只影响教学数据，请核对用户编号和金额。');
    field(f, 'ownerId', '用户编号', {
      inputMode: 'numeric',
      pattern: '[1-9][0-9]{0,18}',
      placeholder: '在乘客或司机资料中查看',
    });
    field(f, 'amount', '充值金额（元）', amountInput);
    submit(
      f,
      '确认模拟充值',
      async (d) => {
        const r = await api('/finance/topups', 'POST', d);
        return '已为用户 #' + r.owner_id + ' 模拟充值 ' + yuan(r.amount);
      },
      true,
    );
  }
  function refund(bill, split) {
    const f = openForm(
      'refundForm',
      '发起退款',
      '订单 #' + bill.orderId + '　实付 ' + yuan(bill.amount) + '　剩余可退 ' + yuan(bill.refundable),
    );
    field(f, 'orderId', '', { type: 'hidden', value: bill.orderId, readOnly: true }).parentElement.hidden = true;
    const amount = field(f, 'amount', '退款金额（元）', { ...amountInput, max: bill.refundable });
    const all = el('button', '退还全部可退金额', 'plain');
    all.type = 'button';
    all.onclick = () => {
      amount.value = bill.refundable;
      amount.oninput();
    };
    const preview = tip();
    f.append(all, preview);
    amount.oninput = () => {
      preview.textContent = '平台和司机按本单比例分别退回。责任方只用于记录。';
      if (!split || !amount.validity.valid) return;
      const cents = Math.round(amount.valueAsNumber * 100);
      const cumulative = Math.round(split.refunded * 100) + cents;
      const platform =
        Math.floor((cumulative * Math.round(split.platform_rate * 100) + 5000) / 10000) -
        Math.round(split.platform_refund * 100);
      preview.textContent =
        '预计平台退回 ' +
        yuan(platform / 100) +
        '，司机扣回 ' +
        yuan((cents - platform) / 100) +
        '。责任方只用于记录。';
    };
    amount.oninput();
    field(f, 'reason', '退款原因', { maxLength: 200, placeholder: '请说明本次退款的原因' });
    field(
      f,
      'responsibility',
      '责任方',
      {},
      ['UNASSIGNED', 'DRIVER', 'PLATFORM', 'PASSENGER', 'OTHER'].map((x) => [x, labels[x]]),
    );
    submit(
      f,
      '确认退款',
      async ({ orderId, ...d }) => {
        const r = await api('/finance/orders/' + orderId + '/refunds', 'POST', d);
        const result = { SUCCESS: '已退回 ', PENDING: '退款处理中，尚未到账 ', FAILED: '退款未通过 ' };
        return '订单 #' + orderId + '　' + result[r.status] + yuan(r.amount);
      },
      true,
    );
  }
  function review(kind, r) {
    const choices = {
      PAYMENT: ['resolveForm', '核对支付', '确认支付成功', '确认支付失败', 'payments', 'resolve'],
      WITHDRAWAL: ['reviewForm', '审核提现', '通过并模拟到账', '驳回并解冻', 'withdrawals', 'review'],
      REFUND: ['refundReview', '处理退款', '重试退款', '驳回退款', 'refunds', 'review'],
    };
    const [id, title, yes, no, base, route] = choices[kind];
    const f = openForm(
      id,
      title,
      (r.order_id ? '订单 #' + r.order_id : '司机 #' + r.owner_id) +
        '　' +
        yuan(r.amount) +
        (r.account_label ? '　收款账户 ' + r.account_label : '') +
        (r.channel ? '　' + labels[r.channel] : ''),
    );
    if (r.note || r.reason) f.append(tip(r.note || r.reason));
    const ref = r.ref_id || r.id;
    field(f, 'id', title.slice(-2) + '编号', { readOnly: true, value: ref });
    const decision = field(f, 'approved', '处理结果', {}, [
      ['', '请选择核实结果'],
      ['同意', yes],
      ['拒绝', no],
    ]);
    let reason;
    if (kind !== 'PAYMENT')
      reason = field(f, 'reason', '处理意见', { maxLength: 200, required: false, placeholder: '驳回时必填' });
    else f.append(tip('请先核实扣款结果。确认成功会按下单比例分账，确认失败后乘客可以重新支付。'));
    const button = submit(f, '提交核实结果', async ({ id: ignored, ...d }) => {
      const r = await api('/finance/' + base + '/' + encodeURIComponent(ref) + '/' + route, 'POST', d);
      return (
        title + '　' + (r.status === 'PENDING' ? '仍在处理中' : labels[r.status] || r.status) + '　' + yuan(r.amount)
      );
    });
    decision.onchange = () => {
      if (reason) reason.required = decision.value === '拒绝';
      button.textContent = decision.value === '同意' ? yes : decision.value === '拒绝' ? no : '提交核实结果';
    };
  }
  return { mount, refresh, reconciliationRows, withdrawalRows, driverPage };
})();
